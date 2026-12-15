#!/usr/bin/env sh
# Creates CONTINUUM's least-privileged database roles ONCE in the Render Free PostgreSQL database, from your machine.
# It changes nothing on Render except roles and database grants (ops/db/00-roles.sql, idempotent), and it never prints a
# password. Run it only after reading docs/RENDER_DATABASE_AND_BACKUP.md.
#
# 1. In the Render dashboard, add your current public IP address to the database's access control list (the Blueprint
#    starts with an empty list: no external connections).
# 2. RENDER_DB_EXTERNAL_URL=<External Database URL from the Connections panel> \
#      ops/render/init-db-roles.sh <directory holding render-secrets.env>
# 3. Remove your IP address from the access control list again.
#
# Pre-flight: the database user Render created must be allowed to create roles (CREATEROLE). If it is not, this script
# stops before changing anything, and the showcase cannot run on this database as designed (the application refuses to
# run its migrations and queries as one all-powerful user, by design). Report it; do not work around it.
set -eu
url=${RENDER_DB_EXTERNAL_URL:?set RENDER_DB_EXTERNAL_URL to the External Database URL}
dir=${1:?usage: init-db-roles.sh <directory holding render-secrets.env>}
root="$(cd "$(dirname "$0")/../.." && pwd)"
command -v psql >/dev/null || { echo "psql (PostgreSQL client 16) is required; or run this script inside the postgres:16.4-alpine image (RENDER_DATABASE_AND_BACKUP.md)" >&2; exit 2; }

# Read only the database passwords from the file, without executing it.
val() { sed -n "s/^$1=//p" "$dir/render-secrets.env" | head -n1; }
for v in OWNER APP WORKER PROVISIONER PAYLOAD IDENTITY; do
  p=$(val "CONTINUUM_DB_${v}_PASSWORD")
  printf '%s' "$p" | grep -Eq '^[A-Za-z0-9]{32,}$' || { echo "CONTINUUM_DB_${v}_PASSWORD is missing or not 32+ letters and digits" >&2; exit 2; }
done

q() { psql "$url" -X -v ON_ERROR_STOP=1 -At -c "$1"; }
echo "Pre-flight: server version and the rights of the Render database user"
ver=$(q "SHOW server_version_num")
[ "$ver" -ge 160000 ] || { echo "PostgreSQL 16 or later is required (found $ver)" >&2; exit 3; }
rights=$(q "SELECT rolcreaterole::text || ',' || rolsuper::text FROM pg_roles WHERE rolname = current_user")
case "$rights" in
  true,*) echo "  the database user may create roles: continuing" ;;
  *) echo "STOP: the Render database user may not create roles (CREATEROLE is false). Nothing was changed." >&2
     echo "See docs/RENDER_DATABASE_AND_BACKUP.md, 'If the pre-flight fails'." >&2
     exit 3 ;;
esac

sed -e "s/__OWNER_PASSWORD__/$(val CONTINUUM_DB_OWNER_PASSWORD)/" \
    -e "s/__APP_PASSWORD__/$(val CONTINUUM_DB_APP_PASSWORD)/" \
    -e "s/__WORKER_PASSWORD__/$(val CONTINUUM_DB_WORKER_PASSWORD)/" \
    -e "s/__PROVISIONER_PASSWORD__/$(val CONTINUUM_DB_PROVISIONER_PASSWORD)/" \
    -e "s/__PAYLOAD_PASSWORD__/$(val CONTINUUM_DB_PAYLOAD_PASSWORD)/" \
    -e "s/__IDENTITY_PASSWORD__/$(val CONTINUUM_DB_IDENTITY_PASSWORD)/" \
    "$root/ops/db/00-roles.sql" | psql "$url" -X -v ON_ERROR_STOP=1 -q

echo "Check: the roles exist and none of them can bypass row-level security or create roles"
q "SELECT rolname || ' login=' || rolcanlogin || ' bypassrls=' || rolbypassrls || ' createrole=' || rolcreaterole || ' super=' || rolsuper
   FROM pg_roles WHERE rolname LIKE 'continuum\_%' ORDER BY rolname"
bad=$(q "SELECT count(*) FROM pg_roles WHERE rolname LIKE 'continuum\_%' AND (rolbypassrls OR rolcreaterole OR rolsuper)")
[ "$bad" = 0 ] || { echo "a continuum role has a right it must not have" >&2; exit 4; }
echo "Done. Remove your IP address from the database's access control list now."
