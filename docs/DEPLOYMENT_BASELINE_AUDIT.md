# CONTINUUM: deployment baseline audit

| Item | Value |
|---|---|
| Date | 2026-11-18. Replaces the uncommitted draft of 2026-11-17, which assumed a `t3.medium` |
| Target, as stated by the owner (not inspected) | `continuum-reviewer-demo`, `c7i-flex.large`, `ap-south-2`, Amazon Linux 2023, x86_64, about 4 GiB RAM (3.2 GiB free), 30 GiB encrypted EBS (28 GiB free), Elastic IP `16.113.105.253`, Docker Engine and Compose installed, SSM Session Manager working |
| Method | A **read-only** inspection of the repository: Git refs and history, source, configuration, migrations, tests, Dockerfiles, compose, scripts, CI and documents. Nothing was built, run, committed, pushed or deployed. This file is the only change |
| Not inspected | AWS (the account, the instance, security groups, prices), DNS for `gokul.quest`, Vercel, the GitHub Actions results (the repository is private and this machine has no authenticated GitHub client), Broks Forge |
| Evidence labels | **Verified** means read in the repository during this audit. **Recorded** means taken from an executed and dated record in `docs/`. **Estimate** means not measured |

---

## 1. Executive summary

1. **Deploy commit `f0bf18c09cd799ee20774942d15191873d8acce1` on branch `phase5-ai-intelligence`.**
   - It contains every implemented phase and every other branch and tag.
   - It is pushed: the remote head is the same commit.
   - It contains the only deployment artefacts in the repository: the Dockerfiles, the compose stack and the `demo` profile.
   - Deploying Phase 4 (`764cd45`) instead would drop Phase 5 and the demonstration, and would need new deployment files.
2. **What it contains:**
   - Phases 1 to 4 are implemented and accepted (Phase 2 conditionally, Phases 3 and 4 with waivers).
   - **Phase 5 (AI enrichment) and the reviewer demonstration are implemented and pass every test locally.** They are **not accepted**: CI has not been read, the live-provider evaluation has not run, and the human rating has not run.
3. **It can be deployed on this EC2 instance in exactly one form:** the repository's own all-in-one stack, using the `demo` profile:
   - PostgreSQL 16;
   - the API, with the background worker inside it;
   - the Next.js console;
   - the Caddy proxy for TLS.

   This form serves the self-service reviewer demonstration with synthetic data. The `prod` profile cannot be deployed: there is no identity provider, no console sign-in and no real connector.
4. **The intended split (console on Vercel, public `api.continuum.gokul.quest`) is not safe as the code stands.**
   - It would publish the API's two anonymous sandbox endpoints with nothing in front of them.
   - The per-visitor limit lives in process memory, which serverless functions do not share.
   - **Recommendation:** serve the console from the EC2 stack at `continuum.gokul.quest`, and do not create `api.continuum.gokul.quest` yet (section 7).
5. **AI after deployment:** all four AI capabilities work, using the deterministic built-in stub model. No hosted provider is reachable, so there are no keys, no outbound calls and no cost.
6. **Decision: CONDITIONAL GO** for the EC2 all-in-one demonstration (conditions in section 15). **NO-GO** for the Vercel split, for live AI and for any real-organisation use.

## 2. Recommended deployment branch

`phase5-ai-intelligence`, **deployed by exact commit, not by branch name**, so that a later push cannot change what runs. Use `git checkout --detach f0bf18c09cd799ee20774942d15191873d8acce1`.

Other branches considered (verified with `git merge-base --is-ancestor`):

| Branch / tag | Commit | Contained in `f0bf18c` | Why not deploy it |
|---|---|---|---|
| `main`, `phase4-investigations`, tag `phase4-complete` | `764cd45` | Yes (21 commits behind) | It has no AI, no public demonstration, no Dockerfiles, no compose stack and no `demo` profile |
| `phase3-completion`, tag `phase3-complete` | `bed2301` | Yes | Older |
| tag `connector-contract-v1` | | Yes | Older |

No branch contains work that `f0bf18c` lacks. The remote has exactly `main`, `phase4-investigations` and `phase5-ai-intelligence` (verified with `git ls-remote origin`, 2026-11-18).

## 3. Exact commit and evidence

| Item | Value (verified 2026-11-18) |
|---|---|
| Commit | `f0bf18c09cd799ee20774942d15191873d8acce1`, 2026-11-17 14:13 +05:30, "docs: reviewer demonstration evidence" |
| Remote | `refs/heads/phase5-ai-intelligence` = `f0bf18c` (`git ls-remote origin`) |
| Last code commit | `2277226`: "feat(demo): self-service reviewer demonstration … deployment preparation". `f0bf18c` changes only documentation |
| Phase 5 history (`764cd45..f0bf18c`, 21 commits) | `37d916d`, `87ec53c`: design. `a127aac`: AI pipeline. `2c12c05`, `d7d06ac`, `0d0914d`, `f57bc33`, `78cdbdc`: console. `edf4f6a`, `9eaac5c`, `a6be751`, `451191d`, `5814b51`, `d11f39c`, `b987989`: post-audit fixes. `99339bc`: design system. `2277226`: demonstration and deployment files. Plus documentation commits |
| Working tree | Clean apart from this report |
| Local verification of the code | Recorded on `2277226` (`docs/PHASE5_TEST_REPORT.md` §11, 2026-11-17): `mvn -B -o clean verify` ran 243 unit and architecture tests and 320 integration tests, 0 failed, SpotBugs 0. The console's typecheck, lint, 22 unit tests and build passed. The browser suite passed 54, with 2 skipped by design. A `demo`-profile rehearsal passed the 6 public-demonstration browser tests |
| CI | `.github/workflows/ci.yml` runs on pushes to this branch. **The result for `f0bf18c` has not been read** |

## 4. Phase implementation matrix

| Phase | Implemented | Tested | Integrated in `f0bf18c` | Deployment ready |
|---|---|---|---|---|
| 1 Product specification | Documents only (by design) | n/a | Yes | n/a |
| 2 Memory core and platform: tenancy, row-level security, audit chain, outbox, bitemporal facts, evidence, erasure | **Yes** (`platform`, `memory`) | **Yes**: unit tests and Testcontainers integration tests. Conditionally accepted; P2-AC-05 (100,000 events per day) PARTIAL | Yes | **Yes**: each demonstration sandbox runs on it |
| 3 Change intelligence: connectors, ingest, webhooks, rules, findings (`V014__intelligence`) | **Yes** (`integration`, `intelligence`) | **Yes**. Accepted, with P3-AC-09 (usability) waived | Yes | **Yes**, inside the demonstration, using synthetic connectors |
| 4 Investigation and independent verification: investigations, actions, approvals, read-back verification (`V022__investigation`) | **Yes** (`investigation`, console) | **Yes**. Accepted and released as `phase4-complete`, with P4-AC-09 waived. Improvements M1 to M7 deferred | Yes | **Yes**, inside the demonstration |
| 5 AI enrichment: four capabilities, provider layer, budgets, pseudonymisation, citation checks (`V023__ai_enrichment`, `V024__feedback_erasure`) | **Yes** (`enrichment`, `platform.ai`). Adapters for Gemini, Groq and Ollama, and the stub | **Locally yes.** P5-AC-03 to 07 PASS (local only). P5-AC-01 BLOCKED (CI unread). P5-AC-02 NOT RUN (no live provider). P5-AC-08 NOT RUN (no human raters). **Not accepted** | Yes (branch only; not in `main`) | **Stub model only**; live providers not ready (section 8) |
| Reviewer demonstration (ADR-024): landing page, per-visitor sandboxes, personas, guided tour | **Yes** (`com.continuum.demo`, console `/`, `/demo`) | **Yes**: `DemoSandboxIT` (3), `DemoGuardAndLimitsTest` (2), browser test `09-public-demo` (6), and a rehearsal run against the `demo` profile | Yes | **Yes**, under the conditions in section 15 |
| Deployment files: Dockerfiles, compose, Caddy, scripts | **Yes** | `docker compose config` is valid. **The images have never been built** | Yes | Needs its first build and a smoke test on the instance |
| Pilot readiness: real identity provider, real connectors, backups, disaster recovery | **No** (roadmap only) | n/a | n/a | No |

**What CI runs** (verified, `.github/workflows/ci.yml`):
- **Backend:** `mvn -B clean verify` on Java 21, with PostgreSQL 16 in Testcontainers and the stub model. That covers all 60 integration-test classes, including:
  - `SignatureUseCaseIT`, `SignatureScenarioIT`, `SignatureInvestigationE2EIT` and `SignatureCriteriaEvidenceIT`;
  - `DeterministicDemonstrationIT`;
  - `DemoSandboxIT`;
  - the 44 ArchUnit rules and SpotBugs.
- **Console:** typecheck, lint, unit tests and build.
- **Not run in CI:** the browser tests (Playwright), the Docker image builds, the AI evaluation harness (`-Pevaluation`), and any dependency or image scan.

## 5. Backend architecture and startup

| Aspect | Finding (verified) |
|---|---|
| Runtime | Java 21; Spring Boot **4.1.2**. One jar, `continuum-0.1.0-SNAPSHOT.jar` (38 MB, recorded). Entry point `com.continuum.ContinuumApplication` |
| Modules | A modular monolith with 44 ArchUnit rules: `platform`, `memory`, `integration`, `intelligence`, `investigation`, `enrichment`, `demo` |
| REST and OpenAPI | Controllers under `/api/v1/...`. springdoc 3.2.0 (API description only, no UI); the API description is not public in `demo` or `prod` (`public-api-docs: false`) |
| Background workers | `OutboxWorker`, a SmartLifecycle bean **inside the API process** (`continuum.outbox.worker-enabled: true` in `demo`). It has two lanes: a deterministic lane (parallelism 6) and an external lane for AI and webhooks (4 threads, 2 per tenant; ADR-023). There are no `@Scheduled` jobs; retries and expiries are due-time outbox events |
| Transactional outbox | Rows are written in the same transaction as the change and claimed with row locks; 5 attempts, then DEAD |
| Database access | Four connection pools, each its own role: app (20), worker (8), payload (6), and Flyway (as the owner, at startup). The demonstration adds the provisioner. Tenant transactions run through `TenantTransactions` / `CommandRunner` |
| Authentication | A stateless JWT resource server; no sessions. `demo`: an RS256 key pair, whose private half signs the sandbox tokens (`DemoTokenIssuer`). `prod`: an OIDC issuer and audience |
| Authorisation and roles | Policy-as-data checked inside every command (`AuthorisationService`), with separation of duties in the services. Each sandbox has 9 personas with real roles |
| Tenant isolation | PostgreSQL row-level security, enabled and forced (30 `FORCE ROW LEVEL SECURITY` statements in 16 migrations). `DatabaseSecurityVerifier` checks at startup **and on every readiness probe** that the app role is not a superuser and not BYPASSRLS, owns nothing, cannot UPDATE, DELETE or TRUNCATE, and cannot read raw payloads. It also checks that every table with a `tenant_id` has forced RLS. A violation stops the application |
| Public endpoints (`SecurityConfig.java`) | `/actuator/health/**`; `POST /api/v1/integration/webhooks/*/*` (verified by HMAC); and in `demo` only, `POST /api/v1/demo/sandboxes` and `POST /api/v1/demo/sandboxes/*/token`. Everything else needs a bearer token |
| CORS | None configured, and none needed: the browser never calls the API (section 7) |
| Health | `/actuator/health/liveness`; `/actuator/health/readiness` covers `readinessState`, `db` and `databaseSecurity` |
| Logging | JSON (logstash format) to stdout in `demo` and `prod`; problem-details errors without stack traces |
| Guards | `DemoGuard` refuses to start under `prod` or with an `issuer-uri`, and requires the provisioner credentials. `ProductionAiGuard` (`prod` only) refuses the stub and unapproved models |
| Scaling | **Exactly one API process.** The demo sandbox registry, the connector registry and the synthetic identity provider are held in memory. A restart therefore ends every open demonstration |

**Build and startup commands** (verified in the Dockerfile and compose):
- Build: `mvn -B -q dependency:go-offline`, then `mvn -B -q -DskipTests -Dspotbugs.skip=true -Dspotless.check.skip=true package`. The Dockerfile build skips tests, so the test gate is CI.
- Start: `java -XX:MaxRAMPercentage=70 -jar /app/continuum.jar`, with `SPRING_PROFILES_ACTIVE=demo` and `JAVA_TOOL_OPTIONS=-Xmx1g`. The explicit `-Xmx` takes precedence over the percentage.
- Startup order: Flyway migrates as the owner, then `DatabaseSecurityVerifier` runs, then the outbox worker starts. The warm pool then seeds 2 sandboxes (about 20 s each, recorded).

## 6. Database: version and migrations

| Item | Requirement (verified) |
|---|---|
| Version | **PostgreSQL 16**. Tested on 16.4; compose pins `postgres:16.4-alpine` |
| Extensions | **None** (`gen_random_uuid()` and `sha256()` are built in) |
| Migrations | Flyway `V001__foundation` to `V024__feedback_erasure`: 24 files, contiguous, 160 KB. 6 schemas, 69 tables, 34 triggers. `validate-on-migrate` is on, `clean` is disabled, out-of-order is off. Run **automatically by the API at startup**, as `continuum_owner`. Never edit or delete an applied migration |
| Roles (`ops/db/00-roles.sql`, run once, as superuser, before the first API start) | `continuum_owner` owns the objects and runs migrations. `continuum_app` is the API. `continuum_worker` is the outbox. `continuum_payload` reads raw payloads. `continuum_provisioner` creates demo tenants. `continuum_eraser` (NOLOGIN) owns the erasure function. None is a superuser or BYPASSRLS. Database access is revoked from PUBLIC. The compose job `db-roles` substitutes the passwords and is idempotent |
| Append-only and audit | Append-only tables: the app role has no UPDATE or DELETE, and triggers reject changes even from a superuser. The audit log is hash-chained (`sha256`). Erasure only happens through the controlled function |
| Persistence | The Docker volume `continuum-demo_pgdata`. The PostgreSQL superuser password applies only when the volume is first initialised |
| Backup and recovery | **None configured.** The demonstration data is disposable: the baseline is code (`DemoScenario`), so recovery means starting a fresh database. Optional: EBS snapshots. For any real data, `pg_dump` or point-in-time recovery plus a tested restore would be required (not in this revision) |
| Growth | Sandbox tenants are **never purged**. They accumulate until a reset (`ops/demo/reset-demo.sh`) |

Nothing destructive is proposed. A reset deliberately discards synthetic demonstration data only.

## 7. Frontend: deployment instructions

**Verified functions:**
- `/`: the public product introduction.
- `/demo`: Start, Continue or Start again.
- Per-visitor sandbox: a new tenant seeded through the real services; isolation is tested in `DemoSandboxIT`.
- An **Acting as** switch for the 9 personas, with permissions enforced by the API.
- A 14-step guided tour.
- Start again, and exit at `/demo/exit`.
- `/dashboard` and the application pages.

**Architecture (verified in `console/src/lib/server/*`, `console/src/app/api/*`):**
- The browser calls only the console; the CSP is `connect-src 'self'`.
- Next.js route handlers call the API **from the server**, at `CONSOLE_API_BASE_URL`.
- The cookie `ct_session` is httpOnly, `SameSite=Strict`, HMAC-signed and `Secure` over https. It holds the sandbox id and its secret.
- Tokens are only cached on the server, so the console is functionally stateless.

**Demo start protections** (`console/src/app/api/demo/start/route.ts`):
- the `x-continuum-console: 1` header;
- a same-origin check;
- **6 starts per address per hour, counted in process memory**, using the first `X-Forwarded-For` entry.

**Recommended: deploy the console on the EC2 instance with the rest of the stack** (`ops/demo/docker-compose.demo.yml`). Caddy publishes `https://continuum.gokul.quest` and proxies only the console. The API has no public hostname and is reachable only on the internal Docker network.

**Vercel plus a public API: not ready (critical issue C1).**

| Problem | Evidence |
|---|---|
| The API must be public, and its anonymous `POST /api/v1/demo/sandboxes` and `/sandboxes/*/token` have no console-only check. A client calling them directly bypasses the console's header, origin and per-address checks. It can use up the global 60 creations per hour and **200 per API process lifetime**, closing the demonstration for everyone | `DemoController.java:36,42`; `SecurityConfig.java:49-51`; `application-demo.yml` (`max-sandboxes`, `max-creates-per-hour`) |
| The per-address limit is a `Map` in process memory, which separate serverless instances do not share | `console/src/lib/server/sandbox.ts:105` |
| A cold sandbox start is synchronous: about 20 s of seeding when the warm pool is empty, and the console waits up to 120 s. It must fit the Vercel plan's function duration (not checked) | `sandbox.ts:64` |
| Every page makes a round trip from Vercel's function region to `ap-south-2` | Topology |

**Minimum changes before a Vercel split** (code; not done in this audit):
1. A console-to-API shared secret on the demo endpoints, enforced by the API, or at minimum by the API's proxy together with a console change that sends the secret.
2. A per-client limit enforced at the API or its proxy.
3. Choosing a Vercel function region near `ap-south-2`, and confirming the duration limit.
4. Then a compose variant without the console, whose proxy publishes `api.continuum.gokul.quest` with only `/api/v1/**` and no `/actuator`.

CORS would still not be needed.

**If the split is adopted later,** the Vercel project settings would be:
- root directory `console`;
- build `npm run build`;
- Node 22;
- environment `CONSOLE_API_BASE_URL=https://api.continuum.gokul.quest`, `CONSOLE_SESSION_SECRET` and `CONSOLE_PUBLIC_DEMO=on`.

## 8. AI capabilities and provider status

| Capability (verified, `AiCapability.java`) | How it runs | Trigger |
|---|---|---|
| CONSEQUENCE_ANALYSIS | Model output, then deterministic validation | Automatic when a finding is recorded |
| SIMILAR_CASES | Model output, then deterministic validation | Automatic |
| SCOPE_SUGGESTION | Model output, then deterministic validation | Automatic |
| DRAFT_NARRATIVE | Model output, then deterministic validation | On a person's request |

**Deterministic, never AI:** detection, findings, severity, investigation state, approvals, verification and audit.

| Question | Answer (verified) |
|---|---|
| Provider integrations implemented? | Yes, as plain HTTP adapters for **Gemini**, **Groq**, **Ollama** (optional) and the **stub** (deterministic, in process) |
| Can AI change application state? | **No.** The AI actor cannot change severity or state, enforced by ArchUnit and policy tests. Output is advisory and stored as enrichment |
| Is output validated? | Yes: output schema validation; citation validation (uncited statements are rejected); pseudonymisation and redaction of people and identifiers before sending; raw payloads never sent; token and USD budgets; circuit breakers; a 30 s timeout with a watchdog. Calls run on the outbox external lane, never inside a database transaction |
| External calls in the reviewer demo? | **Disabled.** The `demo` catalogue contains only `stub-a` (APPROVED, price 0) and replaces the base list, so no hosted provider is routable (`application-demo.yml`) |
| Safe without live credentials? | **Yes.** No AI key is read in `demo` |
| Environment variables for live AI (not to be set now) | `CONTINUUM_SECRETS_REFS_GEMINI_0_VALUE` / `_VERSION`, `CONTINUUM_SECRETS_REFS_GROQ_0_VALUE` / `_VERSION`, plus a catalogue entry promoted to APPROVED |

**After deployment, available:** all four capabilities, run with the **stub model**, deterministic and labelled as AI. **Not available:** any hosted model. Live AI requires all of the following:
- the owner's choice of provider;
- an approved spend limit;
- keys from a secret store;
- the provider's terms re-verified (AI-T9);
- a P5-AC-02 evaluation of at least 200 findings;
- a configuration change to the demonstration's catalogue.

## 9. Docker deployment requirements

| Item | Status (verified in `Dockerfile`, `console/Dockerfile`, `ops/demo/docker-compose.demo.yml`, `ops/demo/Caddyfile`) |
|---|---|
| Backend image | `maven:3.9-eclipse-temurin-21`, then `eclipse-temurin:21-jre-alpine`. Non-root, `EXPOSE 8080`, a HEALTHCHECK on readiness (start period 120 s) |
| Worker | **No separate image or container**; it runs inside the API |
| Console image | `node:22-alpine`, `npm ci`, build, prune. Non-root, port 3100, a HEALTHCHECK on `/` |
| PostgreSQL | `postgres:16.4-alpine`, a `pg_isready` health check, the volume `pgdata`, **no published port** |
| Roles and migrations | The one-shot `db-roles` job (runs `00-roles.sql`), then the API runs Flyway at startup |
| Startup order | postgres (healthy), then db-roles (completed successfully), then api, then console, then proxy. The console waits only for the API to *start*, not to be ready, so expect a short window of errors during the first startup |
| Network | One internal bridge network; **only the proxy publishes 80 and 443** |
| TLS | Caddy 2.8 with automatic Let's Encrypt certificates (volume `caddy-data`), HSTS, nosniff, DENY, a referrer policy, and the `Server` header removed. **No Nginx configuration exists**; Caddy is the supported proxy. It sets `X-Forwarded-For` and `X-Forwarded-Proto` correctly by default, which the cookie's `Secure` flag and the per-address limit depend on |
| Restart policy | `unless-stopped` (db-roles: `no`) |
| Resource limits | **None in compose.** The API heap is capped with `-Xmx1g` |
| Secrets | From `ops/demo/.env` (git-ignored); compose refuses to start if any secret is missing (`${VAR:?}`). They reach containers as environment variables |
| Logging | stdout. **No log rotation configured**: set it on the host in `/etc/docker/daemon.json` |
| Backup | None (section 6) |
| Architecture | Every base image is published for amd64; `c7i-flex.large` is x86_64. Building on the instance gives amd64 images |
| Images built? | **Never.** First build happens on the instance |
| Prerequisite on the host | `docker compose build` needs the **buildx** plugin on current Compose releases. Check `docker buildx version` before building. Also `git` and `openssl` (for the key script) |

**Is a production compose configuration missing?** For this revision's deployable form, no: `ops/demo/docker-compose.demo.yml` is it. A `prod`-profile compose does not exist and would be pointless before OIDC sign-in exists. Nothing new needs to be created for the recommended deployment. Host-level configuration (swap, log rotation) is done on the instance, not in the repository.

## 10. Required environment variables (names and descriptions only)

All of these go in `ops/demo/.env` on the instance (`chmod 600`, never committed). `ops/demo/generate-demo-keys.sh` prints every secret below.

| Variable | Used by | Description |
|---|---|---|
| `POSTGRES_PASSWORD` | postgres, db-roles | PostgreSQL superuser password; used only to initialise the database and create the roles |
| `CONTINUUM_DB_OWNER_PASSWORD` | db-roles, api | Owner of the schema; Flyway migrations |
| `CONTINUUM_DB_APP_PASSWORD` | db-roles, api | Least-privileged application role |
| `CONTINUUM_DB_WORKER_PASSWORD` | db-roles, api | Outbox worker role |
| `CONTINUUM_DB_PROVISIONER_PASSWORD` | db-roles, api | Creates demonstration sandbox tenants |
| `CONTINUUM_DB_PAYLOAD_PASSWORD` | db-roles, api | Raw-payload store role |
| `CONTINUUM_DEMO_SIGNING_KEY` | api | Base64 PKCS#8 RSA private key; signs sandbox tokens. Its public half is written to `ops/demo/keys/demo-signing-public.pem` and mounted read-only |
| `CONTINUUM_PAYLOAD_KEY` | api | Base64 of 32 random bytes; encrypts raw source payloads at rest |
| `CONSOLE_SESSION_SECRET` | console | At least 32 characters; signs the session cookie. **The console does not refuse to start without it** (H6), but compose does |
| `CONTINUUM_HOST` | proxy | The public hostname, `continuum.gokul.quest` (the default) |
| `CONTINUUM_VERSION` | compose | The image tag; use `f0bf18c` |

**Set by compose, not by you:**
- `SPRING_PROFILES_ACTIVE=demo`, `CONTINUUM_DB_URL`, `CONTINUUM_DEMO_PUBLIC_KEY_LOCATION`, `CONTINUUM_SECRETS_REFS_*` and `JAVA_TOOL_OPTIONS`.
- For the console: `CONSOLE_API_BASE_URL=http://api:8080`, `CONSOLE_PERSONAS_FILE=/nonexistent` and `CONSOLE_PUBLIC_DEMO=on`.

**Optional (defaults in brackets):**
- `CONTINUUM_DEMO_WARM_POOL_SIZE` (2), `CONTINUUM_DEMO_MAX_SANDBOXES` (200) and `CONTINUUM_DEMO_MAX_CREATES_PER_HOUR` (60). Compose does not pass these through today.
- `CONSOLE_DEMO_STARTS_PER_HOUR` (6).

**Must never be set on the public deployment:**
- `CONSOLE_DEMO`, `CONSOLE_DEMO_ACCESS_CODE` and `CONSOLE_HARNESS_URL`, which are developer features;
- a real `CONSOLE_PERSONAS_FILE`;
- `CONTINUUM_OIDC_*` (`DemoGuard` refuses them);
- AI provider keys.

The template `ops/demo/.env.demo.example` is **git-ignored** (the `.env.*` rule) and so will **not** be in a fresh clone. Its variable names are those above.

## 11. Security issues and blockers

| ID | Priority | Issue | Applies to | Action |
|---|---|---|---|---|
| C1 | **Critical** | A public API exposes the anonymous sandbox endpoints with no console-only check. Anyone can exhaust the demonstration's capacity and bypass the console's protections | Vercel split only | Do not publish the API; this needs a code change first (section 7) |
| H1 | **High** | The CI result for `f0bf18c` is unknown (P5-AC-01) | All | Read the Actions run before go-live; if it is red, stop |
| H2 | **High** | The images have never been built or run as containers | All | Build and smoke-test on the instance (section 13) |
| H3 | **High** | Capacity can be exhausted: **200 sandbox creations per API process lifetime**, then "at capacity" until a restart, and 60 per hour globally. The console's limit of 6 per address per hour slows one visitor but not many | All | A scheduled restart or reset outside review hours; watch logs for `DEMO_CAPACITY` / `DEMO_RATE_LIMITED`. A durable fix needs code |
| H4 | **High** | Phase 5 is not accepted; publishing shows unaccepted work | All | An explicit owner decision; label it as a demonstration (the landing page already says the data is synthetic) |
| H6 | **High** | The console falls back to **unsigned** cookies if `CONSOLE_SESSION_SECRET` is missing or shorter than 32 characters, instead of refusing to start | All (compose prevents it being missing) | Set it; after deployment check that the cookie value is signed |
| H5 | **High** | If Nginx replaced Caddy, wrong `Host`, `X-Forwarded-Proto` or `X-Forwarded-For` handling would drop the cookie's `Secure` flag or let a client forge its address for the limit | Only if Nginx is used | Use the shipped Caddy |
| M1 | Medium | No Docker log rotation; logs could fill the disk | All | `/etc/docker/daemon.json` log options |
| M2 | Medium | No swap and no container memory limits; building while the stack runs could trigger the out-of-memory killer | All | 2 GiB swap file; build one image at a time |
| M3 | Medium | No Java dependency scan, no image scan, no penetration test; every security review so far is a self-review | All | Scan the built images (for example with Trivy) before go-live, or accept the risk for synthetic data |
| M4 | Medium | Secrets are in a plaintext `.env` file and visible through `docker inspect` to anyone in the `docker` group | All | `chmod 600`; restrict host access to SSM; optionally SSM Parameter Store rendered at boot |
| M5 | Medium | Expired sandboxes are never purged; a restart ends open sessions and orphans their tenants | All | Periodic `reset-demo.sh` |
| M6 | Medium | No monitoring, uptime check or budget alarm | All | Add them after deployment (section 13, step 10) |
| M7 | Medium | Host exposure: the security group was not inspected | All | Allow only 80 and 443 inbound; no 22 (SSM works); never 5432, 8080 or 3100 |
| L1 | Low | The CSP allows `'unsafe-inline'` scripts (Next.js hydration) | All | Accept for now |
| L2 | Low | CI does not build images, run the browser tests or scan dependencies | All | Later improvement |
| L3 | Low | `npm audit`: 7 moderate findings, in development tooling only (production dependencies: 0) | All | None needed for deployment |
| L4 | Low | No backups | All | Acceptable: the data is disposable and synthetic |
| L5 | Low | `ops/demo/.env.demo.example` is not committed | All | Use section 10 |

**Verified as no issue:**
- No secrets are committed. The only tracked env file is `.env.example`, with empty values. A `git grep` for private keys and AWS, Google, Groq and GitHub key patterns found nothing. `.gitignore` covers `ops/demo/.env`, `ops/demo/keys/` and `console-session/`.
- No secrets in the frontend bundle (recorded on 2026-11-17: no hits, and no `NEXT_PUBLIC_` variables).
- PostgreSQL is not published.
- Tenant isolation is enforced by the database and re-checked on every readiness probe.
- The database roles are least-privileged.
- TLS is automatic.
- Security headers are set by both Caddy and the console.
- CORS is not needed.
- AI credentials are not used in `demo`.

## 12. Resource compatibility with `c7i-flex.large`

**Nothing was benchmarked.** These are estimates from the configuration.

| Component | Estimate (steady state, light reviewer traffic) |
|---|---|
| API with worker | **1.3 to 1.7 GB**: heap capped at 1 GB, plus metaspace, threads and buffers |
| PostgreSQL 16 | 250 to 450 MB (up to about 35 pooled connections) |
| Console (Next.js) | 150 to 300 MB |
| Caddy | 20 to 60 MB |
| **Containers in total** | **about 1.7 to 2.5 GB of the 3.2 GiB free.** It fits, with roughly 0.7 to 1.5 GiB of margin |

| Resource | Assessment |
|---|---|
| Image builds | Maven needs about 1 to 1.5 GB and `next build` about 1 to 2 GB. **Build one image at a time, with the stack stopped and swap enabled.** `docker compose build` builds in parallel by default |
| CPU | 2 vCPU. Idle near zero. Bursts while seeding a sandbox (about 20 s each, 2 at a time) and during JVM startup. Adequate for a reviewer demonstration. The Flex instance's baseline and burst behaviour was not checked |
| Disk | 28 GiB free. Runtime images about 1 to 1.5 GB; build cache about 2 to 4 GB (prune it); database size per sandbox not measured (200 sandboxes are expected in the tens to low hundreds of MB). **Sufficient**, with log rotation |
| Architecture | x86_64, matching every base image |

**Verdict:** compatible, on these estimates, with swap and sequential builds. Confirm with `free -m` and `docker stats` after the first start and during a warm-pool refill.

## 13. Deployment sequence

The owner runs these through SSM. They are written out but not executed. The repository path `/opt/continuum` is a suggestion.

1. **Approve:**
   - CI is green for `f0bf18c` (H1);
   - showing Phase 5 publicly (H4);
   - the all-in-one topology with no API hostname (C1);
   - a reset schedule (H3).
2. **Security group (M7):** inbound 80 and 443 from anywhere; nothing else.
3. **Host preparation:**
   ```sh
   docker version; docker compose version; docker buildx version   # install the buildx plugin if this fails
   sudo dnf install -y git openssl                                  # if missing
   sudo dd if=/dev/zero of=/swapfile bs=1M count=2048 && sudo chmod 600 /swapfile && sudo mkswap /swapfile && sudo swapon /swapfile
   echo '/swapfile swap swap defaults 0 0' | sudo tee -a /etc/fstab
   echo '{"log-driver":"json-file","log-opts":{"max-size":"10m","max-file":"5"}}' | sudo tee /etc/docker/daemon.json
   sudo systemctl restart docker
   ```
4. **Source** (read-only deploy key or HTTPS token; never commit credentials):
   ```sh
   sudo git clone <repository URL> /opt/continuum && cd /opt/continuum
   sudo git checkout --detach f0bf18c09cd799ee20774942d15191873d8acce1 && git rev-parse HEAD
   ```
5. **Secrets.** Run as the user who will run compose. The public key must stay readable by the container's non-root user, so do not tighten the umask for the key script:
   ```sh
   sh ops/demo/generate-demo-keys.sh > ops/demo/.env
   printf 'CONTINUUM_HOST=continuum.gokul.quest\nCONTINUUM_VERSION=f0bf18c\n' >> ops/demo/.env
   chmod 600 ops/demo/.env && chmod 644 ops/demo/keys/demo-signing-public.pem
   ```
   Never print `.env` to a terminal you share, and never copy it into chat or Git.
6. **DNS:** add an A record `continuum.gokul.quest` pointing at `16.113.105.253`. Wait until `dig +short continuum.gokul.quest` returns it, because Caddy's certificate request needs it. Do **not** create `api.continuum.gokul.quest`.
7. **Build, sequentially:**
   ```sh
   C="docker compose --env-file ops/demo/.env -f ops/demo/docker-compose.demo.yml"
   $C build api && $C build console && docker builder prune -f
   ```
8. **Start and watch:**
   ```sh
   $C up -d
   $C ps                              # db-roles must show "Exited (0)"
   $C logs -f api                     # Flyway V001..V024, then readiness UP, then warm-pool seeding
   $C logs proxy | grep -i certificate
   ```
9. **Verify:**
   - `curl -sI https://continuum.gokul.quest/` returns 200, with HSTS and the security headers. Plain `http://` redirects to https.
   - `curl -s -o /dev/null -w '%{http_code}\n' https://continuum.gokul.quest/actuator/health` does **not** return the API's health. The API is not published.
   - From outside, ports 5432, 8080 and 3100 are closed.
   - In a browser, start the demo. The `ct_session` cookie is `Secure; HttpOnly; SameSite=Strict`. Walk the guided tour.
   - From a workstation, run `CONSOLE_URL=https://continuum.gokul.quest npx playwright test e2e/09-public-demo.spec.ts` once. It uses several of the 200 sandbox creations, and may hit the limit of 6 per address per hour, which is the limit working.
   - Record `free -m` and `docker stats --no-stream`.
10. **Operate:**
    - an uptime check on `/`;
    - an AWS Budgets alarm;
    - host memory and disk alerts;
    - a cron job outside review hours: `$C restart api` daily (restores the 200 allowance; ends open sessions), and `ops/demo/reset-demo.sh` weekly (empties the database);
    - a dated deployment record (commit, image ids, date).

## 14. Rollback procedure

- **Stop serving immediately:** `$C stop proxy`, or `$C down`. The volumes are kept.
- **First deployment failed:** `$C down`, then fix and redeploy. Alternatively, remove the DNS record. Broks Forge is on a different instance and is unaffected.
- **Later upgrade to a new commit:**
  - Before upgrading, keep the previous images (tagged by `CONTINUUM_VERSION`) and take an EBS snapshot.
  - To roll back, check out the previous commit, set `CONTINUUM_VERSION` to the previous tag, and run `ops/demo/reset-demo.sh`, then `$C up -d`.
  - Flyway is forward-only, and older code refuses a database with newer migrations. The demonstration data is disposable, so rollback means a fresh database. Never edit or delete applied migrations.
- **Configuration rollback:** keep dated copies of `.env` outside Git, for example as SSM parameter versions.
- **Triggers:**
  - readiness is not UP within 5 minutes;
  - `db-roles` does not exit with 0;
  - the certificate is not issued;
  - the post-deploy browser test fails;
  - the cookie lacks `Secure`;
  - any API port is reachable from outside;
  - the host swaps heavily or OOM-kills a container.

## 15. Final deployment decision

**CONDITIONAL GO** for deploying `f0bf18c` as the synthetic-data **reviewer demonstration** (`demo` profile), using the repository's all-in-one compose stack with Caddy, on `continuum-reviewer-demo`, at `https://continuum.gokul.quest`. The conditions:
1. CI is confirmed green for `f0bf18c` (H1).
2. The owner explicitly accepts showing unaccepted Phase 5 work as a demonstration (H4).
3. Swap, log rotation and a security group allowing only 80 and 443 are in place (M1, M2, M7).
4. The images are built sequentially, and every check in step 9 passes (H2, H6).
5. A scheduled restart or reset is set up for capacity (H3).
6. No API hostname is published (C1).

**NO-GO:**
- the Vercel console plus public `api.continuum.gokul.quest`, until the code changes in section 7 exist;
- live AI providers, until section 8's prerequisites are met;
- any real-organisation data or the `prod` profile: there is no OIDC sign-in, no real connectors, no backups, and Phase 5 is not accepted.

### Answers

1. **Which commit?** `f0bf18c09cd799ee20774942d15191873d8acce1` (`phase5-ai-intelligence`, pushed).
2. **Does it contain all implemented phases?** Yes. It contains Phases 1 to 5, the post-audit fixes, the reviewer demonstration and the deployment files. Every other branch and tag is an ancestor. Phase 5 is implemented and tested locally, but not accepted.
3. **Deployable on this EC2?** Yes, as the all-in-one demonstration stack. The architecture matches (x86_64), and memory fits on estimates if swap is added and images are built one at a time. The images have never been built, so the first build is the real test.
4. **What must be fixed before deployment?**
   - For the recommended topology, **no code change is needed.** Required: confirm CI; accept Phase 5 publicly; set up swap, log rotation and the security group; set the secrets; add the DNS A record; a reset schedule.
   - For the Vercel split: the code changes in section 7. Until then, do not create the API hostname.
5. **Exact next steps:** section 13, in order. Start with reading the GitHub Actions run for `f0bf18c`.
