# CONTINUUM: system architecture (consolidated view)

This is an entry-level map of how the system is put together, written for an engineer who is new to the
codebase and for a technical reviewer. It states what the code does today and links to the detailed
documents instead of repeating them. Where a statement can be checked, the file or test that checks it is
named.

**Status, stated plainly.** The product is verified locally by its own test suite. No CI run has been
observed, it is not hosted anywhere, and no independent security review has been done. Nothing here should be
read as a claim of production readiness. See [PRODUCTION_READINESS.md](PRODUCTION_READINESS.md) for the open
items.

Stack: Java 21, Spring Boot 4.1.2, PostgreSQL 16 with Flyway migrations (V001 to V041), explicit SQL through
`JdbcClient` (no ORM; enforced by a test), and a Next.js 16 console in [`console/`](../console).

Detailed documents this one points to:

| Topic | Document |
|---|---|
| Original architecture, pillars, deployment view | [SYSTEM_ARCHITECTURE.md](SYSTEM_ARCHITECTURE.md) |
| Every architecture decision (ADR-001 onwards) | [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md) |
| Signing keys, signatures, decision records, replay | [CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md](CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md) |
| Model providers, gateway, policy, budget | [AI_PROVIDER_ARCHITECTURE.md](AI_PROVIDER_ARCHITECTURE.md) |
| Domain vocabulary and invariants | [DOMAIN_MODEL.md](DOMAIN_MODEL.md), plain-language version in [DOMAIN_MODEL_EXPLAINED.md](DOMAIN_MODEL_EXPLAINED.md) |
| Tables, roles, end-to-end flows | [DATA_MODEL_AND_FLOWS.md](DATA_MODEL_AND_FLOWS.md) |
| Sign-in, sessions, organisations | [AUTHENTICATION_AND_IDENTITY.md](AUTHENTICATION_AND_IDENTITY.md) |
| Threats and controls | [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md) |

## 1. Component view

```
 Browser                                                   (holds only an httpOnly session cookie)
    |
    v
 +-----------------------------+      bearer token + optional gateway key       +--------------------------+
 | Console (Next.js server)    |  ------------------------------------------>  | API (Spring Boot)        |
 |  - allow-list proxy         |      /api/v1/...   (never reachable by the     |  one JVM, modular        |
 |  - session cookie -> token  |       browser directly in the deployed shapes) |  monolith, REST + JSON   |
 +-----------------------------+                                                |                          |
                                                                                |  platform  memory        |
                                                                                |  integration intelligence|
                                                                                |  investigation assurance |
                                                                                |  enrichment  trust demo  |
                                                                                |                          |
                                                                                |  outbox worker (in JVM)  |
                                                                                +------------+-------------+
                                                                                             |
                    one PostgreSQL 16 database, schemas platform, memory, integration, intelligence,
                    investigation, enrichment, trust, assurance, identity
                    separate logins:  continuum_app   continuum_worker   continuum_payload
                                      continuum_identity   continuum_provisioner   continuum_owner (Flyway only)
                                      continuum_eraser (NOLOGIN, owns the erasure functions)
```

Outside the box: identity providers (OIDC federation), source systems that send events or are read back
(synthetic connectors ship in the repository; Microsoft Entra ID is the one snapshot source written for a real
system, synced manually and tested only against a stub, never against a real directory), model
providers (only through the gateway, only when an operator turns AI on), and an optional AWS KMS key for record
signing.

## 2. Modules and how they depend on each other

All code is under `src/main/java/com/continuum/`. Each module uses the package layers `api` (controllers),
`app` (services and handlers), `domain` (pure rules), `persistence` (SQL). Controllers never touch
persistence; domain packages are pure. Both are ArchUnit rules.

| Module | What it owns |
|---|---|
| `platform` | Command runner, audit chain, authorisation, actors, tenancy, outbox, secrets, identity and sign-in, security filters, the AI gateway and policy (`platform.ai`), the read-only `ExplanationSource` port |
| `memory` | Entities, predicates, bitemporal facts, supersession, conflicts, evidence references, conclusions and staleness flags, entity resolution, erasure, GRC file import |
| `integration` | Source systems, canonical event envelope, encrypted raw payloads, normalisation into facts, connectors and read-back, webhooks in |
| `intelligence` | Rules (data, not code), evaluations, findings and their versions, dry-run and replay, webhooks out |
| `investigation` | Investigations, actions, claims, approvals, verification requirements and results, outcomes, templates, JSON and PDF export |
| `assurance` | Evidence content store, population snapshots, assessments (claims), deterministic control tests, runs and verdicts, human reviews, replay, staleness, reassessment, Entra snapshot source |
| `enrichment` | AI enrichment: context packaging, prompts, validation of model output, advisory results, feedback |
| `trust` | Signing keys, signatures over records, decision records, verification and replay |
| `demo` | Self-service demonstration sandboxes (active only in the demo profile) |

### Dependency direction

Derived from the imports in the source and checked against
[`ArchitectureTest.java`](../src/test/java/com/continuum/ArchitectureTest.java):

```
platform  <-  memory  <-  integration  <-  (intelligence reads integration only through EventProvenanceService)
                  ^            ^
                  +-- intelligence
investigation  -> platform, memory (services), integration (ConnectorService only), intelligence (FindingQueryService only)
assurance      -> platform, investigation (services only)
enrichment     -> platform, memory / intelligence / investigation (read-only classes only)
trust          -> platform, intelligence (ReplayService)
demo           -> everything (wiring for sandboxes)
```

Rules that the build enforces (each is a named `@ArchTest`):

- `platform` depends on no other module. `platform` and `memory` know nothing of `integration`,
  `intelligence`, `investigation` or `enrichment`.
- `integration` does not depend on `intelligence`; the two communicate through the outbox.
  `intelligence` may use exactly one integration class (`EventProvenanceService`, which returns event identity
  and type, never payload).
- Raw-payload cryptography (`integration.security`) and the payload store are private to `integration`.
- `investigation` reaches `integration` only through `ConnectorService` and `intelligence` only through
  `FindingQueryService`. It can never call `FactCommandService`: a claim cannot write a fact.
- `investigation` has no dependency on `..ai..`, `..llm..`, `..enrichment..` or `..modelprovider..`, and none
  on `assurance`.
- `assurance` uses `investigation` only through its services (not its tables or domain), and has no
  dependency on `platform.ai`, `enrichment`, `integration`, `intelligence` or `memory`.
- Nothing outside `enrichment` and `platform.ai` touches the model gateway; only the gateway touches provider
  adapters; no domain module depends on `enrichment`.
- No JPA, Hibernate, Spring Data or in-memory database anywhere.
- Outbound HTTP (`java.net.http`) is allowed only in webhook delivery, the model HTTP client, federated sign-in
  and the Entra source.

What is not covered by a rule (so a reviewer should look by hand): `trust` depends on `intelligence`
(`TrustService` uses `ReplayService`), and `demo` is allowed to see every module. There is no rule that
`trust` is private to anything.

## 3. The command and audit pattern

Every state-changing operation is a command run by
[`CommandRunner.execute`](../src/main/java/com/continuum/platform/command/CommandRunner.java):

1. `TenantTransactions` opens one transaction and sets `app.tenant_id` with `set_config(..., true)` as its first
   statement, so PostgreSQL row-level security applies and the setting disappears at commit. Nested tenant
   transactions are refused.
2. The command body runs. It receives a `CommandScope` (a command id that labels every row written, and a
   place to add audit details: identifiers, counts, hashes, codes, never personal content).
3. On success, [`AuditService.append`](../src/main/java/com/continuum/platform/audit/AuditService.java) writes
   exactly one `platform.audit_record` in the same transaction. A per-tenant advisory lock makes sequence
   numbers gap-free; each record stores the SHA-256 of its predecessor (`AuditHasher`, hash version 1).
4. On denial, rejection or failure the command's transaction rolls back and a record with outcome `DENIED`,
   `REJECTED` or `FAILED` is written in a new transaction, so refused commands are audited and leave no partial
   effects. A duplicate that is recognised is recorded with outcome `DUPLICATE`.

The tenant and the actor of a command come only from the authenticated principal
(`CommandContextArgumentResolver`); a request body cannot supply either. The chain detects modification,
deletion or reordering of records inside it; it cannot by itself detect truncation of the tail or a full
rewrite by someone with database write access (stated in `AuditVerificationResult.LIMITATIONS` and V004).

Reads use `executeReadOnly` (repeatable-read, read-only transaction) and are authorised but not audited as
commands, except where a read is itself sensitive: reading evidence content is a command (section 11 of
[DATA_MODEL_AND_FLOWS.md](DATA_MODEL_AND_FLOWS.md)).

## 4. Authorisation as data

- Policies are rows. A tenant's active policy is its highest `platform.policy_version`; its rules are
  immutable rows in `platform.policy_rule` (role or `*`, action code, ALLOW or DENY, JSON condition on basis,
  actor type, source grant).
- Actions are the `Action` enum in
  [`platform/authz/Action.java`](../src/main/java/com/continuum/platform/authz/Action.java); the string code
  (for example `investigation.template.manage`) is what rules store.
- [`PolicyEvaluator`](../src/main/java/com/continuum/platform/authz/internal/PolicyEvaluator.java) is pure Java:
  any applicable DENY wins; otherwise the lowest-numbered applicable ALLOW; otherwise deny by default.
  [`AuthorisationService`](../src/main/java/com/continuum/platform/authz/AuthorisationService.java) reads roles
  fresh inside the command's transaction and remembers decisions only for that transaction.
- New tenants copy `platform.policy_template_rule` (a global table) at provisioning
  (`platform.provision_tenant`). Existing tenants receive new template rules only through the audited
  `platform.roll_out_policy_template`, which creates a new policy version, an insert-only
  `platform.policy_rollout` row and an outbox event that `PolicyRolloutAuditHandler` turns into an audit record.
- Roles are appended, never deleted: revocation is a `REVOKE` row in `platform.actor_role_event`. The
  product roles (Organisation owner, Administrator, GRC manager, Risk analyst, Investigator, Auditor) are
  bundles of policy roles; they add no rule of their own.
- Separation of duties is partly in policy (for example the AI actor `ai_system` is explicitly denied every
  action it does not need, tested by `AiActorPolicyIT`) and partly in service code (a claimant cannot verify,
  a requester cannot approve, a submitter cannot review; see
  [DOMAIN_MODEL_EXPLAINED.md](DOMAIN_MODEL_EXPLAINED.md)).

## 5. Tenancy and database roles

Detail and the grant matrix are in [DATA_MODEL_AND_FLOWS.md](DATA_MODEL_AND_FLOWS.md). In short:

- One database, one set of tables, `tenant_id` on every tenant row, row-level security enabled **and forced**
  on every table that has `tenant_id`.
- The login named by [`ops/db/00-roles.sql`](../ops/db/00-roles.sql) is a different role for each capability:
  `continuum_app` (runtime, no UPDATE or DELETE on any application table), `continuum_worker` (claims outbox
  rows across tenants, nothing else), `continuum_payload` (reads encrypted payloads and sealed evidence,
  nothing else), `continuum_identity` (the `identity` schema only), `continuum_provisioner` (calls
  `platform.provision_tenant` and the policy rollout), `continuum_owner` (migrations), `continuum_eraser`
  (NOLOGIN; owns the controlled erasure and purge functions).
- [`DataSourceConfig`](../src/main/java/com/continuum/platform/config/DataSourceConfig.java) builds one pool per
  role (app, worker, payload); the identity pool is not a `DataSource` bean so nothing can inject it by type.
- [`DatabaseSecurityVerifier`](../src/main/java/com/continuum/platform/security/DatabaseSecurityVerifier.java)
  runs at startup (stops the application unless `continuum.startup.verify-database-roles=false`) and on the
  readiness probe. It checks that the app role is not a superuser, has no `BYPASSRLS`, owns no table, holds no
  UPDATE, DELETE or TRUNCATE on any table of the application schemas, cannot read `integration.raw_payload`,
  cannot use the `identity` schema; that every table with `tenant_id` has RLS enabled and forced; and that the
  payload role is similarly narrow.

## 6. Outbox and workers

Cross-module reactions and anything slow go through a transactional outbox (`platform.outbox`, ADR-005).

- A command writes an outbox row in its own transaction with `OutboxPublisher.publish`; the event exists if and
  only if the command committed. An event can carry a future `available_at` (this is how a due date, a risk
  acceptance expiry or a periodic re-check is scheduled without a scheduler).
- [`OutboxWorker`](../src/main/java/com/continuum/platform/outbox/OutboxWorker.java) claims rows through
  `continuum_worker` (`FOR UPDATE SKIP LOCKED`, one pending event per partition key per batch), then runs the
  registered `OutboxHandler` for the event type inside a tenant transaction on the application connection, as
  the tenant's internal system actor `system:continuum` (or `system:continuum-ai` for AI handlers), authorised
  under the handler's `requiredAction()`. The `(consumer, event)` pair is written to `platform.processed_event`
  in the same transaction, so delivery is at-least-once and the effect is once.
- Failures retry with exponential backoff; after `max-attempts` (default 5 in `application.yml`) the event is
  `DEAD`, stays visible through `/api/v1/outbox` and metrics, and the handler's `onDead` closes any state it
  owns.
- Two lanes (ADR-023). `CORE` carries deterministic work. `EXTERNAL` carries handlers that wait on a remote
  service (model calls, webhook delivery, signature creation); it has its own threads and per-tenant limit so a
  slow remote service cannot delay finding creation. `TwoPhaseOutboxHandler` splits such a handler into
  prepare (transaction), call (no transaction, no tenant context), complete (transaction).
- Ordering per partition key holds for one worker instance; running several API instances against one database
  is not something this release claims to support.

Registered event types, by module: `integration.event.received` (normalise), `memory.fact.recorded` and
`memory.fact.superseded` (rule evaluation; staleness flagging), `memory.conclusion.flagged`,
`memory.match.decided`, `intelligence.evaluation.due`, `integration.health.changed`,
`intelligence.finding.recorded` (AI trigger), `intelligence.finding.changed` and
`intelligence.webhook.deliver` (webhooks), `investigation.verification_due`,
`investigation.verification_retry_due`, `investigation.risk_acceptance_expired`,
`investigation.reverification_due`, `trust.signature.requested`, `trust.decision.capture`,
`platform.policy.rolled_out`, and the enrichment invoke event.

## 7. The console as a server-side proxy

The console is a Next.js application whose server is the only thing that talks to the API in the deployed
shapes.

- The browser holds one signed, httpOnly, same-site cookie (`ct_session`). The bearer token used against the
  API stays on the console's server (resolved from the cookie in
  [`console/src/lib/server/session.ts`](../console/src/lib/server/session.ts)) and is never sent to page
  scripts.
- All API traffic goes through
  [`console/src/app/api/backend/[...path]/route.ts`](../console/src/app/api/backend/%5B...path%5D/route.ts).
  It refuses any method and path not matched by the allow-list in
  [`console/src/lib/proxy-policy.ts`](../console/src/lib/proxy-policy.ts) (GET, POST and PUT patterns with UUID
  and name constraints; no DELETE). Non-GET calls also need the `x-continuum-console: 1` header and a same-host
  `Origin`. It adds `Authorization: Bearer <token>` and passes status and body through unchanged.
- It contains no authorisation logic: the API decides. A path missing from the allow-list is simply not
  reachable from the console, which keeps it from being a general tunnel into the API.
- Binary results are JSON by design: investigation PDF export and evidence content come back base64-encoded
  with their SHA-256, so the proxy only ever forwards text.
- `ApiGatewayKeyFilter` ([platform/security](../src/main/java/com/continuum/platform/security/ApiGatewayKeyFilter.java))
  is opt-in for hosts where the API's address is public (no private network between console and API). When
  `continuum.security.gateway-key-ref` is set, every request needs header `X-Continuum-Gateway-Key` equal to a
  secret of at least 32 characters (constant-time compare) or gets a bare 404; only the three health probes
  are open. The console sends it from `CONSOLE_API_GATEWAY_KEY`. It adds a check and relaxes none.
- Identity endpoints (`/api/v1/identity/**`) answer only calls carrying the console key
  (`ConsoleKeyFilter`).
- There is also a demo-only harness proxy (`api/harness`) and sandbox sign-in; they exist only in demo mode.

## 8. The AI boundary

AI is advisory and has no path into deterministic state. This is enforced in three independent ways.

1. **Build time (ArchUnit).** `nothingDependsOnEnrichment`, `domainModulesDoNotUseAi`,
   `noAiCodePathCanTransitionAnInvestigation`, `enrichmentReadsOtherModulesThroughReadOnlyClassesOnly` (a short
   list of read services only), `enrichmentNeverRegistersEvidence`, `enrichmentDoesNotUseIntegration`, and
   `enrichmentHasNoPathToAssurance` (`com.continuum.enrichment..` must not depend on `com.continuum.assurance..`).
   Assurance reaches the explanation feature only through the read-only port
   `platform.explain.ExplanationSource`, which has no write method.
2. **Authorisation.** AI runs as its own actor `system:continuum-ai`, which may hold only the role `ai_system`
   (a trigger, V023, reserves the role and the actor for each other). The policy template gives it
   `enrichment.system` and a few reads and an explicit DENY on every other action (V023, V029, V033, V034,
   V037). Known limit: it uses the same database login (`continuum_app`) as the rest of the application, so
   the separation is the authorisation layer and the build rules, not PostgreSQL privileges.
3. **Data flow.** Model calls go only through `ModelGateway` (kill switches, tenant policy, model choice from
   the approved catalogue, budget reservation, circuit breakers), outside any database transaction, on the
   external lane. Output is stored only in the `enrichment` schema after validation (every statement must cite
   an alias the packager issued, or be marked a hypothesis). Context packages hold aliases and redactions, not
   raw personal values. Enrichment results are labelled advisory and can be marked potentially outdated when a
   cited fact is superseded.

Details: [AI_PROVIDER_ARCHITECTURE.md](AI_PROVIDER_ARCHITECTURE.md), ADR-020 to ADR-022 and ADR-033.

## 9. Cryptographic trust

Twelve record types are signed (ES256) after commit: evidence references, claims, verification results,
approvals, outcomes, enrichments, enrichment feedback, decision records, assurance evidence items, assessment
versions, assurance runs and assurance reviews. A database trigger (`trust.request_signature`, V027 and V029)
writes an outbox event in the same transaction as the record, so no write path can skip it; the
`trust.sign` handler (two-phase, so a KMS call never holds a transaction) computes and stores the signature.
Signing is therefore asynchronous: a record exists briefly before its signature does. A valid signature shows
that the record has not changed since signing and was signed with that key; it does not show the record is
correct. Local keys or AWS KMS are the two backends. See
[CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md](CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md).

## 10. Deployment shapes

All are Docker Compose files; none is deployed by this repository.

| Shape | Files | What it is |
|---|---|---|
| Local development | [`docker-compose.yml`](../docker-compose.yml) | PostgreSQL only; run the API with the `local` profile and the console with `npm run dev` |
| Demo | [`ops/demo/docker-compose.demo.yml`](../ops/demo/docker-compose.demo.yml), Caddyfile | Profile `demo`: postgres, `db-roles` job, api, console, Caddy proxy. Only the proxy publishes ports (80, 443); the API and database are on an internal network. Each visitor gets a sandbox tenant with fictional data; `DemoGuard` refuses to start if real identity configuration is present |
| Product (isolated, throwaway) | [`ops/product/docker-compose.product.yml`](../ops/product/docker-compose.product.yml) | Profile `product`: product sign-in (own access tokens, organisations, MFA), stub AI model only. The console listens on the loopback only. Used to exercise the product end to end |
| Hardened overlay | [`ops/hardened/docker-compose.hardened.yml`](../ops/hardened/docker-compose.hardened.yml) | Applied on top of the product or demo file: read-only root filesystem, all capabilities dropped (one added for the proxy), no-new-privileges, non-root, CPU, memory and process limits, writable tmpfs only where inventoried. Local only. See [AP_4_HARDENED_STACK.md](AP_4_HARDENED_STACK.md) |

In every shape the roles in `ops/db/00-roles.sql` are created once by a `db-roles` job before Flyway runs, with
passwords from the environment; Flyway runs as `continuum_owner`; the application logs in as the narrower roles.
The profile `prod` adds required issuer and audience settings and fails to start if any credential is missing.
Deployment and environment details: [DEPLOYMENT_GUIDE.md](DEPLOYMENT_GUIDE.md),
[ENVIRONMENT_CONFIGURATION.md](ENVIRONMENT_CONFIGURATION.md).

## 11. Recent additions (uncommitted; checkpoint 496925b)

Each is covered by an integration test named below. Each test was run and passed in the validation round of 2026-12-13 (results in [RELEASE_READINESS_REPORT.md](RELEASE_READINESS_REPORT.md)).

| Addition | Where | Test |
|---|---|---|
| Investigation templates (V037, rules 381 to 387) | `investigation/app/TemplateService`, `TemplateRepository`, `InvestigationTemplateController` | `InvestigationTemplateIT` |
| Periodic re-verification (timing kind `periodic`) | `VerificationService.schedulePeriodic` and `reverify`, handler `InvestigationHandlers.PeriodicReverification` | `PeriodicReverificationIT` |
| PDF export of an investigation (Apache PDFBox 3.0.8; the JSON export stays authoritative) | `InvestigationPdfRenderer`, `InvestigationExportService.exportPdf`, `GET /api/v1/investigations/{id}/export/pdf` | `InvestigationPdfExportIT` |
| GRC file import (`POST /api/v1/memory/imports`) | `memory/app/GrcImportService`, `ImportController` | `GrcImportIT` |
| Optional gateway key for the API | `platform/security/ApiGatewayKeyFilter` | `ApiGatewayKeyFilterTest` |
| Scheduled connector polling (FR-C-08) | `integration/app/ConnectorPollScheduler` | `ScheduledConnectorPollingIT` |
| Tenant role and permission administration (V039) | `platform/authz/TenantPolicyService`, `platform/api/PolicyController`, `ActorMembershipService.setCustomRoles` | `TenantPolicyAdministrationIT` |
| Two-person verification rule | `VerificationService.attest` | `VerificationIndependenceIT` |
| Draft action descriptions (V040) | enrichment capability `DRAFT_ACTIONS`, template `draft_actions/v1` | `EnrichmentPipelineIT` |
| Investigation webhooks (V041) | `intelligence/app/WebhookHandlers.InvestigationChanged`, `InvestigationSupport.transition` publishes `investigation.changed` | `WebhookDeliveryIT` |
| Per-tenant data keys | `platform/secret/TenantKeys`, `SecretBox`, `integration/security/PayloadCipher` | `TenantKeysTest`, `PayloadCipherTest` |
| Per-tenant metrics and trace observations | `platform/tenancy/TenantTransactions`, `intelligence/app/EvaluationService`, `ModelGateway` | `ObservabilityIT` |

## 12. Known limits worth knowing before reading further

- Single JVM: the payload and evidence isolation is enforced by database roles and build rules, but a code
  change that injected the payload pool elsewhere would be caught by tests and review, not by the process
  boundary.
- The audit chain has no external anchor yet (ADR-006 names it as a later step).
- Erasure clears content in live tables; it does not reach backups, WAL, replicas or logs.
- Outbox ordering holds for a single worker instance.
- Hosting, CI and an independent security review are all still to be done.
