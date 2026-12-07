# CONTINUUM — AP-2 Security Review

| Field | Value |
|---|---|
| Date | 2026-12-03 |
| Nature | Self-review by the implementer against the code and the tests below. **Not an independent review** |
| Scope | `com.continuum.assurance`, migrations V029 and V030, the assurance console screens, the CI workflow |

## 1. Controls and their evidence

| Control | Mechanism | Evidence (test) |
|---|---|---|
| Tenant isolation | Forced RLS on all `assurance` tables (25 with V030); every read and write through `TenantTransactions` | `MigrationUpgradeIT`; `TenantIsolationApiIT` (a cross-tenant case per endpoint, 26 assurance endpoints, 100% coverage check); `ErasureIT.anotherTenantNamingTheSameIdentifierErasesNothingOfOurs`; Playwright cross-tenant scenario |
| Authorisation | `AuthorisationService.require` on every operation; roles separated (analyst writes, approver reviews, privacy_admin purges, holds and erases, tenant_admin and auditor read); AI actor DENY on every assurance action including erasure | `AssuranceIT` RBAC test with DENIED audit records; `AiActorPolicyIT`; `ErasureIT.onlyPrivacyAdministratorsMayEraseAndRequestsAreValidated` |
| No self-review | `ReviewService` rejects the submitter (409 SELF_REVIEW) | `AssuranceIT.theSubmitterOfAnAssessmentCannotReviewIt`; Playwright |
| Evidence confidentiality | AES-256-GCM via `SecretBox`, AAD binds tenant, id and hash; app role cannot SELECT `evidence_content`; reads only via payload role under RLS | `AssuranceIT` sealing test; `MigrationUpgradeIT` |
| Evidence integrity | SHA-256 on receipt; re-verified on every read; tamper → TAMPERED and bytes never returned; missing bytes → UNREADABLE | `AssuranceIT` tamper and unreadable tests |
| Immutability | Append-only triggers; app role has no UPDATE/DELETE/TRUNCATE; enforced even for a superuser connection | `AssuranceIT.databaseControlsRejectChangesEvenFromASuperuser` |
| Deletion | Hold and retention enforced inside `assurance.purge_evidence` (SECURITY DEFINER, `continuum_eraser`); existence record kept | `AssuranceIT` retention, hold and purge tests |
| Personal-data erasure | See §2 | `ErasureIT` (8 tests) |
| Input handling | Strict schema; size, row and field limits; UTF-8 and NUL checks; purpose-built CSV reader; declared-length filter | `AssuranceIT` format and size tests; `PopulationParserTest`; `RequestBoundsTest` |
| No sensitive data in logs or audit | Audit details hold identifiers of records and counts only; content and personal identifiers never logged | `AssuranceIT.commandsAreAuditedWithIdentifiersOnlyAndNeverContent`; `ErasureIT` database-wide scan |
| Honest verdicts | SUPPORTED impossible with missing, corrupt or stale evidence; imports never labelled verified | `AssuranceIT` scenarios; `AssuranceEngineTest`; Playwright |
| Architecture | ArchUnit: pure domain; API has no database access; only persistence uses a `DataSource`; no other module uses assurance | `ArchitectureTest` |
| Cryptography | Only `SecretBox` (AES-256-GCM), HMAC-SHA256 from the JDK, and ECDSA trust signing; no homemade primitives | code review |
| Console | BFF allow-list; evidence content and erasure endpoints are not proxied | `proxy-policy.test.ts`; Playwright |

## 2. Personal-data retention and erasure (gate 12)

### 2.1 Trace of identifiers through the model

Account and employee identifiers entered the model in: the parsed population copies (`hr_record`, `identity_record`, `ingestion_issue`), the immutable assessment version (`content`, claim statements, `conclusion`), `assessed_account`, run results (`finding` subject and explanation and source references, `reconciliation_entry`, `test_result` stats, run verdict reasons), the human review `reason`, and the signed payloads and audit details derived from them.

### 2.2 Design: pseudonymisation to tokens with a sealed vault (cryptographic erasure)

Records that are signed or append-only cannot be edited, so identifiers must never enter them. Derived records hold an opaque random token (`~S:<26 base32 chars>~`, 128 bits from `SecureRandom`). The only link from a token back to a person is `assurance.subject_vault`:

- `sealed`: the identifier sealed by `SecretBox` (AES-256-GCM, key `assuranceevidence`, AAD binds tenant and token);
- `lookup`: HMAC-SHA256 of tenant and identifier under a key derived from the evidence key (so an identifier can be found again without being stored in the clear; a plain hash of a small guessable identifier would be confirmable by guessing).

Erasing a subject deletes its vault row. Every token everywhere becomes permanently unresolvable (shown as `[erased subject]`), and nothing in the database, in a dump, or in a backup of derived records can recover the identifier. Because signed rows only ever held tokens, **their signatures remain valid after erasure**, and the append-only triggers are never bypassed. The assessment content hash is a keyed HMAC for the same reason.

What is kept after erasure: a non-identifying, append-only `erasure_event` (kind, counts, reason, who, when) and `erasure_affected_run` (runs that can no longer be reproduced). Neither holds an identifier.

### 2.3 Operations

| Path | Behaviour |
|---|---|
| `POST /api/v1/assurance/subjects/erase` | Privacy administrators only, humans only; tenant-scoped; one transaction. Removes the parsed population rows, ingestion issues and reconciliation entries naming the subject, deletes the vault entries, records the erasure. Idempotent: repeating it erases nothing more and says so. A legal hold on any evidence still holding the subject refuses the **whole** request (nothing partly erased). `purgeOriginals` also deletes the sealed original uploads that hold the subject (explicit, because those files also hold other people) |
| Evidence purge (`/evidence/{id}/purge`) | After the purge, every subject that no other retained evidence still holds is erased the same way |
| `GET /api/v1/assurance/erasures` | Privacy administrators and auditors read the non-identifying records |
| Replay of an affected run | UNAVAILABLE, never a fabricated result; a new run over a version naming an erased subject is refused (409 `SUBJECT_ERASED`) |
| Retention | Per-sensitivity retention (default 365 days) and legal hold are enforced in the database; `RETENTION_NOT_ENDED` unless explicitly early |

The erasure function `assurance.erase_subjects` is `SECURITY DEFINER`, owned by the existing `continuum_eraser` role; the application role has no DELETE on the vault and cannot alter erasure records (`ErasureIT.theVaultAndErasureRecordsCannotBeAlteredByTheApplicationRole`). It fails closed: with no evidence key, nothing is tokenised and nothing is stored (`SubjectVault`, and the ingest check).

### 2.4 Tests that prove it (`ErasureIT`, real HTTP API, real roles, real database)

Identifiers are unique per test so a raw scan of **every table in the `assurance`, `trust` and `platform` schemas** (row text) proves absence:

1. Before erasure no identifier appears in any derived, historical, signed or audit table; authorised readers still see the real identifiers (version, run, review reasons).
2. After erasure the identifier appears in no table at all, including the parsed copies; the API shows `[erased subject]`; other subjects are untouched; the signatures of the assessment version, the run and the review are **VALID**; replay is UNAVAILABLE; repeating the request erases nothing more; the erasure record and the audit trail hold no identifier; a new run is refused.
3. A legal hold blocks erasure completely; releasing it allows it.
4. `purgeOriginals` deletes the original content and everything it held.
5. Deleting evidence erases subjects no retained copy holds.
6. Authorisation, validation and cross-tenant behaviour; vault and erasure records not alterable by the application role.

### 2.5 Limits of the erasure (stated, not hidden)

- **Free text.** Only identifiers that occur in a submitted population or assessment are known to the system. A reviewer's free-text reason or an assessment claim that names a person who is in none of those populations cannot be recognised. Known identifiers inside free text are tokenised (tested); other names are not.
- **Original uploads** retain their identifiers (sealed, integrity-protected) until they are purged by retention, by `purgeOriginals`, or by an evidence purge. They are encrypted with the evidence key; anyone holding that key and the sealed bytes can read them until then.
- **Backups.** Database backups taken before an erasure still contain the vault row of that moment. Backup expiry must be aligned with the retention policy (operational control, outside this repository).
- **Key custody.** Erasure by deleting a vault row relies on the vault being the only place a token resolves. The evidence key must not be exported to an environment that keeps vault snapshots.
- **Producer name** (`producedBy.name`, e.g. a team or person who produced the assessment) is not treated as a subject.
- **Real HR data must not be processed** until this design has been reviewed independently and the points above are accepted by the data controller. Nothing in this repository processes real HR data.

## 3. Other findings and residual risk

| # | Risk | Severity | Status |
|---|---|---|---|
| S1 | Identifiers surviving erasure in derived and signed records | — | **Closed** by §2 (tokens; tested). Residual: free text, originals until purged, backups (see §2.5) |
| S2 | Request body size | Low | **Closed.** There is no streaming path to defend: the filter refuses a body with no declared length (411) and any declared length above the limit (413) before a byte is read, and the container delivers no more than was declared. The limit is the evidence limit (5 MB) plus base64 expansion and 64 KiB. `RequestBoundsTest`, `AssuranceIT` (413) |
| S3 | Evidence key is a single versioned secret; re-seal tooling for rotation not built | Medium | Open. Lookups try every key version, so rotation does not lose subjects; sealed evidence re-encryption is not built |
| S4 | Self-review rule is by user identity; two accounts held by one person are not detected | Low | Accepted; organisational control |
| S5 | Console tests did not cover the new pages | Low | **Closed**: `e2e/21-assurance.spec.ts` (8 scenarios) passes against the real backend |
| S6 | No independent penetration test | — | Open; SpotBugs and Spotless results are in AP_2_TEST_RESULTS.md |
| S7 | `assuranceevidence` key not provisioned | Medium | Provisioned in compose files and key generators; ingest and vault **fail closed** without it (`IllegalStateException` / `EVIDENCE_KEY_MISSING`); startup is unaffected |
| S8 | Raw-payload data source allow-list exception in `PostgresEvidenceStore` | Low | **Reviewed.** It is one exact file in the guard test. It is the only class in the assurance module that touches `payloadDataSource`, it is behind the `EvidenceStore` interface, and the only class outside `com.continuum.assurance` that references its application services is `com.continuum.demo.DemoAssurance` (synthetic seeding, through the same authorised services as the API; ArchUnit still passes), so no intelligence module can reach evidence bytes. Content is returned only after the hash is re-verified |
| S9 | Staleness-triggered re-runs are not built | Low | Not a security gap: stale evidence is detected and makes a run INCONCLUSIVE, and replay detects altered inputs. The feature (roadmap 2.8, a scheduled re-assessment) needs the memory-fact model and the scheduler and is left for the next work package |
| S10 | Free-text identifiers (see §2.5) | Medium for real data | Open; blocks real personal data |

## 4. Statement

No blocker was found in the key-management architecture. The principal limitation of the first pass (identifiers in signed and derived records) is closed by tokenisation and demonstrated by tests. S3 and S10 remain and must be accepted by the data controller before any real HR data is processed.
