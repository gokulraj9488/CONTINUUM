# AP-4 final local validation report (2026-12-08)

## 1. Levels

- **L1: local production-like validation.** The product, run from its built images on one developer machine with production-style hardening, tested backup and restore, monitoring with fault injection, free scans and automated accessibility checks, with synthetic data, at ₹0.
- **L2: hosted production validation.** A funded hosted environment with public TLS, off-site backups, managed secrets, external monitoring, remote CI, independent review, live identity and AI. **Not started, not reachable at ₹0.**

Everything in this report is L1. **L1 is not L2.** Nothing here is external validation, and the product is not declared production-ready.

## 2. Decision

**L1 completion: substantially achieved; AP-4 is not declared complete.**

Done at L1: hardened stack, tested backup/restore with an independent verifier, monitoring (all 16 rule families fired and resolved), free scans with fixes, automated accessibility with fixes, isolated test runs, a measured (small) performance baseline, a requirements traceability matrix, a residual-risk register.

Open mandatory L1 items:
1. **Criterion 7: the product owner's written decision on residual risks.** The register is prepared with blank fields (`AP_4_RESIDUAL_RISK_ACCEPTANCE.md`). Nothing was accepted on the owner's behalf.
2. **The release tree is uncommitted** (49 changed or untracked paths on `ap-3-complete-checkpoint`; no commit authorised), so there is no release commit to verify or to run through CI.
3. Partial items: eleven Playwright specs not rerun (below); no manual accessibility or usability testing; no RPO; performance not load-tested.

## 3. Exact test evidence

| Area | Result |
|---|---|
| Backend `mvn -B verify`, target deleted first | **334 unit, 395 integration, 0 failures, 0 skipped.** Spotless: 449 files clean. SpotBugs: 0 bugs. BUILD SUCCESS |
| Test-count difference (AP-3 395, earlier AP-4 sum 396) | Stale report: the scratch build directory kept `ConsoleEnvironmentIT.txt` (1 test) from a manual run on 2026-12-03. That class is tagged `console`, excluded from the default build, run only by `ops/console/start-console-env.ps1`. Maven's `failsafe-summary.xml` and the clean build say 395. **No test was added or removed in AP-4**; the only `src/test` change is 4 lines in `WebhookIngestionIT` (pinned clock). Expected; not a new test |
| Console | `tsc --noEmit` 0; ESLint 0 problems; Vitest 27 of 27 (6 files); `next build` inside the image build |
| Playwright, isolated hardened projects, images `ap4-hard3` | 20-product 4/4 (fresh DB); 09-public-demo 6/6; 23-demo-ap3-tour 8/8; 24-accessibility 2/2 |
| Playwright skipped | 01 to 08, 21, 22, `screens.spec.ts`: they need the non-Docker console environment (Maven-started backend, `personas.json`), which is not part of the hardened stack. Last recorded run: AP-3. **Not rerun in AP-4.** |
| Backup and restore | Demo DB: backup 16.4 MB, restore 13.5 s, 17 tables compared (15 populated), 0 different. Product DB: 0.6 MB, restore 8.9 s, 17 compared (5 populated), 0 different. Both `REHEARSAL PASSED`; the independent verifier (migrations, forced RLS, audit chain, signatures) passed on source and restored copy. Earlier tamper tests (modified and deleted audit row, flipped signature byte, forced RLS off) each detected |
| Database trust verification | `ops/backup/verify-db.py` run as part of each rehearsal (source and restore); also driven by the `IntegrityCheckFailed` monitoring case (detects a tampered copy, resolves after repair) |
| Monitoring | **18 of 18** in one uninterrupted run (baseline, 12 real faults, 5 lowered thresholds) |
| Security scans | Trivy 0.57: `continuum-api:ap4-hard3` 0 HIGH/CRITICAL; `continuum-console:ap4-hard3` 0 HIGH/CRITICAL. Trivy filesystem (secrets, misconfiguration, all severities): 0. `git grep` secret patterns: 0. Tracked `.env`/key/persona files: 0. `npm audit --omit=dev`: 0. `npm audit` all: **8 (1 critical, 7 moderate), development tooling only, not in any image** |
| Accessibility (axe-core, WCAG 2.0/2.1 A and AA) | 0 violations of any impact on 3 public pages and 15 workspace screens, after fixing serious contrast failures that were present on every workspace screen. Automated only |

## 4. Monitoring coverage (16 rule families, final run)

| Family | How proven | Result |
|---|---|---|
| ContainerDown (api, console) | real: stop | fired, resolved |
| ContainerRestarted | real: kill then start | fired, resolved |
| ContainerUnhealthy | real: pause until health fails | fired, resolved |
| ContainerOOMKilled | real: memory limit lowered to 24 MiB (kernel kill), then restored | fired, resolved |
| HttpsDown | real: stop proxy | fired, resolved |
| HttpsSlow | **threshold lowered** | fired, resolved |
| CertExpiringSoon | **threshold lowered** | fired, resolved |
| DatabaseUnreachable | real: stop PostgreSQL | fired, resolved |
| DatabaseConnectionsHigh | **threshold lowered** | fired, resolved |
| OutboxBacklog | real: synthetic stuck message | fired, resolved |
| ApiErrorRate | real: database down, requests sent | fired, resolved |
| TmpfsFull | real: 115 MB into `/tmp` | fired, resolved |
| MemoryHigh | **threshold lowered** | fired, resolved |
| DiskLow | **threshold lowered** | fired, resolved |
| BackupStale | real: 3-day-old backup | fired, resolved |
| IntegrityCheckFailed | real: tampered scratch copy | fired, resolved |

Untested cases are not claimed as tested. The five threshold-lowered families prove the rule logic and the alert state machine, not that the real condition would trigger them. **No alert is delivered to anyone.**

## 5. Performance (measurements, not capacity)

One machine (Ryzen 5 4600H, 7.4 GB, Docker VM 3.58 GB), hardened stack, 100 requests per endpoint at concurrency 1, 4, 8, read-only GETs, 900 requests, error rate 0. Health: p50 9 to 75 ms, up to 126 req/s. Authenticated list endpoints: p50 20 to 96 ms, p95 40 to 188 ms, 36 to 105 req/s. Database connections 10 to 15 of 100; no restarts or OOM. Full table, environment and caveats: `AP_4_PERFORMANCE_MEASUREMENTS.md`. A first run was discarded because resolving `localhost` costs about 2 s per connection on this host. **Not a capacity claim; no write, ingestion, soak or scale test; NFR-04 to NFR-08 are not re-established.**

## 6. Requirements traceability

`AP_4_REQUIREMENTS_TRACEABILITY.md`: 145 rows. IMPLEMENTED AND VERIFIED 84, IMPLEMENTED BUT NOT VERIFIED 5, VERIFIED AGAINST STUB 16, PARTIAL 16, NOT IMPLEMENTED 6, NON-GOAL 9, PENDING EXTERNAL ACCESS 9. Drafted by a subagent from the repository; test and spec file names were mechanically checked to exist (one cited name, `RoutingTest`, is recorded in the document itself as nonexistent). The statuses have not been independently reviewed. Availability (NFR-07) is not established.

## 7. Backup and restoration status

Encrypted (AES-256-CBC + HMAC-SHA256, encrypt-then-MAC), restore verified and fingerprint-compared, tampering detected. **Same-host, local key, no schedule or retention, no point-in-time recovery, no off-machine copy, no RPO.** Details: `BACKUP_AND_RESTORE.md`.

## 8. Outstanding risks

R-01 to R-12 in `AP_4_RESIDUAL_RISK_ACCEPTANCE.md`: same-host backups; AES-CBC plus HMAC; no notification delivery; eight development-dependency findings; CSP `unsafe-inline`; no independent security review; no manual accessibility or usability testing; no live Entra; no remote CI; no hosted deployment; no live AI; no off-machine disaster recovery. **None is accepted.**

## 9. External validation dependencies

Funded hosted environment (public DNS and TLS, managed secrets/KMS, off-host backups, external monitoring, notification channel), a green remote CI run of a committed release, independent security review, live Entra tenant, live AI provider and spend approval, SMTP, manual accessibility and usability sessions, and the product owner's written decisions. None has been started.

## 10. Repository and environment state

- Branch `ap-3-complete-checkpoint`, HEAD `496925b` (AP-3 checkpoint, preserved). Tags `ap2-checkpoint`, `ap3-m1..m4-checkpoint`, `connector-contract-v1`, `phase3-complete`, `phase4-complete` and the other branches are intact. No commit, push, reset, clean or history change was made in AP-4.
- 49 paths are modified or untracked (all AP-4 work, uncommitted).
- Docker volumes preserved: `continuum-9m-original-backup`, `continuum-ap4_pgdata`, `continuum-ap4-demo_pgdata`, `continuum-hd_pgdata`, `continuum-hp_pgdata`, `continuum-hp2_pgdata`. Throwaway `cv-e2e-*` projects removed only their own volumes; none remain. All stacks are stopped.
- Scratch artefacts (build mirror, generated secrets, Trivy cache) are outside the repository; no secret was committed or written to a document.
- `ops/perf/bench.py` writes no password into its output.
