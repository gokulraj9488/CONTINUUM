# AP-4 readiness matrix (final local validation, 2026-12-08)

**Outcome: L1 (local production-like) validation is complete for everything this machine can do at ₹0, with the exceptions and open items listed below. L2 (hosted production) is NOT reached and cannot be at a ₹0 budget. The product is not declared production-ready, and nothing here is external validation.** Evidence comes from one 7.4 GB Windows machine with Docker Desktop and synthetic data. Nothing is committed or pushed since checkpoint 496925b; all AP-4 work is uncommitted in the working tree.

Status labels: **VERIFIED (L1)** = observed locally, evidence cited; **PARTIAL** = some of it; **NOT DONE**; **PENDING EXTERNAL ACCESS** = needs something outside this machine or budget.

**AP-4 is not declared fully complete.** Mandatory L1 items that are open: criterion 7 (the product owner's written risk decision: see `AP_4_RESIDUAL_RISK_ACCEPTANCE.md`) and the commit of the release tree (not authorised). Several L1 items are PARTIAL for stated reasons.

## 1. Exit criteria of `AP_4_EXECUTION_PLAN.md` §6

| # | L1 criterion | Status | Evidence and what is missing |
|---|---|---|---|
| 1 | Release verified locally in full | **PARTIAL** | Clean `mvn -B verify` (target deleted first): **334 unit, 395 integration, 0 failures, 0 skipped; Spotless: 449 files clean; SpotBugs: 0 bugs; BUILD SUCCESS**. Console: `tsc` 0, ESLint 0, Vitest 27 of 27, `next build` as part of the image build. Playwright in fresh isolated hardened projects: 09 (6/6), 20 (4/4), 23 (8/8), 24 (2/2). **Skipped:** specs 01 to 08, 21, 22 and `screens.spec.ts`. They run only against the non-Docker console environment (`ops/console/start-console-env.ps1`: Maven-started backend, a `personas.json` session file), which is not part of the hardened stack and was not rerun in AP-4 (last recorded run: AP-3, `AP_3_TEST_RESULTS.md`). The tested tree is uncommitted. |
| 2 | Production-profile stack from built images: limits, non-root, TLS (local CA) | **VERIFIED (L1)** | `ap4-hard3` images; `docker inspect` and write probe: read-only root, `cap_drop: ALL` (one capability back for the proxy), no-new-privileges, non-root users, memory/CPU/pids limits, only the proxy publishes a port (127.0.0.1); local-CA TLS verified; HSTS and security headers. Secrets still come from an env file. |
| 3 | Encrypted backup and timed, verified restore; RPO/RTO | **PARTIAL** | Final rehearsals 2026-12-08: demo database (16.4 MB backup, restore 13.5 s, 17 tables compared, 15 populated, 0 different) and product database (0.6 MB, restore 8.9 s, 17 compared, 5 populated, 0 different), both `REHEARSAL PASSED`. Earlier tamper and negative tests all detected. **No RPO (no schedule); RTO is a small-dataset timing, not a capacity statement.** Same-host, AES-CBC+HMAC. |
| 4 | Monitoring with a fault-injection test per alert | **VERIFIED (L1) for detection; PARTIAL for alerting** | **One uninterrupted run: 18 of 18 cases** (baseline, 12 real faults, 5 threshold-lowered). All 16 rule families fired and resolved. Threshold-lowered (no safe real fault): HttpsSlow, DatabaseConnectionsHigh, CertExpiringSoon, DiskLow, MemoryHigh. **No notification channel exists; the monitor runs on the monitored host.** |
| 5 | Free scans clean of fixable critical/high, or accepted in writing | **PARTIAL** | Trivy 0.57 on both final images: **0 HIGH or CRITICAL**. Trivy filesystem secrets and misconfiguration: 0. `git grep` secrets: 0; tracked env/key/persona files: 0. `npm audit --omit=dev`: 0. **Open: `npm audit` (all) 8 findings (1 critical, 7 moderate), development tooling only; acceptance not recorded.** No second Java scanner, no DAST. |
| 6 | Measured performance; requirements trace; accessibility; documentation | **PARTIAL** | Performance: measured on one machine (`AP_4_PERFORMANCE_MEASUREMENTS.md`; read-only requests, concurrency 1/4/8, 900 requests, 0 errors); **not a capacity claim, no write/ingest/soak test**. Requirements trace: `AP_4_REQUIREMENTS_TRACEABILITY.md`, 145 rows with truthful statuses, drafted by a subagent and spot-checked (file references verified; contents not independently reviewed). Accessibility: automated axe-core, 0 violations on 18 pages after fixes; **no manual or user testing**. |
| 7 | Residual risks accepted in writing | **NOT DONE** | Prepared for the owner: `AP_4_RESIDUAL_RISK_ACCEPTANCE.md` with blank decision fields. **Not accepted.** |

## 2. Test evidence (exact)

| Run | Result |
|---|---|
| Backend `mvn -B verify` from a clean target (mirror of the working tree) | unit 334/0 failed/0 skipped; IT 395/0/0; Spotless clean (449 files); SpotBugs 0; exit 0 |
| Console `tsc --noEmit`, ESLint, Vitest | exit 0; exit 0; 27 passed (6 files) |
| Isolated hardened product project, `20-product.spec.ts`, `ap4-hard3` | 4 of 4 |
| Isolated hardened demo project, `09-public-demo.spec.ts` | 6 of 6 |
| same, `23-demo-ap3-tour.spec.ts` | 8 of 8 |
| same, `24-accessibility.spec.ts` | 2 of 2 (0 violations of any impact on 18 pages) |
| Monitoring fault suite, one run | 18 of 18 |
| Backup rehearsals (demo, product) | both PASSED, no fingerprint differences |
| Trivy images (api, console) HIGH+CRITICAL | 0, 0 |
| Performance run | 900 requests, 0 errors (`AP_4_PERFORMANCE_MEASUREMENTS.md`) |

**Test-count difference explained (AP-3: 395 IT; the earlier AP-4 sum: 396).** The extra "test" was a stale report file. The scratch build directory kept `ConsoleEnvironmentIT.txt` (1 test) from a manual run on 2026-12-03; that class is tagged `console`, excluded from the default build, and run only by `start-console-env.ps1`. I had summed the report files; Maven's own `failsafe-summary.xml` and the clean build both say 395. No test was added or removed in AP-4: the only source change under `src/test` is 4 lines in `WebhookIngestionIT` (a pinned clock). The difference is expected and is not a new test.

Honest notes: earlier failures were fixed before the final runs (first fault run 7 of 11; first accessibility run failed on every screen; first scan found 1 critical and 32 high in the console image; monitor defects; test races). The OOM detection was changed to use the Docker event log because `inspect` loses the flag on restart. A manual experiment (stopping PostgreSQL to produce 5xx) left errors in the API log that made the next baseline correctly raise `ApiErrorRate`, which is why the baseline was rerun after the window passed.

## 3. By workstream

| Workstream | Status | Notes |
|---|---|---|
| A. Release baseline, test reliability | PARTIAL | Timing-dependent IT fixed, spec races fixed, isolated runner added. Not committed. |
| B. CI on the GitHub free allowance | PENDING EXTERNAL ACCESS | Workflows exist, never observed running. |
| C. Security hardening and review | PARTIAL | Hardening and scans done; self-review only; CSP `unsafe-inline`. |
| D. Local production-like operations | VERIFIED (L1) | Stack, backup/restore, monitoring: with limits in section 4. |
| E. Real sources and live AI | PENDING EXTERNAL ACCESS | No Entra tenant, no provider keys, no spend. |
| F. Product validation, performance, traceability, usability | PARTIAL | Four hardened suites; performance measured (small); traceability written; no manual accessibility or user testing; 11 specs skipped (above). |
| G. Release readiness and closure | NOT DONE | Needs the commit, the owner's risk decision, and the product owner's closure decision. |

## 4. Limitations and residual risks (none removed)

See `AP_4_RESIDUAL_RISK_ACCEPTANCE.md` (R-01 to R-12) for the owner's register. In short: same-host backups; AES-CBC with HMAC (not AEAD, not reviewed); no notification delivery; 8 development-dependency findings; CSP `unsafe-inline`; no independent security review; no manual accessibility or usability testing; no live Entra; no remote CI; no hosted deployment; no live AI; no off-machine disaster recovery. Also: secrets from an env file; per-tenant application verification endpoints not run on restored data; no backup schedule, retention or point-in-time recovery; `apk upgrade` makes image builds non-reproducible; the monitor uses `localhost`, which adds about 2 s per connection on this host (an artefact, not application latency).

## 5. External validation dependencies (all unstarted)

Funded hosted environment, public DNS/TLS, managed secrets or KMS, off-host scheduled backups and a restore drill, external uptime monitoring and a notification channel, a green remote CI run of a committed release, an independent security review, a live identity provider (Entra), live AI with approved spend, SMTP, manual accessibility and usability sessions, and the product owner's written decisions.
