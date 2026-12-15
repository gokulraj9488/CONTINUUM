# AP-4 execution plan: Production Readiness and Complete Product Validation

**Revision 2 (2026-12-07): infrastructure budget is ₹0.** Replaces revision 1 (which assumed AWS). Local workstreams are in progress as authorised; see §9 for the running record.

AP-3 is accepted as locally complete; its two open external items (live Entra validation, remote CI) are carried into AP-4 as gated work and are not re-opened as AP-3 changes. The AP-3 implementation and checkpoints cb67652 and a5bdbdb are not to be modified or weakened.

## 1. Constraints (binding)

1. **Infrastructure budget ₹0** unless the product owner explicitly approves spending later, in writing, for a named item. No AWS resources, no paid services, no billable infrastructure, no external API costs (no live AI provider calls, no paid scanners, no paid SMTP/KMS/monitoring).
2. Free and local only: local PostgreSQL 16, the existing Spring Boot and Next.js applications, Docker Compose only where needed, GitHub Actions within its free allowance, local encrypted backups with tested restoration, lightweight self-hosted monitoring.
3. Preserve the architecture and all AP-3 work. No weakening of security or test requirements because the infrastructure is free; where a free substitute is weaker than the production control, the gap is stated and the item stays open.
4. No push, no commit and no external registration without recorded authorisation for that action. Synthetic data only.
5. Status labels: IMPLEMENTED AND VERIFIED / IMPLEMENTED BUT NOT VERIFIED / VERIFIED AGAINST STUB / PENDING EXTERNAL ACCESS / NOT IMPLEMENTED. Local results are never reported as CI, hosted or production results.

## 2. Two readiness levels (the distinction this plan enforces)

| Level | Meaning | Reachable at ₹0? |
|---|---|---|
| **L1 Local production-like validated** | The released images run as a production-shaped stack on one machine (separate DB roles, forced RLS, TLS-terminating proxy or documented loopback, secrets from files not env defaults, resource limits, non-root, encrypted backups with a timed restore, monitoring and alert tests, benchmark, full regression, hardening checks). | **Yes** |
| **L2 Hosted production deployment** | The same stack on managed or rented infrastructure reachable by users, with real TLS and DNS, off-machine backups, managed secrets/KMS, external uptime monitoring, independent security review, real SMTP/SSO. | **No, not without spend or external access.** PENDING until approved. |

AP-4 at ₹0 can complete **L1** and can prepare L2 (runbooks, scripts, a costed plan) but must never describe L1 results as hosted production. The AP-4 completion decision states which level was reached.

## 2a. Starting state (inspected 2026-12-07)

- Branch `phase-1-foundation`, HEAD a5bdbdb; 47 uncommitted paths (AP-3 gap closure) existing only in the working tree; nothing pushed; 9 commits ahead of `origin/main`.
- Local evidence: backend 334 unit + 395 IT, Spotless, SpotBugs 0; console tsc/ESLint, Vitest 24, build; Playwright 01-09, 21-23 pass; suite 20 not run in this pass.
- Not verified: any GitHub Actions run (no `gh`/token), live Entra, live AI, any hosted product.
- Inherited open items: P5-AC-01 (CI read), P5-AC-02 (live-model evaluation), P5-AC-08 (human rating), conditional P2-AC-05, flaky `WebhookIngestionIT` rate-limit test, no product backups or restore, no alerting, no KMS, no SMTP, no independent review, CSP `unsafe-inline`, no container memory limits.

## 3. Decisions and access, revised

| # | Item | Status at ₹0 |
|---|---|---|
| D1 | Preserve the working tree by a **local** commit on a new branch (no push) | Still needs your authorisation; not done |
| D2 | Push a feature branch so GitHub Actions (free allowance) can run | Needs authorisation; free |
| D3 | Read access to Actions (`gh` login or token) | Needs you; free |
| D4/D5 | Hosting target and AWS account | **Withdrawn.** Replaced by the local production-like stack (L1). L2 stays PENDING; no plan item spends money |
| D6 | Entra test tenant | PENDING EXTERNAL ACCESS (a free developer tenant would cost nothing but needs you to create it) |
| D7 | Design partner and real export samples | PENDING EXTERNAL ACCESS |
| D8 | Independent security reviewer | PENDING EXTERNAL ACCESS. Substitute: structured self-review plus free tooling, **labelled self-review, not independent** |
| D9 | Live AI | Stub-only. No provider calls; P5-AC-02 stays PENDING |
| D10 | Usability participants | PENDING EXTERNAL ACCESS; a protocol and instrumented scripts are prepared |
| D11 | SMTP, SSO registration, KMS | PENDING EXTERNAL ACCESS. Local substitutes: capture-mode mail, local OIDC test provider (already tested), file-based sealed key with documented KMS migration |

## 4. Workstreams (cost-constrained)

### A. Release baseline and hygiene (local; in progress)
- A1 Preserve state (D1, awaiting authorisation). A2 Re-run the full baseline on the release candidate including suite 20 from the built images; record exact counts.
- A3 Fix the flaky `WebhookIngestionIT` rate-limit test at its root (timing coupling), not by retries.
- A4 Make Playwright specs independent of run order (spec 02 fresh-seed dependence, demo-start limiter) with per-spec isolation; keep the limiter intact.
- A5 Hygiene: no generated logs or secrets in the tree, branch strategy documented, release-candidate tag proposed.

### B. CI on GitHub free allowance (blocked on D2, D3)
- B1 Push a feature branch and read the run; fix real Linux/timing failures. B2 Observe the `stacks` job (images, Trivy, browser tests). B3 The deploy job to AWS is **not configured and not enabled**; keep `deploy.yml` unconfigured, documented as L2-only. Check the free-minute budget (private repo minutes) and keep CI within it.
- Exit: a green run of the release commit read and recorded. Until then: PENDING EXTERNAL ACCESS.

### C. Security hardening and review (local; self-review labelled as such)
- C1 Threat model refresh (AP-3 sources, explanation port, demo org-change, local production-like stack).
- C2 Free scanning in CI and locally: Trivy (already), `npm audit`, OWASP Dependency-Check (free, may need an NVD key: free but rate-limited; otherwise OSV-Scanner), secret scanning (gitleaks), SpotBugs with find-sec-bugs if compatible. Fail on fixable critical/high.
- C3 Hardening: container memory/CPU limits and read-only filesystems where feasible; CSP nonces to remove `unsafe-inline` where Next.js allows; security-header tests; cookie/session review; verified proxy header policy for per-address limits.
- C4 Secrets: file-based secrets with strict permissions, rotation procedure rehearsed, signing key sealing documented; KMS stays PENDING.
- C5 Authenticated ZAP baseline (free) against the local stack; negative-test sweep (CSRF, cross-tenant matrix already 100%, injection corpus for the AI explanation).
- C6 Independent review: PENDING EXTERNAL ACCESS. A self-review checklist is produced and explicitly not a substitute.

### D. Local production-like operations (L1) — replaces "hosting"
- D1 `docker-compose` production profile: PostgreSQL 16 with the existing role split, proxy with TLS using a locally generated CA/self-signed certificate (documented as not publicly trusted), resource limits, non-root, healthchecks, restart policy, secrets from files.
- D2 **Encrypted local backups and tested restore**: scripted `pg_dump`/base backup, encrypted with a key kept outside the backup (age/openssl AES-256, free), integrity checksum, retention; **timed restore into a clean instance**, verification (migrations at head, forced RLS present, audit hash chain verifies, signed records verify, row counts), measured RPO/RTO. Off-machine copy is not available at ₹0: recorded as a residual risk (a second local disk or removable media is the free option, documented).
- D3 **Lightweight self-hosted monitoring**: Prometheus-compatible scraping of the existing health/metrics endpoints plus Grafana or, lighter, Prometheus + Alertmanager + a log-based check; alert rules (down, error rate, latency, outbox lag, DB connections, disk, certificate expiry, backup age); **alert test** by fault injection. Notification stays local (log/desktop/webhook to localhost); no paid pagers. Check that the chosen components are free and that images are pulled only from free registries.
- D4 Migration safety: upgrade rehearsal V024→V035 with data (existing test) and previous-release→current on the production profile; rollback policy = forward-only, restore-based, rehearsed.
- D5 Performance and capacity on this machine: benchmark at stated sizes (WA-14 bound), assurance run, enrichment concurrency, console p95; state the **hardware used** and that figures are not a hosted capacity or cost claim. Cost statement for L2 is estimation only and is not an approval request.
- D6 Failure drills: DB restart, outbox backlog, provider failure (stub), key revocation, restore from backup, disk-full alert.

### E. Real sources and live AI (mostly PENDING)
- E1 Live Entra: PENDING EXTERNAL ACCESS; procedure ready (`AP_3_ENTRA_VALIDATION.md`). E2 Real HR/identity connector: PENDING; only the **export contract and data-quality handling** (duplicates, encodings, partial files, large volumes) can be built and tested locally on synthetic files. E3 Live AI: not used; the AI stays stub-only and labelled; an evaluation harness for the explanation capability can be built against the stub and a recorded fixture without calls. E4 Scheduled sync: not built unless required.

### F. Complete product validation (local) and usability
- F1 Requirements trace: every MASTER_PRODUCT_SPEC capability and acceptance criterion mapped to an automated test or recorded manual check; gaps listed.
- F2 Full regression against the L1 production-profile stack, including upgrade path, tenant isolation and API contract.
- F3 Accessibility audit (WCAG 2.1 AA) with free tools (axe via Playwright, keyboard walkthrough); fix findings.
- F4 Usability: protocol, tasks, success measures and scripts prepared; sessions with real reviewers PENDING EXTERNAL ACCESS and not waived.
- F5 Operator and reviewer documentation: install, upgrade, backup/restore, key rotation, incident response, onboarding; every referenced path checked.
- F6 Design-partner validation plan (4.7) drafted.

### G. Release readiness and closure
- G1 Re-run the quality gates (roadmap §4) on the release commit with evidence. G2 Residual-risk register. G3 AP-4 final report with status labels, exact counts and an explicit statement of the level reached (L1 / L2) and every PENDING item.

## 5. Sequencing

```
A (baseline, local) ─► D (L1 stack, backup/restore, monitoring) ─► C (hardening, free scans) ─► F (regression, a11y, docs) ─► G
B (CI) needs D2/D3 authorisation; E and independent review wait for external access and never block L1.
```

## 6. Exit criteria

**L1: Local production-like validated (achievable now, all mandatory for the "AP-4 local" completion):**
1. Release commit verified locally in full (backend, console, Playwright incl. suite 20 from images).
2. Production-profile stack runs from the built images with limits, non-root, secrets from files, TLS (local CA).
3. Encrypted backup and a **timed, verified restore** rehearsed; RPO/RTO measured; the verification list in D2 passes.
4. Monitoring and alerting with a fault-injection test per alert.
5. Free scans clean of fixable critical/high (or accepted in writing); hardening checks pass.
6. Measured performance on stated hardware; requirements trace without unexplained gaps; accessibility audit done; documentation complete.
7. Residual risks accepted in writing.

**L2: Hosted production (NOT achievable at ₹0; PENDING until funded and approved):** hosted environment with public TLS, off-site backups, managed secrets/KMS, external monitoring; green remote CI of the release commit **and** (if approved) deployment from it; independent security review with no open critical/high; live Entra and real connector validation; usability sessions with real reviewers; live AI evaluation if AI is to be offered as live.

AP-4 cannot be declared **complete** while an L2 item that the product owner has not explicitly deferred in writing is open. At ₹0 the honest outcome is "L1 complete; L2 pending".

## 7. Risks

| Risk | Effect | Mitigation |
|---|---|---|
| Uncommitted AP-3 closure lost | Rework | D1 authorisation; until then no destructive git operation |
| Local machine is the only environment | Single point of failure; off-machine backups impossible | Stated residual risk; second local medium documented |
| Free scanners rate-limited or noisy | Gaps or false confidence | Use more than one; list triage |
| Free-tier CI minutes exhausted | Cannot observe CI | Run the stacks job only on needed pushes; measure minutes |
| Self-review mistaken for independent review | Overclaim | Labelled everywhere; criterion stays open |
| Local TLS CA not publicly trusted | Not equal to real TLS | Stated; L2 item |
| Timing-based tests flaky | Unreliable gates | A3/A4 first |

## 8. What is explicitly not done and not allowed in this plan

No AWS resource, role, state bucket, DNS or domain purchase; no deployment automation enabled; no paid scanner, monitoring, mail or KMS; no live AI or Entra call; no real data. `deploy.yml` stays unconfigured.

## 9. Running record

- 2026-12-07: plan revised to ₹0. Local workstream A started; results are appended below as each item is verified.
- 2026-12-07 **A3 (flaky `WebhookIngestionIT` rate-limit test): IMPLEMENTED AND VERIFIED (single run).** Root cause: the webhook token bucket refills with the clock (600/min = 10/s) and the test used the real clock, so on a slow or busy machine 700 requests could refill as fast as they drained it. The test now pins the clock, which makes the outcome exact (600 admitted, the rest limited). No production code changed. The class passed (8 of 8) after the change; stability under CPU contention was reasoned from the cause, not re-measured under load.
- 2026-12-07 **D2 backup and restore, partial.** `ops/backup/backup.sh` and `restore.sh` (free tools only: `pg_dump`/`pg_restore` in the PostgreSQL container, `openssl`): AES-256-CBC with encrypt-then-MAC (HMAC-SHA256, separate derived keys, random IV), master key kept outside the backup directory, MAC verified before anything is decrypted or restored, restore refuses a non-empty target. **VERIFIED on a disposable PostgreSQL 16 with synthetic data** (50 000 rows, row-level security flag preserved): backup 1 s, restore under 1 s, counts equal, a flipped byte and a wrong key are both rejected with nothing restored, a non-empty target is refused, no plaintext in the file. **Not yet verified:** a restore of the real CONTINUUM schema with the application role split and the application-level checks (migrations at head, forced RLS on every tenant table, audit hash chain, record signatures), which need the production-profile stack built from current images (the local `continuum-api:ci` image predates AP-3). AES-CBC with a separate MAC was chosen because the `openssl` CLI has no authenticated mode; `age` is not installed. Off-machine copy remains a residual risk at ₹0.
- 2026-12-07 **Images rebuilt from AP-3 checkpoint 496925b: IMPLEMENTED AND VERIFIED (local).** `continuum-api:ap4-local` (400 MB) and `continuum-console:ap4-local` (1.05 GB), revision label `496925bd…`, API runs as non-root user `continuum`. Local only; nothing pushed.
- 2026-12-07 **Production-profile stack from those images: VERIFIED (local).** Product stack (`SPRING_PROFILES_ACTIVE=product`, project `continuum-ap4`, generated throwaway secrets kept outside the repo): Flyway applied 35 migrations (V035), API and console healthy. **Suite 20 (`20-product.spec.ts`) 4 of 4 passed against it** (wrong password uniform refusal, MFA enrolment and organisation creation, invitation, role change and suspension). Reviewer-demo stack from the same images (project `continuum-ap4-demo`): `09-public-demo` and `23-demo-ap3-tour` passed (09: 6 passed; 23: 8 passed after restarting the console to clear its per-address demo-start limiter, which is unchanged). This stack is the compose product/demo files as they exist; the extra hardening layer (resource limits, read-only filesystem, local-CA TLS proxy) was not yet added at that point; it was added and validated later the same programme (entries below).
- 2026-12-07 **D2 real-schema backup and restore: IMPLEMENTED AND VERIFIED (local, small dataset).** Scripts: `ops/backup/backup.sh`, `restore.sh`, `verify-db.py`, `rehearse-restore.sh`. Backups now keep owners and privileges (the role split is part of what is restored), so a restore needs the cluster roles from `ops/db/00-roles.sql` first; the rehearsal does that in a brand-new PostgreSQL 16.4 container.
  - Source demo database (9 tenants): 3 843 audit records, 237 signatures, 11 decision records, 19 assurance runs, 27 investigations, 270 memory entities. Backup 2.5 MB in 1 s; restore 8 s (wall 9.4 s). Product database (identity data, MFA, organisations): backup 0.6 MB, restore 8.7 s.
  - `verify-db.py` checks from stored rows only, independent of the application: migrations at V035 with none failed; forced RLS plus a policy on all 101 tenant tables; the identity schema isolated by privilege (application role has no access, no bypass, owns no tables), which is how the product protects it, not by RLS; the audit hash chain of every tenant recomputed (AuditHasher V1) with sequence continuity and previous-hash links, 0 violations; all 237 ES256 signatures verified with the stored public key via `openssl`; and a content fingerprint of 17 tables (count and md5 of every row's text, order-independent). Source and restored fingerprints are identical for both databases.
  - Application check: the API image booted against the restored database with Flyway validation passing, readiness UP (this includes the application's own database security verifier), and the audit chains continued without violation after the application wrote to it.
  - **Negative tests (all detected, exit 1):** modified audit row (hash and next link), deleted audit row (link), flipped signature byte, forced RLS switched off on a trust table. Backup-level negatives (flipped ciphertext byte, wrong key, non-empty target) were shown earlier and still hold.
  - **Not claimed:** this proves the mechanism and its detection, not scale. The dataset is small (a few thousand audit rows), so RTO 9 s is not a capacity statement; backup and restore ran on the same machine and Docker host as the source; per-tenant verification through the application's own `/trust/verify` and audit-verification endpoints was not run on the restored data (the independent offline equivalents were); the master key was a rehearsal key; no off-machine copy (residual risk at ₹0); AES-CBC plus HMAC rather than an authenticated cipher because the available `openssl` CLI has no AEAD file mode.
- **Hardening overlay and monitoring (2026-12-08).** Overlay `ops/hardened/` applied to the product and demo stacks (read-only root, cap_drop ALL, no-new-privileges, non-root, limits, enumerated tmpfs, local-CA TLS via Caddy, only the proxy publishes a port on 127.0.0.1). Against it: product suite 20 4/4 (fresh DB), demo suite 09 6/6, demo suite 23 8/8, product and demo backup/restore rehearsals passed with equal fingerprints. Findings fixed: a console redirect built from `request.url` leaked the internal origin behind the proxy (now relative `Location`, 27 Vitest tests); two test hydration races; a `WebhookIngestionIT` clock dependency. Monitoring: `ops/monitoring/`, 11 of 11 fault cases pass across two runs (cert-expiry and disk-low are threshold-lowered; integrity and memory-high alerts not exercised; no notification channel). Host constraint: 7.4 GB RAM, so only one stack at a time. Details in `AP_4_HARDENED_STACK.md`. **This is L1 local validation only; L2 hosted production, live Entra, remote CI, external review and live AI remain PENDING.** Nothing committed or pushed.
- **2026-12-08 monitoring gaps, scans, accessibility, isolation (L1, local).** Monitor: alert state persisted across restarts; integrity-failure (tampered scratch copy, verifier-backed) and memory-high added; cert-expiry, disk-low and memory-high now also shown resolving (second monitor at the normal threshold on the same state). **Fault suite 13 of 13 in one uninterrupted run** (baseline, 9 real faults, 3 threshold-lowered); five rule families still untested (HttpsSlow, DatabaseConnectionsHigh, ApiErrorRate, ContainerUnhealthy, ContainerOOMKilled). Scans: Trivy found 1 critical and 32 high in the console image (npm bundled in the base) and 9 high OS packages in the API image; fixed in both Dockerfiles; final images `ap4-hard3` 0 HIGH or CRITICAL; Trivy filesystem secrets and misconfiguration 0; `npm audit` production 0, all 8 (development tooling, open). Accessibility: new axe-core spec found serious contrast failures on every workspace screen; fixed; 0 violations on 18 pages (automated only). Isolation: `ops/hardened/run-e2e.sh` (throwaway project and volume per run); suites on fresh isolated projects: 20 4/4, 09 6/6, 23 8/8, 24 2/2. Backend `mvn verify`: 334 unit, 396 IT, 0 failures, SpotBugs 0. Defects found in my own work and fixed: monitor restart detection, Windows disk check, outbox fixture, spec 09 tour-link race. Existing volumes (`continuum-ap4*`, `continuum-hd`, `continuum-hp`, `continuum-hp2`) preserved. Documents updated: `PRODUCTION_READINESS.md`, `CHANGELOG.md`, `BACKUP_AND_RESTORE.md` (new), `AP_4_HARDENED_STACK.md`, `AP_4_READINESS_MATRIX.md` (new). **L1 reached for the items in the matrix; L2 and every external item remain PENDING; nothing committed or pushed.**
- **2026-12-08 final local validation (L1).** Test-count difference resolved (395 IT is correct; 396 was a stale 2026-12-03 `ConsoleEnvironmentIT` report in the scratch build directory; no test added). All 16 monitoring rule families now fired and resolved: **18 of 18 in one uninterrupted run** (12 real faults, 5 lowered thresholds, baseline); OOM detection moved to the Docker event log. Performance measured (`AP_4_PERFORMANCE_MEASUREMENTS.md`; found that `localhost` costs about 2 s per connection on this host). Requirements traceability written (`AP_4_REQUIREMENTS_TRACEABILITY.md`). Residual-risk register prepared with blank owner fields (`AP_4_RESIDUAL_RISK_ACCEPTANCE.md`); **nothing accepted**. Final regression: clean `mvn verify` 334 unit + 395 IT, 0 failures, SpotBugs 0, Spotless clean; console tsc/ESLint/Vitest 27 clean; isolated hardened Playwright 20 (4/4), 09 (6/6), 23 (8/8), 24 (2/2); backup rehearsals passed (demo, product); Trivy 0 HIGH/CRITICAL on both images; fs scan 0; `npm audit` prod 0, all 8. **Skipped:** Playwright 01 to 08, 21, 22, screens (need the non-Docker console environment). Exit criteria status is in `AP_4_READINESS_MATRIX.md`: L1 detection, stack, backup and scans done; criterion 7 (owner's written risk decision) and the release commit are open, so **AP-4 is not declared complete**; L2 and all external items remain PENDING.
