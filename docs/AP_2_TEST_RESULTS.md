# CONTINUUM — AP-2 Test Results

| Field | Value |
|---|---|
| Date | 2026-12-03 |
| Base | `phase-1-foundation` @ `9da365d`, **uncommitted working tree** |
| Where run | Local machine (Windows, Docker Desktop, Testcontainers PostgreSQL 16.4), Maven from a copy of the sources outside the editor-watched `target/` |
| CI | **UNVERIFIED.** The repository is private and no `gh` access exists here. The workflow was changed and validated locally only; no remote run is claimed |

## 1. Executed and measured

| Command | Result |
|---|---|
| `mvn -B -o verify` (full), final run | Unit stage passed; integration stage **370 tests, 1 failure** (`MigrationAndPrivilegeIT.allMigrationsAppliedSuccessfullyInOrder`: the expected migration list lacked V030 — a test expectation, fixed) |
| After the fix: `mvn -B -o verify -Dit.test=MigrationAndPrivilegeIT,MigrationUpgradeIT,ErasureIT,AssuranceIT` | 47 / 47 pass; the same invocation ran **Spotless check (pass)** and **SpotBugs: BugInstance size is 0**. The full suite was **not re-run in one piece** after that one-line fix; the other 369 integration tests passed in the run above |
| `ErasureIT` (new, gate 12) | 8 / 8 |
| `SubjectVaultTest`, `RequestBoundsTest` (new unit) | 6 / 6, 4 / 4 |
| `AssuranceIT` | 22 / 22 (with tokenised storage) |
| `TenantIsolationApiIT` (26 assurance endpoints, 100% coverage check), `OpenApiContractIT` (erasure operations included; snapshot regenerated), `ProvisioningIT` (277 rules), `ArchitectureTest` | pass in the full run |
| Console `tsc --noEmit`, `eslint .`, `vitest run`, `next build` | clean; 24 / 24 vitest; `/assurance` pages in the build |
| **Playwright** `e2e/21-assurance.spec.ts` against the real application (ConsoleEnvironmentIT: real Spring Boot, PostgreSQL 16, outbox worker, real signing) and the built console on port 3100 | **8 / 8 pass** |

Failures found and fixed in this completion pass (all real): identifiers used inside the tests' own evidence reference names (test bug; the scan found them); a `List.of(null)` NullPointerException when recording a review with no reason (500, found by the OpenAPI contract test); a primitive boolean in the erase request rejected as malformed when omitted (now optional); a sentence-ending full stop prevented an identifier from being tokenised (found while writing `SubjectVaultTest`; a real leak path, fixed); the migration-list assertion.

## 2. Playwright scenarios (no mocks; synthetic data; expectations computed from the seeded data)

1. Seeded defect: a person uploads evidence, imports HR and identity CSVs, submits the assessment JSON, runs; the console shows verdict **Not supported**, the confirmed discrepancy naming the leaver's privileged account, reasons, reconciliation, claims still "asserted"; the API returns the same UNSUPPORTED verdict.
2. A different person records REJECT with a reason: visible in the reviews table, review state updated, the machine verdict unchanged, persisted after reload, the stored review verified by the API, and the signature polled to **VALID**.
3. The person who ran it cannot decide it (refusal shown; still one review).
4. Replay shows EQUIVALENT.
5. Clean scenario: SUPPORTED, no findings, still "not yet reviewed".
6. Stale HR population: INCONCLUSIVE.
7. Unauthorised: an auditor is refused (403) for assessment, evidence and review writes and for erasure; state unchanged.
8. Cross-tenant: another organisation's analyst gets "Not found" for the run, sees none of the data in any list, is refused review and replay; the owning tenant's state is unchanged.

## 3. Erasure evidence (`ErasureIT`)

A raw scan of every table in the `assurance`, `trust` and `platform` schemas for unique identifiers: absent from all derived, historical, signed and audit tables before erasure; absent from everything after; API shows `[erased subject]`; signatures of the version, run and review stay **VALID**; replay UNAVAILABLE; idempotent; legal hold blocks completely; `purgeOriginals` and evidence purge erase; authorisation, validation, cross-tenant, and vault immutability for the application role. Details: AP_2_SECURITY_REVIEW.md §2.

## 4. Completion gates

| # | Gate | Status |
|---|---|---|
| 1 | Structured assessment submission, immutable versions, claims ASSERTED | Met (tests) |
| 2 | Evidence ingestion, preservation, hash computation and verification | Met (tests) |
| 3 | HR and identity population ingestion and validation | Met (tests) |
| 4 | Independent reconciliation with versioned deterministic tests | Met (tests) |
| 5 | Explainable findings; verdicts; never SUPPORTED on bad evidence | Met (tests) |
| 6 | Human ACCEPT / REJECT / QUALIFY separate from verdict; no self-review | Met (tests, browser) |
| 7 | Signed, traceable decision records | Met (tests; signature VALID in browser run and after erasure) |
| 8 | Reproducible replay pinned to test versions | Met (tests) |
| 9 | API and console integration; browser workflow | **Met**: 8 / 8 Playwright scenarios against the real backend |
| 10 | Security controls and negative authorisation tests | Met (tests) |
| 11 | End-to-end scenarios with computed expectations | Met |
| 12 | Retention, legal hold, erasure designed and demonstrated | **Met for synthetic data**, with stated limits (free text, originals until purged, backups; security review §2.5). Not approved for real HR data |
| 13 | Required documents | Met |
| 14 | CI verified | **Not met as verified**: `ci.yml` now covers every required check (§5) and each was run locally, but **no remote run exists**. Unverified, not green |

## 5. CI configuration (`.github/workflows/ci.yml`; `deploy.yml` unchanged)

| Requirement | Where | Locally run |
|---|---|---|
| Java build, unit, integration, Postgres-dependent (Testcontainers), architecture, migration, Spotless, SpotBugs | job `backend`: `mvn -B clean verify` | yes |
| tsc, ESLint, Vitest, Next build | job `console` | yes |
| Playwright, product environment and demo | job `stacks` (existing) | not re-run in this pass |
| **Playwright, AP-2 assurance workflow** | **new** job `assurance-e2e`: starts the real application through `ConsoleEnvironmentIT`, builds and serves the console, runs `21-assurance.spec.ts`, stops the application | the same steps run locally (8 / 8) |
| No accidental deploy | `deploy` job only for a push to `main`, needs all jobs including `assurance-e2e`; `deploy.yml` is called only by `ci.yml` | read; not executed |

Resource use: jobs are independent runners; the new job reuses one Testcontainers PostgreSQL and builds the console once. YAML parses; no remote run was made.

## 6. Overall verdict

All gates are met **except gate 14, which cannot be verified from here**. The directive's COMPLETE condition requires CI "verified or its unavailability explicitly reported": the unavailability is reported here. Not covered: load or performance, live connectors, real HR data, an independent security review, the full backend suite re-run in a single piece after the final one-line test fix. Nothing is committed or pushed; AP-3 is not started.

## 7. Demo-readiness pass (2026-12-07)

Demo seeding (`DemoAssurance`) added; `DemoSandboxIT` 3/3 including seeded UNSUPPORTED run, approver REJECT, replay EQUIVALENT; Spotless and SpotBugs (0) pass in that run; console typecheck, lint, vitest 24/24 and build clean. Details and unverified items: `AP_2_DEMO_READINESS.md`.
