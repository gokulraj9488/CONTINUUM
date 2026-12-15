#!/usr/bin/env bash
# CONTINUUM backup -> clean-cluster restore -> verification rehearsal (AP-4 D2). Local, free tools only.
# 1) verify the SOURCE database, 2) encrypted backup, 3) a brand-new PostgreSQL container with the cluster
# roles from ops/db/00-roles.sql, 4) restore (timed), 5) verify the RESTORE, 6) compare content fingerprints of every
# application table (including the stored evidence bytes). Quiesce the application first: rows written between
# step 1 and step 2 would show as a difference.
# Exit 0 only if every step passes. The throwaway target is removed at the end.
#
# Usage: rehearse-restore.sh <source-postgres-container> <env-file with POSTGRES_PASSWORD + CONTINUUM_DB_*_PASSWORD>
#                            <backup-dir> <master-key-file> [expected-migration-version, default 41]
set -euo pipefail
src=${1:?source container}; envf=${2:?env file}; dir=${3:?backup dir}; key=${4:?key file}; ver=${5:-41}
here=$(cd "$(dirname "$0")" && pwd); root=$(cd "$here/../.." && pwd)
export MSYS_NO_PATHCONV=1
set -a; . "$envf"; set +a; export PGPASSWORD="$POSTGRES_PASSWORD"
py=""; for c in python3 python; do command -v "$c" >/dev/null 2>&1 && "$c" -c "import sys" >/dev/null 2>&1 && { py=$c; break; }; done
[ -n "$py" ] || { echo "no working Python 3 found" >&2; exit 2; }; win() { command -v cygpath >/dev/null && cygpath -m "$1" || echo "$1"; }
mkdir -p "$dir"; tgt=cv-rehearsal-$$; trap 'docker rm -f "$tgt" >/dev/null 2>&1 || true' EXIT
echo "== 1. verify source"; "$py" "$(win "$here")/verify-db.py" "$src" continuum postgres --expect-version "$ver" --fingerprint-out "$(win "$dir")/src-fp.json" >/dev/null
echo "   source OK"
echo "== 2. encrypted backup"; f=$(bash "$here/backup.sh" "$src" continuum postgres "$dir" "$key"); cat "${f%.dump.enc}.meta" | tr '\n' ' '; echo
echo "== 3. clean target cluster"; docker run -d --name "$tgt" -e POSTGRES_PASSWORD="$POSTGRES_PASSWORD" postgres:16.4-alpine >/dev/null
for i in $(seq 1 40); do docker exec "$tgt" pg_isready -h 127.0.0.1 -U postgres >/dev/null 2>&1 && break; sleep 1; done; sleep 2
docker exec -e PGPASSWORD "$tgt" psql -U postgres -qc "create database continuum"
sed -e "s/__OWNER_PASSWORD__/$CONTINUUM_DB_OWNER_PASSWORD/" -e "s/__APP_PASSWORD__/$CONTINUUM_DB_APP_PASSWORD/" \
    -e "s/__WORKER_PASSWORD__/$CONTINUUM_DB_WORKER_PASSWORD/" -e "s/__PROVISIONER_PASSWORD__/$CONTINUUM_DB_PROVISIONER_PASSWORD/" \
    -e "s/__PAYLOAD_PASSWORD__/$CONTINUUM_DB_PAYLOAD_PASSWORD/" -e "s/__IDENTITY_PASSWORD__/$CONTINUUM_DB_IDENTITY_PASSWORD/" \
    "$root/ops/db/00-roles.sql" | docker exec -i -e PGPASSWORD "$tgt" psql -U postgres -d continuum -v ON_ERROR_STOP=1 -q
echo "== 4. restore"; t0=$(date +%s.%N); bash "$here/restore.sh" "$f" "$tgt" continuum postgres "$key"; t1=$(date +%s.%N)
echo "   restore wall time: $(awk "BEGIN{printf \"%.1f\", $t1-$t0}") s"
echo "== 5. verify restore"; "$py" "$(win "$here")/verify-db.py" "$tgt" continuum postgres --expect-version "$ver" --fingerprint-out "$(win "$dir")/dst-fp.json" >/dev/null
echo "   restore OK"
echo "== 6. fingerprints"
"$py" - "$(win "$dir")/src-fp.json" "$(win "$dir")/dst-fp.json" <<'PY'
import json, sys
a, b = (json.load(open(p))["fingerprint"] for p in sys.argv[1:3])
diff = [k for k in a if a[k] != b.get(k)]
print("   tables compared:", len(a), " populated:", sum(1 for v in a.values() if not v.startswith(("0|", "unavail"))), " different:", diff)
sys.exit(1 if diff else 0)
PY
echo "REHEARSAL PASSED"
