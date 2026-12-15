# Release readiness report (final validation rounds, 2026-12-13 and 2026-12-14)

Sections 1 to 7 record the round of 2026-12-13. Section 8 records the final acceptance round of 2026-12-14, which
re-ran the checks on rebuilt images and supersedes earlier results where they differ (in particular the monitoring
fault test, now 18 of 18, and the backend suite, now run in full after the SpotBugs fixes).

Written for the product owner and anyone deciding whether CONTINUUM may be frozen. Every result below was produced on
one development machine (7.4 GB RAM, Windows 11, Docker Desktop) with synthetic data. **None of it is a CI result, a
hosted result or an external validation, and none of it is a production-readiness claim.** The working tree is
uncommitted on branch `ap-3-complete-checkpoint` (checkpoint 496925b); nothing was committed, pushed or deployed.

## 1. Verdict

**Complete with explicitly documented external dependencies.** Every Must and Should requirement in
`PRODUCT_REQUIREMENTS.md` that the product can fulfil by itself is implemented. Three Should requirements depend on
something outside it: FR-X-03 (real-system connectors beyond Entra; the requirement selects targets with design
partners), NFR-07 (99.5 % availability can only be observed on a host) and NFR-13 (data pinning needs the cloud and
regions that ADR-013 defers; the AI-routing half is built and tested). Must requirements are verified by automated tests, or against a stub where the real
counterpart (an AI provider) is outside the ₹0 budget; the parts of NFR-09 and NFR-10 that need a host (disk
encryption, trusted TLS, a key service, external monitoring) are pending external access. The open items in section 6
are either measurements that need a host or people, or items the source documents defer. No in-scope requirement is
known to be missing.

## 2. How the machine affected the results

The host ran with 90 to 650 MB of free memory for most of the round. This caused JVM pauses ("thread starvation or
clock leap", gaps of 1 to 4 minutes), browser and proxy timeouts, and once a crash of Docker Desktop. Every failure
below is classified as either:

- **Defect**: the product, a script or a test was wrong. It was fixed, and the check was run again until it passed.
- **Infrastructure**: a timeout or stall caused by the host. The same check passed on a rerun with no code change, or
  only a timing allowance changed (named where it did).

No assertion was weakened, no deterministic assurance rule was changed, and no security control was relaxed to make a
check pass.

## 3. Checks run in this round

### 3.1 Backend (`mvn -B verify` on a mirror of the working tree)

| Run | Result | Classification |
|---|---|---|
| `full3` | unit 354/354; IT 433 run, 6 failures and 4 errors in 5 classes | TenantIsolationIT (2 errors): **test defect**. Its all-table sweep read `memory.evidence_content` as the application role, which is correctly denied (the table has its own role); the sweep now accounts for that role and a separate isolation test covers the table. ScheduledConnectorPollingIT, WebhookIngestionIT, BuiltInRulesIT, ReplayIT: **infrastructure**, waits of about 100 s timed out during host stalls |
| Rerun of the 5 classes (`fin19`) | all pass (TenantIsolationIT 17/17) | |
| ManualInvestigationIT (FR-I-01) | 1/1 pass | FR-I-01 keeps IMPLEMENTED AND VERIFIED |
| InvestigationPdfExportIT | 1/1 pass in isolation | The earlier failure was **infrastructure** (a stall during rendering); no code change |
| ApiGatewayKeyFilterTest after the gateway fix | 5/5; ArchitectureTest 52/52; NoHardcodedSecretsTest 5/5 | |
| Final full run (`full-final`, 38 min) | Spotless clean; **unit 355/355, integration 434/434, 0 failures**; then the SpotBugs gate failed with 3 findings, so the build failed | **Code defects** (static analysis) in classes changed in this round: `ConnectorPollScheduler` and `TenantTransactions` could throw from a non-final class's constructor (CT_CONSTRUCTOR_THROW; both are now `final`, as `OutboxWorker` already was); `TenantPolicyService.currentView` iterated `keySet` and looked each key up (WMI_WRONG_MAP_ITERATOR; now `entrySet`, same order). No exclusion was added |
| After the SpotBugs fixes | `mvn -B verify -DskipITs`: Spotless clean, unit 355/355, **SpotBugs 0**, BUILD SUCCESS; integration tests of the changed classes (TenantPolicyAdministrationIT, ScheduledConnectorPollingIT, TenantIsolationIT, ObservabilityIT) 21/21 | The full integration suite was not run a third time; the fixes add `final` and change one loop, and the full suite had just passed on the code before them. The container images (`final2`, `final3`) were built before these fixes and were not rebuilt |

### 3.2 Console

After every console change (approval card, `Field` labels, demo-bar guard): TypeScript 0 errors, ESLint 0 problems,
Vitest 8 files / 38 tests pass (including the new `field-label.test.ts`, 3 tests).

### 3.3 API contract

`docs/api/openapi.json` (generated from the running application by the build) has 135 operations;
`API_REFERENCE.md` lists 135 rows. Every method and path matches in both directions.

### 3.4 Browser suites on hardened containers

Images built from the working tree: API `final1`/`final2` (identical API), console `final2` (445 s build), and API
`final3` (the gateway fix, used for the 512 MB rehearsal and the operational checks; the gateway filter is inactive in
the hardened stacks, so the browser results on `final2` still apply). Each run used a fresh throwaway Compose project
(`cv-e2e-*`), `E2E_TIMEOUT_SCALE=4`.

| Spec | Passing run | Earlier failed attempts and cause |
|---|---|---|
| 09 public demonstration | 6/6 (runs c and f) | `final1`: one test timed out at 6 min (**infrastructure**); run e: 1 failed, 3 not run, demo badge not found during an API stall of up to 4 min 26 s (**infrastructure**) |
| 20 product (includes the guarded custom-role editor, FR-A-02) | 5/5 (product run a) | none |
| 23 AP-3 tour | 8/8 (runs d and f) | run c: "stale" assertion failed because the test navigated before the publish request finished (**test defect**: now waits for the success notice); run e: host stall (**infrastructure**) |
| 24 accessibility (axe) | 2/2 (run e) | run d: critical `select-name` on `/memory`, an unlabelled select (**product defect**: `Field` now links every label to its control, about 60 fields) |
| 25 showcase journey (Kiran's 11 points plus F1-F8) | 11/11 (run g) | run d: `net::ERR_ABORTED` after choosing the same persona again, which reloaded the page (**product defect**: the demo bar ignores a re-selection); run f: the signature check's 60 s wait was not scaled for the slow host (**test timing**: now scaled by `E2E_TIMEOUT_SCALE`) |
| 26 final features | 5/5 (run e) | run d: same reload defect as spec 25 |
| (runs a, b) | not started | `db-roles` exited 2 on a fresh volume (**ops defect**: the database healthcheck passed during PostgreSQL's temporary init server; all Compose files now check over TCP) |

Specs 01-08, 21 and 22 were not rerun on the hardened stack in this round (there are no specs numbered 10 to 19);
they last passed on the AP-3 environment (`AP_3_TEST_RESULTS.md`) and were rerun on 2026-12-14 (section 8.2).

### 3.5 Render Free rehearsal (512 MB, 0.1 CPU per service, local)

| Check | Result |
|---|---|
| Role pre-flight with a user lacking CREATEROLE | refused before any change, exit 3 |
| Role creation, then a second run | idempotent; no role can bypass row-level security |
| API first start, 41 migrations, to readiness | 206 s, 209 s (`final2`), 286 s (`final3`) |
| API restart to readiness (wake) | 181 to 200 s |
| Console start | 134 to 146 s |
| Peak memory (cgroup) | API 244 MiB of 512 MiB (218 MiB after restart); console 90 MiB; no out-of-memory event |
| CPU | throttled in 78 % (API) and 96 % (console) of scheduling periods: CPU-bound throughout |
| Database connections | 8 (application 3, worker 3, payload 2) |
| Without the gateway key | liveness and readiness 200; every other path 404 |
| With the key, no token | 401 |
| Sandbox access code none / wrong / correct | 403 / 403 / 200 |
| Sandbox start | 86 s; database grew 14.4 to 17.4 MB |
| Dashboard and investigation reads in the sandbox | both 200 |

Defects found: the **gateway key defect** (the API refused the console's correctly configured key, so a Render
deployment could not have started a demonstration; fixed, see section 4) and **carriage returns in generated secrets**
on Windows (fixed in every generator). The rehearsal harness itself also needed path fixes (not product defects).

### 3.6 Operational checks (hardened demo stack, `final3`, fresh throwaway projects)

| Check | Result |
|---|---|
| Backup and restore rehearsal | PASSED three times. Final pass: backup 1.39 MB, restore 9.8 s, 41 migrations with 0 failed, forced RLS on 104 tenant tables with no gaps |
| Evidence integrity | 123 application tables fingerprinted, 81 populated, 0 different after restore, including the evidence bytes (`memory.evidence_content` 1 row, `assurance.evidence_content` 15 rows) |
| Evidence tamper negative | one flipped byte in a sealed `memory.evidence_content` row of a scratch copy; detected, exactly that table |
| Audit chain | 1,546 records across 4 tenants, 0 violations |
| Signatures | 76 of 76 valid |
| Tenant isolation | `TenantIsolationIT` 17/17 (every tenant table, including evidence content under its own role); RLS forced on every tenant table in the restored copy |
| Monitoring fault test | 17 of 18 cases: baseline, 11 real faults (API stopped, crash and restart, database stopped, proxy stopped, console stopped, tmpfs full, backup stale, API error rate, container unhealthy, container OOM-killed, integrity failure) and 5 at lowered thresholds fired and resolved. **OutboxBacklog fired but did not resolve**: a real backlog (pending messages 133 to 182 s old) persisted on the starved host. It fired and resolved on 2026-12-08. Slow-host thresholds were needed (`http_timeout_s=20`, `latency_warn_ms=20000`) |

Problems found in the ops scripts and fixed: the verifier compared only 17 hand-picked tables and missed the evidence
bytes (now every table); the rehearsal chose the Windows `python3` stub (now a working interpreter is chosen); the
fault test started its baseline before the stack settled, and could not pass slow-host thresholds to every monitor run
(settle loop and `--set` added).

## 4. Defects found and fixed in this round

| Defect | Kind | Fix | Test |
|---|---|---|---|
| API gateway filter compared the raw header with the Base64-decoded secret, refusing the correct key | product, security filter | decode the header, constant-time byte comparison, minimum 24 bytes | `ApiGatewayKeyFilterTest` (5), against the real secret provider |
| Unlabelled form controls (about 60) | product, accessibility (WCAG 1.3.1, 4.1.2) | `Field` generates and links an id; the hint is linked by `aria-describedby` | `field-label.test.ts` (3); spec 24 |
| Re-selecting the current persona reloaded the page and aborted navigation | product, console | demo bar ignores a re-selection | specs 25, 26 |
| `db-roles` failed on a fresh volume | ops | TCP healthcheck in all Compose files and the restore rehearsal | runs after the fix |
| Generated secrets ended with a carriage return on Windows | ops | `tr -d '\r\n'` in every generator | rehearsal |
| Backup verifier missed the evidence bytes | ops, verification coverage | every application table fingerprinted | rehearsal and tamper negative |
| Restore rehearsal picked a non-working Python | ops | interpreter probe | rehearsal |
| Fault test baseline raced the stack's start | ops | settle loop, `--set` pass-through | fault test |
| TenantIsolationIT read a table its role must not read | test | role-aware sweep plus dedicated test | `TenantIsolationIT` 17/17 |
| Constructors that can throw in two non-final components; an inefficient map iteration (3 SpotBugs findings) | product code quality | `final` classes; `entrySet` loop | SpotBugs 0; the four covering ITs 21/21 |
| Spec 23 navigated before the request completed | test | wait for the success notice | spec 23 |

## 5. Requirements reconciliation

From `AP_4_REQUIREMENTS_TRACEABILITY.md`, recounted 2026-12-13 (145 rows):

| Status | Rows |
|---|---|
| Implemented and verified | 94 |
| Verified against stub (real provider, directory or key service pending) | 16 |
| Partially verified / partial | 11 |
| Pending external access | 11 |
| Implemented but not verified | 2 (ADR-029 programme naming; AP4-TRACE, which has not had a second reviewer) |
| Not implemented | 2 (FR-X-04 write-back, priority C, excluded by decision; AP3-R5c scheduled Entra sync, an AP-3 design item, manual sync only) |
| Non-goal | 9 |

Items the final-completion brief named specifically:

| Item | Status | Evidence |
|---|---|---|
| FR-I-13 periodic re-verification | Implemented and verified | `PeriodicReverificationIT` (4) |
| FR-I-14 investigation templates | Implemented and verified | `InvestigationTemplateIT` (5); spec 26 on the hardened stack |
| FR-I-15 evidentiary export (JSON and PDF) | Implemented and verified | `InvestigationExportIT`, `InvestigationPdfExportIT`; spec 26 (auditor PDF with the record hash) |
| FR-M-12 GRC file import | Implemented and verified | `GrcImportIT` (4); spec 26 |
| Evidence-content preservation (Phase 1 gap R1, ADR-026, FR-M-11) | Implemented and verified | V038 and `EvidenceContentStore`, sealed bytes under a dedicated role; `MemoryEvidenceContentIT` (4); `TenantIsolationIT` test for the bytes; spec 26 (downloaded byte for byte after re-verification); bytes survive backup and restore, and tampering is detected (section 3.6) |
| FR-I-01 | Implemented and verified | `ManualInvestigationIT` rerun |
| FR-I-10 (reopen by rule), FR-A-02 (guarded role editor), NFR-09 (per-tenant derived keys) | Implemented and verified as decided | traceability rows; spec 20 custom-role test; `TenantKeysTest` |
| FR-X-01 | Read-only by decision | |

## 6. What remains open, and why

| Item | Priority | State | What closes it |
|---|---|---|---|
| NFR-04, NFR-06, NFR-08 performance and scale | S | Partially verified: measured on one machine (Phase 2-3 runs; AP-4 read-only latency) | A soak and scale run on a host |
| NFR-14 WCAG 2.1 AA | S | Partially verified: automated axe only, 0 serious or critical | Manual keyboard, screen-reader and zoom testing by a person |
| FR-X-03 real-system connectors | S | Entra only, against a stub | A design partner's tenant; the requirement itself selects targets with design partners |
| NFR-07 availability | S | Pending external access: not measured | A hosted deployment and observed uptime |
| NFR-13 residency | S | AI routing by residency built and tested (`ResidencyRoutingIT`); data pinning not built | The cloud and region decision deferred in ADR-013 |
| NFR-09, NFR-10 host parts | M | Application-level encryption, per-tenant keys and per-tenant metrics verified; the rest pending external access | A host (disk encryption, trusted TLS, key service, trace collector, external monitoring) |
| AI-provider items (FR-C-05, FR-E-01/02/04, NFR-05, NFR-11, related ADRs) | M/S | Verified against the deterministic stub | A live provider key (excluded by the ₹0 budget) |
| Live Entra (AP3-R5b), CI (AP3-CI), reviewer and usability sessions | - | Pending external access | A real directory, a CI runner, people |
| ADR-006 external anchoring | ADR | Chain verified; anchoring deferred to post-build milestone 1 by the approved Phase 2 clarification | That milestone |
| ADR-012 dedicated tenancy tier | ADR | Pooled tier and per-tenant keys verified | A host |

## 7. Not done, by rule

No commit, push, tag or history change. No Render account, service or database created; no payment details entered;
nothing deployed or publicly exposed. No paid service or AI provider used. The six protected Docker volumes were
checked intact after Docker Desktop was restarted; only throwaway projects created in this round were removed.

## 8. Final acceptance round (2026-12-14)

Images: API `final4` (working tree after the SpotBugs and reassessment fixes; also tagged `final5`, same image) and
console `final5` (working tree with the `X-Powered-By` fix). Same machine and limits as above; heavy runs one at a time.

### 8.1 Backend

| Run | Result |
|---|---|
| Full `mvn -B verify` on the `final4` source (mirror of the working tree) | Spotless clean; **unit 355/355; integration 434/434, 0 failures, 0 errors**; **SpotBugs 0** (BugInstance size 0); BUILD SUCCESS. This closes the gap noted in 3.1 (the full suite now ran after the SpotBugs fixes) |
| `AssuranceChangeIT` after the reassessment fix | passes; asserts the comparison returned by the API contains no pseudonym token while the stored record still holds only tokens |
| `PeriodicReverificationIT` with the new FR-I-10 signature assertions | **4/4**. First attempt 3/4: the new assertion read the closure's signature as PENDING because the scenario's simulated clock (March 2026) is months before the database's wall clock, which the signing trigger uses to make the request due. Classified **test defect**; the test now moves only the pending request's due time to the simulated clock before draining. No product change |
| `IdentityIT` with a new single-use invitation assertion | **10/10**: a used invitation link is refused (`400 INVITATION_INVALID`); before this, single use was enforced in code but not tested |

### 8.2 Browser suites

| Suite | Environment | Result |
|---|---|---|
| 01-08, 21, 22 | console test environment (`next start`), `final4` source | **63/63** (21.6 min) |
| 09, 23, 24, 25, 26 | hardened demo stack, `final4` | 6/6, 8/8, 2/2, 11/11, 5/5 (**32/32**) |
| 20 | hardened product stack, `final4` | **5/5** |
| 09, 23, 24, 25, 26 (regression for the `X-Powered-By` fix) | hardened demo stack, `final5` | 6/6, 8/8, 2/2, 11/11, 5/5 (**32/32**), first attempt |
| 20 (same regression) | hardened product stack, `final5` | **5/5**, first attempt |

Every numbered spec ran in this round; only `screens.spec.ts` (a screenshot utility, not a test of behaviour) did not.

### 8.3 Operational checks (hardened demo stack, `final4`, throwaway project on port 8449)

| Check | Result |
|---|---|
| Stack start | healthy in 65 s; only the proxy publishes a port, on `127.0.0.1` |
| Two sandboxes, GRC imports | started (200); imports 200 |
| Tenant isolation through the proxy | sandbox 2 reading sandbox 1's investigation: 404; its evidence content: 404 |
| Evidence verification | 200 for each of 5 items |
| Audit chain | analyst verification refused (403); auditor: valid, 451 records checked |
| Exposure | `/actuator/*` and the API description: 404 through the proxy; audit without a session: 401; plain HTTP on the TLS port: 400 |
| TLS | 1.0 and 1.1 refused, 1.2 and 1.3 accepted; certificate SAN `DNS:localhost`; chain verifies against the stack's own CA (OpenSSL code 0); a wrong host name is rejected (code 62); without the CA the client refuses (untrusted root) |
| Response headers | CSP, HSTS (`max-age=31536000`), `nosniff`, `X-Frame-Options: DENY`, Referrer-Policy, Permissions-Policy present; `Server` removed. **`X-Powered-By: Next.js` was present** (defect, 8.4); absent on `final5` (checked on the regression stack) |
| Background processing at rest | 12 min idle: no backlog; polling bursts of 156 and 136 events processed within 20 s; longest wait 7 s |
| Backup and restore rehearsal | **PASSED**: backup 1.68 MB, restore 10.0 s; 123 tables fingerprinted (82 populated), 0 differences, evidence bytes included (`memory.evidence_content` 2 rows, `assurance.evidence_content` 20 rows); audit 2,136 records across 4 tenants, 0 violations; 102 signatures, 0 invalid |
| Tamper negative | one flipped byte detected, in exactly `memory.evidence_content` |
| OutboxBacklog alone | 2 of 2: fired and resolved |
| **Full monitoring fault test** | **18 of 18**: baseline, API stopped, API crash and restart, database stopped, proxy stopped, console stopped, tmpfs full, outbox backlog, backup stale, API error rate, container unhealthy, container OOM-killed, HTTPS slow, database connections high, certificate expiry, disk low, memory high, integrity failure. Backlog cleared after the test |

**The earlier 17 of 18 (section 3.6) explained.** A watch of the outbox during the crash cases showed 17 events still
marked PROCESSING by the killed process plus 2 pending, the oldest ageing from 14 to 136 s, and all of them processed
once their 5-minute lease expired. A crash therefore delays background processing by up to the lease, without losing
anything; on the starved host of 2026-12-13 that delay outlasted the alert's resolve window. Classified **limitation,
not a defect**; documented in `PRODUCT_LIMITATIONS.md` and `TROUBLESHOOTING.md`. The lease length
(`continuum.outbox.lock-duration`, 5 minutes) was not changed in this round.

### 8.4 Defects found and fixed in this round

| Defect | Kind | Fix | Regression |
|---|---|---|---|
| The reassessment comparison showed subject pseudonym tokens (`idp/~S:...~`) instead of names | product | `ReassessmentService` reveals them on read, as runs and reviews already did | `AssuranceChangeIT`; full backend suite; specs 25 and 26 |
| Console sent `X-Powered-By: Next.js` | product, hardening | `console/Dockerfile` runtime stage copies `next.config.ts` | header check on `final5`; browser suites 37/37 on `final5` |
| FR-I-10 signature preservation was not asserted | test coverage | assertions added to `PeriodicReverificationIT` | 4/4 |
| Single-use invitations were not asserted | test coverage | assertion added to `IdentityIT` | 10/10 |
| Documentation that did not match the code (listed in the changelog) | documentation | corrected | checked against the code |

The demonstration screenshots in `docs/evidence/kiran-showcase/` 14 to 16 were taken before the reassessment fix and
still show the tokens. They are kept as taken; `DEMO_RUNBOOK.md` says so.

### 8.5 Benchmarks (`-Pbenchmark`, one after the other, nothing else running)

Details, caveats and the comparison with Phase 2 and 3 are in `AP_4_PERFORMANCE_MEASUREMENTS.md` (last section); raw
reports in `docs/benchmarks/r13-*` and `r14-*`. One machine, synthetic data, short runs: **not a capacity claim**.

| Benchmark | Result |
|---|---|
| `IngestionBenchmarkIT`, steady: 10 tenants at the NFR-06 mean rate, 10 min | 2/2 tests pass. 6,689 events accepted, 0 errors; queue flat (max 25), drained 0.5 s after the last request; **event to finding p95 0.46 s** (n=216); HTTP accept p95 39.9 ms; 0 retries, 0 dead |
| `IngestionBenchmarkIT`, burst: 20,000 events, 4 tenants | accepted at 168 events/s; one worker sustained **16.3 events/s** end to end; the backlog took 1,071 s to clear, so findings during the burst arrived up to 17 minutes late (above NFR-04's five minutes, which is stated for pilot scale, not bursts); 0 lost, 0 retried, 0 duplicated; every integrity check 0 |
| `MemoryBenchmarkIT`: 2.1 million facts (1 tenant at full NFR-06 entity scale, 9 at one tenth), 5 years | 1/1 test passes; 600 consistency probes match; **highest p95 137.66 ms** against NFR-08's 2 s; two single requests above 2 s (a read at 2,101.55 ms, a write at 2,179.76 ms) while free host memory was as low as 26 MB |
| `FullVolumeDryRunIT` | **not run** (needs about 12 GB of disk and hours; 17 GB were free) |

NFR-04, NFR-06 and NFR-08 stay PARTIAL.

### 8.6 Presenter-stack client journey (`ops/presenter/start-demo.sh --tag final5`, https://localhost:8447)

Run as `LOCAL_SETUP.md` and `DEMO_RUNBOOK.md` describe it, with a fresh presenter environment.

| Step | Result |
|---|---|
| `--check` | every prerequisite ok; one expected warning (no environment yet; it is generated outside the repository) |
| Start | **READY in 53 s**; HTTPS verified against the stack's CA; negative control (no CA) refused |
| HTTP journey with strict TLS against the CA (scratch script, two sandboxes) | sandboxes started (200); session cookie **Secure, HttpOnly, SameSite=Strict**; no `X-Powered-By`, no `Server`; HSTS, CSP, `DENY`, `nosniff` present; sandbox 2 reading sandbox 1's investigation and evidence content: **404, 404**; evidence hash re-verified (expected equals actual); analyst audit verification 403, auditor valid (440 records); **25 of 25** sandbox signatures VALID |
| Checklist check 15 commands | only the proxy publishes a port (`127.0.0.1:8447`); `/api/health` 200 (`revision final5`) with `--cacert`; `/actuator/health`, `/api/backend/actuator/health`, `/api/backend/v3/api-docs` 404 |
| Browser specs 25 (showcase journey) and 26 (final features) against the presenter | **16/16** |
| Product acceptance stack (checklist section 3 commands, port 8446) | starts healthy; login page 200; actuator 404; administrator created with authenticator enrolment required; the password does not appear in the API or console logs; stopped (volume kept), not signed in |

Two checklist statements were corrected against what the screens show (the evidence badge reads "Hash re-verified
before opening"; the proxy container has no health check of its own).

### 8.7 Requirement status after this round

Unchanged from section 5 (recounted from the matrix: 94 implemented and verified, 16 verified against stub, 11
partial, 11 pending external access, 2 implemented but not verified, 2 not implemented, 9 non-goals; 145 rows). The
evidence for FR-I-10, NFR-04, NFR-06, NFR-08 and AP4-PERF was updated; no status changed. Still open and not closable
by the build: the formal review of ADR-029, a second person's review of the traceability matrix (AP4-TRACE), and the
items in section 6.
