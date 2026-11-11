# CONTINUUM — Phase 2 Implementation Notes

| Field | Value |
|---|---|
| Document | PHASE2_IMPLEMENTATION.md |
| Status | Describes what was built in Phase 2 and how to operate it |
| Baseline | Specification v0.2.1 (repository baseline commit `2f9e8bc`) plus the Phase 2 execution directive. Phase 2 advanced the specification to v0.3.0 (MASTER_PRODUCT_SPEC section 15). |
| Related | [PHASE2_DATABASE_DESIGN.md](PHASE2_DATABASE_DESIGN.md), [PHASE2_SECURITY_REVIEW.md](PHASE2_SECURITY_REVIEW.md), [PHASE2_TEST_REPORT.md](PHASE2_TEST_REPORT.md), [PHASE2_ACCEPTANCE_REPORT.md](PHASE2_ACCEPTANCE_REPORT.md) |

Nothing here is claimed unless a test or a build step in the test report exercises it.

---

## 1. What was built

A secure, tested foundation for Pillar 1 (persistent organisational memory) and the platform services it needs:

- A Spring Boot modular monolith with two modules, `platform` and `memory`, enforced by architecture tests.
- PostgreSQL schema with row-level security, an insert-only bitemporal fact store, supersession, conflicts, provenance,
  evidence metadata, conclusion staleness and controlled erasure.
- A hash-chained audit log, authentication from validated tokens, policy-as-data authorisation, and a transactional
  outbox with a reliable worker.
- A REST API with OpenAPI, consistent problem-detail errors, health and readiness endpoints, structured logging.
- A deterministic synthetic data generator and a benchmark harness.

Not built, by decision: AI, rules, findings, investigations, connectors, a frontend, dashboards, a GRC register,
write-back, a blob store, a message broker (see section 9).

## 2. Technology (as approved)

| Area | Choice |
|---|---|
| Language, framework | Java 21, Spring Boot **4.1.2** (the supported line; 3.5 reached end of life on 2026-06-30). Pinned exactly in the parent. |
| Build | Maven, one application module. Enforcer rules: Java 21 only, no Hibernate, no JPA, no H2/HSQLDB/Derby. |
| Persistence | Spring `JdbcClient`, HikariCP, Flyway 12.4.0 (managed by the Spring Boot BOM), PostgreSQL 16.4. Explicit SQL only. |
| API | REST, springdoc-openapi 3.2.0, code-first, committed snapshot. |
| Authentication | Spring Security resource server validating signed JWTs. |
| Test tooling (test scope) | JUnit 6, AssertJ, Testcontainers 2.0.5, ArchUnit 1.5.1, swagger-request-validator 3.0.0. |

Only test and documentation tooling was added beyond the approved stack. A property-testing library was considered and
rejected: a seeded generator compared with an independent reference model gives the same coverage with one fewer
dependency.

## 3. Module and package structure

```
com.continuum
├── ContinuumApplication
├── platform                       published API of the platform module
│   ├── tenancy      TenantTransactions, TenantContext, TenantResolver
│   ├── actor        Actor, CommandContext, ActorDirectory, ActorAdminService
│   ├── authz        AuthorisationService, Action, Decision        (+ internal/ PolicyEvaluator, PolicyRepository)
│   ├── audit        AuditService, AuditQueryService, verification (+ internal/ CanonicalJson, AuditHasher, AuditRepository)
│   ├── command      CommandRunner, CommandScope                   one transaction, one audit record per command
│   ├── outbox       OutboxPublisher, OutboxWorker, OutboxHandler  (+ internal/ OutboxWorkerRepository)
│   ├── security     SecurityConfig, authentication converter, DatabaseSecurityVerifier
│   ├── web          Problem details, exception handler, correlation id, command-context resolver
│   ├── api          REST controllers for actors, audit, outbox
│   ├── config       Validated properties, data sources, OpenAPI
│   ├── error, time  Shared exception types, microsecond time handling
└── memory
    ├── domain       Pure rules: Basis, PrecedenceRule, FactResolver, ValidPeriod, views (no Spring, no SQL)
    ├── persistence  Explicit-SQL repositories (EntityRepository, FactRepository, EvidenceRepository, ...)
    ├── app          Services: EntityService, FactCommandService, MemoryQueryService, EvidenceService, ErasureService, StalenessHandler
    └── api          REST controllers
```

Boundary rules (ArchUnit, run on every build): `platform` never depends on `memory`; `memory` uses only the platform's
published packages, never `..internal..`; each `internal` package is private to its own package tree; `memory.domain`
depends on nothing else; controllers never touch persistence or JDBC; no ORM or in-memory database anywhere.

## 4. The request and command flow

```
HTTP -> CorrelationIdFilter -> Spring Security (JWT signature) -> ContinuumAuthenticationConverter
        -> (iss + tenant claim) -> tenant, (sub) -> actor        -> controller
        -> CommandContext(tenant, actor, correlation id)         -> application service
        -> CommandRunner: ONE tenant transaction
              set_config('app.tenant_id', ..., local)            <- RLS applies from here
              AuthorisationService (policy-as-data, deny by default)
              validation, SQL, outbox event
              AuditService.append (same transaction)
        denied / rejected / failed: rollback, audit record written in a fresh transaction
```

Tenant and actor come only from the validated token, never from a body, parameter or header (tested).

## 5. Key behaviours

**Fact write path (`FactCommandService`)**: authorisation by basis and source, validation against the predicate
catalogue, idempotency, append, supersession by the precedence rule, outbox event, audit.
Human users may only record `ASSERTED` facts. `OBSERVED` facts require a SYSTEM actor with a source-system grant for the
named source; `DERIVED` and `INFERRED` require the corresponding reserved system role. An unconditional DENY rule
enforces this even if a role is misassigned.

**Point-in-time reads (`MemoryQueryService`)**: modes `CURRENT`, `WORLD_AT`, `KNEW_AT`, `AS_OF`; results separate what
was effective, what was superseded, what was learned later, and what is disputed.

**Staleness**: superseding a fact publishes an outbox event; the worker flags dependent conclusions.

**Erasure**: `privacy_admin` only, audited, executed by a narrow database function (see database design, section 9). Erasure clears personal content in the live tables only. It does **not** automatically cover backups, WAL archives, replicas, application logs, external systems, platform actor records (`display_name`, `subject`) or dead tuples before vacuum. Vacuuming after an erasure and managing backup retention are operational requirements that the product does not perform. CONTINUUM does not claim universal or regulatory-complete erasure.

**Recorded time**: `recorded_at` is assigned from the **application clock** at the moment the command runs, after the writer has taken the per-(subject, predicate) lock, and truncated to microseconds. It is **not** the database commit timestamp, and the model does not claim it is. Consequences for point-in-time reconstruction: (1) writers of the same subject and predicate are serialised, so on one node with a steady clock their `recorded_at` values follow commit order; (2) writers of different subjects or predicates are not ordered against each other, and a transaction that took its timestamp first may commit later; (3) a `knownAt` query for an instant within the transaction duration (tens of milliseconds were measured on the write path) plus any clock skew between application nodes may later return a different answer once that transaction commits, so such answers are not stable; (4) a clock that steps backwards, or skew between nodes, can give a later fact an earlier `recorded_at`; ties and reversals are resolved deterministically by `recorded_at` then fact id, but not corrected; (5) reconstruction therefore answers 'what the system had recorded as of its own timestamps', not 'what a reader could have seen at that instant'. The window is small and bounded, and it is acceptable for Phase 2 investigation and audit use. **Future decision:** if evidence or regulation requires exact transaction-time semantics, the product owner must choose between database-assigned time (`clock_timestamp()` or commit timestamps, which need `track_commit_timestamp`), a gap-free transaction-time ordinal assigned under lock, or an external time source. That choice changes the write path and the point-in-time SQL, so it is not made here. The storage model is unchanged.

**Authorisation**: policy rows are evaluated by `PolicyEvaluator`, a pure function: DENY overrides ALLOW, default deny,
closed condition vocabulary. No external policy engine (decision D-3).

## 6. Configuration and environments

| Profile | Purpose | Credentials |
|---|---|---|
| (default) | Base settings, no secrets | none |
| `local` | Developer machine | environment variables (`.env.example`); verification key from a PEM file |
| `prod` | Deployment | every credential and endpoint required from the environment, no defaults, so a misconfiguration fails at startup. The token issuer (`CONTINUUM_OIDC_ISSUER_URI`) and audience (`CONTINUUM_OIDC_AUDIENCE`) are both required and the audience must not be blank: `ProductionAuthenticationGuard` refuses to start otherwise, because Spring Boot silently skips audience validation when the list is empty. |
| tests | Integration tests | generated per run: random database passwords, a fresh RSA key pair |

Configuration is validated at startup (`ContinuumProperties`); `toString` never prints a password. Three database
credentials exist: owner (Flyway only), application, worker.

### Local setup

```bash
# 1. PostgreSQL
cp .env.example .env            # set the passwords
docker compose up -d postgres
# 2. Roles: substitute the placeholders, run once as the superuser
sed -e "s/__OWNER_PASSWORD__/$CONTINUUM_DB_OWNER_PASSWORD/" \
    -e "s/__APP_PASSWORD__/$CONTINUUM_DB_APP_PASSWORD/" \
    -e "s/__WORKER_PASSWORD__/$CONTINUUM_DB_WORKER_PASSWORD/" \
    -e "s/__PROVISIONER_PASSWORD__/$CONTINUUM_DB_PROVISIONER_PASSWORD/" \
    ops/db/00-roles.sql | docker exec -i <container> psql -U postgres -d continuum -v ON_ERROR_STOP=1
# 3. Run (Flyway migrates as the owner at startup)
mvn spring-boot:run -Dspring-boot.run.profiles=local
# 4. Provision a tenant (operational procedure; there is no public tenant API in Phase 2)
psql -U continuum_provisioner -d continuum \
  -c "select platform.provision_tenant('acme','Acme','<issuer>','<tenant-claim-value>','<admin-subject>','Admin')"
```

## 7. Decisions taken during implementation

| # | Decision | Reason |
|---|---|---|
| I-1 | Spring Boot 4.1.2 | The supported line. 3.5 is end of life. Decided from the endoflife.date record and Maven Central, not from memory. |
| I-2 | Equal-rank facts supersede only within the same source relationship | The execution directive: equal rank must not supersede automatically. Replaces the Stage 1 draft (greater or equal). |
| I-3 | Predicate catalogue is global platform data, not per tenant | Tenant extensions were never required for Phase 2; avoids a governance surface. |
| I-4 | Source identity is an actor grant, not a separate source registry | Smaller. Authorisation of "which actor may speak for which source" is exactly the grant. |
| I-5 | No head-pointer table for the audit chain; a per-tenant advisory lock serialises appends | A mutable head row would be a mutable audit artefact. |
| I-6 | One audit record per command, including denied, rejected and failed commands; reads are not audited | Approved default B6; reads carry no effects. |
| I-7 | Optional fields are omitted from JSON rather than sent as null | Keeps the OpenAPI schemas accurate; found by the contract tests. |
| I-8 | Tenant provisioning is a database function for operators, not an API | No public attack surface for the most powerful operation. |
| I-9 | A bulk loader (COPY) for synthetic data, validated through the real read path | Loading ten million rows through the write path would take hours; the loader writes exactly the shapes the write path produces. |
| I-10 | `privacy_admin` role added | Erasure needs an explicit authoriser; no existing role fits (separation of duties). |

## 8. Requirement coverage

Status uses only DONE, PARTIAL, DEFERRED. DONE means implemented and exercised by an executed test. The full evidence
mapping is in the [acceptance report](PHASE2_ACCEPTANCE_REPORT.md).

| Requirement | Status | Note |
|---|---|---|
| FR-M-01 entity types | DONE | 13 types and the predicate catalogue. |
| FR-M-02 fact provenance | DONE | Per fact. |
| FR-M-03 no overwrite or deletion | DONE | Immutable; erasure is the one controlled exception (FR-M-09). |
| FR-M-04 point-in-time queries, explicit mode | DONE | Four modes. |
| FR-M-05 conclusions with dependencies | DONE | |
| FR-M-06 staleness flagging | DONE | Through the outbox. |
| FR-M-07 entity resolution | PARTIAL | `resolves_to` relationships, confidence classes and the data model exist. **No matching algorithm.** Matching belongs with connectors (Phase 3). |
| FR-M-08 typed, directional, temporal relationships | DONE | |
| FR-M-09 tombstoning for erasure | DONE | With documented limits. |
| FR-M-10 versioned memory API | DONE | `/api/v1`. |
| FR-M-11 evidence with hash and retention class | DONE (metadata only) | No blob store; hash is declared, never verified. |
| FR-M-12 import from GRC | DEFERRED | Not a Phase 2 requirement. |
| FR-A-01, FR-A-02, FR-A-03 tenancy, roles, audited configuration | DONE | Policy versions are data; there is no API to publish a new version yet (DEFERRED). |
| NFR-01 audit tamper evidence | DONE, with stated limits | See database design, section 6. |
| NFR-02 tenant isolation | DONE | |
| NFR-03 event durability | DONE | Outbox. |
| NFR-08 point-in-time performance | measured | See the test report. |
| NFR-09 data protection | PARTIAL | Encryption at rest, TLS and per-tenant keys are deployment and post-build milestone 1 items. |
| NFR-10 observability | PARTIAL | Structured logs, correlation ids, health, outbox metrics. No tracing backend. |

## 9. Explicitly deferred or out of scope

| Item | Where it belongs |
|---|---|
| AI, LLM integration, model routing, agents | Phase 5 (ADR-007, ADR-008) |
| Change-intelligence rules, findings | Phase 3 (ADR-015) |
| Investigations, approvals, verification | Phase 4 |
| Real HRIS or IdP connectors, canonical event envelope | Phase 3 and post-build milestone 1 (ADR-009) |
| Frontend and dashboards | Phase 4 |
| GRC register, write-back | Not in the initial product (D-4, D-5) |
| Audit anchoring, per-tenant encryption keys, dedicated tenancy, DR drills, rate limiting, TLS termination | Post-build milestone 1 |
| Entity-resolution matching, neighbourhood (multi-hop) queries, policy-version publishing API, erasure of platform user records | Later phases |
