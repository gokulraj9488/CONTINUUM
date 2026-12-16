#!/usr/bin/env sh
# Creates CONTINUUM's six least-privileged database roles ONCE in a Neon project, from your machine, using the exact
# script the product always uses (ops/db/00-roles.sql, idempotent). It never prints a password or the connection URL.
# It never weakens the role model: if Neon refuses any step, it stops and says so (the product is not run with a single
# all-powerful database user, and the role script is not edited to make it pass).
#
#   --check   DRY RUN. Runs the real role script inside a transaction that is ROLLED BACK, with throw-away passwords,
#             so nothing remains. This proves, on the real Neon database, that the owner role may do everything the
#             real run needs (CREATE ROLE with NOBYPASSRLS, GRANT of one role to another, REVOKE/GRANT on the database).
#   (none)    The real run: pre-flight, create the roles, verify, and prove each role can sign in over TLS.
#
# Usage:
#   NEON_DATABASE_URL='postgresql://<owner>:<password>@<DIRECT host>/<database>?sslmode=require' \
#     ops/render/init-neon-roles.sh [--check] <directory holding product-secrets.env>
# NEON_DATABASE_URL is Neon's connection string for the project's owner role (the default role, "neondb_owner"), the
# DIRECT one (host WITHOUT "-pooler"), with sslmode=require. Do not put it in a file in the repository.
# Needs psql 16 (or Docker: the script then uses the postgres:16.4-alpine image, with no volume, and removes the container).
set -eu
mode=run
if [ "${1:-}" = "--check" ]; then mode=check; shift; fi
dir=${1:?usage: init-neon-roles.sh [--check] <directory holding product-secrets.env>}
url=${NEON_DATABASE_URL:?set NEON_DATABASE_URL to the DIRECT connection string (with sslmode=require)}
root="$(cd "$(dirname "$0")/../.." && pwd)"
file="$dir/product-secrets.env"
[ -f "$file" ] || { echo "$file not found (run ops/render/generate-product-secrets.sh first)" >&2; exit 2; }

case "$url" in
  *-pooler*) echo "STOP: that is Neon's POOLED address. CONTINUUM needs the DIRECT one (session-level features, transaction settings, row-level security context)." >&2; exit 2 ;;
esac
case "$url" in
  *sslmode=require*|*sslmode=verify-full*|*sslmode=verify-ca*) ;;
  *) echo "STOP: the connection string must contain sslmode=require (TLS is mandatory)." >&2; exit 2 ;;
esac

if command -v psql >/dev/null 2>&1; then
  ps() { psql "$@"; }
elif command -v docker >/dev/null 2>&1; then
  ps() { docker run --rm -i -e PGPASSWORD -e PGSSLMODE postgres:16.4-alpine psql "$@"; }
else
  echo "psql 16 (or Docker) is required" >&2; exit 2
fi

val() { sed -n "s/^$1=//p" "$file" | head -n1; }
for v in OWNER APP WORKER PROVISIONER PAYLOAD IDENTITY; do
  p=$(val "CONTINUUM_DB_${v}_PASSWORD")
  printf '%s' "$p" | grep -Eq '^[A-Za-z0-9]{32,}$' || { echo "CONTINUUM_DB_${v}_PASSWORD is missing or not 32+ letters and digits" >&2; exit 2; }
done

q() { ps "$url" -X -v ON_ERROR_STOP=1 -At -c "$1"; }
subst() {
  # $1 = "real" or "probe": the passwords substituted into the role script. Probe passwords are random and never stored.
  if [ "$1" = real ]; then
    o=$(val CONTINUUM_DB_OWNER_PASSWORD); a=$(val CONTINUUM_DB_APP_PASSWORD); w=$(val CONTINUUM_DB_WORKER_PASSWORD)
    pr=$(val CONTINUUM_DB_PROVISIONER_PASSWORD); pa=$(val CONTINUUM_DB_PAYLOAD_PASSWORD); i=$(val CONTINUUM_DB_IDENTITY_PASSWORD)
  else
    r() { openssl rand -base64 96 | tr -dc 'A-Za-z0-9' | cut -c1-40; }
    o=$(r); a=$(r); w=$(r); pr=$(r); pa=$(r); i=$(r)
  fi
  sed -e "s/__OWNER_PASSWORD__/$o/" -e "s/__APP_PASSWORD__/$a/" -e "s/__WORKER_PASSWORD__/$w/" \
      -e "s/__PROVISIONER_PASSWORD__/$pr/" -e "s/__PAYLOAD_PASSWORD__/$pa/" -e "s/__IDENTITY_PASSWORD__/$i/" \
      "$root/ops/db/00-roles.sql"
}

echo "Pre-flight: server version and the rights of the connecting role"
ver=$(q "SHOW server_version_num")
[ "$ver" -ge 160000 ] || { echo "PostgreSQL 16 or later is required (found $ver)" >&2; exit 3; }
echo "  server_version_num=$ver"
q "SELECT '  connecting role: createrole=' || rolcreaterole || ' superuser=' || rolsuper
   FROM pg_roles WHERE rolname = current_user"
own=$(q "SELECT (pg_get_userbyid(datdba) = current_user)::text FROM pg_database WHERE datname = current_database()")
[ "$own" = true ] || { echo "STOP: the connecting role does not own the database, so database-level grants would be refused. Nothing was changed." >&2; exit 3; }
echo "  the connecting role owns the database"
pre=$(q "SELECT count(*) FROM pg_roles WHERE rolname LIKE 'continuum\_%'")
echo "  existing continuum_ roles: $pre"

if [ "$mode" = check ]; then
  echo "Dry run: the real role script, inside a transaction that is rolled back"
  {
    echo "BEGIN;"
    subst probe
    echo "SELECT 'inside the transaction: ' || count(*) || ' continuum_ roles exist' FROM pg_roles WHERE rolname LIKE 'continuum\_%';"
    echo "SELECT 'inside the transaction: bad roles (bypassrls, createrole or superuser): ' || count(*) FROM pg_roles WHERE rolname LIKE 'continuum\_%' AND (rolbypassrls OR rolcreaterole OR rolsuper);"
    echo "ROLLBACK;"
  } | ps "$url" -X -v ON_ERROR_STOP=1 -At -q
  after=$(q "SELECT count(*) FROM pg_roles WHERE rolname LIKE 'continuum\_%'")
  [ "$after" = "$pre" ] || { echo "UNEXPECTED: the number of continuum_ roles changed ($pre -> $after)" >&2; exit 4; }
  echo "PASS (dry run): Neon let this role run the complete role script, and nothing was changed (continuum_ roles: $after)."
  exit 0
fi

echo "Creating the roles (ops/db/00-roles.sql, unchanged)"
subst real | ps "$url" -X -v ON_ERROR_STOP=1 -q
echo "Check: the roles exist and none of them can bypass row-level security, create roles or be a superuser"
q "SELECT '  ' || rolname || ' login=' || rolcanlogin || ' bypassrls=' || rolbypassrls || ' createrole=' || rolcreaterole || ' super=' || rolsuper
   FROM pg_roles WHERE rolname LIKE 'continuum\_%' ORDER BY rolname"
bad=$(q "SELECT count(*) FROM pg_roles WHERE rolname LIKE 'continuum\_%' AND (rolbypassrls OR rolcreaterole OR rolsuper)")
[ "$bad" = 0 ] || { echo "a continuum role has a right it must not have" >&2; exit 4; }
n=$(q "SELECT count(*) FROM pg_roles WHERE rolname IN ('continuum_owner','continuum_app','continuum_worker','continuum_provisioner','continuum_payload','continuum_identity','continuum_eraser')")
[ "$n" = 7 ] || { echo "expected 7 roles (six login roles and the NOLOGIN erasure role), found $n" >&2; exit 4; }

host=$(printf '%s' "$url" | sed -E 's#^[a-z]+://[^@]*@([^/:?]+).*#\1#')
db=$(printf '%s' "$url" | sed -E 's#^[a-z]+://[^/]+/([^?]*).*#\1#')
echo "Check: each login role can sign in over TLS"
for pair in owner:OWNER app:APP worker:WORKER provisioner:PROVISIONER payload:PAYLOAD identity:IDENTITY; do
  role=continuum_${pair%%:*}; key=${pair##*:}
  PGPASSWORD=$(val "CONTINUUM_DB_${key}_PASSWORD") PGSSLMODE=require \
    ps "host=$host dbname=$db user=$role" -X -At -q -c "SELECT 'sign-in ok: ' || current_user || ' ssl=' || (SELECT ssl FROM pg_stat_ssl WHERE pid = pg_backend_pid())"
done
echo "Done. Next: set CONTINUUM_DB_URL on continuum-api to the DIRECT jdbc URL with ?sslmode=require; the API runs the migrations as continuum_owner on its first start."
