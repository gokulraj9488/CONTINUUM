# CONTINUUM full product: deployment readiness report

Date: 2026-12-15, updated 2026-12-16 (section 16). Written for the product owner. Covers the **full product** (console on 8446), not the presenter demo.

**Verdict: the product passes everything that could be run locally, after three defects found by this validation were
fixed in source. It is not shown to be production ready.** Sections 1 to 14 are the original run; **section 16 holds the latest results on the committed HEAD `97473c9`**. Nothing has been pushed or deployed. The fixes are
not yet in the running product.

## 1. Totals

Final results only. Earlier failed runs are in section 4.

| Group | Executed | Passed | Failed | Skipped |
|---|---|---|---|---|
| Backend unit and architecture (`mvn clean verify`, HEAD `97473c9`) | 361 | 361 | 0 | 0 |
| Backend integration, real PostgreSQL 16.4 in Testcontainers (HEAD `97473c9`) | 444 | 444 | 0 | 0 |
| Frontend unit and component (HEAD `97473c9`) | 71 | 71 | 0 | 0 |
| Browser, real backend and real database (10 suites) - earlier run, **not rerun on HEAD** | 64 | 64 | 0 | 0 |
| Browser, authenticated product, isolated stack from `final5` images - earlier run, **superseded by section 16.2** | 7 | 7 | 0 | 0 |
| **Tests (sum of the rows above; the two browser rows are not from HEAD)** | **947** | **947** | **0** | **0** |

Also run, all clean: TypeScript, ESLint, Spotless format check, SpotBugs (0 bugs), backend package build, console
production build, two container images built, migrations applied to a fresh database (42 rows, all successful,
latest V041 in the original run; V042 is applied by the integration tests on HEAD), Trivy image scan, secret scan, `npm audit`. The image scans were run on the earlier images and are **not yet rerun on the HEAD images** (section 16.3).

## 2. Results by category (your list of 18)

| # | Category | Kind | Result |
|---|---|---|---|
| 1 | Backend unit | unit | 356 pass |
| 2 | Backend integration | integration | 438 pass |
| 3 | Architecture and domain rules | unit | `ArchitectureTest` pass |
| 4 | Frontend unit and component | unit | 68 pass |
| 5 | TypeScript | static | pass |
| 6 | Lint and format | static | ESLint, Spotless, SpotBugs pass |
| 7 | API contract and authentication | integration, browser | `OpenApiContractIT`, `IdentityIT`, `PipelineSecurityIT`, product browser test: pass |
| 8 | Database migration | integration, container | `MigrationUpgradeIT`, `MigrationAndPrivilegeIT` pass; fresh database reached V041 three times |
| 9 | Evidence hashing, encryption, tenant isolation | integration, browser | payload cipher, raw-payload isolation, evidence content, tenant keys, `TenantIsolationIT`, `TenantIsolationApiIT`, browser suite 03: pass |
| 10 | Assurance evaluation, verdicts, signed decisions, replay | integration, browser | `ReplayIT`, signature-criteria evidence, browser suites 04, 21, 22: pass |
| 11 | Bitemporal memory, provenance, staleness, reassessment | integration, browser | `BitemporalQueryIT`, `StalenessIT`, `AccessRecertificationIT`, browser 08, 22: pass |
| 12 | Investigation lifecycle and automatic reopening | integration, browser | `InvestigationControlsIT`, browser 04 (reopen by rule), 05 (reopen at expiry): pass |
| 13 | Connector and scheduled Entra sync | integration | Connector, scheduled connector polling and Entra source tests pass, **against a fake Entra**. **Scheduled Entra sync (AP3-R5c) is not built**, so it could not be tested. |
| 14 | RBAC and separation of duties | integration, browser | `InvestigationControlsIT`, browser 05, 06, 20 (custom role, suspension): pass |
| 15 | Security headers, CSP, cookies, MFA, sessions | unit, browser | proxy policy and session unit tests; product browser test covers MFA enrolment, sign-in, suspension at once. **No separate header or CSP scan was run.** |
| 16 | Dependency and container scans | scan | section 5 |
| 17 | Production builds | build | console build, backend package, both images: pass |
| 18 | Browser and end-to-end | browser | 71 pass; demo-mode suites not run (section 7) |

What each kind means here. Unit and integration tests use no mocks of the database; integration tests use a real
PostgreSQL. The AI model is a deterministic stub in every test. The identity provider in the signature scenario is a
simulated source. Browser suites 01 to 08, 21 and 22 sign in with demonstration bearer tokens, not the product login;
the product login, MFA and organisation lifecycle are covered by suite 20 only (7 tests). **No external service was
contacted by any test.**

## 3. Login failure (Phase 1)

Not an application defect in the credentials, session or database. The proxy could not look up the console container
(`lookup console: i/o timeout`) and answered 502 after 15 seconds; the API never saw the request. A later test sign-in
took 15.6 seconds, 13.1 of them inside the API, normally well under one second. The cause is this computer running out
of memory: about 3 GB of the Docker machine was paged to a hard disk, and the containers' CPU limits make stalls longer.
It recurred at 15:06 and 15:44 UTC while heavy tests ran. Containers never restarted, ran out of memory, or lost data.

Proposed fix: free memory, move the page file to the SSD (needs your approval, administrator rights and a restart),
and consider raising the proxy's 0.25 CPU limit. On a hosted machine with enough memory this should not occur.
The application part: the running images show the browser's raw "Failed to fetch"; the current source shows a clear
message. Details: BUG-08 in `docs/MANUAL_ACCEPTANCE_BUG_REGISTER.md`.

## 4. Defects and failures (Phase 3)

Full text in `docs/MANUAL_ACCEPTANCE_BUG_REGISTER.md`.

| Class | Defects |
|---|---|
| Blocker | none |
| Critical | none |
| Major, fixed in source | **BUG-03** a slow organisation creation reported as "API cannot be reached"; **BUG-09** a sign-in form submitted before the page is ready is cleared silently; **BUG-10** the console closed idle connections after 5 seconds while the proxy reuses them for 2 minutes, so a request after a pause can fail with 502; **BUG-11** the dashboard showed 0 and "No approvals are waiting" when its data could not be loaded |
| Minor, open | BUG-01 `/demo` shows a demo introduction; BUG-02 session API answers 400 instead of 401; BUG-05 the import card says content is not kept, but it is |
| Environmental | BUG-07 stalls of up to 100 seconds; BUG-08 the login failure; BUG-04 (20-second creation delay) probably, not proven |
| Owner decision | BUG-06 invited people are never required to use an authenticator |

Each fix was verified: BUG-03, BUG-09, BUG-10 by the final product browser test on rebuilt images (7 of 7) and a
30-second idle-connection check; BUG-11 by a new browser test (suite 02, 8 of 8). Every fix has a regression test.
BUG-03 proof is a browser test that imitates a lost answer; the original 20-second delay was not repeated.

Two tests were corrected, not weakened (register, "Test corrections"): suite 04 expected a verified closure to stay
closed, which contradicts your FR-I-10 decision, and now checks the reopening in more detail; suite 05 had waits that
ran longer than a 55-second expiry on this slow machine, and the expiry now scales with the waits.

Failures seen on the way, none counted as a pass: several earlier browser runs failed on timeouts, a closed
connection, a 502 and the defects above. They were diagnosed from logs and repeated after the fix, not retried until
green.

## 5. Security scan results

| Check | Result |
|---|---|
| Trivy, console image (`val4`) | 0 vulnerabilities, operating system and Node packages |
| Trivy, API image | operating system 0; **1 medium**: OpenTelemetry Java library 1.62.0, CVE-2026-118259, quadratic CPU use parsing a trace header; fixed in 1.67.0; not applied |
| Trivy secret scan of the source tree | only 10 test sign-in tokens in `console-session/personas.json`, which Git ignores (0 tracked files); no other secret |
| `npm audit`, production dependencies | 0 |
| `npm audit`, all | 8 in the ESLint toolchain: 1 critical (`cross-spawn`, Windows command injection), 7 moderate. **Not in the runtime image** (checked); fix available with `npm audit fix`; not applied, it changes the lock file |
| SpotBugs | 0 bugs |
| Tracked files | no `.env`, key, `personas.json` or certificate tracked |

Not done: dynamic scan of the running application, penetration test, separate security-header or CSP scan,
Maven dependency scan beyond what Trivy reads from the API image, independent security review.

## 6. Build and migration results

| Item | Result |
|---|---|
| Backend `mvn clean verify` | BUILD SUCCESS, 1605 seconds; lowest free memory during it 207 MB |
| API image `continuum-api:val1` / `val4` | e94649b61b4c, 434 MB |
| Console image `continuum-console:val4` | 03a39460cffe, 1.06 GB |
| Migrations on three fresh databases | 42 rows, all successful, latest V041 |
| Upgrade path | `MigrationUpgradeIT` pass |
| Running product after a hard power-off | PostgreSQL recovered by itself (3 buffers redone, ready in 8 seconds); migration history, one organisation and one owner membership intact |

The running product (images `final5`) does **not** contain BUG-03, 09, 10 or 11 fixes. Getting them in means
rebuilding and restarting the product containers, which I have not done because it interrupts what you are testing.

## 7. Known limitations and unverified external integrations

Not run, and why:

- Browser suites 09, 23, 24 (accessibility), 25, 26: they need the presenter demo stack and its keys; running them would
  not validate the product and risks the demo's signing key. The product's own screens have **no automated
  accessibility scan** run in this validation.
- Backend tests tagged benchmark, usability, evaluation: excluded by default; not run.
- Live Microsoft Entra, live AI provider, remote CI on GitHub, independent review, hosted production: **pending**.
  The workflow has never run on GitHub for these changes.
- Scheduled Entra synchronization (AP3-R5c): not built. Write-back (FR-X-04): excluded by decision.
- NFR-07 availability and NFR-13 data pinning need a real host.
- E-mail is disabled by default: invitation links are shown to the inviter, and password reset needs a mail server.
- BUG-06 (no mandatory authenticator for invited people) needs your decision.

## 8. Resource requirements of the full product

| Part | Measured peak | Local limit |
|---|---|---|
| API (Java 21, Spring Boot) | 332 MiB | 1280 MB, 1.5 CPU |
| Console (Next.js) | 80 MiB | 768 MB, 1.0 CPU |
| PostgreSQL | 104 MiB | 768 MB, 1.0 CPU |
| Proxy (Caddy) | 16 MiB | 128 MB, 0.25 CPU |
| Total working set | about 530 MiB | about 2.9 GB limits |

Building the images needs roughly 1 GB more for a few minutes; the full backend test run needs Docker and about 1.5 GB.
This computer (7.5 GB, 3.5 GB for Docker, page file on a hard disk) runs the product but stalls when a build, tests and
the product run together.

## 9. Can the chosen host (Render Free) run the full product?

**Not shown to, and the evidence points to "barely, and not dependably".** The full product was never run at Render
Free limits. The presenter demo was, at 512 MB and 0.1 CPU per service: API first start 286 seconds, restart 181
seconds, one dashboard plus one read 39 seconds. The product adds password hashing (Argon2id), the identity tables and
more screens, so it will be slower.

- Memory fits on paper: the API peaked at 332 MiB, but a 512 MB limit leaves little room for the JVM.
- 0.1 CPU is the problem: slow start, slow sign-in, and a long wait after each 15-minute sleep.
- The free database is 1 GB, **expires after 30 days, and has no backups**. For real customer data that is
  unacceptable; for a short showcase it is tolerable.
- `ops/render/render.yaml` deploys the presenter demo. **It must not be used.** There is no product blueprint yet.
- The free tier needs separate API, console and database services, and the database roles script
  (`ops/render/init-db-roles.sh`), which is untested for the product.
- A zero-cost rehearsal is possible first: run the product locally with 512 MB and 0.1 CPU limits and measure start,
  sign-in and the first organisation. I recommend that before any decision.

## 10. Environment variables and secrets (names only)

Database: `POSTGRES_PASSWORD`, `CONTINUUM_DB_OWNER_PASSWORD`, `CONTINUUM_DB_APP_PASSWORD`,
`CONTINUUM_DB_WORKER_PASSWORD`, `CONTINUUM_DB_PROVISIONER_PASSWORD`, `CONTINUUM_DB_PAYLOAD_PASSWORD`,
`CONTINUUM_DB_IDENTITY_PASSWORD`.
Keys: `CONTINUUM_PAYLOAD_KEY`, `CONTINUUM_IDENTITY_MFA_KEY`, `CONTINUUM_ASSURANCE_EVIDENCE_KEY`,
`CONTINUUM_AI_CREDENTIAL_KEY`, `CONTINUUM_TRUST_SIGNING_KEY`, `CONTINUUM_IDENTITY_TOKEN_KEY`,
`CONTINUUM_IDENTITY_CONSOLE_KEY` and `CONTINUUM_IDENTITY_CONSOLE_KEY_B64`.
Console and administrator: `CONSOLE_SESSION_SECRET`, `PRODUCT_ADMIN_EMAIL`, `PRODUCT_ADMIN_PASSWORD` and
`PRODUCT_ADMIN_PASSWORD_B64`.
Settings: `CONTINUUM_PUBLIC_BASE_URL`, `CONTINUUM_VERSION`, `SPRING_PROFILES_ACTIVE=product`, `CONSOLE_PRODUCT=on`,
`CONSOLE_API_BASE_URL`. Optional: `CONTINUUM_MAIL_*`, Entra client settings, an AI provider.
All secrets are generated per environment by `ops/product/generate-product-keys.sh`. Losing the payload,
evidence or signing keys makes stored data or signatures unreadable or unverifiable: they must be backed up separately
from the database.

## 11. Persistence, backup and recovery

- Local: Docker volume `continuum-acceptance_pgdata`; it survived a hard power-off. Backup and restore scripts exist
  (`ops/backup/backup.sh`, `restore.sh`, `rehearse-restore.sh`); no backup was taken or restored in this validation.
- The proxy keeps its local certificate authority in memory, so every restart creates a new one and browsers must trust
  it again. A hosted deployment uses a real certificate instead.
- Render Free: no backups, 30-day database expiry. Any backup would be a manual `pg_dump` kept off the platform.
- The audit chain of the running product is empty (no audit records have been written to it so far).

## 12. Git state

- Branch `ap-3-complete-checkpoint`, HEAD `496925bd7bba182c2ff230892cb84ae820ebe223`; 10 commits ahead of `main`.
- Working tree: **155 modified, 113 untracked, 0 staged**. All of this session's work, including the fixes, is
  **uncommitted**. Nothing is tracked that holds a secret.
- Preserved and untouched: branches `main`, `phase-1-foundation`, `phase3-completion`, `phase4-investigations`,
  `phase5-ai-intelligence`, `product-evolution`; tags `ap2-checkpoint`, `ap3-m1` to `m4-checkpoint`,
  `connector-contract-v1`, `phase3-complete`, `phase4-complete`; all protected volumes, including
  `continuum-9m-original-backup`.
- Remote: `origin` is GitHub. **CI runs on every push. A push to `main` runs `deploy.yml`, which deploys the old
  reviewer demo to AWS EC2**, against your zero-cost, no-AWS rule. Never push `main`; push this branch only after you
  review, and the branch workflow will not deploy.

## 13. Disclosures

- One diagnostic sign-in with a non-existent address was made on the running product; it may appear as a failed attempt.
- Docker stopped when the computer restarted at 21:29. I restarted Docker Desktop; the product came back by itself.
  Nothing else was started, stopped or removed except my own throwaway test stacks (`cv-val-*`, volumes kept).
- Test stacks left behind: containers `cv-val-product*` and volumes `cv-val-product_pgdata`, `cv-val-product2_pgdata`,
  `cv-val-product3_pgdata`, `cv-val-trivy`, one exited Testcontainers database. All are mine and can be removed on your word.
- Browser suites 01, 03, 07, 08, 21 and 22 ran on the console build from before the BUG-11 change; the API was the
  same. Suites 02, 04, 05, 06 and 20 ran after it.

## 14. Decisions I need from you before any push or deployment

1. Review this report and the register; say whether to **commit** (and in which pieces) to this branch.
2. Rebuild and restart the product with the fixes (interrupts your testing), or wait until you finish.
3. Hosting: confirm Render Free, or a local rehearsal first, given section 9. Name a product configuration to create.
4. BUG-06 authenticator policy; apply the OpenTelemetry update and `npm audit fix`, or accept them.
5. Page-file change (administrator rights and a restart).
6. Later: scheduled Entra sync, ADR-029 review, second reviewer for AP4-TRACE, AP4-RISK acceptance.

## 15. Addendum 2026-12-15 (evening): owner decisions applied

Written after the owner's decisions on this report. Nothing was committed, pushed, deployed, rebuilt or restarted; the
running product (images `final5`) is unchanged and does **not** contain any change below.

### 15.1 Security updates

| Item | Before | Change | Result |
|---|---|---|---|
| OpenTelemetry (CVE-2026-118259) | 1.62.0 (managed by Spring Boot 4.1.2) | `pom.xml` property `opentelemetry.version` = **1.67.0** (the fixed version; remove when Boot manages 1.67 or later). Micrometer tracing stays 1.7.2 | `mvn dependency:tree`: every `io.opentelemetry` artifact is 1.67.0. `ObservabilityIT`, `ApiSchemaNamesTest`, `OpenApiContractIT`: 6 of 6 pass. Trivy on the rebuilt jar (`rootfs`, 154 packages, 16 OpenTelemetry): **0 vulnerabilities**. **The API image was not rebuilt or scanned**: one rebuild is planned after the owner approves all source changes. The earlier image's operating-system layer scanned 0 |
| npm development advisories (8: 1 critical, 7 moderate) | `cross-spawn` 7.0.6; `typescript-eslint` family 8.72.2 with `minimatch` 10.2.6 | `console/package.json` `overrides`: `cross-spawn` ^7.1.2 (resolved 7.1.2) and `typescript-eslint` 8.76.0 (brings `minimatch` 11.0.13). `npm audit fix` was **not** used. Only the lock entries for those packages and their dependencies changed | `npm audit`: **0 vulnerabilities**. Typecheck, lint, unit tests (**71 of 71**) and the production build all pass. These packages are development tools and are not in the runtime image (checked earlier), so exposure of the product was nil; the fix keeps developer machines and CI clean |

Why the npm path is safe: `cross-spawn` 7.1.2 is a patch within the range eslint declares (^7.0.6); `typescript-eslint`
8.76.0 is the same major version, supports eslint 9 and TypeScript below 6.1 (the project uses 6.0.3), and its only new
runtime dependency is `minimatch` 11 (Node 20 or newer; the project runs Node 22).

### 15.2 Defects

See [MANUAL_ACCEPTANCE_BUG_REGISTER.md](MANUAL_ACCEPTANCE_BUG_REGISTER.md). BUG-01, BUG-02, BUG-05 fixed in source;
BUG-06 implemented per the owner's policy ([MFA_POLICY.md](MFA_POLICY.md)). Verified so far: `ArchitectureTest` 52/52,
`IdentityIT` 15/15, console unit tests 71/71, typecheck, lint and build. Not yet verified: any of it in a browser or
on rebuilt images. All four should be fixed before public deployment.

### 15.3 Scheduled Entra sync

In scope, not implemented, not deferred: [ENTRA_SCHEDULED_SYNC_PLAN.md](ENTRA_SCHEDULED_SYNC_PLAN.md). About 5 working days
plus an external directory for the final check.

### 15.4 Hosting

[HOSTING_FEASIBILITY_FULL_PRODUCT.md](HOSTING_FEASIBILITY_FULL_PRODUCT.md): a throw-away trial of the full product on
Render Free is possible but unrehearsed; a lasting installation is not possible on the free plan (database expires after
30 days, no backups, 0.1 CPU, sleeping services).

### 15.5 Exact remaining deployment blockers

| # | Blocker | Type | Needs |
|---|---|---|---|
| 1 | Source changes since `496925b` are uncommitted (268 paths) | Git | Owner approval of the commit plan, then local commits only |
| 2 | Running product lacks BUG-03, 09, 10, 11 and the fixes above | Rebuild | Owner approval to rebuild images once and restart, preserving every volume |
| 3 | Manual acceptance of the rebuilt product, including the privileged-role authenticator flow in a browser | Verification | Owner testing, then the regression browser suites |
| 4 | Scheduled Entra sync (AP3-R5c) not built | Requirement | Owner decision on tenant discovery, then about 5 days |
| 5 | No full-product hosting blueprint; no rehearsal at free-plan limits | Hosting | Owner choice among the options in the hosting assessment |
| 6 | No persistent free database; no backups on the free plan | Hosting | Cannot be solved at ₹0 on Render; owner decision |
| 7 | Remote CI never observed green; independent review not done; live Entra and live AI never exercised | External | Owner access; unchanged |
| 8 | Pushing to `main` would trigger the old AWS deployment workflow | Safety | Never push to `main`; consider disabling or guarding that workflow (owner decision) |

## 16. Addendum 2026-12-16: results on the committed HEAD

Git: branch `ap-3-complete-checkpoint`, HEAD `97473c9`, working tree clean (0 changed paths), parent `496925b` preserved, nothing
pushed. Eight local commits (`672a3fc` to `97473c9`). The running product (images `final5`) is unchanged and does **not**
contain any change from these commits.

### 16.1 Verified on HEAD

| Check | Result |
|---|---|
| Backend `mvn clean verify` (compile, spotless, unit, integration, SpotBugs, package) | **Passed.** Unit and architecture 361 of 361; integration 444 of 444; SpotBugs 0 bugs |
| Console TypeScript, ESLint, production build | **Passed** |
| Console unit tests | **71 of 71** |
| `npm audit` | **0 vulnerabilities** |
| Images built from HEAD (`continuum-api:post1`, `continuum-console:post1`) | **Built** (not scanned yet) |

One integration test (`PolicyRolloutAuditIT`) failed once in a heavily loaded full run, passed alone and passed in the next
full run. It is load-sensitive (it drains an outbox for a bounded number of polls); it is not a product defect, but it
should be made robust.

### 16.2 Browser suites: partial and inconclusive

`20-product.spec.ts` was run against an isolated stack (`cv-post`, images `post1`): **4 of 5 passed**, including the new
BUG-01/BUG-02 test (`/demo` answers 404 and does not mention a demonstration; `/api/auth/session` without a session
answers 401), the wrong-password test, the no-JavaScript form test, and the first administrator's authenticator
enrolment with organisation creation. The fifth test, "the owner invites a risk analyst", **did not complete**: the
console logged backend calls with a 20-second timeout that took about 480 seconds, so the console process was frozen
while the host had under 100 MB of free memory. **This is recorded as interrupted and environmentally inconclusive, not as
a product defect. It must be rerun.** The remaining tests in that file (custom role, privileged-role authenticator
flow, suspension) and the other browser suites were not run. The stack was stopped (not removed).

### 16.3 Not yet done

| Item | State |
|---|---|
| Rerun the invitation test and the rest of `20-product` | Pending (needs free memory) |
| Other Playwright suites (01 to 09, 21 to 26) on the HEAD images | Pending |
| Trivy and secret scan on the `post1` images | Pending |
| Rebuild and restart of the running product | Pending owner approval |

### 16.4 V042 and the policy rollout for existing tenants

Reviewed from the migration and tests; the running database was only read.

- **What V042 does** ([V042 file](../src/main/resources/db/migration/V042__scheduled_entra_sync.sql)): adds the function `platform.list_active_tenants()` (ids only, `SECURITY DEFINER`, execute granted to the application role only), the append-only schedule table with forced row-level security, the column `snapshot_source_fetch.trigger_kind` (default `MANUAL`, so existing fetch history stays valid), and three template rules (396 to 398) for the internal system actor. No cross-tenant table was added.
- **Running database, read-only** (`SELECT` only): Flyway 42 rows all successful, latest V041, no failed rows; 306 template rules, highest 395; one tenant (active) on policy version 1 with none of rules 396 to 398. So V042 has **not** been applied there, and the existing tenant has not received the new rules.
- **What happens on upgrade:** V042 only adds objects and a defaulted column, so existing data is untouched. The tenant keeps its policy version until an operator runs the policy rollout, which adds the missing template rules (three) as a new policy version and records it in the audit chain. Until then, scheduled sync cannot run for that tenant because its system actor lacks the three permissions. The scheduler is off by default, and the schedule defaults to off, so nothing changes until a tenant administrator sets a schedule.
- **Verified by tests on HEAD:** `MigrationUpgradeIT` migrates a database holding data from V024 to the latest version (including V042) with nothing lost; `PolicyRolloutIT` and `PolicyRolloutAuditIT` verify that a rollout adds missing template rules to an existing tenant without touching earlier versions and is audited; `ProvisioningIT` pins the new-tenant count at 309; `MigrationAndPrivilegeIT` checks version 042 and privileges; `ScheduledEntraSyncIT` (5) verifies scheduling for a new tenant.
- **Not verified:** the exact path "tenant created before V042, then rollout adds rules 396 to 398, then a scheduled sync succeeds" has no dedicated test (the pieces are tested separately). It was not tried on the running product, because that needs a migration of the live database, which is not allowed before approval. Recommended: one targeted integration test for that path, then run the rollout on the rebuilt product after the restart.

### 16.5 Remaining deployment blockers (supersedes 15.5)

| # | Blocker | Type | Needs |
|---|---|---|---|
| 1 | Running product lacks all fixes and V042 | Rebuild | Owner approval to rebuild and restart once, preserving every volume (images `post1` already exist) |
| 2 | Invitation test, rest of `20-product`, other browser suites not run on HEAD | Verification | Free memory, then sequential runs |
| 3 | Trivy and secret scan of the HEAD images | Verification | Free memory |
| 4 | Policy rollout for the existing tenant after the restart; targeted test for the pre-V042 tenant path | Verification | After approval |
| 5 | Manual acceptance including the privileged-role authenticator flow | Verification | Owner testing |
| 6 | Host memory pressure (under 100 MB free, 3 GB compressed) | Environment | Owner: close heavy applications; BUG-07 and BUG-08 are the same cause |
| 7 | No full-product hosting blueprint; no persistent free database or backups at no cost | Hosting | Owner decision |
| 8 | Remote CI never observed green; independent review not done; live Entra and live AI never exercised | External | Owner access |
| 9 | Pushing to `main` would trigger the old AWS deployment workflow | Safety | Never push to `main`; consider guarding that workflow |
