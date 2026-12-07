# AP-3 M2 report — USER_ACCESS_RECERTIFICATION

Status: backend complete and verified; console and Playwright coverage is delivered with the M3 console pass.

## What was added
- Second control family `USER_ACCESS_RECERTIFICATION` (ADR-031), registered in `ControlFamilies`; PA behaviour unchanged.
- New snapshot kind `REVIEW_DECISION` (reviewer-decision snapshot): CSV columns campaign_ref, provider, account_id, reviewer_ref, decision (CERTIFY/REVOKE/MODIFY), decided_at (ISO instant), source_record_id. Same import path (`PopulationService`), evidence purpose `REVIEW_DECISION_SNAPSHOT`.
- Family codec for the assessment: `campaign{ref,system,startDate,dueDate}` plus declared account count.
- Tests AR-01..AR-07 (version 1): evidence integrity; inputs valid/fresh/in scope; every in-scope account has a decision and counts match; revocations executed; reviewer independence; no leaver certified; decisions on time. New finding classification `PROCESS_DEVIATION`.
- Claims: ALL_ACCOUNTS_REVIEWED, NO_LEAVER_CERTIFIED, REVOCATIONS_EXECUTED, REVIEWERS_INDEPENDENT, COMPLETED_ON_TIME, EVIDENCE_IS_CURRENT.
- Runs take exactly the family's required snapshots (`SNAPSHOTS_MISMATCH` otherwise). `RunRequest.decisionSnapshotId` (optional) and `RunSummary.controlFamily/decisionSnapshotId` are additive API changes.
- Verdict, review, signing, replay, erasure and purge are shared; V032 redefines `purge_evidence` and `erase_subjects` to cover `review_decision_record`.

## Assumptions (documented in `AccessRecertificationTests`)
A TERMINATED holder without an end date counts as a leaver; "leaver" means end date before the decision day; the decision snapshot uses the identity max-age policy; in-scope accounts are those of the campaign system that are enabled or have a decision.

## Migration
V032 (new; V029–V031 untouched): widens CHECKs (snapshot kind, evidence purpose, finding classification, claim type), creates `assurance.review_decision_record` (forced RLS, purge guard, eraser grants), adds `assurance_run.decision_snapshot_id`, redefines the two controlled functions.

## Verification actually run
- Unit: AccessRecertificationTest, ControlFamiliesTest, AssessmentFamiliesTest, AssuranceEngineTest, SubjectVaultTest — 44 tests, 0 failures.
- IT: AccessRecertificationIT (6: planted defects, clean campaign, snapshot mismatch, malformed file, erasure + replay UNAVAILABLE, tenant isolation), AssuranceIT (22), assurance and memory ErasureIT, MigrationAndPrivilegeIT, MigrationUpgradeIT, OpenApiContractIT, ProvisioningIT, TenantIsolationApiIT — 0 failures; SpotBugs 0.
- Two test changes, not weakenings: the registry assertion now lists AR-01..07 as well, and the erasure IT counts are scoped by tenant (they previously counted other tenants' rows).
- Not yet run: full `verify`, console, Playwright.

## Final gap closure (2026-12-07)

The recertification run is now part of the real demo sandbox (UAR-2026-Q4, with planted defects AR-03..AR-06) and of the guided tour; Playwright `23-demo-ap3-tour.spec.ts` checks it.
