#!/usr/bin/env bash
# Adds the secret variables that newer versions need to an existing ops/demo/.env, without changing or printing any
# existing value. Prints only the NAMES it added. Idempotent.
#
#   ensure-env.sh <path to .env>
set -euo pipefail
ENV_FILE="$1"
umask 077
[[ -f "$ENV_FILE" ]] || { echo "missing $ENV_FILE" >&2; exit 66; }

has() { grep -q "^$1=" "$ENV_FILE"; }
add() { printf '%s=%s\n' "$1" "$2" >> "$ENV_FILE"; echo "added secret variable $1"; }
rnd() { openssl rand -base64 48 | tr -d '\r\n/+=' | cut -c1-40; }

# Product identity database login (V025). Unused by the demonstration but created by the roles script.
has CONTINUUM_DB_IDENTITY_PASSWORD || add CONTINUUM_DB_IDENTITY_PASSWORD "$(rnd)"
# Record signing key (V027): ECDSA P-256, PKCS#8, base64. Stays on this host.
if ! has CONTINUUM_TRUST_SIGNING_KEY; then
  add CONTINUUM_TRUST_SIGNING_KEY "$(openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 2>/dev/null \
    | openssl pkcs8 -topk8 -nocrypt -outform DER | base64 | tr -d '\r\n')"
fi
# Assurance evidence sealing key (V029): AES-256, base64.
has CONTINUUM_ASSURANCE_EVIDENCE_KEY || add CONTINUUM_ASSURANCE_EVIDENCE_KEY "$(openssl rand -base64 32 | tr -d '\r\n')"
chmod 600 "$ENV_FILE"
