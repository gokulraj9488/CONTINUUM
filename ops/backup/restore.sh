#!/usr/bin/env bash
# CONTINUUM restore into a CLEAN, EMPTY database (AP-4 D2). Refuses a non-empty target. Verifies the MAC
# (tamper/corruption detection) BEFORE decrypting or restoring anything.
#
# Usage: restore.sh <backup.dump.enc> <container> <target-db> <db-user> <master-key-file>
# PGPASSWORD must be set in the environment.
set -euo pipefail
f=${1:?backup}; c=${2:?container}; db=${3:?target db}; user=${4:?user}; keyfile=${5:?keyfile}
master=$(tr -d '\n\r ' < "$keyfile")
kdf() { printf '%s' "$1" | openssl dgst -sha256 -mac HMAC -macopt "key:$master" -r | cut -d' ' -f1; }
enc_key=$(kdf "continuum-backup-enc"); mac_key=$(kdf "continuum-backup-mac")
want=$(tr -d '
 ' < "$f.mac")
got=$(openssl dgst -sha256 -mac HMAC -macopt "hexkey:$mac_key" -r < "$f" | cut -d' ' -f1)
[ ${#got} -eq 64 ] || { echo "MAC computation failed" >&2; exit 5; }
[ "$want" = "$got" ] || { echo "MAC MISMATCH: backup is corrupt, tampered or the key is wrong; nothing restored" >&2; exit 3; }
export PGPASSWORD="${PGPASSWORD:?}"
n=$(docker exec -e PGPASSWORD "$c" psql -U "$user" -d "$db" -Atc "select count(*) from information_schema.tables where table_schema not in ('pg_catalog','information_schema')")
[ "$n" = "0" ] || { echo "target database is not empty ($n tables); refusing" >&2; exit 4; }
start=$(date +%s)
iv=$(head -c 16 "$f" | xxd -p | tr -d '\n')
tail -c +17 "$f" | openssl enc -d -aes-256-cbc -K "$enc_key" -iv "$iv" \
  | docker exec -i -e PGPASSWORD "$c" pg_restore -U "$user" -d "$db" --exit-on-error
echo "restored in $(( $(date +%s) - start )) s"
