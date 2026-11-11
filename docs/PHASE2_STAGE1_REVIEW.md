# CONTINUUM — Phase 2 Stage 1: Audit, ADR Review and Implementation Plan

| Field | Value |
|---|---|
| Document | PHASE2_STAGE1_REVIEW.md |
| Status | Stage 1 complete, **awaiting product-owner approval**. No application code has been written. |
| Baseline | Documentation version 0.2.0 |
| Date | 2026-11-12 |
| Governs | Phase 2: Persistent Memory Core and Platform ([PHASE_ROADMAP.md](PHASE_ROADMAP.md)) |
| Related | [MASTER_PRODUCT_SPEC.md](MASTER_PRODUCT_SPEC.md), [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md), [DOMAIN_MODEL.md](DOMAIN_MODEL.md), [SYSTEM_ARCHITECTURE.md](SYSTEM_ARCHITECTURE.md), [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md) |

---

## 1. Repository and environment audit

### 1.1 Repository

| Check | Finding |
|---|---|
| Contents | Only `docs/` with the nine Phase 1 documents (plus this file). No source, build files, configuration, migrations or dependencies exist. |
| Version control | **Not a git repository.** There is no history to preserve or revert to. Recommendation: `git init` and commit the documentation baseline before any code (needs the product owner's go-ahead; not done). |
| Conflicts with approved architecture | None. Nothing exists that could conflict. Nothing will be overwritten. |

### 1.2 Toolchain on this machine

| Tool | Finding | Consequence |
|---|---|---|
| JDK | `JAVA_HOME` is JDK 21.0.11. The `java` on `PATH` is JDK 25. Maven reports it runs on 21. | Builds are safe if they go through Maven with `JAVA_HOME`. Running a built jar with bare `java` would use 25. Plan pins `release 21` and a Maven Enforcer rule, and run scripts use `JAVA_HOME`. |
| Maven | 3.9.16 present. Gradle 9.5.1 also present. | Recommend Maven (decision B8). |
| Docker | Docker Desktop 29.5.3 is installed, but **its engine is not running** (API pipe not found). | **Blocker B1.** Testcontainers cannot start PostgreSQL. |
| PostgreSQL | No local server or client installed. | Same blocker; see options in B1. |
| Maven Central | Reachable. Spring Boot 4.1.2 is the newest release visible; 4.0.x also present. Testcontainers 1.21.4, PostgreSQL JDBC 42.7.14, jqwik 1.10.2, ArchUnit 1.5.1 listed as current releases. | Exact versions pinned at Stage 3 start from Maven Central, not from memory. |
| Node | 22.20.0 present. | Not needed until Phase 4. |

## 2. Documentation consistency findings

Findings are ordered by consequence for Phase 2. "Conflict" means the existing text cannot be implemented as written without breaking another approved statement.

| ID | Type | Finding | Proposed resolution | Needs approval |
|---|---|---|---|---|
| F-1 | **Conflict** | **Append-only versus supersession.** [SYSTEM_ARCHITECTURE.md §4.2](SYSTEM_ARCHITECTURE.md) and [DOMAIN_MODEL.md §5.1](DOMAIN_MODEL.md) put `superseded_at` and `superseded_by` on the fact row. Setting them is an UPDATE. P2-AC-01 requires that updating fact rows through the application role fails. Both cannot hold. | Keep fact rows fully immutable. Record supersession as rows in a separate insert-only table that stores the overlap interval (see §5.3). | **Yes** (revises ADR-002 detail and two sections) |
| F-2 | Ambiguity | **Precedence algorithm.** [DOMAIN_MODEL.md §5.3](DOMAIN_MODEL.md) says supersession is "by basis precedence when times are equal", and separately that conflicts are recorded. It does not say what happens when a lower-basis fact arrives later than a higher-basis fact. | Define it exactly (see §5.4): a new fact supersedes an existing fact over their valid-time overlap only if its basis rank is greater than or equal to the existing one. Otherwise both stay and the read path resolves by rank and exposes the contest. | **Yes** (refines ADR-014, DOMAIN_MODEL §5.3) |
| F-3 | **Conflict** | **Append-only versus erasure.** P2-AC-08 and FR-M-09 require tombstoning, which removes personal content. That is a physical change to stored rows. | Formalise one controlled exception: erasure runs through a dedicated, audited database function owned by a separate role. The application role still has no UPDATE or DELETE. Tombstone removes content only; structure, times and hashes remain. | **Yes** |
| F-4 | Conflict with D-3 | [ADR-011](ARCHITECTURE_DECISIONS.md) names Cedar-class, OPA/Rego-class and relationship-based engines as candidates. D-3 now says: policy-as-data, a central Java authorisation boundary, **no heavyweight policy engine without demonstrated need**. | Revise ADR-011: policies are versioned rows evaluated by a plain Java policy decision point. Engines are deferred until a demonstrated need. | **Yes** (ADR-011 text; D-3 itself is approved) |
| F-5 | Over-claim | [PRODUCT_REQUIREMENTS.md](PRODUCT_REQUIREMENTS.md) NFR-01 says the verification tool "detects any modification". A hash chain detects in-chain edits only. Someone with full database write access can recompute the whole chain or truncate its tail. | Reword to "detects modification of any record within the chain; detection of tail truncation or full-chain rewrite requires the external anchors (later phase)". Phase 2 stores a sequence and head hash but makes no tamper-proof claim. | Yes (wording) |
| F-6 | Consistency | [MASTER_PRODUCT_SPEC.md §10](MASTER_PRODUCT_SPEC.md#10-decisions-requiring-approval-before-phase-2) still lists D-1, D-3, D-4, D-5 and D-6 as outstanding. D-4 text says "until Post-build Milestone 1 or later"; the approved position is "not built in the initial product". | Updated in this pass: D-1, D-3, D-4, D-5, D-6 recorded as approved; D-7 remains open. | No |
| F-7 | Gap | Phase 2 scope in the roadmap includes items not named in the kickoff list: entity resolution, tombstoning, outbox and job queue, OIDC authentication, a synthetic data generator, and REST APIs. P2-AC-04, P2-AC-05 and P2-AC-08 depend on them. | Treat the roadmap scope as controlling and the kickoff list as emphasis. Confirm (B9). | Yes (scope confirmation) |
| F-8 | Gap | Who may write `observed` facts is not specified for the API. If any human user can POST a fact with basis `observed`, the "claims are not observations" principle is unenforceable. | Only named system actors may write `observed`, `derived` or `inferred`. Human users may write `asserted`. Enforced in the authorisation boundary. | Yes (clarifies ADR-014, SEC-05) |
| F-9 | Gap | Audit granularity for memory writes is unspecified. One audit record per fact would roughly double write volume. | One audit record per API command or ingestion batch, listing the fact ids and a digest of their content hashes. Fact history is itself provenance. | Yes (B6) |
| F-10 | Gap | Evidence blob storage and an object store are listed in the architecture, but Phase 2 scope only needs evidence **metadata** (FR-M-11). | Phase 2 stores metadata, content hash and a storage reference only. No object store, no blob upload. Blob handling arrives with snapshots in Phase 3. | Yes (B7) |
| F-11 | Gap | Security items SEC-15 (per-tenant encryption keys), SEC-16 (residency), SEC-20 to SEC-25 (connector credentials), SEC-31 (anchors), SEC-40 to SEC-46 (AI) and SEC-61/62 (backups, DR) are not Phase 2 work and no acceptance criterion covers them. | Explicitly mapped as out of Phase 2 in §6. No silent omission. | No |
| F-12 | Observation | A test PostgreSQL superuser bypasses row-level security, and a table owner does too unless `FORCE ROW LEVEL SECURITY` is set. A test suite that connects as the owner would pass while proving nothing. | Isolation tests must connect as a non-owner, non-superuser application role. Tables use `FORCE ROW LEVEL SECURITY`. A test asserts the role flags. | No (implementation rule) |

No contradiction was found between the product vision, the three pillars, the non-goals and the approved technology direction. The Java 21 decision did not disturb the domain model.

## 3. D-7 ADR decision matrix

Status is as recorded in [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md). "Java 21" means consistency with the approved stack. All recommendations are for the product owner to accept or change; **D-7 is not approved by this document.**

| ADR | Decision and status | Java 21 consistent | Conflicts with a principle | Unnecessary complexity | Recommendation | Phase 2 implementation consequence |
|---|---|---|---|---|---|---|
| 001 | Modular monolith, event-driven internals, boundaries enforced at build time. Accepted. | Yes | No | No | **Accept** | Single Spring Boot application. Packages per module with published and internal sub-packages. ArchUnit tests enforce boundaries (P2 exit criterion). Only `platform` and `memory` modules exist in Phase 2. |
| 002 | Relational bitemporal fact store, append-only, RLS. Accepted. | Yes | **Partly**: the described `superseded_at` update contradicts append-only (F-1). | No | **Revise** | Adopt insert-only supersession table. Fact rows immutable. Explicit SQL for all as-of queries. Update SYSTEM_ARCHITECTURE §4.2 and DOMAIN_MODEL §5.1. |
| 003 | No graph database; relationships as temporal facts. Accepted. | Yes | No | No (avoids a store) | **Accept** | Neighbourhood queries implemented with joins and a bounded recursive query. Revisit triggers unchanged. |
| 004 | No vector store; structured similarity. Accepted. | Yes | No | No | **Accept** | None in Phase 2. |
| 005 | Transactional outbox with PostgreSQL-backed queue; broker deferred. Accepted. | Yes | No | No | **Accept** | Outbox table written in the same transaction as the domain change. A Java poller claims rows with `FOR UPDATE SKIP LOCKED`. Phase 2 consumer is the staleness job (P2-AC-04). Per-entity ordering is achieved by a partition key; no broker. |
| 006 | Hash-chained audit with external anchoring. Accepted. | Yes | **Wording risk** against the instruction not to overclaim (F-5). The decision itself is sound. | No | **Accept with wording revision** | Chain with length-prefixed field encoding and SHA-256, serialised per tenant through a head row locked in the same transaction. Phase 2 stores head (sequence and hash) but implements no anchoring and states the limitation. |
| 007 | Model-provider abstraction. Accepted. | Yes | No | No | **Accept** | **Nothing implemented in Phase 2.** No LLM integration, no model routing. Interface is designed in Phase 5. |
| 008 | No agent framework; fixed enrichment pipeline. Accepted. | Yes | No | No | **Accept** | Nothing implemented in Phase 2. |
| 009 | CloudEvents-compatible canonical envelope. Accepted. | Yes | No | No | **Accept** | Nothing implemented in Phase 2. Phase 3 introduces the envelope. The outbox row shape should not preclude it. |
| 012 | Pooled tenancy with RLS; dedicated tier available. Accepted. | Yes | No | The dedicated tier is configuration only | **Accept** | Phase 2 builds and tests the pooled tier only. Dedicated-tenant validation is POST1-AC-05. `FORCE ROW LEVEL SECURITY`, non-owner application role, transaction-local tenant setting, fail-closed policies. |
| 014 | Claims are not observations; basis precedence; independence. Accepted (domain). | Yes | No | No | **Accept with clarification** | Implement the precise algorithm in §5.4. Independence rules for verification are Phase 4. Basis write permissions per F-8. |
| 015 | Declarative, non-Turing-complete rule language. Accepted. | Yes | No | No | **Accept** | Nothing implemented in Phase 2 (change-intelligence rules are out of scope). |
| 016 | REST with OpenAPI, outbound webhooks, GraphQL deferred. Accepted. | Yes | No | No | **Accept** | REST and OpenAPI in Phase 2. Webhooks are Phase 3. Recommend code-first generation with a committed spec snapshot and a contract test (§5.6), which adds one library (B-Q1). |

Not in D-7 but affected: **ADR-011** needs the D-3 revision (F-4). **ADR-013** stays Deferred. **ADR-010** is Accepted and unchanged.

**Summary of recommendations:** accept 001, 003, 004, 005, 007, 008, 009, 012, 015, 016; accept with revision or clarification 002, 006, 014. Nothing is recommended for rejection. No ADR introduces infrastructure beyond PostgreSQL.

## 4. Phase 2 acceptance criteria mapping

Criteria are taken verbatim in intent from [PHASE_ROADMAP.md](PHASE_ROADMAP.md). None is weakened. Evidence column states what will be produced; **nothing is marked complete yet.**

| ID | Criterion | Work package | Evidence to be produced | Status |
|---|---|---|---|---|
| P2-AC-01 | Facts append-only; UPDATE and DELETE through the application role fail. | WP4 | Integration test running as the application role against real PostgreSQL; trigger and privilege tests. Tombstoning is the single documented exception (F-3). | Not started |
| P2-AC-02 | `current()`, `worldAt(T)`, `knewAt(T)` correct over a history of 10,000 or more supersessions, verified against a reference model. | WP5, WP11 | Property-based suite comparing SQL results to an in-memory reference implementation; zero discrepancies; seed recorded. | Not started |
| P2-AC-03 | Supersession precedence enforced per basis pair. | WP5 | Exhaustive test over all 16 basis pairs, equal and unequal times. | Not started |
| P2-AC-04 | Superseding an input fact flags all dependent conclusions within 5 s at 1,000 dependents. | WP6, WP7 | Timed integration test through outbox and worker. | Not started |
| P2-AC-05 | Point-in-time entity query p95 below 2 s over a 5-year synthetic history at NFR-06 scale. | WP10, WP11 | Benchmark report with data volume, hardware, query plans. Reported honestly if unmet. | Not started |
| P2-AC-06 | Every endpoint rejects cross-tenant access; isolation suite has 100% endpoint coverage. | WP2, WP8, WP11 | Test that enumerates all mapped endpoints and fails if any lacks a cross-tenant test. | Not started |
| P2-AC-07 | Audit verifier detects a single-byte modification in a 100,000-record chain. | WP3 | Tamper tests (edit, delete, reorder, insert) on a 100,000-record chain. Truncation and rewrite limits documented, not claimed. | Not started |
| P2-AC-08 | Tombstoning removes personal content, structure stays queryable, audit record created. | WP9 | Integration test including a check that the raw column is physically cleared. | Not started |
| P2-AC-09 | OpenAPI valid; every endpoint covered by contract tests. | WP8 | Spec validation and a coverage check in CI. | Not started |
| P2-AC-10 | Threat model reviewed and updated; no open critical findings. | WP12 | Review record in documentation. | Not started |

Phase 2 exit gate (unchanged): all P2-AC pass, the architecture review confirms module boundaries hold, and the product owner approves.

## 5. Proposed implementation plan

### 5.1 Principles for this plan

- Smallest stack that meets the approved direction: Spring Boot web, Spring Security resource server, `JdbcClient`, HikariCP, Flyway, PostgreSQL driver, Jackson, a validation library, and an OpenAPI generator. Test scope: JUnit 5, Testcontainers (or the B1 alternative), ArchUnit, a property-testing library. No ORM, no message broker, no Redis, no object store, no policy engine.
- Migrations written and reviewed before any code depends on the schema. Every table carries `tenant_id`, RLS and a cross-tenant test.
- Each work package has its own tests and is not "done" without executed evidence.

### 5.2 Package and module structure

Single Maven module (build tool per B8), base package to be confirmed (B8). Illustrative:

```
src/main/java/<base>/
  ContinuumApplication
  platform/            (published API: TenantContext, Actor, AuthorisationService, AuditService, OutboxPublisher)
    tenancy/ security/ authorisation/ audit/ outbox/ web/ config/ internal/
  memory/              (published API: MemoryCommands, MemoryQueries; DTO records)
    api/ (REST controllers)   domain/ (records, enums)   app/ (services)   persistence/ (SQL)   internal/
src/main/resources/
  db/migration/        Flyway SQL
  db/sql/              named bitemporal queries (explicit SQL)
src/test/java/...      unit, integration (real PostgreSQL), architecture, property tests
```

Architecture tests (ArchUnit) enforce: `memory` may call `platform` published API only; no module touches another module's `internal` or `persistence`; no JPA/Hibernate imports anywhere; controllers never reach persistence directly. Spring Modulith is not used, to avoid a second boundary mechanism (ADR-010 permitted either).

### 5.3 Core data design (proposal; F-1, F-2, F-3)

**Entities.** One `entity` registry table (id, tenant, type, created time). Typed attributes live as facts, not columns, as the domain model requires. A `predicate` catalogue (per tenant seeded from a platform default) declares, per entity type, the allowed predicate, value type, cardinality, and whether it is a relationship. This validates writes without a table per entity type. The thirteen entity types in the approved model (Person, IdentityAccount, Asset, Vendor, OrganisationalUnit, Obligation, Policy, Control, Risk, Incident, Assessment, Evidence, SourceRecord) are registered as types. Findings, investigations and rules are **not** created in Phase 2.

**Facts.** `fact` is immutable. Columns, conceptually: id, tenant, subject entity, optional object entity, predicate, typed value, `valid_period` (a PostgreSQL range type, open-ended allowed), `recorded_at`, basis, confidence, time precision, source system, source record reference, connector and mapping version fields (nullable until Phase 3), recording actor, evidence references, content hash.

**Supersession.** `fact_supersession` is insert-only: (superseded fact, superseding fact, overlap range, recorded_at, reason). A fact's effective validity at knowledge time K is its own range minus all overlap ranges recorded at or before K. This handles partial overlap without writing remnant rows and without ever updating a fact. The common case, a new observation superseding an open-ended current fact from time t, is one row with overlap `[t, ∞)`.

**Query modes.** `current()`, `worldAt(T)` and `knewAt(T)` are explicit SQL against the two tables, living as named `.sql` resources. Results always carry the mode.

**Supersession key.** (subject, predicate) for single-valued attributes and cardinality-one relationships; (subject, predicate, object) for multi-valued relationships. The predicate catalogue declares which.

**Conclusions.** A conclusion is a fact with basis `derived` or `inferred`. `conclusion_dependency` (conclusion fact, input fact) is insert-only. Staleness is an insert-only `conclusion_flag` table (stale, with reason fact; resolved, with resolving fact), not a mutable column.

**Tombstones.** A privileged database function, owned by a separate role and callable only through a dedicated authorised operation, clears the value and payload of a fact and inserts a `fact_tombstone` row. The audit record stores the fact id and content hash, never the content.

**Audit.** `audit_record` insert-only with per-tenant `sequence`, `previous_hash`, `hash`. An `audit_head` row per tenant is locked `FOR UPDATE` inside the writing transaction to serialise appends and keep audit atomic with the change it describes. Canonical encoding is explicit length-prefixed fields, not JSON, to avoid serialisation ambiguity. Hash is SHA-256. Triggers and privilege revocation reject UPDATE and DELETE for the application role.

### 5.4 Precedence algorithm (F-2), stated for approval

Ranks: `observed` 4, `derived` 3, `asserted` 2, `inferred` 1.

1. A new fact N with key K, valid range V, basis rank r(N) is recorded unconditionally as an immutable row.
2. For every existing, not-yet-fully-superseded fact O with the same key whose effective validity overlaps V: if r(N) ≥ r(O), insert a supersession row for the overlap. If r(N) < r(O), insert nothing.
3. Among equal ranks, the later `recorded_at` wins by virtue of step 2 (same rank supersedes).
4. After step 2, a lower-ranked fact can coexist with a higher-ranked one. Reads resolve the effective value by highest rank, then latest `recorded_at`, and expose the other fact as `contested`.
5. Consequences that match the approved rules: a claim (`asserted`) never supersedes an observation; an `inferred` fact supersedes only `inferred`; `derived` supersedes `derived`, `asserted` and `inferred`.

One honest consequence: an old `observed` fact with an open end keeps outranking newer `asserted` facts until a new observation arrives. That is the intended behaviour (claims are not observations). Freshness handling belongs to Phase 3 rules and is not a Phase 2 concern.

### 5.5 Tenancy and security design

- **Roles.** Three PostgreSQL roles, created by an infrastructure script outside Flyway: an owner role used only for migrations, a non-owner, non-superuser application role (all runtime access, subject to RLS), and a narrowly scoped provisioning role for creating tenants. Every tenant table uses `ENABLE` and `FORCE ROW LEVEL SECURITY`.
- **Tenant context.** At the start of every transaction the application sets a transaction-local setting (`set_config(..., true)`), so pooled connections cannot leak context. A transaction boundary component refuses to open a transaction without a tenant. Policies are fail-closed: an unset or empty setting matches no rows, and inserts use `WITH CHECK`. Invalid or non-UUID context raises a defined error that maps to a 4xx or 5xx response, never to an empty-success.
- **Authentication.** Spring Security resource server validating signed JWTs from one configured OIDC issuer (SEC-01 subset). No real identity provider is available or assumed; tests use locally generated signing keys. Issuer-and-claim to tenant mapping is stored in the tenant registry. Open question B10.
- **Authorisation (D-3).** Roles, scopes and rules are versioned rows. One `AuthorisationService` is the only decision point. It is deterministic, takes (actor, action, resource, context), returns an explainable decision, and logs denials and high-impact allows to the audit log. Policy evaluation is plain Java. Row-level security remains a second line of defence, not the primary one. Phase 2 policies cover memory, audit and administration. Separation-of-duty rules tied to investigations (SEC-50 to SEC-53) arrive in Phase 4. SEC-54 (AI cannot transition state) is trivially satisfied now because no AI exists, and is re-tested in Phase 5.
- **Actors.** Every request resolves to an `Actor` (human or named system process). Only system actors may write `observed`, `derived` or `inferred` facts (F-8).

### 5.6 API boundaries

Versioned under `/api/v1`. Errors use RFC 9457 problem responses with a correlation id. Temporal parameters are explicit: `validAt`, `knownAt`, and a named `mode`.

| Area | Endpoints (outline) |
|---|---|
| Memory | create and read entities; record facts and relationships; read facts by mode; neighbourhood read; list stale conclusions; record and read evidence metadata; request tombstone |
| Audit | list audit records; run chain verification |
| Platform | health and readiness (actuator); tenant provisioning is internal, not a public tenant API |

OpenAPI is generated from code, a snapshot is committed, and a test fails if the generated spec and snapshot differ or if any mapped endpoint lacks a contract test (P2-AC-09).

### 5.7 Migration sequence (proposed)

| Version | Content |
|---|---|
| V001 | Extensions needed (none beyond PostgreSQL built-ins expected), helper function returning the current tenant setting, privilege defaults |
| V002 | Tenant registry, issuer mapping |
| V003 | Users, roles, role assignments, policy and policy-version tables (authorisation as data) |
| V004 | Audit tables, head row, immutability triggers, grants |
| V005 | Outbox and job tables |
| V006 | Entity registry, predicate catalogue |
| V007 | Source system, source record, evidence metadata |
| V008 | Fact and supersession tables, indexes, immutability, RLS |
| V009 | Conclusion, dependency, flag tables |
| V010 | Tombstone function and table |
| V011 | Read views and performance indexes tuned by P2-AC-05 evidence |

Every migration is forward-only and backward compatible with the previous application version.

### 5.8 Work packages and dependencies

| WP | Name | Depends on | Deliverable |
|---|---|---|---|
| WP0 | Environment and baseline | B1 | Real PostgreSQL available to tests; `git init` and baseline commit if approved |
| WP1 | Application foundation | WP0 | Build, Enforcer on Java 21, Spring Boot skeleton, configuration profiles, health and readiness, error handling, structured logging with correlation and tenant ids, ArchUnit rules |
| WP2 | Tenancy and RLS | WP1 | Roles script, tenant registry, transaction boundary, policies, fail-closed behaviour, isolation test harness |
| WP3 | Audit foundation | WP2 | Audit tables, deterministic construction, chain, verifier, tamper tests |
| WP4 | Memory schema and immutability | WP2 | Entity, predicate, evidence, fact, supersession migrations and immutability tests |
| WP5 | Memory write path and precedence | WP3, WP4 | Fact recording, supersession algorithm, provenance, basis permissions |
| WP6 | Conclusions and staleness | WP5, WP7 | Dependencies, flags, staleness propagation |
| WP7 | Outbox and worker | WP2 | Transactional outbox, polling worker, idempotent handlers |
| WP8 | Authentication, authorisation and REST API | WP1, WP2, WP3 | JWT validation, policy decision point, endpoints, OpenAPI, contract tests |
| WP9 | Entity resolution and tombstoning | WP5, WP3 | Resolution relationship facts with confidence, review-gated low confidence, tombstone function |
| WP10 | Point-in-time query API | WP5 | `current`, `worldAt`, `knewAt`, neighbourhood |
| WP11 | Synthetic data generator, property tests and benchmark | WP10 | Reproducible seeded generator, reference model, P2-AC-02 and P2-AC-05 evidence |
| WP12 | Documentation, threat model, verification | all | Schema documentation, API contract, security notes, implementation notes, changelog, threat-model review, acceptance evidence |

Critical path: WP0, WP1, WP2, WP4, WP5, WP10, WP11. WP3, WP7 and WP8 can proceed in parallel once WP2 lands.

### 5.9 Testing strategy

| Layer | Approach | Evidence |
|---|---|---|
| Unit | Pure logic: precedence ranks, hash encoding, policy decisions, mapping | JUnit report |
| Integration | Every repository, migration, RLS policy and endpoint against real PostgreSQL as the application role | JUnit report and recorded Postgres version |
| RLS isolation | Two tenants, every table and every endpoint; plus missing, empty and malformed tenant context | Coverage check that every table with `tenant_id` has a test |
| Bitemporal correctness | Property-based generation of event histories compared with an in-memory reference model; fixed seeds recorded for reproduction | P2-AC-02 report |
| Provenance and supersession | Table-driven basis matrix; partial-overlap cases; contested reads | P2-AC-03 report |
| Audit integrity | Edit, delete, reorder, insert, and 100,000-record chain verification; documented limits | P2-AC-07 report |
| Architecture | ArchUnit rules for module boundaries and forbidden imports | Build gate |
| Contract | Generated OpenAPI against committed snapshot; per-endpoint contract tests | P2-AC-09 report |
| Performance | Seeded NFR-06-scale data; query plans captured | P2-AC-05 benchmark |
| Static and supply chain | Compiler warnings as errors, SpotBugs if it runs cleanly on Java 21, dependency vulnerability scan if the tool and its data source are reachable. Availability will be reported honestly, not assumed. | Tool output |

Only real PostgreSQL is accepted for any persistence or RLS test. Mocks are limited to pure-logic units.

### 5.10 Explicitly not in Phase 2

AI or LLM code, model routing, change-intelligence rules, findings, investigations, actions, verification, production connectors (including any real HRIS or IdP), the Next.js frontend, dashboards, a replacement GRC register, write-back, brokers, object storage, external audit anchoring, and per-tenant encryption keys.

## 6. Security and non-functional requirement scope for Phase 2

| In Phase 2 | Deferred (with owner phase) |
|---|---|
| SEC-01 (single OIDC issuer, JWT validation), SEC-02 (scoped tokens), SEC-05 (actors), SEC-10, SEC-12, SEC-13, SEC-14 (no shared caches), SEC-30, SEC-32, SEC-33, SEC-35, SEC-70 (minimisation by catalogue), SEC-72 (tombstoning), SEC-80 (dependency scanning where available), SEC-83 (threat model update) | SEC-03, SEC-04 (MFA, step-up: later with approver roles, Phase 4); SEC-11 and SEC-15 and SEC-16 (dedicated tier, keys, residency: POST1); SEC-20 to SEC-25 (connectors: Phase 3 and POST1); SEC-31 (anchoring: POST1); SEC-34 (approval snapshots: Phase 4); SEC-40 to SEC-46 (AI: Phase 5); SEC-50 to SEC-53 (separation of duty: Phase 4); SEC-55 (break-glass: POST1); SEC-60 to SEC-62 (TLS termination, backups, DR: POST1); SEC-71 (retention classes: Phase 3 onward) |
| NFR-01 (with F-5 wording), NFR-02, NFR-03 (outbox durability), NFR-08, NFR-09 (partial), NFR-10 (logs, metrics basics), NFR-12 (determinism of rule outputs: n/a until Phase 3, but memory queries deterministic) | NFR-04, NFR-05 (Phase 3 and 5), NFR-07, NFR-13, NFR-14 (POST1 and Phase 4) |

## 7. Blockers and decisions requiring the product owner

| ID | Item | Blocks coding | Recommendation |
|---|---|---|---|
| B1 | **Real PostgreSQL for tests.** Docker Desktop is installed but its engine is stopped. No local PostgreSQL exists. | **Yes** | Option A (recommended): start Docker Desktop and use Testcontainers. Option B: install PostgreSQL locally. Option C: embedded PostgreSQL binaries (real PostgreSQL, no Docker) as a test dependency. All three satisfy "real PostgreSQL". Please choose or start Docker. |
| B2 | Approve insert-only supersession with overlap ranges (F-1). | **Yes** | Approve. Revises ADR-002 detail. |
| B3 | Approve the precedence algorithm (F-2, §5.4). | **Yes** | Approve. Refines ADR-014. |
| B4 | Approve the single controlled tombstone exception (F-3). | **Yes** | Approve. |
| B5 | D-7 decision per §3, including the ADR-002, ADR-006, ADR-014 revisions and the ADR-011 revision under D-3 (F-4). | **Yes** | Accept the recommendations. |
| B6 | Audit granularity: one record per command or batch rather than per fact (F-9). | No (default applies) | Approve default. |
| B7 | Phase 2 stores evidence metadata only; no blob store (F-10). | No (default applies) | Approve default. |
| B8 | Build tool and base package. | No | Maven; base package `com.continuum` unless you prefer your domain name. |
| B9 | Confirm roadmap scope (F-7): include entity resolution, tombstoning, outbox, OIDC, synthetic generator. | No (default applies) | Confirm. |
| B10 | Tenant mapping for OIDC: tenant resolved from a configured claim or from issuer; and whether a real test identity provider is available later. | No | Claim-based mapping via the tenant registry. No real provider assumed. |
| B-Q1 | Library additions beyond the core: OpenAPI generator, property-testing library, ArchUnit, a Testcontainers or embedded-PostgreSQL test dependency. | No | Approve as test and documentation tooling only. |
| B-Q2 | `git init` and baseline commit of the documentation before coding. | No | Approve. |

Stage 3 will not start until B1 to B5 are resolved.

## 8. Not verified in Stage 1

- No code was compiled or run. Nothing in this plan has been tested.
- Library versions are not pinned. They will be pinned from Maven Central at Stage 3.
- Performance of the supersession design at NFR-06 scale is an expectation, not a measurement. P2-AC-05 will measure it, and the design may need index changes or a materialised current view if the target is missed.
- Docker, PostgreSQL and dependency-scanner availability are as found today and may differ later.
