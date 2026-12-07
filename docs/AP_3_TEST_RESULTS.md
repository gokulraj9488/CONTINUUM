# AP-3 test results

Run on 2026-12-07 from a scratch mirror of the working tree (Windows, JDK 21, Docker/Testcontainers). Nothing here is a CI result: **CI has not been run or verified for AP-3.**

## Backend (`mvn -B -o verify`, full)
- Unit tests: **334 run, 0 failures, 0 errors, 0 skipped.**
- Integration tests (failsafe): **387 run, 0 failures, 0 errors, 0 skipped.** BUILD SUCCESS, including Spotless check and SpotBugs.
- New in AP-3: `AccessRecertificationTest` (11), `AccessRecertificationIT` (6), `RunCurrencyTest` (5), `AssuranceChangeIT` (4), `EntraIdSnapshotSourceTest` (13), `EntraSourceIT` (5), `AssuranceAiBoundaryIT` (2), plus new cases in `OpenApiContractIT`, `TenantIsolationApiIT`, `ArchitectureTest`, `ProvisioningIT` (290 policy rules) and `MigrationAndPrivilegeIT` (to V034).

### Failures found and fixed during the run (not hidden)
1. SpotBugs `CT_CONSTRUCTOR_THROW` in `AssessmentCodecs` (first full run). Fixed by moving validation into a static helper.
2. `BudgetIT.automaticRetriesNeverBypassTheBudget` failed twice in the full run (stub called twice) and passed alone. Cause (inferred, not independently proven): the provider-failure case in my `AssuranceAiBoundaryIT` left a delayed retry in the shared outbox. It now runs its retries out. After the fix the pair passes and the third full run passes.

## Console
- `tsc --noEmit`: clean. ESLint: clean. Vitest: **24 passed (5 files)**, including the new proxy allow-list cases. `next build`: succeeds.

## Playwright (real backend from the console environment, synthetic tenant)
- `21-assurance.spec.ts` (AP-2): 8 passed. `22-assurance-ap3.spec.ts`: **7 passed**: recertification run and finding; signed human decision by a different person; current state and investigation from a finding (idempotent); stale after a newer snapshot with stated reason, verdict and decision unchanged; human-started reassessment preserving the original and recording it; tenant and role restrictions (other tenant 404, read-only role refused, nothing created); live-source screen status, visible refusal when it cannot sync, no secret shown.
- The first two runs of the spec failed for test/UI defects (Badge `testId` prop, a wrong expectation about when a conclusion is flagged possibly stale, a URL race, a nonexistent persona). Each was fixed; the product code under test was correct apart from the Badge prop.
- The full existing Playwright suite (specs 01-09, 20) was **not** re-run for AP-3.

## Not tested
- A real Microsoft Entra directory. Entra behaviour is tested against an in-process HTTP stub only.
- Playwright for the incomplete-sync and expired-credential states through the UI (covered at the backend level by `EntraIdSnapshotSourceTest` and `EntraSourceIT`).
- Console accessibility and the full Playwright regression suite.
