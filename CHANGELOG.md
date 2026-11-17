# Changelog

All notable changes to CONTINUUM. Dates are in ISO format. This project has no released version yet; Phase 2 is
conditionally accepted and Phase 3 is accepted (2026-11-14) with a documented product-owner waiver of P3-AC-09 (no independent usability session). Phase 4 is accepted (2026-11-15) with a documented product-owner waiver of P4-AC-09 and deferred additive backend improvements. Phase 5 is implemented (2026-11-16) and awaits acceptance. Section versions below are **specification** versions; the build version in
`pom.xml` (0.1.0-SNAPSHOT) is separate.

## [0.7.0] - 2026-11-18 - Product evolution: identity, cryptographic trust, AI providers, workspace, CI/CD

### Added
- **Product identity** (V025, V026; docs/AUTHENTICATION_AND_IDENTITY.md): built-in accounts (Argon2id), authenticator
  MFA (TOTP) with recovery codes, lockout, server-side sessions (30 min idle, 12 h absolute, revocation effective within
  15 s), CONTINUUM-issued five-minute ES256 access tokens per membership, OpenID Connect sign-in (Entra ID, Google,
  generic; PKCE, state, nonce), organisations, invitations, organisation switching, six product roles as bundles of the
  existing policy roles, role removal and member suspension without deleting history, first-administrator bootstrap,
  e-mail (SMTP, or disabled with links shown to administrators). Identity data is reachable only by the new
  `continuum_identity` login.
- **Cryptographic trust** (V027; docs/CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md): ECDSA P-256 signatures over a canonical
  form of evidence, claims, verification results, approvals, outcomes, AI recommendations, human reviews and decision
  records, requested by database triggers; local key store or AWS KMS; key registry with rotation and revocation;
  verification with tamper and erasure detection; public keys published; replayable decision records with replay that
  re-checks fingerprints and signatures and re-runs deterministic rules (never the AI model).
- **AI providers** (V028; docs/AI_PROVIDER_ARCHITECTURE.md): OpenAI and Anthropic adapters; organisation-held,
  write-only, sealed provider keys with rotation and revocation; connectivity test; usage view.
- **Workspace** (console): product sign-in, MFA, organisation selection and switching, invitations, password reset,
  registration (when enabled); new screens for evidence, change intelligence, AI recommendations, decision records,
  cryptographic verification, integrations, organisation settings, users and roles, AI providers, security and signing.
- **CI/CD** (docs/CICD_ARCHITECTURE.md): image builds, Trivy scan, browser tests of the reviewer demo and of an isolated
  product environment on every push; automatic reviewer-demo deployment from `main` after green CI through GitHub OIDC
  and a restricted SSM document; host deployment with locking, sequential builds, migration-downgrade refusal, health
  and HTTPS checks, revision tracking and automatic application rollback.
- Tests: IdentityIT, OidcIT, TrustIT, TrustCryptoTest, AiCredentialIT, NewProviderAdaptersTest, MigrationUpgradeIT,
  console e2e `20-product.spec.ts`.

### Changed
- `main` fast-forwarded to the Phase 5 line (no rewritten history).
- Authentication refuses suspended actors; role resolution honours revocations.
- The reviewer demo signs its records with a local key (new variable `CONTINUUM_TRUST_SIGNING_KEY`).

### Not done
- The authenticated product is not hosted (hosting deferred); it runs only in isolated test environments.
- No live AI provider call, no real SSO tenant, no SMTP, no KMS key (external credentials not supplied).
- Three blueprint AI capabilities (investigation summary, evidence interpretation, next steps) not implemented.
- Real vendor connectors (HRIS, IdP, cloud, ITSM, GRC, SIEM) not implemented.

## [0.6.2] - 2026-11-17 - Self-service reviewer demonstration (not deployed)

### Added
- **Public product introduction** (`/`) and **demonstration introduction** (`/demo`), with no account needed. The dashboard moved to `/dashboard`.
- **Demonstration sandboxes** (ADR-024, package `com.continuum.demo`): one isolated tenant per visitor, provisioned by the `continuum_provisioner` login and seeded by `DemoScenario` through the real services. The developer environment uses the same seeder.
- **Access:** two anonymous endpoints, existing only with `continuum.demo.enabled`, with rate and capacity limits. A sandbox secret buys tokens for nine predefined personas only.
- **Supporting pieces:**
  - `DemoGuard` refuses the `prod` profile or a real identity provider;
  - a warm pool;
  - synthetic identity-provider controls per sandbox.
- **Console:**
  - the DEMO strip (persona switch, guided tour, start again, exit);
  - a 14-step guided tour;
  - sandbox sessions with server-side tokens;
  - a per-address start limit;
  - a single-step exit.
- **Deployment preparation:**
  - the `demo` profile;
  - `Dockerfile` and `console/Dockerfile`;
  - `ops/demo/` (compose, Caddy TLS, key generation, reset);
  - `docs/DEMO_GUIDE.md` and `docs/AWS_DEPLOYMENT_PLAN.md`;
  - P5-AC-08 reviewer instructions.
- **Tests:**
  - `DemoSandboxIT` (3);
  - `DemoGuardAndLimitsTest` (2);
  - `09-public-demo.spec.ts` (6, including the guided path from approval to verified closure);
  - console unit tests for incomplete demonstration cookies and the start limit.

### Changed
- An incomplete demonstration cookie is never read as another kind of session.
- The guided tour stays open across pages until the visitor closes it.

### Not done
- Not deployed.
- Container images not built here (offline).
- No live AI provider.
- No console sign-in through an organisation's identity provider.

## [0.6.0] - 2026-11-16 - Phase 5: AI Enrichment and Complete Product Demonstration (implemented; acceptance awaits the product owner)

### Added
- **AI enrichment, advisory and cited:** consequence analysis, similar earlier cases (deterministic structured scoring, no embeddings), scope suggestions and, on request, a draft closing narrative. Statements are CLAIMs citing the context package or labelled HYPOTHESES; everything else is discarded and counted. AI never changes severity, findings, investigations, approvals, verification, outcomes or facts (no code path, explicit policy denials, behavioural test).
- **Context packages** built from memory under tenant isolation: allow-listed fields, personal values pseudonymised or redacted by tenant policy (never sent), no raw payloads, no internal identifiers, human-entered investigation text and evidence text excluded unless the tenant and the operator both allow it, names, titles and descriptions of organisation records sent only as scrubbed, capped text marked untrusted, typed aliases, SHA-256 of what was sent, redaction report.
- **Provider layer** (`platform.ai`): Gemini and Groq over plain HTTPS (no SDK), optional Ollama, deterministic stub with fault modes; model catalogue with pinned ids and approval status; deterministic routing with fallback, circuit breakers and bounded retries; one egress client (HTTPS, exact host, no redirects).
- **Two-phase outbox execution:** prepare and complete in short tenant transactions, the model call with no transaction; leases, `OUTCOME_UNKNOWN`, fencing of acknowledgements; kill switches re-checked before persisting.
- **Tenant AI policy and budgets:** versioned, audited policy with the tenant kill switch, providers, routes and capability switches; monthly token and cost caps with reservation before every call and conservative settlement under uncertain outcomes; near-limit and exhausted states with visible notices.
- **Explainability trace and feedback:** provenance per enrichment; trace with the package as sent, routing, validation report, usage and every attempt; raw output for auditors only; human ratings and corrections, insert-only.
- Migration V023; AI system actor `system:continuum-ai` with the reserved role `ai_system`; 75 policy template rules (54 explicit DENYs: each of the 53 actions the AI actor may not perform, and `enrichment.system` for every human role); 9 REST operations (72 in all); 13 ArchUnit rules (44 in all); the source scan `NoRawPayloadAccessInAiTest`.
- Console: finding detail with the AI panel and citations, trace drawer, rating, scope suggestions, draft narrative, budget notice, potentially-outdated page, AI settings; 9 browser tests against the real backend with the stub model.
- Console: **organisational memory** explorer (an entity's facts now, as they were, or as they were known; incoming and outgoing relationships; superseded and learned-later facts; per fact its source, basis, validity, evidence, dependencies, supersessions and conflicts); the finding page shows the rule's relationship path (why the finding exists) and links a recurrence to the earlier finding; governance records are shown by their recorded names; 2 browser tests.
- Demonstration environment: Northwind Assurance's governance context (systems, controls, risks, a policy, obligations, ownership, a unit) recorded by a named GRC analyst before anyone leaves; the demo identity provider can enable an account again, so a recurrence (a new finding linked to the earlier one) can be shown live; the browser scenario covers it.
- Console hardening for access beyond the developer's machine: signed session cookie (`CONSOLE_SESSION_SECRET`), demo access code (`CONSOLE_DEMO_ACCESS_CODE`), Content-Security-Policy, Permissions-Policy and HSTS headers. [docs/DEPLOYMENT_AND_DEMO.md](docs/DEPLOYMENT_AND_DEMO.md): how to run and show CONTINUUM.

### Fixed
- The finding page crashed in the browser (it read finding ids from the investigation list, which does not carry them); found by the first run of the AI browser tests.
- Documentation: the free-text guarantee was overstated. Human-entered and evidence text are excluded by default; names, titles and descriptions of organisation records are always sent as scrubbed, capped, untrusted text. Prompt injection through them is mitigated, not eliminated.
- `SignatureUseCaseIT` (AC-01 to AC-12 in one run with AI), the demonstration transcript with the AI section, `EvaluationHarnessIT` (profile `evaluation`), `.github/workflows/ci.yml` (stub only, no secrets).
- Documents: PHASE5_ACCEPTANCE_REPORT, PHASE5_TEST_REPORT, PHASE5_SECURITY_REVIEW, PHASE5_EVALUATION_REPORT, PHASE5_RELEASE_NOTES; SEC-44 amended; ADR-020 to ADR-022 accepted and implemented.

### Not done
- P5-AC-02 NOT RUN (no live-provider run; needs paid access); P5-AC-08 HUMAN VERIFICATION PENDING (no reviewers yet); no model approved; CI workflow not executed (not pushed).

## [0.5.0] - 2026-11-14 - Phase 4: Persistent Investigation and Independent Verification (accepted 2026-11-15 with a documented waiver of P4-AC-09; tag `phase4-complete`)

### Added
- **Investigations** created from findings (a finding belongs to at most one), with owner, scope and hypothesis as insert-only versions, a timeline, point-in-time reads (`asOf`) and a JSON export validated by a published schema (`docs/api/investigation-export.schema.json`).
- **Remediation actions and claims:** a claim is an assertion by its assignee and writes no fact to memory; high and critical impact actions need an approval whose decision package is hashed and cannot be edited.
- **Independent verification:** connector read-back (recorded as an observed fact), human attestation with cited evidence, method preference with an approved exception, independence rules, retry and escalation of inconclusive results through delayed outbox events.
- **Outcomes and reopening:** closure as resolved is impossible unless every required verification is verified; risk acceptance needs a separate approver, a justification and an expiry and reopens the investigation when it expires; authorised people can reopen, and the earlier closure stays in the history.
- Separation of duty enforced in the services (SEC-50, 51, 52), new roles `action_owner`, `verifier`, `approver`, `risk_acceptor`, 28 policy template rules (existing tenants receive them through the audited policy rollout), migration V022, 21 REST operations (63 in all).
- `docs/demo/SIGNATURE_DEMONSTRATION.md`: a deterministic transcript of the signature scenario, checked by a test that runs it twice in two tenants. No AI was involved in Phase 4. *(Note 2026-11-17: in Phase 5 the same file was regenerated and now includes the AI enrichment run on the deterministic stub.)*
- 453 tests in the verified build (190 unit and architecture, 263 integration), 31 ArchUnit rules.

### Operator console (added to 0.5.0, 2026-11-15)
- `console/`: a minimal operator console (Next.js, TypeScript, Tailwind CSS), a thin client of the REST API with an allow-listed server-side proxy; dashboard, findings, investigations (ownership, scope, hypothesis, state, timeline, point-in-time view), claims, approvals with the fixed decision package, verification, outcomes, audit and export. No backend behaviour changed; no AI.
- Test-side: `ConsoleEnvironmentIT` and the `console` Maven profile (not part of the normal build), `ops/console/` scripts. 14 unit tests and 36 browser tests against the real backend; backend regression unchanged at 453 tests.
- P4-AC-09 is WAIVED by the product owner (2026-11-15; not a usability pass; run sheet kept: `docs/usability/P4_AC_09_RUNSHEET.md`). Backend findings M1 to M7 are DEFERRED: `docs/CONSOLE_SCOPE_AND_API_MAPPING.md`.
- Phase 4 acceptance report: `docs/PHASE4_ACCEPTANCE_REPORT.md` (accepted with a documented product-owner waiver of P4-AC-09 and deferred additive backend improvements).

### Known limitations
Operator console and P4-AC-09 not built; verification timing is immediate only, the two-person rule and periodic re-verification are not available; scoped roles are not implemented; see [docs/PHASE4_IMPLEMENTATION_PLAN.md](docs/PHASE4_IMPLEMENTATION_PLAN.md) section 7.

## [0.4.0] - 2026-11-12 - Phase 3: Continuous Change Intelligence (accepted 2026-11-14 with a documented product-owner waiver of P3-AC-09)

### Added
- **Event ingestion:** CloudEvents-compatible canonical envelope with strict validation and compatibility rules; source
  registry bound to a system actor; authenticated API ingestion (ingest scope, source scope, registered actor) and
  HMAC-signed webhooks with bounded timestamps, replay handling and rate limiting; idempotent, durable, acknowledged only
  after commit; processing log, failure classes, retries and dead letters; refusals recorded as metadata only.
- **Raw payload protection:** AES-256-GCM with per-payload nonces and authenticated additional data, key reference and
  version stored, a secret-provider interface, production start-up guards, audited access for `integration_admin` and
  `auditor_readonly`.
- **Normalisation:** versioned declarative mappings from seven person and identity event types to observed facts, with an
  exact event-to-fact link; late events bounded so they cannot overwrite newer state.
- **Entity resolution:** deterministic candidate generation and classification (exact, strong, ambiguous, weak, none); only
  an exact source-issued identifier links automatically; review API; no merge operation.
- **Rules and findings:** declarative non-Turing-complete rules with a validating parser and a pure evaluator; five
  built-in rules; delayed time-based evaluation; consequence analysis as linkage with explicit unknowns; findings with
  immutable versions, deduplication, freshness statements, derived conclusions that use Phase 2 staleness propagation.
- **Dry-run and replay** with result hashes and a database-enforced zero-live-mutation check.
- **Connectors:** read-only contract v1; synthetic HRIS and identity provider; read-back; health probes and health-driven
  reassessment.
- **Outbound finding webhooks:** HMAC signing, destination allowlist, SSRF protection, retry with backoff, idempotent delivery.
- **Platform:** `memory.fact.recorded` events; `integration_admin`; 42 new policy template rules; audited policy rollout for
  existing tenants; outbox worker drains a backlog; handlers can act as the system actor.
- **Migrations V011 to V021.** V019 replaces `fact_by_object` with `(tenant_id, object_entity_id, predicate)`; V020 moves the encrypted raw payload to `integration.raw_payload`, readable only by a new database role `continuum_payload` (**re-run `ops/db/00-roles.sql` with the new `__PAYLOAD_PASSWORD__` placeholder on an existing database before upgrading**; new settings `continuum.database.payload.*`); V021 publishes `platform.policy.rolled_out` so a policy rollout is a record in the hash-chained audit log. 24 new API operations (42 total); the 13 Phase 2 paths and schemas are unchanged.
- **Tests and tooling:** ArchUnit rules for the new modules (24 in all; 426 tests in the final build), a raw-payload source scan, contract tests for all
  42 operations, cross-tenant cases for every new endpoint, an ingestion benchmark harness.
- **Documents:** Phase 3 plan, implementation, database design, security review, test report, acceptance report, rule
  authoring guide, usability session procedure; ADR-017, ADR-018, ADR-019.

### Changed
- **Release (2026-11-14):** Phase 3 closed by the product owner with a documented waiver of P3-AC-09; connector contract v1 frozen (2026-11-13); release tag `phase3-complete` (and `connector-contract-v1`). See docs/PHASE3_P3_AC_09_DISPOSITION.md and docs/PHASE3_ACCEPTANCE_RECORD.md.
- **Completion pass:** evaluation reads ask for one predicate (`Snapshot.entries(entity, incoming, predicate)`, `MemoryQueryService.queryWithinCommand`, `FactRepository.pointInTime`), proven identical to the unrestricted read (`PredicateReadEquivalenceIT`); the full 9,000,000-event dry-run completes (run R12-C, 360 slices, every assertion). **Fixed:** an incoming read of a many-valued relationship collapsed different subjects into one entry; the envelope's `correlationid` did not reach the outbox rows. Raw payloads can no longer be read by the application database role. The benchmark harness can attach to an already loaded history (`BENCH_EXTERNAL_DB_URL`).
- The outbox worker keeps claiming batches while a full batch is returned (it previously did one batch per interval).
- Acceptance closure: the outbox worker processes a claimed batch with tenant affinity (`continuum.outbox.parallelism`, default 6 in `application.yml`); pools are 20 (application) and 8 (worker), with two idle connections; `ReplayService.dryRunSliced` (audited start, per-slice and finish commands; the API dry-run is unchanged); a bulk change-history loader and a full-volume benchmark (tagged, outside the normal build); a hosted P3-AC-09 session environment (`usability` profile). Tests: 406 (175 unit, 231 integration).
- `ContinuumAuthentication` carries token scopes; `EntityService`, `FactCommandService` and `MemoryQueryService` gained
  in-command variants; `StalenessHandler` announces flagged conclusions.

### Known limitations
See [docs/PHASE3_SECURITY_REVIEW.md](docs/PHASE3_SECURITY_REVIEW.md) and [docs/PHASE3_ACCEPTANCE_REPORT.md](docs/PHASE3_ACCEPTANCE_REPORT.md):
raw payloads are outside erasure and share one key reference; no secrets manager or KMS; the payload and application pools share one JVM; entitlement revocation unsupported; the independent rule-authoring usability session was not held (P3-AC-09 WAIVED by the product owner; no independent usability success is claimed; a self-run rehearsal found that the session task's last step cannot be completed as the environment is built); a dry-run does not checkpoint (an interruption restarts it; follow-up task recorded); the connector contract v1 was frozen by product-owner decision on 2026-11-13 (tag pending the merge) and D-7 and ADR-019 were accepted, with the causation identifier (CC-2) deferred; no real connectors.

## [0.3.0] - 2026-11-12 - Phase 2: Persistent Memory Core and Platform (implemented, awaiting acceptance)

### Added
- **Application foundation:** Spring Boot 4.1.2 / Java 21 modular monolith with `platform` and `memory` modules;
  Maven with Enforcer rules (Java 21 only; no Hibernate, JPA or in-memory databases); validated configuration with
  `local` and `prod` profiles; health and readiness endpoints; RFC 9457 problem responses; correlation ids;
  structured logging in production.
- **PostgreSQL foundation:** database roles script (`ops/db/00-roles.sql`); Flyway migrations V001 to V010;
  HikariCP pools for the application and worker roles; startup self-check that refuses to run with an unsafe role.
- **Tenant isolation:** forced row-level security on every tenant table; transaction-local tenant context;
  fail-closed and fail-loud behaviour; tenant resolved from a validated token claim; operator-only provisioning
  function.
- **Persistent memory:** immutable bitemporal facts; insert-only supersession recording the overlap interval;
  conflict records; basis precedence (`observed > derived > asserted > inferred`) with same-source supersession for
  equal rank; point-in-time reads in four modes; provenance on every fact; evidence metadata (no blob store);
  conclusion dependencies and staleness flags; 13 entity types and a predicate catalogue.
- **Write path:** authorisation by basis and source grant, validation, idempotency, supersession, outbox event and
  audit in one transaction.
- **Audit:** per-tenant hash chain with deterministic canonical details and a verification endpoint; one record per
  command including denied, rejected and failed commands.
- **Authorisation:** policy-as-data evaluated by a pure, deterministic Java evaluator; default deny; DENY overrides.
- **Controlled erasure:** narrowly scoped database function, authorised role, audited.
- **Transactional outbox:** atomic with the business write; worker with its own least-privilege role; retry with
  backoff; dead-event visibility; idempotent consumption.
- **REST API:** 14 operations under `/api/v1`, OpenAPI with a committed snapshot.
- **Tests:** unit, architecture (12 ArchUnit rules), PostgreSQL integration, adversarial tenant isolation, reference-model
  differential, audit tamper, erasure, outbox, API contract; benchmark harness and deterministic synthetic data generator.
- **Tooling:** Spotless formatting check; SpotBugs; OSV dependency scan script.
- **Documentation:** Phase 2 implementation notes, database design, security review, test report, acceptance report;
  README.

### Changed
- ADR-002 (immutable facts, insert-only supersession), ADR-006 (limits of the hash chain stated), ADR-011 (policy-as-data
  through a central Java boundary; no policy engine), ADR-014 (precedence algorithm) revised to the decisions approved in the
  Phase 2 directive. Decisions D-1, D-3, D-4, D-5 and D-6 recorded as approved.
- Domain model and system architecture updated: supersession is a separate insert-only record, not a field of the fact.
- NFR-01 wording corrected: a hash chain alone does not detect tail truncation or a consistent rewrite.

### Fixed during implementation (found by the tests)
- Advisory-lock statements read a `void` result as a number, which would have failed every command.
- Controllers returned persistence row types (caught by an architecture rule); read models moved to the domain package.
- OpenAPI did not declare JSON responses, the 201/200 duplicate response, or nullable fields (caught by contract tests);
  controllers now declare JSON, both responses are documented, and absent optional values are omitted.

### Final audit corrections (2026-11-12)
- **Security:** `ProductionAuthenticationGuard` refuses to start the production profile without a token issuer and a
  non-blank audience (a blank audience silently disabled audience validation). Tests: `ProductionJwtDecoderTest` (6),
  `ProductionAudienceJarIT` (3). Full build: 279 tests, 0 failed.
- **Documentation:** P2-AC-05 clarified (data volume versus event rate; what the benchmark does and does not prove);
  recorded-time semantics documented; erasure limits stated uniformly; specification headers aligned to 0.3.0.
  P2-AC-05 remains PARTIAL.

### Not implemented (by decision)
AI and LLM integration, change-intelligence rules, investigations, production connectors, frontend, dashboards, a GRC
register, write-back, a blob store, a message broker, audit anchoring, dedicated tenancy.

### Known limitations
See [docs/PHASE2_SECURITY_REVIEW.md](docs/PHASE2_SECURITY_REVIEW.md) (erasure and backups, hash-chain limits, no real
identity provider) and [docs/PHASE2_ACCEPTANCE_REPORT.md](docs/PHASE2_ACCEPTANCE_REPORT.md).

## [0.2.1] - 2026-11-12 - Phase 1 documentation
- Specification v0.2.1: five-phase roadmap with two post-build milestones; Java 21 and Spring Boot approved; Phase 2
  Stage 1 review.

## [0.2.0] - 2026-11-12 - Phase 1 decision update
- ADR-010 finalised; roadmap reconciled.

## [0.1.0] - 2026-11-12 - Phase 1 documentation
- Nine specification documents.
