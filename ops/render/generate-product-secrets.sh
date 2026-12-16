#!/usr/bin/env sh
# Generates every secret the Render + Neon acceptance deployment of the FULL PRODUCT needs, on YOUR machine, into a
# directory OUTSIDE the repository. Nothing is sent anywhere and no secret is printed. Paste the values into the Render
# dashboard by hand (docs/RENDER_NEON_PRODUCT_DEPLOYMENT.md), run ops/render/init-neon-roles.sh with the same file, then
# keep the directory in a password manager or delete it. Never commit the output; never paste it into chat, tickets or
# documents. The gateway key is NOT generated here: Render creates it and shares it between the two services.
#
# Usage: ops/render/generate-product-secrets.sh <output-directory-outside-the-repository> [administrator-email]
#   The administrator e-mail defaults to a synthetic address; use one that does not identify a real person if you can.
set -eu
out=${1:?usage: generate-product-secrets.sh <output-directory-outside-the-repository> [administrator-email]}
admin_email=${2:-platform.admin@acceptance.test}
repo="$(cd "$(dirname "$0")/../.." && pwd)"
command -v openssl >/dev/null || { echo "openssl is required" >&2; exit 2; }
mkdir -p "$out"
out="$(cd "$out" && pwd)"
case "$out/" in
  "$repo"/*) echo "refusing: $out is inside the repository; choose a directory outside it" >&2; exit 2 ;;
esac
case "$admin_email" in
  *@*.*) ;;
  *) echo "the administrator e-mail address does not look like an address" >&2; exit 2 ;;
esac
file="$out/product-secrets.env"
[ ! -e "$file" ] || { echo "refusing to overwrite $file; secrets are never regenerated over existing ones" >&2; exit 2; }
umask 077
# Alphanumeric only, so that the roles script can substitute the database passwords into SQL safely.
rnd() { openssl rand -base64 96 | tr -dc 'A-Za-z0-9' | cut -c1-"$1"; }
b64() { printf '%s' "$1" | base64 | tr -d '\r\n'; }
ec() { openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 2>/dev/null | openssl pkcs8 -topk8 -nocrypt -outform DER | base64 | tr -d '\r\n'; }

console_key="$(rnd 48)"
admin_password="Admin-$(rnd 28)"
{
  echo "# continuum-api  (Render dashboard > continuum-api > Environment). Generated $(date -u +%Y-%m-%dT%H:%M:%SZ). Keep private."
  for v in OWNER APP WORKER PROVISIONER PAYLOAD IDENTITY; do
    echo "CONTINUUM_DB_${v}_PASSWORD=$(rnd 40)"
  done
  echo "CONTINUUM_SECRETS_REFS_PAYLOADKEY_0_VALUE=$(openssl rand -base64 32 | tr -d '\r\n')"
  echo "CONTINUUM_SECRETS_REFS_ASSURANCEEVIDENCE_0_VALUE=$(openssl rand -base64 32 | tr -d '\r\n')"
  echo "CONTINUUM_SECRETS_REFS_IDENTITYMFA_0_VALUE=$(openssl rand -base64 32 | tr -d '\r\n')"
  echo "CONTINUUM_SECRETS_REFS_AICREDENTIAL_0_VALUE=$(openssl rand -base64 32 | tr -d '\r\n')"
  echo "CONTINUUM_SECRETS_REFS_TRUSTSIGNING_0_VALUE=$(ec)"
  echo "CONTINUUM_SECRETS_REFS_IDENTITYTOKEN_0_VALUE=$(ec)"
  echo "CONTINUUM_SECRETS_REFS_IDENTITYCONSOLE_0_VALUE=$(b64 "$console_key")"
  echo "CONTINUUM_IDENTITY_BOOTSTRAP_EMAIL=$admin_email"
  echo "CONTINUUM_SECRETS_REFS_BOOTSTRAPADMIN_0_VALUE=$(b64 "$admin_password")"
  echo
  echo "# continuum-console  (Render dashboard > continuum-console > Environment). The same key as IDENTITYCONSOLE, unencoded."
  echo "CONSOLE_IDENTITY_KEY=$console_key"
  echo
  echo "# Your sign-in for the hosted product (the first platform administrator). You will be asked to enrol an authenticator app."
  echo "ADMIN_EMAIL=$admin_email"
  echo "ADMIN_PASSWORD=$admin_password"
} > "$file"
chmod 600 "$file" 2>/dev/null || true
echo "Written: $file (readable by you only). No value was printed."
echo "Neither CONTINUUM_DB_URL, the gateway key, nor the session secret is in it: the first is yours from Neon, the others are created by Render."
