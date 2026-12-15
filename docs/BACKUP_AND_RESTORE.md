# Backup, restore and independent verification (AP-4, local L1)

Status: **IMPLEMENTED AND VERIFIED locally (L1)** on synthetic data, on one developer machine. **Not** a production backup
service: backups are on the same host as the database, there is no off-host copy, no schedule, no retention policy and no
key-management service. See "Limitations" before relying on any of this.

## Scripts (`ops/backup/`)

| Script | Purpose |
|---|---|
| `backup.sh <container> <db> <user> <backup-dir> <master-key-file>` | `pg_dump --format=custom --serializable-deferrable` (owners and privileges kept), encrypted with AES-256-CBC, random IV prepended, then an HMAC-SHA256 over the ciphertext (encrypt-then-MAC, separate keys derived from the master key). Writes `.dump.enc`, `.mac`, `.sha256`, `.meta`. `PGPASSWORD` comes from the environment. |
| `restore.sh <backup.dump.enc> <container> <target-db> <db-user> <master-key-file>` (with `PGPASSWORD` set) | Verifies the MAC **before** decrypting (exit 3 on mismatch), refuses a non-empty target database (exit 4), then `pg_restore --exit-on-error`. The cluster roles from `ops/db/00-roles.sql` must exist first, because ownership and privileges are preserved. |
| `verify-db.py <container> <db> <user> [--expect-version 41] [--fingerprint-out FILE]` | Read-only verifier that reads stored rows only and does not use the application (below). Exit 0 only if everything passes. |
| `rehearse-restore.sh <source-container> <env-file> <backup-dir> <master-key-file>` | End to end: verify the source, back up, start a new `postgres:16.4-alpine` target, apply roles, restore, verify the restored copy, compare the fingerprints of every application table, remove the target. Prints `REHEARSAL PASSED`. Stop or pause the API first: rows written between the source check and the backup show as a difference. |

The master key file must live **outside** the backup directory and is never committed.

## What the verifier checks

1. Flyway history at the expected version with no failed migration.
2. Forced row-level security and at least one policy on every table that has a `tenant_id` column. The `identity` schema is excluded from that rule because it is isolated by privilege (V025); it is checked separately (the application role has no schema access, no BYPASSRLS, and owns no tables).
3. Audit hash chain recomputed from stored rows (AuditHasher V1: SHA-256 over the `CONTINUUM-AUDIT-V1` tag and length-prefixed fields): every link and every hash.
4. ES256 signatures verified with `openssl pkeyutl` against the stored digest and the registered public key.
5. A content fingerprint (row count plus md5 of the sorted row text) of **every** base table in the nine application
   schemas, read from the catalogue, so a restored copy can be compared with its source. This includes the stored
   evidence bytes (`memory.evidence_content`, `assurance.evidence_content`, as sealed bytes) and any table a later migration
   adds. Until 2026-12-13 only 17 hand-picked tables were compared, which left the evidence bytes out.

## Evidence (local, 2026-12-07/08 and 2026-12-13)

| Evidence | Result |
|---|---|
| Product database, hardened stack | backup 0.6 MB, restore 9.5 s, rehearsal PASSED |
| Demo database, hardened stack (25 tenants, 10,522 audit records, 626 signatures, 26 decision records) | backup 5.8 MB, restore 19.3 s, rehearsal PASSED, all 17 fingerprints equal |
| Earlier demo database (3,843 audit records, 237 signatures) | the API image booted on the restored copy, readiness UP, audit chain continued without violation |
| Tampered copies of a restored database | each detected, exit 1: modified audit row, deleted audit row, flipped signature byte, forced RLS switched off |
| Backup-level negatives | flipped ciphertext byte, wrong key, non-empty target: each refused |
| Final rehearsals 2026-12-08 on the hardened `ap4-hard3` stacks | demo database: backup 16.4 MB, restore 13.5 s, 17 tables compared (15 populated), 0 different; product database: 0.6 MB, restore 8.9 s, 17 compared (5 populated), 0 different; both `REHEARSAL PASSED` |
| Monitoring: `IntegrityCheckFailed` | fires on a tampered scratch copy (`audit violations=2`) and resolves after the row is restored; see `AP_4_HARDENED_STACK.md` |
| Rehearsal 2026-12-13, hardened demo stack (`final3` images), every-table verifier, application quiesced | backup 1.39 MB, restore 9.8 s; migrations 41, 0 failed; forced RLS on 104 tenant tables, no gaps; audit chain 1,546 records over 4 tenants, 0 violations; signatures 76/76 valid; **123 tables compared, 81 populated, 0 different**, including `memory.evidence_content` (1 row) and `assurance.evidence_content` (15 rows); `REHEARSAL PASSED` |
| Evidence-bytes tamper negative 2026-12-13 | scratch copy of the source database (`create database … template`), one byte of one sealed `memory.evidence_content` row flipped; the verifier's fingerprint of the copy differed from the source in exactly `['memory.evidence_content']` |
| Earlier 2026-12-13 rehearsals | two further passes on fresh stacks: PASSED (1,029 audit records, 50 signatures, backup 1.1 MB, restore 14.8 s); one pass had no imported evidence bytes, so its tamper check was not counted |

## Limitations (kept deliberately)

- **AES-CBC with HMAC, not an AEAD mode.** Encrypt-then-MAC with separate keys and MAC-before-decrypt is sound, but it is a hand-assembled construction with `openssl enc`. It has not been reviewed by an independent party. An AEAD tool (for example age or GPG with AEAD) would be preferable for production.
- **Same-host backups.** A disk or host loss loses both. Nothing here is an off-site or off-host copy. The 3-2-1 rule is not met.
- **Verification is database-level.** The verifier recomputes hashes and signatures from stored rows. The application's own per-tenant verification endpoints were not run against restored data in the hardened rehearsals (they were exercised once, earlier, by booting the API on a restored copy).
- **Scale and recovery objectives not established.** Datasets are small (thousands of audit rows); restore times are not a capacity statement. No RTO or RPO is claimed. Backups are run by hand; there is no schedule or retention policy.
- **Master key handling.** A file on the same machine, not a managed secret store; no rotation procedure.
- **Point-in-time recovery is not implemented** (dumps only, no WAL archiving).
- Synthetic data only. Restoring real personal data would also need an erasure and retention policy that does not exist yet.
