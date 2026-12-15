#!/usr/bin/env sh
# Generates every secret the Render Free showcase needs, on YOUR machine, into a directory OUTSIDE the repository.
# Nothing is sent anywhere. Paste the values into the Render dashboard by hand (docs/RENDER_ENVIRONMENT_VARIABLES.md),
# upload demo-signing-public.pem as a Secret File of continuum-api, then delete the directory (or keep it in a password
# manager). Never commit the output; never paste it into chat, tickets or documents.
#
# Usage: ops/render/generate-render-secrets.sh <output-directory-outside-the-repository>
set -eu
out=${1:?usage: generate-render-secrets.sh <output-directory-outside-the-repository>}
repo="$(cd "$(dirname "$0")/../.." && pwd)"
mkdir -p "$out"
out="$(cd "$out" && pwd)"
case "$out/" in
  "$repo"/*) echo "refusing: $out is inside the repository; choose a directory outside it" >&2; exit 2 ;;
esac
umask 077
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

# Alphanumeric only, so that the roles script can substitute them into SQL safely.
rnd() { openssl rand -base64 48 | tr -dc 'A-Za-z0-9' | cut -c1-"$1"; }

openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$tmp/private.pem" 2>/dev/null
openssl rsa -in "$tmp/private.pem" -pubout -out "$out/demo-signing-public.pem" 2>/dev/null
{
  echo "# continuum-api (Render dashboard > continuum-api > Environment). Generated $(date -u +%Y-%m-%dT%H:%M:%SZ)."
  echo "CONTINUUM_SECRETS_REFS_DEMOSIGNING_0_VALUE=$(openssl pkcs8 -topk8 -nocrypt -in "$tmp/private.pem" -outform DER | base64 | tr -d '\r\n')"
  echo "CONTINUUM_SECRETS_REFS_PAYLOADKEY_0_VALUE=$(openssl rand -base64 32 | tr -d '\r\n')"
  echo "CONTINUUM_SECRETS_REFS_ASSURANCEEVIDENCE_0_VALUE=$(openssl rand -base64 32 | tr -d '\r\n')"
  echo "CONTINUUM_SECRETS_REFS_TRUSTSIGNING_0_VALUE=$(openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 2>/dev/null | openssl pkcs8 -topk8 -nocrypt -outform DER | base64 | tr -d '\r\n')"
  for v in OWNER APP WORKER PROVISIONER PAYLOAD IDENTITY; do
    echo "CONTINUUM_DB_${v}_PASSWORD=$(rnd 40)"
  done
  echo "# continuum-console (Render dashboard > continuum-console > Environment). Give this code only to invited viewers."
  echo "CONSOLE_DEMO_ACCESS_CODE=$(rnd 20)"
} > "$out/render-secrets.env"
echo "Written: $out/render-secrets.env and $out/demo-signing-public.pem (readable by you only)."
echo "CONTINUUM_DB_IDENTITY_PASSWORD is used only by ops/render/init-db-roles.sh; the demo does not use that role."
