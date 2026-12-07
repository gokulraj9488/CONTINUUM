# CONTINUUM — AP-2 Core Assurance Engine: Implementation Report

| Field | Value |
|---|---|
| Date | 2026-12-03 |
| Branch / base commit | `phase-1-foundation` / `9da365d` (**all AP-2 work is uncommitted**; nothing committed or pushed) |
| Scope | Privileged access review assurance, deterministic only, synthetic CSV data |
| Verdict on completion | **NOT COMPLETE** — see [gates](#gates) |
| Related | [AP_2_TEST_RESULTS.md](AP_2_TEST_RESULTS.md), [AP_2_SECURITY_REVIEW.md](AP_2_SECURITY_REVIEW.md), ADR-025 to 029 |

## 1. What was built

New module `com.continuum.assurance` (layers `domain`, `app`, `persistence`, `api`), migration **V029** (forward-only; no applied migration edited), console screens, and wiring.

| Workflow step | Implementation |
|---|---|
| 1 Structured assessment | `AssessmentParser` (schema v1, unknown or missing fields rejected) |
| 2 Immutable version | `AssessmentService`: identical content returns the existing version; a change creates n+1; claims are always ASSERTED |
| 3–4 Evidence + hash | `AssuranceEvidenceService`: UTF-8 text, 5 MiB cap, SHA-256 computed by CONTINUUM, declared hash compared, sealed AES-256-GCM (`SecretBox`, AAD = tenant, id, hash); verify and read-back re-check the hash (VERIFIED / TAMPERED / UNREADABLE / PURGED) |
| 5–6 Populations | `PopulationParser` (RFC 4180 CSV; whole-file refusal for a bad header; per-row issues; conflicting duplicates rejected; identical duplicates warned) + `PopulationService` (future as-of refused) |
| 7–8 Reconciliation, tests | `AssuranceEngine` + `TestRegistry`; PA-01 evidence integrity, PA-02 population validity/freshness, PA-03 terminated holders, PA-04 unresolved accounts, PA-05 completeness, PA-06 assessed accounts exist (all version 1; PA-02..06 require PA-01/PA-02 to pass) |
| 9 Findings | Classified (confirmed discrepancy, control failure, unresolved relationship, data quality, evidence limitation) with explanation and data references |
| 10 Verdict | Decision table, first match: confirmed discrepancy or control failure → UNSUPPORTED; inconclusive test or indeterminate claim → INCONCLUSIVE; any other finding → QUALIFIED; else SUPPORTED. No scores |
| 11–12 Review, signatures | `ReviewService`: ACCEPT / REJECT / QUALIFY (reason required for REJECT and QUALIFY); submitter cannot review (409 SELF_REVIEW); later review supersedes; evidence item, assessment version, run and review are signed (V027 trigger pattern) |
| 13 Replay | `RunService.replay`: pinned test versions; EQUIVALENT / DIFFERENT / UNAVAILABLE (purged evidence or missing test version) |

Also: retention policy per sensitivity, legal hold, controlled purge (`assurance.purge_evidence`, role `continuum_eraser`), a deletion existence record; 24 REST endpoints; 13 `ASSURANCE_*` actions with policy rules 300-362 (AI actor explicitly denied); request-size filter; console page `/assurance` (runs, assessments, populations, evidence) and run detail with review and replay panels; allow-list entries (evidence content is deliberately not proxied); the `assuranceevidence` key plumbed into compose files, key generators, `ensure-env.sh` and `ENVIRONMENT_CONFIGURATION.md`.

## 2. Files

- Java main: `assurance/{domain,app,persistence,api}` (about 32 files); `Action.java`, `TrustRepository.java`, `DatabaseSecurityVerifier.java` edited. Final-completion additions: `app/SubjectVault.java`, `app/SubjectErasureService.java`; `AssessmentService`, `RunService`, `ReviewService`, `AssuranceEvidenceService`, `AssuranceRepository` and `AssuranceController` changed to hold tokens instead of identifiers.
- Migrations: `V029__assurance.sql` (22 tables, forced RLS, append-only triggers, purge/review guards, signature triggers, 41 policy rules); `V030__assurance_personal_data_erasure.sql` (subject vault, erasure records, `assurance.erase_subjects`, policy rules 363-367). Both forward-only; no applied migration was modified.
- Tests: `AssuranceIT` (22), `ErasureIT` (8), `AssuranceEngineTest` (19), `PopulationParserTest` (8), `SubjectVaultTest` (6), `RequestBoundsTest` (4); edited `TenantIsolationApiIT`, `OpenApiContractIT`, `ArchitectureTest` (5 rules), `MigrationUpgradeIT`, `ProvisioningIT` (277 rules), `TestSecretProvider`.
- Console: `components/assurance.tsx`, `app/(app)/assurance/**`, `shell.tsx`, `proxy-policy.ts` and its test; Playwright `e2e/21-assurance.spec.ts` (8 scenarios).
- CI: `.github/workflows/ci.yml` gains the `assurance-e2e` job (see AP_2_TEST_RESULTS.md §5). `deploy.yml` unchanged.
- Ops/docs: compose files, key scripts, `ENVIRONMENT_CONFIGURATION.md`; six authoritative documents updated; OpenAPI snapshot regenerated (26 assurance operations).

## 3. Personal-data erasure (gate 12)

Designed and implemented: derived and signed records hold opaque tokens; identifiers live only in a sealed, keyed vault; erasure deletes the vault entry (cryptographic erasure), so signatures stay valid and nothing recoverable remains. Full design, operations, tests and limits: [AP_2_SECURITY_REVIEW.md](AP_2_SECURITY_REVIEW.md) §2.

## 4. Known limitations

1. Free-text identifiers that are in no imported population or assessment cannot be recognised (security review §2.5); original uploads keep identifiers until purged; backups need aligned expiry. **No real HR data may be processed until these are accepted.**
2. Staleness-triggered re-runs (roadmap 2.8) are not built; stale evidence is detected and makes a run INCONCLUSIVE. Population snapshots are not written as OBSERVED memory facts.
3. The `assuranceevidence` key must be provisioned in every environment; ingestion and the subject vault fail closed without it (startup unaffected).
4. Evidence key rotation has no re-seal tool (lookups already try every key version).
5. Only six tests (PA-01..06); no live connectors; one control family. The erasure endpoints are deliberately not exposed through the browser proxy.
6. CI has been changed but **remote CI is UNVERIFIED** (private repository, no `gh` access here); everything the workflow runs was run locally.

## 5. Deferred

Object-storage evidence store; additional control families; staleness linkage; re-seal tooling; an erasure screen in the console; AP-3.

<a id="gates"></a>
## 6. Completion gates

See the gate table in [AP_2_TEST_RESULTS.md](AP_2_TEST_RESULTS.md) §4 for the status of each gate and the overall verdict.
