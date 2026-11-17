#!/usr/bin/env bash
# Starts a previously deployed image tag again on the reviewer-demo host (docs/ROLLBACK_PROCEDURE.md).
# Application rollback only: database migrations are forward-only and are never reversed. The previous version must
# be compatible with the current schema (every migration is additive, and Flyway ignores migrations newer than the
# code). The demo reset script is never run.
#
#   rollback.sh [tag]     tag defaults to the one recorded in /var/lib/continuum/previous
set -Eeuo pipefail
REPO="${CONTINUUM_REPO:-/opt/continuum}"
STATE="${CONTINUUM_STATE:-/var/lib/continuum}"
TAG="${1:-$(cat "$STATE/previous" 2>/dev/null || true)}"
[[ "$TAG" =~ ^[0-9a-f]{7,40}$|^local$ ]] || { echo "usage: rollback.sh <image tag>" >&2; exit 64; }
docker image inspect "continuum-api:$TAG" >/dev/null && docker image inspect "continuum-console:$TAG" >/dev/null || {
  echo "images for $TAG are not on this host" >&2
  exit 66
}
exec 9>"$STATE/deploy.lock"
flock -n 9 || { echo "a deployment is running" >&2; exit 75; }
cd "$REPO"
CONTINUUM_VERSION="$TAG" docker compose --env-file ops/demo/.env -f ops/demo/docker-compose.demo.yml up -d --no-build api console
for ((i = 0; i < 300; i += 5)); do
  [[ "$(docker inspect continuum-demo-api-1 --format '{{.State.Health.Status}}')" == healthy ]] && break
  sleep 5
done
docker inspect continuum-demo-api-1 --format 'api {{.Config.Image}} {{.State.Health.Status}}'
docker inspect continuum-demo-console-1 --format 'console {{.Config.Image}} {{.State.Health.Status}}'
printf '{"at":"%s","rollbackTo":"%s"}\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$TAG" >> "$STATE/deployments.log"
