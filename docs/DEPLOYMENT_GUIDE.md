# CONTINUUM deployment guide

| Item | Value |
|---|---|
| Audience | The operator who deploys CONTINUUM for one or more organisations, and whoever approves that deployment |
| Status | **Configuration and procedure. Not yet exercised on a hosted environment.** Everything below is what the code requires and enforces. No hosted deployment, no live AI provider and no external OpenID Connect provider has been tested end to end. The local demonstration is in [DEPLOYMENT_AND_DEMO.md](DEPLOYMENT_AND_DEMO.md) |
| Related | [TENANT_ONBOARDING.md](TENANT_ONBOARDING.md), [PHASE5_AI_SECURITY_MODEL.md](PHASE5_AI_SECURITY_MODEL.md), [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md), [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md) |

## 1. What is deployed

| Part | What it is | State |
|---|---|---|
| Backend | Spring Boot 4 jar (Java 21), profile `prod` | Built and tested (`ProductionJarIT` starts the real jar with the prod profile) |
| Database | PostgreSQL 16; schema by Flyway (V001 to V024) on start; four login roles | Required. The roles are created once by `ops/db/00-roles.sql` |
| Console | Next.js 16 server (`console/`), port 3100 | Built and tested against the backend. It has no OpenID Connect sign-in yet (section 5) |
| AI providers | Gemini, Groq (hosted) and Ollama (local) adapters; deterministic stub for development and CI | Adapters tested against a local fake server only. Production refuses the stub |

The backend is the only component that talks to the database and to AI providers. Browsers talk only to the console. The console reaches the backend through a server-side proxy with an allow-list of paths, and bearer tokens never reach page scripts.

## 2. Database

1. Create the roles once, as a database superuser: `ops/db/00-roles.sql`. This creates `continuum_owner` (migrations), `continuum_app` (requests), `continuum_worker` (outbox delivery state only), `continuum_payload` (encrypted raw payloads only) and the NOLOGIN roles `continuum_eraser` and the policy owner. Give each login role its own strong password, from the secret manager.
2. Create the database, owned by `continuum_owner`.
3. Start the backend. Flyway migrates as `continuum_owner`. At start-up the backend checks that the runtime roles are not superusers and do not bypass row-level security (`continuum.startup.verify-database-roles`, readiness group `databaseSecurity`). It refuses to become ready otherwise.

Row-level security is forced on every tenant table; tenant isolation does not depend on application code alone. Backups, point-in-time recovery and replicas are the platform's responsibility. They are not configured by CONTINUUM, and the erasure function does not reach them (V010, V024).

## 3. Environment variables

### Backend (profile `prod`: every value is required, with no defaults)

| Variable | Meaning |
|---|---|
| `SPRING_PROFILES_ACTIVE=prod` | Production profile: structured logs, no defaults for credentials, production guards active |
| `CONTINUUM_DB_URL` | JDBC URL, for example `jdbc:postgresql://db.internal:5432/continuum?sslmode=verify-full` |
| `CONTINUUM_DB_OWNER_USER`, `CONTINUUM_DB_OWNER_PASSWORD` | Migration role |
| `CONTINUUM_DB_APP_USER`, `CONTINUUM_DB_APP_PASSWORD` | Request role |
| `CONTINUUM_DB_WORKER_USER`, `CONTINUUM_DB_WORKER_PASSWORD` | Outbox worker role |
| `CONTINUUM_DB_PAYLOAD_USER`, `CONTINUUM_DB_PAYLOAD_PASSWORD` | Encrypted raw-payload role |
| `CONTINUUM_OIDC_ISSUER_URI` | The organisation-managed OpenID Connect issuer whose tokens the API accepts (section 5) |
| `CONTINUUM_OIDC_AUDIENCE` | The audience the tokens must carry. Tokens for another API from the same issuer are refused |
| `CONTINUUM_SECRETS_REFS_<REF>_0_VERSION`, `CONTINUUM_SECRETS_REFS_<REF>_0_VALUE` | A secret by reference (base64 value): connector webhook secrets, payload-encryption keys and AI provider keys (section 4). Add `_1_` entries to rotate; the highest version is used. **Use references without hyphens when they are set as environment variables:** Spring turns `_` into `.` in environment names, so a reference such as `payload-default` cannot be set this way. Point the setting at a hyphen-free reference instead (for example `continuum.integration.payload-key-ref=payloadkey`, as the `demo` profile does) |

Optional tuning (defaults in `application.yml`):
- `CONTINUUM_OUTBOX_PARALLELISM` (6).
- `CONTINUUM_OUTBOX_EXTERNAL_PARALLELISM` (4): concurrent AI and webhook calls.
- `CONTINUUM_OUTBOX_EXTERNAL_PER_TENANT_LIMIT` (2).
- `CONTINUUM_DATABASE_APP_MAXIMUM_POOL_SIZE` (20).

### Console

| Variable | Meaning |
|---|---|
| `CONSOLE_API_BASE_URL` | The backend URL, reachable from the console server only |
| `CONSOLE_SESSION_SECRET` | At least 32 random characters. Signs the session cookie; required for any access beyond one machine |
| `CONSOLE_DEMO=off` | **Required in production.** Turns the synthetic-person sign-in off completely |
| `CONSOLE_DEMO_ACCESS_CODE` | Demonstrations only: the demo sign-in asks for this code |
| `CONSOLE_PERSONAS_FILE`, `CONSOLE_HARNESS_URL` | Developer demonstration environment only. Never set them in production or in a public demonstration |
| `CONSOLE_PUBLIC_DEMO` | `on` (default) shows the demonstration entry on the product introduction and allows starting sandboxes when the API offers them; `off` hides it. A production deployment for an organisation sets `off` |
| `CONSOLE_DEMO_STARTS_PER_HOUR` | Demonstrations one address may start per hour (default 6) |

No secret is a `NEXT_PUBLIC_*` variable, and none is compiled into the browser bundle.

## 4. AI providers

AI is optional. With AI off, findings, investigations, approvals, verification and audit work exactly the same (P5-AC-04, ADR-022). Provider calls run on the outbox's external lane, so a slow or failing provider cannot delay finding creation (ADR-023).

### 4.1 Configuration

```yaml
continuum:
  ai:
    enabled: true                  # global kill switch K1; each tenant also has its own policy, off by default
    request-timeout: 30s           # the whole exchange, response body included
    providers:
      gemini:
        base-url: https://generativelanguage.googleapis.com
        key-ref: gemini            # the key is CONTINUUM_SECRETS_REFS_GEMINI_0_VALUE, never this file
      groq:
        base-url: https://api.groq.com
        key-ref: groq
      ollama:
        base-url: http://10.0.4.12:11434   # loopback or private address only; never billed
      stub:
        enabled: false             # production refuses to start with the stub on
    catalogue:
      - key: gemini-flash-lite-a
        provider: gemini
        model-id: gemini-3.5-flash-lite
        status: APPROVED           # production routes only to APPROVED models
        approved-by-run: <evaluation run id>
        price-input-per-mtok-usd: 0.30
        price-output-per-mtok-usd: 2.50
```

Equivalent environment variables use Spring's relaxed binding, for example:
- `CONTINUUM_AI_ENABLED=true`
- `CONTINUUM_AI_PROVIDERS_GROQ_KEYREF=groq`
- `CONTINUUM_SECRETS_REFS_GROQ_0_VALUE=<base64 key>`

### 4.2 What production enforces (`ProductionAiGuard`)

- The stub provider is refused, and so are candidate models routed in an evaluation (`allow-candidate-models`).
- Every `APPROVED` model's provider must be configured and have its key available through the secret provider.
- Hosted providers are reached only over HTTPS, and only at the configured host.
- Ollama is reachable only on a loopback or private address.

**Current state: every catalogue entry is `CANDIDATE`.** A production deployment with AI enabled therefore routes to no model, and each request ends as `NO_ELIGIBLE_MODEL`, which is visible in the console. A model becomes `APPROVED` only after an evaluation run with a live provider (P5-AC-02) justifies it. That run has not happened.

### 4.3 Per tenant

The tenant administrator (console: AI settings) sets:
- the tenant kill switch;
- the allowed providers;
- an ordered route per capability (primary, then fallback);
- template versions;
- a monthly token and cost budget.

Every change is versioned and audited, and takes effect on the next enrichment without a restart (P5-AC-05). Budgets are enforced per tenant with a lock, so concurrent reservations never overspend (`BudgetConcurrencyIT`). A call without reported usage is charged at its full reservation.

### 4.4 Failure behaviour

| Situation | Behaviour |
|---|---|
| Timeout, 5xx, 429 | Transient: falls back to the next model in the route, retries later (1, 3 and 6 minutes), then `FAILED` with a visible reason |
| 401/403, unknown model | The provider's circuit opens for all tenants (the key and model are shared); the operator log names the provider. Fix the key or model |
| Other 4xx (one request rejected) | That request fails over; the circuit is not opened for other tenants |
| Budget exhausted | `SKIPPED_BUDGET` and a visible notice; no call is made |
| A delivery that keeps failing | After five attempts the outbox event is DEAD and the request becomes `FAILED (DELIVERY_FAILED)`; a person can request again |

Circuit breakers are in memory and per backend instance.

## 5. Authentication and user access

There is **no public self-service registration**, and there will not be one.

- **Organisations** are provisioned by the operator: `SELECT platform.provision_tenant(slug, name, issuer, claim_value, admin_subject, admin_display_name)`, run as the owner role. This creates the tenant and binds it to its identity provider (issuer plus the value of the tenant claim). It also creates the first tenant administrator, the tenant's system actors and its policy.
- **People** are provisioned by the tenant administrator (API `POST /api/v1/actors`, action `platform.actor.create`), with a subject that matches their identity-provider subject, and one or more roles. Roles are enforced by the backend on every call. A role chosen in the browser is never trusted.
- **Production sign-in** is the organisation's own OpenID Connect provider (Entra ID, Okta, Google Workspace, Keycloak and others). The backend validates every token's issuer, signature, audience and tenant claim, and resolves the person from their subject. An unknown subject is refused. This part is implemented and tested with a fake identity provider (`FakeIdentityProvider`, `ProductionJarIT`).
- **Gap: the console has no OpenID Connect login flow yet.** Today it accepts a pasted bearer token, or the demo sign-in. Before production, the console needs an authorization-code flow with PKCE against the same issuer, with the token held server-side in the session (as it is now) and refreshed there. This is required work, not done.
- **Demo mode** is for one machine. It is on only when a personas file exists and `CONSOLE_DEMO` is not `off`. For any shared demonstration, set `CONSOLE_SESSION_SECRET` and `CONSOLE_DEMO_ACCESS_CODE`, and expose only the console. Never expose demo mode on a public deployment: set `CONSOLE_DEMO=off`.

## 6. Health checks

| Endpoint | Use |
|---|---|
| `GET /actuator/health/liveness` (backend) | Process is alive |
| `GET /actuator/health/readiness` (backend) | Database reachable and runtime roles safe (`readinessState`, `db`, `databaseSecurity`) |
| `GET /login` (console) | Console server is up |

Useful metrics (Micrometer):
- `continuum.outbox.pending`, `continuum.outbox.dead.current`.
- `continuum.outbox.external.in_flight`, `continuum.outbox.external.pending`.
- `continuum.ai.requests{state}`, `continuum.ai.latency`, `continuum.ai.outcome.unknown`.

Alert when DEAD events exist, or when the external backlog keeps growing.

## 7. Troubleshooting

| Symptom | Look at |
|---|---|
| Backend does not become ready | Readiness details: a runtime role that is a superuser or bypasses RLS is refused; missing environment variables fail start-up by design |
| Every API call is 401 | Issuer URI and audience; clock skew; the tenant claim value bound at provisioning |
| 403 "not permitted" | The person's roles (tenant administrator), or a separation-of-duty rule; the audit log shows the refusal and its reason |
| Findings appear, AI does not | Global `continuum.ai.enabled`, the tenant's AI policy, the route, the budget, and `NO_ELIGIBLE_MODEL` (no `APPROVED` model) |
| AI requests stay queued | `continuum.outbox.external.pending` and `in_flight`; the provider's circuit state; DEAD outbox events (API: outbox status) |
| Console shows "could not reach its server" | `CONSOLE_API_BASE_URL`, network policy between the console and the backend |

## 8. Before calling a deployment production-ready

These are required and not yet done:
- The OpenID Connect login in the console.
- A hosted environment with TLS and managed PostgreSQL backups.
- A live-provider evaluation that approves at least one model, if AI is wanted.
- Real HRIS and identity-provider connectors (only synthetic connectors exist; see [TENANT_ONBOARDING.md](TENANT_ONBOARDING.md)).
- A CI run.
- An independent security review.

## 9. The self-service demonstration deployment

A separate deployment that serves only the reviewer demonstration ([DEMO_GUIDE.md](DEMO_GUIDE.md), ADR-024). It must never share a database or an identity provider with an organisation's deployment, and `DemoGuard` enforces the identity-provider part.

- **API:**
  - `SPRING_PROFILES_ACTIVE=demo` (`application-demo.yml`): the demonstration on, the AI stub, the warm pool, hyphen-free secret references.
  - Required:
    - `CONTINUUM_DB_URL` and the five role passwords;
    - `CONTINUUM_DEMO_PUBLIC_KEY_LOCATION` (the public key file);
    - `CONTINUUM_SECRETS_REFS_DEMOSIGNING_0_VALUE` (base64 PKCS#8 private key) and `..._VERSION=1`;
    - `CONTINUUM_SECRETS_REFS_PAYLOADKEY_0_VALUE` (base64 of 32 random bytes) and `..._VERSION=1`.
  - Optional: `CONTINUUM_DEMO_WARM_POOL_SIZE`, `CONTINUUM_DEMO_MAX_SANDBOXES`, `CONTINUUM_DEMO_MAX_CREATES_PER_HOUR`.
- **Console:**
  - `CONSOLE_API_BASE_URL`;
  - `CONSOLE_SESSION_SECRET` (at least 32 characters);
  - `CONSOLE_PUBLIC_DEMO=on`;
  - no sign-in file.
- **Generating values:** `ops/demo/generate-demo-keys.sh` prints every secret and writes only the public key.
- **Composition:** `ops/demo/docker-compose.demo.yml` with `Dockerfile`, `console/Dockerfile` and `ops/demo/Caddyfile` (TLS). Only the reverse proxy publishes ports.
- **Reset:** `ops/demo/reset-demo.sh`, which recreates the database volume.
- **Rehearsal (2026-11-17, one developer machine, not a deployment):**
  - The built jar ran with the `demo` profile, against a fresh PostgreSQL 16.4 container prepared with `ops/db/00-roles.sql`, with keys from the key script. It started in 10.5 s, passed readiness, and a sandbox was handed out in 108 ms from the warm pool.
  - Anonymous API calls, the API documentation and the identity-provider endpoints answered 401 without a token, and a wrong sandbox secret answered 404.
  - The console, built for production, with no sign-in file and a session secret set, passed all 6 public-demonstration browser tests against it.
  - The container images were **not** built (the base images could not be pulled offline).
- **Hosting:** see [AWS_DEPLOYMENT_PLAN.md](AWS_DEPLOYMENT_PLAN.md).

