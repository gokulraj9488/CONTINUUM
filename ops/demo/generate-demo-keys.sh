#!/usr/bin/env sh
# Generates the demonstration signing key pair and random secrets. Prints the values to put in ops/demo/.env (or the
# secret store); writes only the PUBLIC key to ops/demo/keys/. Run once per deployment; never commit the output.
set -eu
dir="$(cd "$(dirname "$0")" && pwd)"
mkdir -p "$dir/keys"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$tmp/private.pem" 2>/dev/null
openssl rsa -in "$tmp/private.pem" -pubout -out "$dir/keys/demo-signing-public.pem" 2>/dev/null
pk8="$(openssl pkcs8 -topk8 -nocrypt -in "$tmp/private.pem" -outform DER | base64 | tr -d '\r\n')"
rnd() { openssl rand -base64 "$1" | tr -d '\r\n/+=' ; }
echo "CONTINUUM_DEMO_SIGNING_KEY=$pk8"
echo "CONTINUUM_ASSURANCE_EVIDENCE_KEY=$(openssl rand -base64 32 | tr -d '\r\n')"
echo "CONTINUUM_PAYLOAD_KEY=$(openssl rand -base64 32 | tr -d '\r\n')"
echo "CONSOLE_SESSION_SECRET=$(rnd 48)"
# Record signing key (V027): ECDSA P-256, PKCS#8, base64. Stays on the host.
echo "CONTINUUM_TRUST_SIGNING_KEY=$(openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 2>/dev/null | openssl pkcs8 -topk8 -nocrypt -outform DER | base64 | tr -d '\r\n')"
for v in POSTGRES_PASSWORD CONTINUUM_DB_OWNER_PASSWORD CONTINUUM_DB_APP_PASSWORD CONTINUUM_DB_WORKER_PASSWORD \
         CONTINUUM_DB_PROVISIONER_PASSWORD CONTINUUM_DB_PAYLOAD_PASSWORD CONTINUUM_DB_IDENTITY_PASSWORD; do
  echo "$v=$(rnd 32)"
done
