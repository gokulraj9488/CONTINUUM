# Unified demonstration: acceptance report

Branch: `feature/unified-scenario`, from `deploy/render-full-product` at `0032016`. Local work 2026-12-18; final CI results below for commit `e7510277cf6c61cb31014fe0a5f4aba4299bff18` (`e751027`).
Pull request: [#3](https://github.com/gokulraj9488/CONTINUUM/pull/3), targeting `deploy/render-full-product`. Not merged. Not deployed.

## Status key

| Status | Meaning |
|---|---|
| PASS | Executed in this work and passed |
| FAIL | Executed in this work and failed |
| NOT RUN | Written but not executed here. The reason is given |
| BLOCKED | Needs something not available: Docker, the hosted deployment, or approval |
| DOCUMENTED ONLY | Described for the owner to perform |

Docker was not started, as instructed. All integration tests (`*IT`) need Docker (Testcontainers PostgreSQL), so none ran locally. They ran in GitHub CI (see "CI results").

## Tests executed locally

| Check | Command | Result |
|---|---|---|
| Backend unit, architecture and format checks | `mvn -B spotless:check test` | **PASS**: 367 tests, 0 failures. Includes `ArchitectureTest` (52), `ApiSchemaNamesTest`, `ScenarioDatasetTest` (5, new) |
| Backend compile, including all ITs | as above (test-compile) | **PASS** |
| Console type check | `npx tsc --noEmit` | **PASS** |
| Console lint (changed files) | `npx eslint …` | **PASS** |
| Console unit tests | `npx vitest run` | **PASS**: 18 files, 96 tests. Includes the new `scenario.test.ts` and the scenario case in `proxy-policy.test.ts` |
| Console production build | `next build` | **NOT RUN**: skipped to spare the 7.5 GB host. CI builds it |

The first backend run failed one test, `ApiSchemaNamesTest`. Three scenario response types (`RunSummary`, `RunDetail`, `ReplayView`) had the same API schema names as the assurance module's. They were renamed with a `Scenario` prefix and the suite then passed. No test or assertion was changed.

## Acceptance tests (`ScenarioRunIT`)

`src/test/java/com/continuum/scenario/ScenarioRunIT.java` (needs Docker). **NOT RUN locally. PASS in CI** on `30a840a`, `e4790fb` and `e751027`: 3 of 3 tests (see "CI results"). The rows below are what the three tests assert.

| ID | What it asserts |
|---|---|
| SC-01 | An administrator prepares the showcase. All 12 stages are COMPLETE, each evaluated against persisted data, with the dataset hash recorded and a stage history of at least 13 records |
| SC-02 | The read-only reviewer can read the showcase, but its attempts to close the investigation or claim completion are refused |
| SC-03 | The reviewer runs a fresh scenario. All stages are COMPLETE, and the showcase's stages, records and finding count are unchanged |
| SC-04 | Replay reproduces every stage with the live finding count unchanged. The replay is stored with its hash |
| SC-05 | Comparing the showcase and the fresh run shows 0 stage differences. The report carries a SHA-256 |
| SC-06 | The API over HTTP with the reviewer's token returns 200. Another organisation gets 404 for the run (tenant isolation) |
| SC-07 | An organisation that is not designated cannot start a run |
| SC-08 | Only an administrator can prepare the showcase. The read-only reviewer's attempt to start the first run is refused and nothing is recorded |

The AI stage in the IT uses the deterministic test stub (`stub-a`, approved in the test profile), not a live provider.

## CI results

### Final result: commit `e7510277cf6c61cb31014fe0a5f4aba4299bff18`

Both runs passed all applicable jobs. These were run by GitHub Actions, not locally. This commit is documentation-only on top of the code that passed at `30a840a`: it corrects the AI-stage wording in the two scenario docs and changes no application code.

| Run | Result |
|---|---|
| [Push run 50674556084](https://github.com/gokulraj9488/CONTINUUM/actions/runs/50674556084) | **PASS** |
| [PR run 50674560411](https://github.com/gokulraj9488/CONTINUUM/actions/runs/50674560411) | **PASS** |

| Job (same result in both runs) | Result |
|---|---|
| Backend (Java 21, PostgreSQL 16 in Testcontainers, stub model) | **PASS**: 457 tests, 0 failures, 0 errors, 0 skipped. `ScenarioRunIT` **PASS** (3/3) |
| Operator console (type check, lint, unit tests, build) | **PASS** |
| Assurance workflow in a real browser | **PASS** |
| Images, reviewer demo and isolated product environment (browser tests), image scan | **PASS** (one combined job; the image scan is a step inside it and was not read separately) |
| Deploy the reviewer demo | Skipped (runs on `main` only). Nothing was deployed |

Pull request [#3](https://github.com/gokulraj9488/CONTINUUM/pull/3) remains open and unmerged, and nothing has been deployed to Render or any other environment.

The AI stage in `ScenarioRunIT` ran against the deterministic test stub, so this result is not evidence of a live AI provider. No screenshots and no hosted-runtime evidence exist yet.

### Earlier result: commit `30a840a`

The same set of jobs also passed on the last code change. These were run by GitHub Actions, not locally.

| Run | Result |
|---|---|
| [Push run 50668599880](https://github.com/gokulraj9488/CONTINUUM/actions/runs/50668599880) | **PASS** |
| [PR run 50668604380](https://github.com/gokulraj9488/CONTINUUM/actions/runs/50668604380) | **PASS** |

| Job (same result in both runs) | Result |
|---|---|
| Backend (Java 21, PostgreSQL 16 in Testcontainers, stub model) | **PASS**: 457 tests, 0 failures, 0 errors, 0 skipped. `ScenarioRunIT` **PASS** (3/3). `AiActorPolicyIT`, `ProvisioningIT`, `MigrationUpgradeIT`, `MigrationAndPrivilegeIT` **PASS** |
| Operator console (type check, lint, unit tests, build) | **PASS** |
| Assurance workflow in a real browser | **PASS** |
| Images, reviewer demo and isolated product environment (browser tests), image scan | **PASS** |
| Deploy the reviewer demo | Skipped (runs on `main` only). Nothing was deployed |

The backend job's own log reports 367 unit tests passing and then 457 tests in total, with `BUILD SUCCESS`. The 5 `ScenarioDatasetTest` tests are among the 367. The same figures were read from the backend logs of both runs on `e751027`.

The AI stage in `ScenarioRunIT` ran against the deterministic test stub, so this result is not evidence of a live AI provider.

### How CI got there

Three CI rounds were needed. The first two found real mistakes in this branch. No test or assertion was changed, weakened, skipped or removed in any fix.

**Round 1, commit `4d13cfa` (push and PR runs):** the console, browser and image jobs passed. The backend job failed: 457 tests, 5 failures. Root causes and fixes (commit `578e6d2`):

| Test | Cause | Fix |
|---|---|---|
| `ScenarioRunIT` | Stage 8 required two completion claims. The second claim is made in stage 9 and each stage is evaluated right after its own step, so stage 8 could never pass. This was an evaluator error, not a product defect. Stages 1–7 were already COMPLETE, AI included | Stage 8 requires the premature claim and its FAILED verification. Stage 9 now requires both claims and a FAILED attempt before the VERIFIED one (stricter than before) |
| `MigrationUpgradeIT` | V043 rolled the new rules out to every existing tenant. The product rule (V037–V042 precedent) is that a migration never changes an existing tenant's policy | The in-migration rollout was removed. Existing tenants get the rules through the audited policy rollout |
| `AiActorPolicyIT` | The AI actor had no explicit deny for the two new permissions | Template rules 410–411: `ai_system` DENY `scenario.read` and `scenario.run` |
| `ProvisioningIT` | The new-tenant rule count is an inventory (309) | Updated to 322 (+11 scenario rules, +2 AI denies), with the reason in the comment, as for every earlier migration |
| `MigrationAndPrivilegeIT` | The migration list is an inventory | `043` added |

No assertion was weakened or removed.

**Round 2, commit `578e6d2`:** the four inventory and policy failures above passed. One failure remained: `ScenarioRunIT` failed at its check that the run status is COMPLETE (it was INTERRUPTED), although all 12 stages were COMPLETE. 457 tests, 1 failure.

**Round 3, commit `30a840a` (final fix):** the final run-result record (stage 0) looked up its stage key in the list of the 12 acceptance stages, which does not contain stage 0. The lookup threw, the result was never written, and the run showed INTERRUPTED. The record now uses its own key, `RUN_RESULT`. This was a code change in `ScenarioRunner`; no test was changed for it. After it, both runs passed as shown above.

## Security and tenant isolation

| Control | How it is enforced | Evidence |
|---|---|---|
| Tenant isolation of scenario records | Forced RLS on all three tables, so every read and write runs in the caller's tenant transaction | V043. SC-06 (CI) |
| Completed records cannot be changed | Update, delete and truncate triggers reject the change. The service has no update path | V043 |
| Showcase never overwritten | Unique partial index (one SHOWCASE per tenant). Fresh runs use new run numbers, people and sources | V043. SC-03 (CI) |
| Read-only reviewer cannot change product records | Existing policy (auditor_readonly holds no write action). Unchanged | SC-02 (CI) |
| Runs only in designated organisations | `continuum.scenario.showcase-tenants`, checked on every start and replay | SC-07 (CI) |
| Bounded run right for reviewers | `scenario.run` is HUMAN only, rate-limited per day, and audited | V043, `ScenarioService` |
| No secrets in the browser | The console calls only the six proxied operations. No provider or connector secret is returned | `proxy-policy.ts`. Proxy test PASS |
| Sandbox demo mode not used | The module does not use `DemoGuard` or the demo HTTP API. `DemoGuard` is unchanged | Code |
| Synthetic data labelled | Dataset, report and console carry a synthetic notice. Domain `northwind.example` | `ScenarioDatasetTest` PASS |
| AI cannot change decisions | The evaluator records the finding's severity and assessment after enrichment. AI output is advisory | `ScenarioEvaluator` |

## Not done, and why

| Item | Status | Reason |
|---|---|---|
| Screenshots of the running interface | BLOCKED | Needs a running environment: local Docker or a hosted deployment. Both need approval |
| Hosted reviewer organisation and account | DOCUMENTED ONLY | Needs deployment approval. Steps are in `docs/UNIFIED_DEMONSTRATION.md` |
| AI stage on the hosted product | NOT RUN | Not run on the hosted product. The Render blueprint configures the deterministic stub (`stub`, `stub-model-1`), so the stage may complete using the stub; whether the running service has those values is not verified. A COMPLETE result there would not be evidence of live AI. Live AI is off under the ₹0 rule and no live provider is claimed anywhere in this report |
| `ScenarioRunIT` and all other ITs, locally | NOT RUN | Docker not started. They ran in GitHub CI and passed on `30a840a` and again on `e751027` (see "CI results"). Not run on the owner's machine or against a hosted deployment |

## Known limitations

These are documented in `docs/UNIFIED_DEMONSTRATION.md`:

- The synthetic identity provider keeps its state in memory and loses it on restart.
- An unsuccessful showcase is kept as it is.
- One run executes at a time per API instance.
- Free-tier wake-up delay.
