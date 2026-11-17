#!/usr/bin/env bash
# CONTINUUM reviewer-demo deployment of one exact, CI-approved commit (docs/DEPLOYMENT_RUNBOOK.md).
#
# Run on the reviewer-demo host only, by the SSM document Continuum-DeployReviewerDemo, which has already fetched
# origin/main, verified that <sha> is on main and checked it out detached. Never run the demo reset script here, never
# remove a volume, never print a secret.
#
#   deploy.sh <40-hex commit>
#
# Steps: lock, preflight, add new secret variables to .env without touching existing ones, check migration
# compatibility, build the API then the console image (sequentially: 4 GiB host), validate compose, start, wait for
# API readiness (database security included), console health and HTTPS through Caddy reporting this revision, record,
# prune old images. If the new version does not become healthy, the previous images are started again (application
# rollback; database migrations are forward-only and are never reversed).
set -Eeuo pipefail

SHA="${1:-}"
REPO="${CONTINUUM_REPO:-/opt/continuum}"
STATE="${CONTINUUM_STATE:-/var/lib/continuum}"
HOST="${CONTINUUM_PUBLIC_HOST:-continuum.gokul.quest}"
COMPOSE_FILE="$REPO/ops/demo/docker-compose.demo.yml"
ENV_FILE="$REPO/ops/demo/.env"
KEEP_IMAGES=3

if [[ ! "$SHA" =~ ^[0-9a-f]{40}$ ]]; then
  echo "usage: deploy.sh <40-hex commit>" >&2
  exit 64
fi
mkdir -p "$STATE"
chmod 700 "$STATE"
log() { printf '%s %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$*" | tee -a "$STATE/deploy.log"; }
record() { printf '{"at":"%s","sha":"%s","result":"%s","previous":"%s"}\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$SHA" "$1" "${PREVIOUS:-}" >> "$STATE/deployments.log"; }

exec 9>"$STATE/deploy.lock"
if ! flock -n 9; then
  log "another deployment is running; refusing to start a second one"
  exit 75
fi

cd "$REPO"
OWNER="$(stat -c %U "$REPO")"
HEAD="$(runuser -u "$OWNER" -- git -C "$REPO" rev-parse HEAD)"
if [[ "$HEAD" != "$SHA" ]]; then
  log "checkout is $HEAD, expected $SHA; refusing"
  exit 65
fi
compose() { CONTINUUM_VERSION="$TARGET" docker compose --env-file "$ENV_FILE" -f "$COMPOSE_FILE" "$@"; }
SHORT="${SHA:0:12}"
TARGET="$SHORT"

log "deploying $SHA"
# ------------------------------------------------------------------------------------------------- preflight
command -v docker >/dev/null || { log "docker is missing"; exit 69; }
docker compose version >/dev/null || { log "the docker compose plugin is missing"; exit 69; }
docker buildx version >/dev/null 2>&1 || { log "the docker buildx plugin is missing (docker compose build needs it)"; exit 69; }
[[ -f "$ENV_FILE" ]] || { log "$ENV_FILE is missing (see docs/DEPLOYMENT_RUNBOOK.md)"; exit 66; }
avail_kb="$(df -Pk "$REPO" | awk 'NR==2{print $4}')"
(( avail_kb > 5*1024*1024 )) || { log "less than 5 GiB of free disk"; exit 70; }
if ! swapon --show=NAME --noheadings | grep -q .; then
  log "warning: no swap is enabled; image builds may run out of memory on a 4 GiB host"
fi
log "memory before build: $(free -m | awk '/Mem:/{print "used " $3 " MiB, available " $7 " MiB"}')"

# ----------------------------------------------------------------------- new secret variables (values never printed)
bash "$REPO/ops/deploy/ensure-env.sh" "$ENV_FILE" | while read -r line; do log "$line"; done

# --------------------------------------------------------------------------------------- previous version
PREVIOUS="$(docker inspect continuum-demo-api-1 --format '{{.Config.Image}}' 2>/dev/null | sed -n 's/^continuum-api://p' || true)"
log "previous api image tag: ${PREVIOUS:-none}"

# ------------------------------------------------------------------------- migration compatibility check
if docker inspect continuum-demo-postgres-1 >/dev/null 2>&1; then
  applied="$(docker exec continuum-demo-postgres-1 psql -U postgres -d continuum -Atc \
    "SELECT version FROM platform.flyway_schema_history WHERE success AND version IS NOT NULL ORDER BY installed_rank" 2>/dev/null || true)"
  for v in $applied; do
    if ! ls "$REPO/src/main/resources/db/migration/" | grep -q "^V0*${v}__"; then
      log "the database has migration V$v that commit $SHORT does not know: refusing a downgrade"
      record REFUSED_DOWNGRADE
      exit 67
    fi
  done
  log "migration check passed ($(echo "$applied" | wc -w) applied migrations known to this commit)"
fi

# ---------------------------------------------------------------------------------- build, one at a time
export DOCKER_BUILDKIT=1
log "building the API image continuum-api:$TARGET"
compose build --build-arg CONTINUUM_REVISION="$SHA" api 2>&1 | tail -n 5
log "building the console image continuum-console:$TARGET"
compose build --build-arg CONTINUUM_REVISION="$SHA" console 2>&1 | tail -n 5
compose config --quiet
log "images built; memory: $(free -m | awk '/Mem:/{print "available " $7 " MiB"}')"

rollback() {
  local reason="$1"
  log "deployment failed: $reason"
  if [[ -n "${PREVIOUS:-}" ]] && docker image inspect "continuum-api:$PREVIOUS" >/dev/null 2>&1; then
    log "starting the previous version $PREVIOUS again (application rollback; migrations are not reversed)"
    TARGET="$PREVIOUS"
    compose up -d --no-build api console || true
    if wait_healthy continuum-demo-api-1 300 && wait_healthy continuum-demo-console-1 120; then
      log "previous version $PREVIOUS is serving again"
      record ROLLED_BACK
    else
      log "the previous version did not become healthy either: manual action needed (docs/ROLLBACK_PROCEDURE.md)"
      record FAILED_ROLLBACK
    fi
  else
    log "no previous image to roll back to: manual action needed (docs/ROLLBACK_PROCEDURE.md)"
    record FAILED
  fi
  exit 1
}

wait_healthy() {
  local name="$1" seconds="$2" status=""
  for ((i = 0; i < seconds; i += 5)); do
    status="$(docker inspect "$name" --format '{{.State.Health.Status}}' 2>/dev/null || echo missing)"
    [[ "$status" == "healthy" ]] && return 0
    sleep 5
  done
  log "$name is $status after ${seconds}s"
  return 1
}

# --------------------------------------------------------------------------------------------- start
log "starting $TARGET (the API restarts: open demonstration sessions end)"
compose up -d --no-build || rollback "compose up failed"
wait_healthy continuum-demo-api-1 300 || rollback "API readiness"
wait_healthy continuum-demo-console-1 120 || rollback "console health"
served=""
for ((i = 0; i < 24; i++)); do
  served="$(curl -fsS --max-time 10 --resolve "$HOST:443:127.0.0.1" "https://$HOST/api/health" 2>/dev/null || true)"
  [[ "$served" == *"\"revision\":\"$SHA\""* ]] && break
  sleep 5
done
[[ "$served" == *"\"revision\":\"$SHA\""* ]] || rollback "HTTPS through Caddy does not serve revision $SHA"
log "HTTPS through Caddy serves revision $SHA"

# --------------------------------------------------------------------------------------------- record
echo "$SHA" > "$STATE/current"
[[ -n "${PREVIOUS:-}" ]] && echo "$PREVIOUS" > "$STATE/previous"
record DEPLOYED
log "memory after start: $(free -m | awk '/Mem:/{print "used " $3 " MiB, available " $7 " MiB"}')"

# ------------------------------------------------------------- keep the newest images, the current and previous
for repo in continuum-api continuum-console; do
  docker image ls "$repo" --format '{{.CreatedAt}}|{{.Tag}}' | sort -r | awk -F'|' '{print $2}' | tail -n +$((KEEP_IMAGES + 1)) |
    while read -r tag; do
      [[ "$tag" == "$TARGET" || "$tag" == "${PREVIOUS:-}" ]] && continue
      docker image rm "$repo:$tag" >/dev/null 2>&1 && log "removed old image $repo:$tag" || true
    done
done
docker builder prune -f --filter until=72h >/dev/null 2>&1 || true
log "deployed $SHA"
