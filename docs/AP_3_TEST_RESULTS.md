# AP-3 test results

Run on 2026-12-07 from a scratch mirror of the working tree (Windows, JDK 21, Docker/Testcontainers). Nothing here is a CI result: **CI has not been run or verified for AP-3.**

## Backend (`mvn -B -o verify`, full)
- Unit tests: **334 run, 0 failures, 0 errors, 0 skipped.**
- Integration tests (failsafe): **395 run, 0 failures, 0 errors, 0 skipped.** BUILD SUCCESS, including Spotless check and SpotBugs (0 bugs). (Final gap-closure run, 2026-12-07; the unit count is unchanged at 334.)
- New in AP-3: `AccessRecertificationTest` (11), `AccessRecertificationIT` (6), `RunCurrencyTest` (5), `AssuranceChangeIT` (4), `EntraIdSnapshotSourceTest` (13), `EntraSourceIT` (5), `AssuranceAiBoundaryIT` (2), plus new cases in `OpenApiContractIT`, `TenantIsolationApiIT`, `ArchitectureTest`, `ProvisioningIT` (290 policy rules) and `MigrationAndPrivilegeIT` (to V035), `AssuranceExplanationIT` (8), extended `DemoSandboxIT` (3).

### Gap-closure failures found and fixed
- `OutputSchemaValidatorTest` failed on the first full run: its fixture had no valid sample for the new capability (T citations, topic VERDICT_BASIS). Fixture corrected; the validator and the JSON Schema agree on valid and mutated outputs.
- `DemoSandboxIT` and the dashboard Playwright spec (02) needed their expectations updated for the third (assurance-opened) investigation now in the seed.

### Failures found and fixed during the run (not hidden)
1. SpotBugs `CT_CONSTRUCTOR_THROW` in `AssessmentCodecs` (first full run). Fixed by moving validation into a static helper.
2. `BudgetIT.automaticRetriesNeverBypassTheBudget` failed twice in the full run (stub called twice) and passed alone. Cause (inferred, not independently proven): the provider-failure case in my `AssuranceAiBoundaryIT` left a delayed retry in the shared outbox. It now runs its retries out. After the fix the pair passes and the third full run passes.

## Console
- `tsc --noEmit`: clean. ESLint: clean. Vitest: **24 passed (5 files)**, including the new proxy allow-list cases. `next build`: succeeds.

## Playwright (real backend from the console environment, synthetic tenant)
- `21-assurance.spec.ts` (AP-2): 8 passed. `22-assurance-ap3.spec.ts`: **7 passed**: recertification run and finding; signed human decision by a different person; current state and investigation from a finding (idempotent); stale after a newer snapshot with stated reason, verdict and decision unchanged; human-started reassessment preserving the original and recording it; tenant and role restrictions (other tenant 404, read-only role refused, nothing created); live-source screen status, visible refusal when it cannot sync, no secret shown.
- The first two runs of the spec failed for test/UI defects (Badge `testId` prop, a wrong expectation about when a conclusion is flagged possibly stale, a URL race, a nonexistent persona). Each was fixed; the product code under test was correct apart from the Badge prop.
- Gap-closure run on a freshly built console environment: `23-demo-ap3-tour.spec.ts` **8 passed** (real sandbox, guided tour, AI explanation, org change, staleness, reassessment, replay); specs 01-08, 09 and 21-22 passed (62 tests in the first group, then 09 and 23 in the second; 6 skipped by design: `screens.spec.ts` needs SCREENS=1, and `20-product.spec.ts` needs product credentials). `02-dashboard-and-states` was run on a clean seed and passes (7). Specs ran in two groups because the console rate-limits demo starts per address; the web server was restarted between groups, the limit was not weakened.
- Test-isolation notes, not product defects: spec 02 assumes a freshly seeded environment (it fails if run after other suites), and the first sandbox test needed a hydration wait.

## CI
- Not verified. The GitHub CLI is not installed in this environment, so Actions status could not be read. No claim is made that CI passed.

## Not tested
- A real Microsoft Entra directory (**PENDING EXTERNAL ACCESS**; see `AP_3_ENTRA_VALIDATION.md`). Entra behaviour is tested against an in-process HTTP stub only.
- Playwright for the incomplete-sync and expired-credential states through the UI (the console environment has Entra disabled; those states are covered at backend level by `EntraIdSnapshotSourceTest` and `EntraSourceIT`).
- A live (non-stub) AI provider; console accessibility audit.
