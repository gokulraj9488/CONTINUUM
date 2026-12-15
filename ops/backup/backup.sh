#!/usr/bin/env bash
# CONTINUUM local encrypted backup (AP-4 D2). Free tools only: pg_dump (inside the PostgreSQL container),
# openssl. Output: <dir>/continuum-<UTC stamp>.dump.enc + .mac + .sha256 + .meta. Encrypt-then-MAC:
# AES-256-CBC with a random IV, then HMAC-SHA256 over IV+ciphertext; the encryption and MAC keys are
# derived separately from the master key. The master key file is NEVER stored beside the backups.
# Nothing here uploads anywhere: copy to a second local medium yourself.
#
# Usage: backup.sh <container> <db> <db-user> <backup-dir> <master-key-file>
# The PostgreSQL password comes from PGPASSWORD in the environment (never a command-line argument).
# Owners and privileges ARE preserved (a restored database must keep its role split); restore therefore needs
# the cluster roles to exist first (ops/db/00-roles.sql).
set -euo pipefail
c=${1:?container}; db=${2:?db}; user=${3:?user}; dir=${4:?dir}; keyfile=${5:?keyfile}
[ -s "$keyfile" ] || { echo "key file missing or empty" >&2; exit 2; }
umask 077; mkdir -p "$dir"
stamp=$(date -u +%Y%m%dT%H%M%SZ); base="$dir/continuum-$stamp"
master=$(tr -d '\n\r ' < "$keyfile")
[ ${#master} -ge 64 ] || { echo "master key must be at least 64 hex characters" >&2; exit 2; }
kdf() { printf '%s' "$1" | openssl dgst -sha256 -mac HMAC -macopt "key:$master" -r | cut -d' ' -f1; }
enc_key=$(kdf "continuum-backup-enc"); mac_key=$(kdf "continuum-backup-mac")
iv=$(openssl rand -hex 16 | tr -d '\r\n')
start=$(date +%s)
docker exec -e PGPASSWORD="${PGPASSWORD:?PGPASSWORD must be set}" "$c" \
  pg_dump -U "$user" -d "$db" --format=custom --serializable-deferrable \
  | openssl enc -aes-256-cbc -K "$enc_key" -iv "$iv" > "$base.body"
{ printf '%s' "$iv" | xxd -r -p; cat "$base.body"; } > "$base.dump.enc"; rm -f "$base.body"
mac=$(openssl dgst -sha256 -mac HMAC -macopt "hexkey:$mac_key" -r < "$base.dump.enc" | cut -d' ' -f1)
[ ${#mac} -eq 64 ] || { echo "MAC computation failed" >&2; exit 5; }
printf '%s\n' "$mac" > "$base.dump.enc.mac"
sha256sum "$base.dump.enc" | cut -d' ' -f1 > "$base.dump.enc.sha256"
printf 'created=%s\nseconds=%s\nbytes=%s\ndb=%s\n' "$stamp" "$(( $(date +%s) - start ))" "$(wc -c < "$base.dump.enc")" "$db" > "$base.meta"
echo "$base.dump.enc"
