#!/usr/bin/env sh
# Generates throwaway secrets for an ISOLATED product environment (CI or a developer machine). Prints KEY=VALUE lines
# for ops/product/.env (git-ignored). Never use these for anything shared; a production environment takes its secrets
# from a managed secret store (docs/ENVIRONMENT_CONFIGURATION.md).
set -eu
rnd() { openssl rand -base64 48 | tr -d '\r\n/+=' | cut -c1-"$1"; }
ec() { openssl genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 2>/dev/null | openssl pkcs8 -topk8 -nocrypt -outform DER | base64 | tr -d '\n'; }
for v in POSTGRES_PASSWORD CONTINUUM_DB_OWNER_PASSWORD CONTINUUM_DB_APP_PASSWORD CONTINUUM_DB_WORKER_PASSWORD \
         CONTINUUM_DB_PROVISIONER_PASSWORD CONTINUUM_DB_PAYLOAD_PASSWORD CONTINUUM_DB_IDENTITY_PASSWORD; do
  echo "$v=$(rnd 32)"
done
echo "CONTINUUM_PAYLOAD_KEY=$(openssl rand -base64 32 | tr -d '\r\n')"
echo "CONTINUUM_IDENTITY_MFA_KEY=$(openssl rand -base64 32 | tr -d '\r\n')"
echo "CONTINUUM_ASSURANCE_EVIDENCE_KEY=$(openssl rand -base64 32 | tr -d '\r\n')"
echo "CONTINUUM_AI_CREDENTIAL_KEY=$(openssl rand -base64 32 | tr -d '\r\n')"
echo "CONTINUUM_TRUST_SIGNING_KEY=$(ec)"
echo "CONTINUUM_IDENTITY_TOKEN_KEY=$(ec)"
console_key="$(rnd 40)"
echo "CONTINUUM_IDENTITY_CONSOLE_KEY=$console_key"
echo "CONTINUUM_IDENTITY_CONSOLE_KEY_B64=$(printf '%s' "$console_key" | base64 | tr -d '\r\n')"
echo "CONSOLE_SESSION_SECRET=$(rnd 48)"
admin_password="Admin-$(rnd 24)"
echo "PRODUCT_ADMIN_EMAIL=platform.admin@product.test"
echo "PRODUCT_ADMIN_PASSWORD=$admin_password"
echo "PRODUCT_ADMIN_PASSWORD_B64=$(printf '%s' "$admin_password" | base64 | tr -d '\r\n')"
