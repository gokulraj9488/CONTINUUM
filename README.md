# CONTINUUM

> **Product freeze, 2026-12-13.** Feature development is complete within the documented product scope and verified
> locally with synthetic data. It is not hosted and not production-ready; live AI, live Entra/SSO, remote CI and an
> independent security review are pending external access. Start with
> [docs/FINAL_PRODUCT_OVERVIEW.md](docs/FINAL_PRODUCT_OVERVIEW.md); limitations are in
> [docs/PRODUCT_LIMITATIONS.md](docs/PRODUCT_LIMITATIONS.md). The history below is kept as written: where it mentions
> a "public site", a "reviewer demonstration" host or "automated reviewer-demo delivery", that describes a deployment
> path that was prepared but **never run**. Nothing is hosted anywhere. To run the product locally, see
> [docs/LOCAL_SETUP.md](docs/LOCAL_SETUP.md).

Persistent GRC intelligence layer. **Phase 2: Persistent Memory Core and Platform** is conditionally accepted. **Phase 3:
Continuous Change Intelligence** is implemented and every engineering criterion is closed (P3-AC-04, the 9,000,000-event dry-run, passed in run R12-C; P3-AC-08 is enforced by the database), and it is **accepted with a documented product-owner waiver of P3-AC-09** (2026-11-14): the independent non-engineer usability session was not conducted and no independent usability success is claimed ([docs/PHASE3_P3_AC_09_DISPOSITION.md](docs/PHASE3_P3_AC_09_DISPOSITION.md)). The connector contract v1 is frozen (CC-1), D-7 and ADR-019 are accepted and CC-2 (a causation identifier) is deferred (all 2026-11-13). The product definition lives in
[docs/MASTER_PRODUCT_SPEC.md](docs/MASTER_PRODUCT_SPEC.md); Phase 3 is described in
[docs/PHASE3_IMPLEMENTATION.md](docs/PHASE3_IMPLEMENTATION.md) and its evidence in
[docs/PHASE3_ACCEPTANCE_REPORT.md](docs/PHASE3_ACCEPTANCE_REPORT.md).

**Phase 4: Persistent Investigation and Independent Verification** is **accepted and released** (tag `phase4-complete`) (investigations, ownership, claims, approvals, independent verification, reopening; a deterministic end-to-end demonstration in [docs/demo/SIGNATURE_DEMONSTRATION.md](docs/demo/SIGNATURE_DEMONSTRATION.md); no AI). A minimal **operator console** ([console/](console/README.md)) is built over it and tested against the real backend. Phase 4 is accepted with a documented product-owner waiver of its usability criterion P4-AC-09 (no session held, not a usability pass) and with additive backend improvements deferred ([docs/PHASE4_ACCEPTANCE_REPORT.md](docs/PHASE4_ACCEPTANCE_REPORT.md)).

**Phase 5: AI Enrichment and Complete Product Demonstration** is **implemented** on `phase5-ai-intelligence` and awaits the product owner's acceptance ([docs/PHASE5_ACCEPTANCE_REPORT.md](docs/PHASE5_ACCEPTANCE_REPORT.md)). AI adds advisory, cited statements to findings and investigations (consequence analysis, similar earlier cases, scope suggestions, a draft closing narrative) through a fixed pipeline: context package built from memory under tenant isolation with personal data pseudonymised, a model call outside any database transaction, strict schema and citation validation, and insert-only `Enrichment` records with full provenance. The AI runs as its own system actor that is explicitly denied every state change; it never alters a finding, a severity, an investigation, an approval, a verification or a fact. Providers: Gemini and Groq (plain HTTPS adapters, keys through the secret provider), optional local Ollama, and a deterministic stub for CI and the demonstration. Per-tenant policy, kill switches and monthly budgets. The signature use case now runs end to end in one test with AI enrichment (`SignatureUseCaseIT`), and the deterministic transcript in [docs/demo/SIGNATURE_DEMONSTRATION.md](docs/demo/SIGNATURE_DEMONSTRATION.md) includes it. **Not done:** no live-provider evaluation has been run (needs paid provider access), and the human rating session for P5-AC-08 has not been held; both are reported as such, not claimed.

This is a synthetic-data foundation. No real HRIS, identity provider or customer system is integrated, and no
customer validation has taken place.

**Reviewer demonstration (2026-11-17).** The console opens on a public product introduction, with a self-service interactive demonstration. Each visitor gets an isolated sandbox: a fictional organisation seeded through the real pipeline, predefined people with enforced roles, and a guided tour from the first warning to an independently verified fix and its recurrence. See [docs/DEMO_GUIDE.md](docs/DEMO_GUIDE.md). Deployment preparation is in [docs/DEPLOYMENT_GUIDE.md](docs/DEPLOYMENT_GUIDE.md) section 9 and [docs/AWS_DEPLOYMENT_PLAN.md](docs/AWS_DEPLOYMENT_PLAN.md); **nothing is deployed**.

**Product evolution (2026-11-18).** CONTINUUM now has its own accounts, authenticator MFA, single sign-on (OpenID
Connect), organisations, invitations and product roles (docs/AUTHENTICATION_AND_IDENTITY.md); ECDSA signatures on every
record that matters and replayable decision records (docs/CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md); OpenAI and Anthropic
alongside Gemini, Groq and Ollama with organisation-held keys (docs/AI_PROVIDER_ARCHITECTURE.md); and automated
reviewer-demo delivery from `main` (docs/CICD_ARCHITECTURE.md). The authenticated product is tested in isolated
environments and **not publicly hosted**; the public site remains the reviewer demonstration
(docs/ENVIRONMENT_CONFIGURATION.md, docs/PRODUCTION_READINESS.md).

## Requirements

| Tool | Version | Notes |
|---|---|---|
| JDK | 21 | The build enforces Java 21 (Maven Enforcer). `JAVA_HOME` must point to a JDK 21. |
| Maven | 3.9 or later | |
| Docker | any recent | Required for the integration tests (Testcontainers starts real PostgreSQL 16.4). |

## Build and test

```bash
mvn clean verify
```

This compiles with `-Xlint:all`, runs the unit and architecture tests, starts a real PostgreSQL in Docker, applies all
Flyway migrations and runs the integration tests as the non-owner, non-superuser application role.

| Command | What it runs |
|---|---|
| `mvn test` | Unit and architecture tests only. No Docker needed. |
| `mvn verify` | Everything above plus the integration tests (Docker required). |
| `mvn verify -Dit.test=TenantIsolationIT -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false` | One integration test class. |
| `mvn verify -Pbenchmark ...` | The P2-AC-05 and Phase 3 ingestion benchmarks (see [docs/PHASE2_TEST_REPORT.md](docs/PHASE2_TEST_REPORT.md) and [docs/PHASE3_TEST_REPORT.md](docs/PHASE3_TEST_REPORT.md)). Not part of the normal build. |
| `mvn verify -Dit.test=OpenApiContractIT -Dopenapi.update=true ...` | Regenerate the committed OpenAPI snapshot after an intended API change. |
| `mvn verify -Dit.test=DeterministicDemonstrationIT -Ddemo.update=true ...` | Regenerate the golden demonstration transcript after an intended change. |
| `mvn verify -Pevaluation -Dit.test=EvaluationHarnessIT -Devaluation.route=stub-a ...` | The AI evaluation harness (Phase 5): 200 synthetic findings, metrics M1 to M8, the blind-rating export. With live providers add the keys as secrets, `-Devaluation.candidates=true` and the catalogue keys to route to; see [docs/PHASE5_EVALUATION_REPORT.md](docs/PHASE5_EVALUATION_REPORT.md). Not part of the normal build. |
| `ops/console/start-console-env.ps1`, then `cd console; npm ci; npm run build; npm start` | The product on this machine: the real backend with a synthetic organisation, and the console on http://localhost:3100. How to run, the demonstration path, and how to show it safely to someone elsewhere: [docs/DEPLOYMENT_AND_DEMO.md](docs/DEPLOYMENT_AND_DEMO.md). Nothing is publicly deployed. |
| `.github/workflows/ci.yml` | GitHub Actions: `mvn clean verify` and the console checks with the stub model and no secrets (Phase 5, D5-10). |

## Running locally

1. Start PostgreSQL (`docker compose up -d postgres` uses `docker-compose.yml`) and create the roles:
   copy `.env.example` to `.env`, set the passwords, then run `ops/db/00-roles.sql` as the database superuser after
   substituting the `__..._PASSWORD__` placeholders (see [docs/PHASE2_IMPLEMENTATION.md](docs/PHASE2_IMPLEMENTATION.md)).
2. Provide a public key that verifies development tokens (`CONTINUUM_OIDC_PUBLIC_KEY_LOCATION`).
3. `mvn spring-boot:run -Dspring-boot.run.profiles=local`

Health: `/actuator/health/liveness` and `/actuator/health/readiness`. API documentation: `/v3/api-docs` (enabled only
with the `local` profile). The committed snapshot is [docs/api/openapi.json](docs/api/openapi.json).

## Repository layout

| Path | Contents |
|---|---|
| `src/main/java/com/continuum/platform` | Tenancy, authentication, authorisation, audit, outbox, error handling, configuration. |
| `src/main/java/com/continuum/integration` | Canonical events, encrypted raw event store, signed webhooks, normalisation, connector contract and synthetic connectors. |
| `src/main/java/com/continuum/intelligence` | Declarative rules, deterministic evaluation, findings, dry-run and replay, outbound webhooks. |
| `src/main/java/com/continuum/memory` | Entities, bitemporal facts, supersession, provenance, evidence metadata, erasure, staleness. |
| `src/main/java/com/continuum/investigation` | Investigations, actions and claims, approvals, independent verification, outcomes (Phase 4). |
| `src/main/java/com/continuum/enrichment` | AI enrichment (Phase 5): context packaging, structured retrieval, the AI capabilities (`AiCapability`), citation validation, enrichment persistence, feedback, staleness. |
| `src/main/java/com/continuum/assurance` | Independent assurance (AP-2, AP-3): sealed evidence, assessment runs and verdicts, human reviews, replay, staleness and reassessment, live identity sources. |
| `src/main/java/com/continuum/trust` | ECDSA record signatures, signing keys, replayable decision records. |
| `src/main/java/com/continuum/demo` | The synthetic demonstration scenario and per-visitor sandboxes. |
| `src/main/java/com/continuum/platform/ai` | Provider abstraction and adapters (Gemini, Groq, Ollama, OpenAI, Anthropic, stub; only the stub has been run, the others against mock servers), model catalogue, tenant AI policy, budget ledger, routing, circuit breakers, the egress client. |
| `src/main/resources/enrichment/templates` | Versioned prompt templates and output schemas, locked by `templates.lock`. |
| `console` | The operator console (Next.js, TypeScript, Tailwind CSS): a thin client of the REST API. |
| `src/main/resources/db/migration` | Flyway migrations V001 to V041. |
| `ops/db` | Database role provisioning (runs once, outside Flyway). |
| `ops/presenter`, `ops/hardened`, `ops/backup`, `ops/monitoring`, `ops/render` | Local presenter stack, hardened overlay and browser-test runner, encrypted backup and restore rehearsal, local monitor and fault test, Render Free showcase preparation (not deployed). |
| `src/test` | Unit, architecture, PostgreSQL integration, contract and benchmark tests. |
| `docs` | Specification, architecture decisions, Phase 2 design, security review, test and acceptance reports. |
| `tools` | Dependency vulnerability scan script. |

## Technology (ADR-010)

Java 21, Spring Boot 4.1.2, PostgreSQL 16, Spring `JdbcClient` with explicit SQL, HikariCP, Flyway, REST with OpenAPI.
No JPA or Hibernate, no ORM, no message broker, no Python service, no microservices, no vendor AI SDK, no agent
framework, no vector database. The frontend (Next.js and TypeScript) was introduced in Phase 4; AI enrichment runs
in-process in Phase 5 (ADR-020 to ADR-022).

## AI enrichment (Phase 5)

AI is off by default at two levels: the installation (`continuum.ai.enabled`) and each tenant's policy
(`POST /api/v1/ai/policy`, tenant administrators). The `local` profile enables the deterministic stub model so the
whole pipeline runs without keys. Live providers need `continuum.secrets.refs.gemini` or `.groq` (secret references,
never values), catalogue entries approved after a recorded evaluation run, and paid accounts: the free Gemini tier
permits Google to use submitted content and is acceptable for synthetic data only (see
[docs/PHASE5_AI_SECURITY_MODEL.md](docs/PHASE5_AI_SECURITY_MODEL.md) section 7). Production refuses to start with
the stub enabled.
