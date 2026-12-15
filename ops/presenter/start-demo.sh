#!/usr/bin/env bash
# One-command presenter setup for the CONTINUUM demonstration (L1: one local machine, synthetic data, no cost).
#
#   ops/presenter/start-demo.sh [--tag TAG] [--port N] [--build] [--check] [--down]
#
#   (no flag)  check prerequisites, create or validate the local environment, start the hardened demo stack,
#              wait until it is healthy and prove that HTTPS verifies against the stack's own local CA,
#              then print the URL and the readiness report.
#   --check    only report prerequisites and configuration; change nothing (does not even create the env file).
#   --build    build the two images from this checkout if they are missing (needs Docker only; slow the first time).
#   --down     stop the presenter stack. Never deletes volumes or data.
#   --tag      image tag (default: local).     --port   local HTTPS port (default: 8447).
#
# Safety: it uses its OWN Compose project (continuum-presenter) and volume. It never removes volumes, never prunes,
# never touches the other CONTINUUM projects (continuum-*, cv-e2e-*), never overwrites an existing env file, never
# disables TLS verification, publishes only 127.0.0.1, and keeps every secret outside the repository
# (default: ~/.continuum-presenter, mode 700 / 600).
set -euo pipefail

TAG=local; PORT=8447; BUILD=0; CHECK=0; DOWN=0
while [ $# -gt 0 ]; do
  case "$1" in
    --tag) TAG=${2:?--tag needs a value}; shift 2 ;;
    --port) PORT=${2:?--port needs a value}; shift 2 ;;
    --build) BUILD=1; shift ;;
    --check) CHECK=1; shift ;;
    --down) DOWN=1; shift ;;
    -h|--help) sed -n 2,19p "$0"; exit 0 ;;
    *) echo "unknown option: $1 (try --help)" >&2; exit 2 ;;
  esac
done

export MSYS_NO_PATHCONV=1   # Git Bash on Windows: do not rewrite container paths
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
STATE=${CONTINUUM_PRESENTER_HOME:-$HOME/.continuum-presenter}
ENVF=$STATE/demo.env; KEYS=$STATE/keys; OVERRIDE=$STATE/override.yml; CA=$STATE/caddy-local-root.crt
PROJ=continuum-presenter
FAIL=0; WARN=0
# A native (Windows) openssl does not understand Git Bash paths when path conversion is off: pass it native paths.
wp() { if command -v cygpath >/dev/null 2>&1; then cygpath -m "$1"; else printf '%s' "$1"; fi; }
ok()   { printf '  [ ok ] %s\n' "$*"; }
warn() { printf '  [warn] %s\n' "$*"; WARN=$((WARN+1)); }
bad()  { printf '  [FAIL] %s\n' "$*"; FAIL=$((FAIL+1)); }
need() { command -v "$1" >/dev/null 2>&1 && ok "$1 found" || bad "$1 not found. $2"; }
dc() {
  HARDENED_HTTPS_PORT=$PORT CONTINUUM_VERSION=$TAG docker compose -p "$PROJ" --env-file "$(wp "$ENVF")" \
    -f "$(wp "$ROOT/ops/demo/docker-compose.demo.yml")" -f "$(wp "$ROOT/ops/hardened/docker-compose.hardened.yml")" -f "$(wp "$OVERRIDE")" "$@"
}

if [ "$DOWN" = 1 ]; then
  if [ -f "$ENVF" ] && [ -f "$OVERRIDE" ]; then dc down --remove-orphans; echo "Stopped $PROJ. Volumes were kept."; else echo "Nothing to stop: no presenter configuration at $STATE"; fi
  exit 0
fi

echo "CONTINUUM presenter setup (L1: local, synthetic data, no cost)"
echo "Checking prerequisites"
need docker "Install Docker Desktop (or Docker Engine) and start it."
need openssl "Install OpenSSL (it ships with Git for Windows)."
need curl "Install curl."
if command -v docker >/dev/null 2>&1; then
  if docker info >/dev/null 2>&1; then ok "the Docker daemon is running"; else bad "the Docker daemon is not reachable. Start Docker Desktop and retry."; fi
  if docker compose version >/dev/null 2>&1; then ok "docker compose available"; else bad "docker compose v2 is required."; fi
  mem=$(docker info --format '{{.MemTotal}}' 2>/dev/null || echo 0)
  if [ "${mem:-0}" -ge 3000000000 ] 2>/dev/null; then ok "Docker has $((mem/1024/1024)) MiB of memory"; else warn "Docker has under 3 GB of memory; the stack needs about 2.5 GB. Raise it in Docker Desktop settings and stop other stacks."; fi
  running=$(docker ps --format '{{.Names}}' 2>/dev/null | grep -E '^(continuum-|cv-e2e-)' | grep -v "^$PROJ-" || true)
  [ -z "$running" ] && ok "no other CONTINUUM stack is running" || warn "other CONTINUUM containers are running ($(echo "$running" | head -3 | tr '\n' ' ')...): on a small host stop them first. They are left untouched."
  for img in continuum-api continuum-console; do
    if docker image inspect "$img:$TAG" >/dev/null 2>&1; then ok "image $img:$TAG present"
    elif [ "$BUILD" = 1 ]; then ok "image $img:$TAG will be built (--build)"
    else bad "image $img:$TAG is missing. Re-run with --build, or build it: docker build -t $img:$TAG $([ "$img" = continuum-console ] && echo console || echo .)"; fi
  done
fi
if (exec 3<>"/dev/tcp/127.0.0.1/$PORT") 2>/dev/null; then
  if docker ps --format '{{.Names}}' 2>/dev/null | grep -q "^$PROJ-proxy-1$"; then ok "port $PORT is held by this presenter stack (it will be reused)"; else bad "port $PORT is already in use by something else. Choose another with --port."; fi
else ok "port $PORT is free"; fi

echo "Checking configuration in $STATE"
REQUIRED="CONTINUUM_DEMO_SIGNING_KEY CONTINUUM_ASSURANCE_EVIDENCE_KEY CONTINUUM_PAYLOAD_KEY CONTINUUM_TRUST_SIGNING_KEY CONSOLE_SESSION_SECRET POSTGRES_PASSWORD CONTINUUM_DB_OWNER_PASSWORD CONTINUUM_DB_APP_PASSWORD CONTINUUM_DB_WORKER_PASSWORD CONTINUUM_DB_PROVISIONER_PASSWORD CONTINUUM_DB_PAYLOAD_PASSWORD CONTINUUM_DB_IDENTITY_PASSWORD CONTINUUM_HOST"
if [ -f "$ENVF" ]; then
  missing=""
  for v in $REQUIRED; do grep -Eq "^$v=.+" "$ENVF" || missing="$missing $v"; done
  if [ -n "$missing" ]; then bad "the existing $ENVF lacks:$missing. It is never overwritten: add the values or move the file aside."; else ok "environment file complete (not shown, not modified)"; fi
  grep -Eq '^CONTINUUM_HOST=localhost$' "$ENVF" || warn "CONTINUUM_HOST is not 'localhost'; the printed URL and the TLS check assume localhost."
  [ -f "$KEYS/demo-signing-public.pem" ] && ok "demo public key present" || bad "the demo public key $KEYS/demo-signing-public.pem is missing; it must match the private key in the env file."
else
  if [ "$CHECK" = 1 ]; then warn "no environment yet; a real run would generate one in $STATE (secrets stay outside the repository)"; else ok "no environment yet; it will be generated now"; fi
fi

if [ "$FAIL" -gt 0 ]; then echo; echo "Not ready: $FAIL problem(s). Nothing was started or changed."; exit 1; fi
if [ "$CHECK" = 1 ]; then echo; echo "Ready to start ($WARN warning(s)). Nothing was changed (--check)."; exit 0; fi

# ------------------------------------------------------------------ configuration
umask 077
mkdir -p "$KEYS"
if [ ! -f "$ENVF" ]; then
  tmp=$(mktemp -d); trap 'rm -rf "$tmp"' EXIT
  openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$(wp "$tmp")/private.pem" 2>/dev/null || { echo "openssl could not create a key" >&2; exit 1; }
  openssl rsa -in "$(wp "$tmp")/private.pem" -pubout -out "$(wp "$KEYS")/demo-signing-public.pem" 2>/dev/null || { echo "openssl could not write the public key" >&2; exit 1; }
  rnd() { openssl rand -base64 "$1" | tr -d '\r\n/+='; }
  {
    echo "CONTINUUM_DEMO_SIGNING_KEY=$(openssl pkcs8 -topk8 -nocrypt -in "$(wp "$tmp")/private.pem" -outform DER | base64 | tr -d '\r\n')"
    echo "CONTINUUM_ASSURANCE_EVIDENCE_KEY=$(openssl rand -base64 32 | tr -d '\r\n')"
    echo "CONTINUUM_PAYLOAD_KEY=$(openssl rand -base64 32 | tr -d '\r\n')"
    echo "CONSOLE_SESSION_SECRET=$(rnd 48)"
    echo "CONTINUUM_TRUST_SIGNING_KEY=$(openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 2>/dev/null | openssl pkcs8 -topk8 -nocrypt -outform DER | base64 | tr -d '\r\n')"
    for v in POSTGRES_PASSWORD CONTINUUM_DB_OWNER_PASSWORD CONTINUUM_DB_APP_PASSWORD CONTINUUM_DB_WORKER_PASSWORD CONTINUUM_DB_PROVISIONER_PASSWORD CONTINUUM_DB_PAYLOAD_PASSWORD CONTINUUM_DB_IDENTITY_PASSWORD; do echo "$v=$(rnd 32)"; done
    echo "CONTINUUM_HOST=localhost"
  } > "$ENVF"
  chmod 600 "$ENVF" 2>/dev/null || true
  echo "Generated a new local environment in $STATE (never commit or share it)."
fi
# The public key is mounted from the state directory, not from the repository's ops/demo/keys.
kp=$KEYS/demo-signing-public.pem; command -v cygpath >/dev/null 2>&1 && kp=$(cygpath -m "$kp")
cat > "$OVERRIDE" <<YML
services:
  api:
    volumes:
      - "$kp:/run/demo/demo-signing-public.pem:ro"
YML

if [ "$BUILD" = 1 ]; then
  docker image inspect "continuum-api:$TAG" >/dev/null 2>&1 || { echo "Building continuum-api:$TAG (first build is slow)"; docker build -t "continuum-api:$TAG" "$(wp "$ROOT")"; }
  docker image inspect "continuum-console:$TAG" >/dev/null 2>&1 || { echo "Building continuum-console:$TAG"; docker build -t "continuum-console:$TAG" "$(wp "$ROOT/console")"; }
fi

# ------------------------------------------------------------------ start and wait
echo "Starting the hardened demo stack ($PROJ, port $PORT)"
dc up -d --no-build
healthy() { for _ in $(seq 1 90); do [ "$(docker inspect -f '{{.State.Health.Status}}' "$1" 2>/dev/null)" = healthy ] && return 0; sleep 4; done; return 1; }
healthy "$PROJ-api-1" && ok "api healthy" || { bad "api did not become healthy: docker logs $PROJ-api-1"; exit 1; }
healthy "$PROJ-console-1" && ok "console healthy" || { bad "console did not become healthy: docker logs $PROJ-console-1"; exit 1; }

# ------------------------------------------------------------------ TLS: trust the stack's own local CA, verified, never skipped
URL=https://localhost:$PORT
for _ in $(seq 1 30); do
  # (docker cp cannot read the proxy's tmpfs, so read the public certificate through exec)
  docker exec "$PROJ-proxy-1" cat /data/caddy/pki/authorities/local/root.crt > "$CA" 2>/dev/null && [ -s "$CA" ] && break
  curl -s -o /dev/null --max-time 5 --resolve "localhost:$PORT:127.0.0.1" -k "$URL/" || true   # first request makes Caddy create its CA; -k only here, only to trigger issuance
  sleep 2
done
[ -s "$CA" ] || { bad "could not read the local CA certificate from the proxy"; exit 1; }
cam=$CA; command -v cygpath >/dev/null 2>&1 && cam=$(cygpath -m "$CA")
# Windows curl (Schannel) also asks for revocation status, which a private local CA does not publish. Only the revocation
# lookup is skipped there; the chain to the pinned CA file, the host name and the expiry are still verified.
norevoke=""; curl --version | grep -qi schannel && norevoke="--ssl-no-revoke"
if curl -fsS --max-time 20 $norevoke --cacert "$cam" --resolve "localhost:$PORT:127.0.0.1" "$URL/api/health" >/dev/null; then ok "HTTPS verified against the local CA (certificate chain, host name and expiry checked${norevoke:+; revocation lookup skipped: a private CA publishes none}"")"; else bad "HTTPS did not verify against the local CA"; exit 1; fi
# Negative control: the same request WITHOUT the CA must fail, proving verification is real and not bypassed.
if curl -fsS --max-time 20 $norevoke --resolve "localhost:$PORT:127.0.0.1" "$URL/api/health" >/dev/null 2>&1; then bad "HTTPS succeeded without the CA: verification is not effective"; exit 1; else ok "negative control: without the CA the connection is refused, as it should be"; fi
fp=$(openssl x509 -in "$(wp "$CA")" -noout -fingerprint -sha256 | cut -d= -f2)

cat <<TXT

READY (L1, local, synthetic data)
  Open:   $URL/demo        (use the host name 'localhost'; an IP address cannot match the certificate)
  Stop:   ops/presenter/start-demo.sh --down      (keeps all data; nothing is ever deleted)

Browser trust (one-time, optional; your choice, nothing was changed on your machine):
  The certificate is issued by this stack's own local CA, so a browser warns until you trust it.
  CA file:        $CA
  SHA-256 of CA:  $fp
  Compare that fingerprint, then trust the file for your user only:
    Windows:  certutil -user -addstore Root "$cam"        (remove later: certutil -user -delstore Root "Caddy Local Authority*")
    macOS:    security add-trusted-cert -r trustRoot -k ~/Library/Keychains/login.keychain-db "$CA"
    Linux:    import it into your browser's own certificate store (Settings > Certificates > Authorities)
  The CA is held in memory by the stack and is recreated whenever the proxy container is recreated; trust it again then.
  Do NOT disable certificate checks. curl and the checks above use --cacert with this file.
Warnings: $WARN
TXT
