#!/usr/bin/env bash
# Isolated Playwright run against the HARDENED local stack (AP-4). Each invocation creates its own throwaway Compose
# project (name prefix cv-e2e-, its own database volume), runs the named suites in order, and removes ONLY that project and
# its volume. Existing projects and volumes (continuum-ap4*, continuum-hd, continuum-hp*) are never touched. Suites that
# use up state (20: first-administrator MFA enrolment) therefore always start from a fresh database, and the demo-start
# rate limit never carries over: the console is restarted between suites.
#
# Usage: ops/hardened/run-e2e.sh product|demo <env-file> <image-tag> [suite ...]
#   product default suites: e2e/20-product.spec.ts
#   demo    default suites: e2e/09-public-demo.spec.ts e2e/23-demo-ap3-tour.spec.ts e2e/24-accessibility.spec.ts
# Requires the images continuum-api:<tag> and continuum-console:<tag>, and one free port (HARDENED_HTTPS_PORT, default 8445).
# Host note: run nothing else heavy meanwhile; on a 7.4 GB host set E2E_TIMEOUT_SCALE=4.
set -euo pipefail
kind=${1:?product|demo}; envfile=${2:?env file}; tag=${3:?image tag}; shift 3
root=$(cd "$(dirname "$0")/../.." && pwd)
case "$kind" in
  product) base=$root/ops/product/docker-compose.product.yml; suites=("${@:-e2e/20-product.spec.ts}") ;;
  demo)    base=$root/ops/demo/docker-compose.demo.yml; suites=("${@:-e2e/09-public-demo.spec.ts e2e/23-demo-ap3-tour.spec.ts e2e/24-accessibility.spec.ts}") ;;
  *) echo "kind must be product or demo" >&2; exit 2 ;;
esac
read -r -a suites <<<"${suites[*]}"
proj="cv-e2e-$kind-$(date +%s)"
export HARDENED_HTTPS_PORT=${HARDENED_HTTPS_PORT:-8445} CONTINUUM_VERSION=$tag
dc() { docker compose -p "$proj" --env-file "$envfile" -f "$base" -f "$root/ops/hardened/docker-compose.hardened.yml" "$@"; }
cleanup() { dc down -v --remove-orphans >/dev/null 2>&1 || true; echo "removed project $proj and its volume"; }
trap cleanup EXIT
dc up -d --no-build
healthy() { for _ in $(seq 1 90); do [ "$(docker inspect -f '{{.State.Health.Status}}' "$1" 2>/dev/null)" = healthy ] && return 0; sleep 4; done; echo "$1 not healthy" >&2; return 1; }
healthy "$proj-api-1"; healthy "$proj-console-1"
export CONSOLE_URL="https://localhost:$HARDENED_HTTPS_PORT" CONSOLE_INSECURE_TLS=1 E2E_TIMEOUT_SCALE=${E2E_TIMEOUT_SCALE:-4}
if [ "$kind" = product ]; then
  export PRODUCT_ADMIN_EMAIL=$(grep '^PRODUCT_ADMIN_EMAIL=' "$envfile" | cut -d= -f2-)
  export PRODUCT_ADMIN_PASSWORD=$(grep '^PRODUCT_ADMIN_PASSWORD=' "$envfile" | cut -d= -f2-)
fi
rc=0
cd "$root/console"
for s in "${suites[@]}"; do
  docker restart "$proj-console-1" >/dev/null; healthy "$proj-console-1"
  echo "== $s"; npx playwright test "$s" --reporter=line || rc=1
done
exit $rc
