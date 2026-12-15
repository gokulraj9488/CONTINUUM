# CONTINUUM — Architecture Decision Records

| Field | Value |
|---|---|
| Document | ARCHITECTURE_DECISIONS.md |
| Status | Specification v0.6.0: **Phase 5 implemented on `phase5-ai-intelligence` (ADR-020 to ADR-022 accepted by the product owner's implementation mandate of 2026-11-15 and implemented, with the design-review corrections; acceptance: [PHASE5_ACCEPTANCE_REPORT.md](PHASE5_ACCEPTANCE_REPORT.md))**; Phase 4 ACCEPTED (2026-11-15) with a documented product-owner waiver of P4-AC-09 and released as `phase4-complete`; Phase 3 ACCEPTED WITH DOCUMENTED PRODUCT-OWNER WAIVER OF P3-AC-09 (2026-11-14); Phase 2 conditionally accepted; D-7 and ADR-019 accepted and connector contract v1 frozen by product-owner decision (2026-11-13) |
| Version | 0.6.1 |
| Date | 2026-11-12 |
| Related | [SYSTEM_ARCHITECTURE.md](SYSTEM_ARCHITECTURE.md), [DOMAIN_MODEL.md](DOMAIN_MODEL.md), [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md) |

Status values: **Accepted** (recommended and considered settled for Phases 2–5 unless the user objects), **Proposed** (requires explicit approval before Phase 2), **Deferred** (deliberately not decided; trigger conditions stated). Each ADR records context, decision, alternatives, consequences, and the condition under which it should be revisited.

**Phase 3 note on D-7.** At the Phase 3 execution authorisation the product owner formally **approved ADR-009 (CloudEvents-compatible envelope) and ADR-015 (declarative rule language)**, and approved the decisions recorded as ADR-017 and ADR-018 below. D-7, the acceptance of the remaining ADRs (001 to 008, 012 and 014 to 016) as a set, was **accepted by the product owner on 2026-11-13**, after this note was first written (ADR-007 and ADR-008 as direction only, implementation deferred to Phase 5).

**Phase 2 note on D-7.** The product owner approved, in the Phase 2 execution directive, the decisions recorded as revisions below (fact immutability and supersession, precedence, personal-data erasure, authorisation, audit integrity, observed-fact authorship, and the approved defaults). The formal acceptance of ADRs 001 to 009, 012 and 014 to 016 as a set (decision D-7) was **not** given and remains open. Phase 2 implemented only decisions inside the approved technology direction or explicitly approved; it implemented nothing from ADR-007, ADR-008, ADR-009 or ADR-015. Where an ADR below carries an "Implementation record", that record states what Phase 2 actually built, with evidence in [PHASE2_ACCEPTANCE_REPORT.md](PHASE2_ACCEPTANCE_REPORT.md).

---

## ADR-001 — Modular monolith with event-driven internals

**Status:** Accepted

**Context.** Small initial team; domain semantics (bitemporal memory, verification independence, authorisation) are the hard part; the three pillars have different scaling profiles and we expect to separate them eventually; API-first and event-driven are required principles.

**Decision.** Build one deployable application with strictly bounded modules (Integration, Memory, Change Intelligence, Investigation, Platform), communicating through an in-process command/event bus backed by a transactional outbox. Workers share the codebase. Boundaries are enforced at build time.

**Alternatives.**
- *Microservices from day one.* Rejected: multiplies operational and contract overhead before the domain is understood; distributed transactions would complicate bitemporal consistency.
- *Unstructured monolith.* Rejected: the pillars would entangle; extraction later would be a rewrite.
- *Serverless functions.* Rejected for core: long-lived state machines and ordered event processing fit poorly; may be used for connector edges later.

**Consequences.** Faster iteration; single deployment; must invest in boundary enforcement and contract tests (TR-08). Extraction path exists per module.

**Revisit when.** A module's scaling or team ownership diverges (e.g., ingestion throughput or AI cost isolation), or a second engineering team forms.

**Implementation record (Phase 2).** One Maven module with packages `platform` and `memory`. Boundaries are enforced by ArchUnit tests that run on every build (12 rules), chosen over Spring Modulith so there is a single boundary mechanism. Only these two modules exist; none of the later modules were created.

**Implementation record (Phase 3).** The two further modules now exist as packages of the same Maven module: `integration` and `intelligence`. Twenty-two ArchUnit rules run on every build (12 from Phase 2). New rules: `platform` and `memory` do not know the new modules; `integration` does not depend on `intelligence`; `intelligence` reaches `integration` only through one provenance service that returns no payload; neither new module uses memory persistence classes; the new domain packages are pure; controllers never touch persistence; payload cryptography is private to `integration`; secrets come only through the secret provider; and only one class makes outbound HTTP calls. A source scan additionally forbids any mention of the raw event store in `intelligence`.

---

## ADR-002 — Relational database with append-only, bitemporal fact tables as the memory store

**Status:** Accepted, revised in Phase 2 (insert-only supersession approved by the product owner)

**Context.** Pillar 1 requires per-fact provenance, valid-time and transaction-time queries, immutability, strict tenancy, transactional consistency with investigations, and auditability. Pilot scale is modest (NFR-06).

**Decision.** Use a mature relational database (PostgreSQL, approved in ADR-010; see ADR-013 for hosting provider) with: an entity registry; append-only fact tables carrying a `valid_period` (valid time) and `recorded_at` (transaction time); **supersession as a separate insert-only table recording the overlap interval** (see the revision below); a conclusion-dependency table; materialised current-state views; row-level security by tenant. Bitemporal logic is encapsulated in the Memory module's query API.

**Alternatives.**
- *Event-sourced store with projections.* Considered seriously; raw events are in fact stored append-only (FR-C-01). Rejected as the *primary* memory model because queries over facts with valid-time semantics are more natural on fact tables than on replayed event streams, and auditors reason in facts, not events.
- *Purpose-built bitemporal database (e.g., XTDB-class systems).* Attractive semantics; rejected for now due to ecosystem maturity, operational familiarity, tenancy tooling (RLS) and hiring. Revisit if bitemporal query complexity becomes the dominant engineering cost.
- *Document database.* Rejected: weak transactional guarantees across the investigation/memory boundary and weaker tenancy enforcement.

**Consequences.** Query complexity lives in one module; fact-table growth must be managed (partitioning, retention tiers; TR-03); differential tests against an independent reference model are required for supersession invariants.

**Revision (Phase 2, approved).** The original text put `superseded_at` and `superseded_by` on the fact row. Setting them is an UPDATE, which contradicts append-only storage (P2-AC-01). The approved design: **fact rows are immutable**; the application role has no UPDATE or DELETE privilege and triggers reject mutation from any other role. Supersession is a row in `fact_supersession` naming the superseded fact, the superseding fact, the **overlap interval** and the provenance of the decision. A fact's effective validity at a known time is its own valid period minus the overlaps recorded at or before that time, so a new fact displaces only the valid time it overlaps and no remnant rows are written. Competing facts that may not supersede each other are preserved and recorded in `fact_conflict`. The single permitted exception is controlled erasure of personal content (ADR-014 revision, database design section 9).

**Implementation record (Phase 2).** PostgreSQL 16, explicit SQL through `JdbcClient`, `tstzrange` valid time, row-level security forced on every tenant table. Verified by `ImmutabilityIT`, `BitemporalQueryIT` and `BitemporalReferenceModelIT` (10,197 supersessions compared with the reference model). No separate current-state view was needed.

**Revisit when.** Point-in-time query latency exceeds NFR-08 at pilot scale after indexing/partitioning, or the team spends more than ~20% of Memory-module effort on temporal plumbing.

---

## ADR-003 — No property-graph database initially

**Status:** Accepted

**Context.** The domain is relationship-rich, which invites a graph database reflexively. Actual Phase 2–5 queries are shallow: Person → Account → Asset → Control → Obligation/Risk (≤ 3–4 hops), scoped by tenant and time.

**Decision.** Model relationships as temporal relationship facts in the relational store. Provide a graph-shaped read API (neighbourhood queries) implemented with joins and recursive CTEs where needed. Do not introduce a graph database.

**Alternatives.**
- *Graph database as primary store.* Rejected: bitemporal versioning and tenancy are immature or bespoke in most graph stores; dual-write to graph + relational doubles consistency risk.
- *Graph projection (read-only replica) from fact tables.* Reasonable future step; not needed now.

**Consequences.** Some traversal queries will be verbose; keep them in the Memory module. Keep relationship facts normalised so a projection can be built later.

**Revisit when.** A required feature needs variable-depth traversal (> 4 hops), path-finding, or graph algorithms (centrality, blast-radius ranking) at interactive latency, or relationship-fact volume makes join-based neighbourhood queries exceed NFR-08.

---

## ADR-004 — No vector store initially; structured similarity first

**Status:** Accepted

**Context.** "Similar historical findings" and "related policy text" could use embeddings. Pillar 1 memory is structured facts, not documents.

**Decision.** Implement similarity via structured attributes (rule, entity types, controls, time window) and database full-text search. Defer embeddings. If embeddings are later needed for document-heavy obligations/policies, prefer an extension within the relational store (pgvector-class) over a separate system, to keep tenancy and audit uniform.

**Alternatives.** Dedicated vector database: rejected now; adds a store with weaker tenancy guarantees for a feature that is not on the critical path.

**Consequences.** Enrichment "similar cases" is precise but narrow in Phase 5. Document-level retrieval is deferred to Post-build Milestone 1 or later.

**Revisit when.** Obligation/policy document ingestion enters scope, or users report that structured similarity misses relevant precedents.

**Phase 5 design note (proposed, awaiting approval).** Unchanged: no vector store. Similar cases use a deterministic structured score (same rule and finding type, affected entity types, shared controls, obligations and risks, privileged flag, recency), with the top 5 kept ([PHASE5_IMPLEMENTATION_SPEC.md](PHASE5_IMPLEMENTATION_SPEC.md) section 7.3). The codebase has no full-text search yet, and Phase 5 data has no documents, so none is added. Embeddings would be proposed, inside PostgreSQL and in a new ADR, only if a labelled precedent set of at least 50 findings shows that structured scoring finds fewer than 80% of relevant precedents in its top 5 **and** text similarity finds at least 90% of those missed within the latency budget (spec section 7.8).

---

## ADR-005 — Transactional outbox with database-backed queue; broker deferred

**Status:** Accepted

**Context.** Reliable, ordered, idempotent background processing is required (NFR-03). Pilot throughput is ~10⁵ events/day/tenant.

**Decision.** Domain writes and outbox rows commit in one transaction; a dispatcher moves outbox rows to a database-backed job queue with per-tenant and per-entity ordering keys; workers process with idempotency keys and retries. The queue is behind an interface.

**Alternatives.** Kafka/Pulsar/NATS from the start: rejected for pilot as operational overhead without need; SQS-class managed queues: acceptable later but would couple to a provider before ADR-013 is decided.

**Consequences.** Simple operations; one fewer system; throughput ceiling in the low thousands of jobs/second, well above pilot need.

**Revisit when.** Sustained throughput exceeds ~500 jobs/s, or cross-region fan-out, or external consumers need a streaming interface.

**Implementation record (Phase 2).** Outbox rows are written in the business transaction. A Java worker with its own least-privilege database role claims rows with `FOR UPDATE SKIP LOCKED`, runs each handler in a tenant transaction after recording the event in `processed_event` (idempotent redelivery), retries with exponential backoff and parks failures as DEAD. **Known limitation:** ordering per partition key holds for a single worker instance; multiple instances would need a partition lease. The only consumer in Phase 2 is the conclusion-staleness handler.

**Implementation record (Phase 3).** Used as designed, with three additions. Handlers may now receive the command context, so they can act as the internal system actor. A publisher can schedule an event for later (`available_at`), which is how time conditions (grace periods, contract end dates) are evaluated without a scheduler, and how webhook retries back off. The worker now keeps claiming batches while a full batch is returned; the poll interval is how often an idle worker looks, not a throughput limit (measured in [PHASE3_TEST_REPORT.md](PHASE3_TEST_REPORT.md)). A broker was not introduced. The single-instance ordering limit remains.

---

## ADR-006 — Hash-chained, append-only audit log with external anchoring

**Status:** Accepted, clarified in Phase 2 (limits of a hash chain made explicit)

**Context.** Tamper evidence is required (NFR-01), including against CONTINUUM operators.

**Decision.** Per-tenant append-only audit table with sequence numbers and `hash = H(prev_hash ‖ canonical(record))`; database roles for the application have no UPDATE/DELETE on it; periodic export of chain-head anchors to a customer-visible/customer-controlled location; a verification utility recomputes the chain.

**Alternatives.** Blockchain/ledger databases (e.g., QLDB-class): rejected as provider-coupling and operational complexity for a property achievable with hash chaining. WORM object storage for audit exports: complementary, adopt in Post-build Milestone 1.

**Consequences.** Tamper *evidence*, not tamper *prevention*; anchoring frequency is a tenant setting; canonicalisation of records must be stable.

**Revisit when.** A customer or regulator requires third-party timestamping or a specific ledger technology.

**Clarification (Phase 2, approved).** A hash chain alone detects modification, deletion or reordering of records **inside** the chain. It does **not**, by itself, detect truncation of the tail, nor a complete rewrite of the chain by a party that can write to the database and knows the algorithm. It must therefore not be described as tamper-proof. External anchoring of the head hash, which would close both gaps, remains a post-build milestone 1 requirement.

**Implementation record (Phase 2).** One record per command; SHA-256 over a domain tag and length-prefixed fields (including the previous hash); deterministic canonical JSON for details; a per-tenant advisory lock serialises appends so sequences are gap-free; no mutable head table. `AuditIT` proves detection of edits to any field, byte flips in stored hashes, deletion, reordering and forged records, including a single-byte change at the start, middle and end of a 100,000-record chain, **and** demonstrates the two undetected cases above as named `knownLimitation_*` tests.

---

## ADR-007 — Model-provider abstraction with ≥2 providers and a deterministic stub

**Status:** Accepted as direction only (D-7, product owner, 2026-11-13); implementation deferred to Phase 5

**Context.** Vendor neutrality, provider risk (TR-10), per-tenant AI policy and residency (SEC-16, SEC-41).

**Decision.** All model calls go through `invoke(templateId, templateVersion, contextPackage, constraints)` returning structured output and a trace. Implement adapters for at least two commercial providers and a deterministic stub for CI. Templates are versioned in the repository. Provider selection is per tenant and per capability.

**Alternatives.** Direct SDK calls in domain code: rejected (lock-in, untestable). Third-party gateway products: acceptable later as an adapter, not as the abstraction.

**Consequences.** Slight indirection cost; strong testability; enables AI kill-switch per tenant.

**Revisit when.** Never for the abstraction itself; adapters are added as needed.

**Phase 5 implementation record (2026-11-16).** The abstraction lives in `platform.ai`. The provider interface `ModelProvider.generate(ProviderRequest)` has no tenant context and no database access. The gateway `ModelGateway` applies the tenant AI policy and kill switches, routes deterministically through a configured model catalogue, reserves and settles the tenant budget, and is the only entry point used by the `enrichment` module. Provider choices (ADR-021): Gemini and Groq as the two commercial providers, Ollama as an optional local provider, and a deterministic stub with fault modes for CI. Adapters use plain HTTPS/JSON through one egress client and no vendor SDK. Model ids are pinned per catalogue entry after a recorded selection run; no version is committed in advance. Details: [PHASE5_IMPLEMENTATION_SPEC.md](PHASE5_IMPLEMENTATION_SPEC.md) section 5.

---

## ADR-008 — No general agent framework; fixed, auditable enrichment pipeline

**Status:** Accepted as direction only (D-7, product owner, 2026-11-13); implementation deferred to Phase 5

**Context.** Vision forbids a generic agent platform; AI must be explainable and side-effect free; agent frameworks encourage open-ended tool loops that are hard to audit and budget.

**Decision.** Enrichment is a fixed sequence: build context package (code) → invoke model (ADR-007) → validate schema and citations (code) → store Enrichment. No autonomous loops, no tool-calling in Phases 2–5. Multi-step reasoning, if later required, is implemented as explicit, named steps with recorded traces and per-step budgets, not as an open-ended agent.

**Alternatives.** Adopt an agent framework: rejected now; re-evaluate only for bounded, high-value tasks (e.g., multi-source evidence gathering) once the fixed pipeline is proven and measured.

**Consequences.** Lower capability ceiling for AI in early phases; far higher auditability; predictable cost.

**Revisit when.** A measured gap exists that a bounded multi-step process would close, and the trace/budget model for it is designed.

**Phase 5 implementation record (2026-11-16).** The fixed sequence is realised as: build context package in Java → apply tenant policy → select provider and model → invoke with a versioned template → validate output schema → validate every citation against the aliases of that exact package → discard uncited non-hypothesis statements → persist only validated Enrichment records → attach to the finding by reference → record full provenance. Retries are new attempts of the same step (bounded, with fallback); there is no repair loop and no tool calling. Model calls run outside any database transaction (ADR-020). Four fixed capabilities: consequence analysis, similar cases, scope suggestion, draft narrative. Details: [PHASE5_IMPLEMENTATION_SPEC.md](PHASE5_IMPLEMENTATION_SPEC.md) sections 4, 8 to 10.

---

## ADR-009 — CloudEvents-compatible canonical event envelope

**Status:** Accepted

**Context.** Vendor-neutral ingestion needs a stable envelope; CloudEvents is a widely adopted, provider-neutral specification.

**Decision.** Wrap all inbound and outbound events in a CloudEvents-compatible envelope with CONTINUUM extension attributes (tenant, source system, connector version, dedup key, subject references, canonical type). Payload schemas per canonical type are versioned.

**Alternatives.** Bespoke envelope: rejected (no benefit). Vendor-specific formats passed through: rejected (couples rules to vendors).

**Consequences.** Interoperable with common brokers and webhook tooling; small envelope overhead.
**Implementation record (Phase 3).** Approved by the product owner. Structured-mode JSON. Required: `specversion` (only `1.0`), `id`, `source`, `type` (the canonical type), `time` (occurrence time), `data` (an object). CONTINUUM extension attributes, in the lowercase-alphanumeric form CloudEvents requires: `sourcesystem` (the architecture's `source_system_id`), `connectorversion`, `dedupkey` (defaults to `id`), `schemaversion` (default `1.0`), `correlationid`, `subjectrefs`, and `tenantid`, an **untrusted assertion** that is compared with the authenticated tenant and refused on mismatch. `received_at` is set by the server and never accepted. Unknown attributes and unknown payload fields are refused. Compatibility rule: any minor version of a supported major is accepted. Seven canonical person and identity types have closed payload schemas. Verified by `EventIngestionIT` (invalid envelopes, versions, tenant binding) and `ConcurrentIngestionIT`.

---

## ADR-010 — Implementation language and runtime: Java 21 and Spring Boot

**Status:** Accepted (approved by the user in Phase 1 decision update 1; supersedes the earlier Proposed recommendation of TypeScript on Node.js)

**Context.** One language for the modular monolith is strongly preferred (one build, one boundary-enforcement toolchain, one on-call skill set). Requirements favour strong typing (domain invariants), good relational tooling, mature OIDC and cryptography libraries, long-running background workers, and reasonable model-provider SDK support. The approval of the JVM stack reflects the team's skills and the enterprise-integration profile of the beachhead segment. This decision changes no requirement, domain rule, security requirement, acceptance criterion or pillar.

**Decision (approved stack).**

| Area | Choice |
|---|---|
| Backend language and runtime | **Java 21** (LTS) |
| Backend framework | **Spring Boot** |
| Database | **PostgreSQL** |
| API | **REST with OpenAPI** (ADR-016) |
| Architecture | **Modular monolith** with explicit bounded modules (ADR-001) |
| Background processing | **Java workers** using the transactional outbox pattern (ADR-005), same codebase as the API with separate entrypoints |
| Frontend | **Next.js + TypeScript**, a separate client of the REST API, introduced in the UI phase (Phase 4, minimal operator console). No frontend work in Phases 2 and 3. |

**Persistence approach (recommended defaults, to be confirmed in the Phase 2 technical design; none requires new infrastructure).**

1. **Explicit SQL for all bitemporal, fact, conclusion-dependency and audit access.** Valid-time and transaction-time predicates, supersession, as-of queries and recursive neighbourhood queries are written as readable SQL (Java text blocks or versioned `.sql` resources) and are never generated or obscured by an ORM. This is a binding constraint, not a preference.
2. **Spring `JdbcClient` (built on `JdbcTemplate`) over a HikariCP pool** as the default data-access mechanism, with hand-written row mappers. It keeps SQL visible, adds no code generation, and integrates with Spring transaction management.
3. **No JPA/Hibernate for the Memory, Investigation, Verification or Audit modules.** Entity-state tracking, lazy loading and implicit flushing conflict with append-only, bitemporal semantics and make the tenant context harder to audit. Spring Data JDBC may be used for simple, non-temporal platform configuration records if it reduces boilerplate; this is optional.
4. **jOOQ is a deferred option**, adopted only if hand-written SQL becomes error-prone at scale (type-safe query construction while keeping SQL semantics). It is not introduced in Phase 2 because it adds a code-generation step.
5. **Flyway for schema migrations**, as versioned SQL files in the repository, including RLS policies and the audit-table grants (SEC-10, SEC-30).
6. **Tenant context per transaction.** Each transaction sets the tenant (for example via a transaction-local database setting) before any statement so PostgreSQL row-level security applies; repositories refuse to run without it (SEC-12).
7. **Outbox and worker queue in PostgreSQL** (ADR-005), claiming rows with `SELECT ... FOR UPDATE SKIP LOCKED` and per-tenant and per-entity ordering keys. No separate message broker in Phases 2–5.
8. **Boundary enforcement** with a build-time architecture test (ArchUnit) and/or Spring Modulith verification, to be selected in Phase 2. Either keeps ADR-001's rule that no module reads another module's tables.
9. **Integration tests against a real PostgreSQL** (for example via Testcontainers) so RLS, supersession and as-of queries are tested against the actual engine, not an in-memory substitute.

**Explicit exclusions for Phase 2 (and by default Phases 3–5).**
- **No separate Python AI service.** Enrichment is implemented inside the Java modular monolith behind the model-provider abstraction (ADR-007) and the fixed pipeline (ADR-008). Provider adapters use plain HTTPS/JSON clients or vendor Java SDKs.
- **No microservices.** Module extraction remains a later option under ADR-001's revisit conditions.
- **No ORM-driven schema generation**, graph database or vector database (ADR-003, ADR-004).

**Alternatives considered.**
- *TypeScript on Node.js* (the earlier recommendation). Single language with the frontend and fast iteration; not chosen because the approved team profile and enterprise-integration needs favour the JVM.
- *Kotlin on the JVM.* Same platform with more concise syntax; not chosen, to keep one mainstream language and a single hiring profile.
- *Python.* Best AI ecosystem, weaker static guarantees for domain invariants; rejected for the core, and an AI side service is explicitly excluded for now.
- *Go.* Excellent for workers and connectors; less ergonomic for rich domain models.
- *Polyglot (a Java core plus a Python AI service).* Defensible only once AI workload justifies extraction; rejected for the monolith phase.

**Consequences.** Strong typing and mature tooling for domain invariants, OIDC, cryptography and background processing. The Java backend and the TypeScript frontend share a contract through OpenAPI, not shared types, so the OpenAPI document is a first-class, versioned artefact with contract tests (P2-AC-09). Two toolchains exist, but the frontend does not appear until Phase 4. Explicit SQL costs some boilerplate in exchange for auditability of temporal logic.

**Revisit when.** Hand-written SQL becomes a measurable source of defects (consider jOOQ), or a measured AI workload cannot be served in-process (consider extraction under ADR-001, which would be a new ADR).

**Implementation record (Phase 2).** Maven; Java 21 enforced by Maven Enforcer (`[21,22)`) with `release 21`; Spring Boot **4.1.2**, the supported line (3.5 reached end of life on 2026-06-30), pinned exactly; Flyway, HikariCP and the PostgreSQL driver at the versions managed by that BOM; springdoc-openapi 3.2.0. Enforcer also bans Hibernate, JPA and in-memory databases. No ORM, no Python service, no microservices. Build verified on JDK 21.0.11. The JDK on this machine's `PATH` is 25; builds use `JAVA_HOME` (21).

**Phase 5 note (2026-11-15).** This decision was already Accepted (Java 21, Spring Boot, AI in-process, no Python AI service). The product owner confirmed it for Phase 5 on 2026-11-15: AI runs inside the existing modular monolith, with no Python service and no separate AI microservice. Phase 5 uses no vendor SDKs for model providers (plain HTTPS/JSON adapters, ADR-021). The output schema is enforced by an in-house strict validator kept in agreement with the JSON Schema documents by a test (`OutputSchemaValidatorTest`), so no main-scope JSON-schema library was added (D5-06 resolved without a new dependency).

---

## ADR-011 — Authorisation as policy-as-data evaluated through a central Java authorisation boundary

**Status:** Accepted — decision D-3 approved by the product owner; revised in Phase 2 (supersedes the earlier "evaluated by a policy engine" draft)

**Context.** Fine-grained authorisation with scopes, impact classes and relationship conditions (SEC-50..56), where every decision must be explicit, deterministic, testable and auditable.

**Decision.** Represent roles, grants and rules as versioned **policy data** in the database. Evaluate every decision through **one central Java authorisation boundary** (`AuthorisationService`) using a pure, deterministic evaluator: a rule applies when its action matches, its role is held (or is `*`) and its stated conditions hold; any applicable DENY denies (DENY overrides ALLOW); otherwise the lowest-numbered applicable ALLOW allows; otherwise the request is denied (default deny). Conditions use a small closed vocabulary (`basis`, `actorType`, `requireSourceGrant`). Each allowing decision returns the policy version and rule that authorised it (for example `v1:r26`), which is stored on facts as authorisation information. Denials are audited.

**Not adopted.** A heavyweight policy engine (Cedar-class, OPA/Rego-class, or OpenFGA/Zanzibar-class). The final selection of one of them is **deferred**; none is justified by a demonstrated need in Phase 2. Revisit if rules need relationship traversal (deep scope hierarchies), policy authoring by non-engineers, or conditions beyond the closed vocabulary. Any candidate must offer a JVM-embeddable or low-latency integration path (ADR-010).

**Alternatives.** Hard-coded role checks: rejected (unauditable, drift). Database-only RLS: insufficient for action-level and relationship conditions; RLS remains a second line of defence.

**Consequences.** Policies are testable artefacts; the evaluator is a pure function with 100% explicit unit tests. Policy changes are data changes: there is **no API yet to publish a new policy version** (deferred); the default template is copied into each tenant at provisioning.

**Implementation record (Phase 2).** `PolicyEvaluatorTest` (11 tests) covers default deny, DENY precedence irrespective of rule order, basis and actor-type conditions, source grants and determinism. `FactWriteIT`, `AuditIT` and `ErasureIT` exercise the policy end to end, including the rule that a human cannot write observed, derived or inferred facts even when assigned a permissive role.

**Implementation record (Phase 3).** Forty-two rules were added to the policy template (new actions for integration, rule authoring and activation, findings, replay, webhooks, entity-match review and policy reading; the `integration_admin` role; and the permissions the internal system actor needs). **Existing tenants are not changed silently:** an operator runs `platform.roll_out_policy_template`, which creates the next policy version (all earlier rules plus any missing template rule), records a rollout row, and is idempotent. Earlier versions are never touched. Verified by `PolicyRolloutIT`. The rollout record is insert-only but is not in the hash-chained audit log (SR-19).


**Implementation record (final product completion, 2026-12-13; FR-A-02).** The deferred API to publish a policy version now exists, scoped to one tenant. A tenant administrator grants and revokes permissions (`POST /api/v1/platform/policy/changes`, reason required). Each change publishes the next insert-only policy version through the same evaluator; nothing earlier is rewritten, and each change is audited. Custom roles (`custom_` names) can be created and held by people only. Migration V039 adds `platform.policy.manage` and database guards: no rule may name the AI actor, and a system actor cannot hold a custom role. The service refuses system and AI roles as targets, permissions that belong to system processes, and removing the administrator's own administration permissions. The evaluator, DENY precedence and default deny are unchanged. A heavyweight policy engine is still not adopted. Tests: `TenantPolicyAdministrationIT`, `ProvisioningIT`, `TenantIsolationApiIT`.
---

## ADR-012 — Tenancy: pooled with row-level security by default; dedicated tier available

**Status:** Accepted

**Context.** Strong isolation (NFR-02) with economical operations for mid-sized customers; some customers will demand physical separation.

**Decision.** Default pooled tier: shared database, `tenant_id` on every row, database-enforced RLS bound to a per-request tenant context, per-tenant encryption keys for evidence and sensitive columns. Dedicated tier: separate database (and optionally object store and keys) per tenant, same application code. Isolation tests in CI (SEC-13).

**Alternatives.** Dedicated-only: rejected (cost at low ARPA, operational sprawl). Pooled-only: rejected (blocks customers with hard requirements).

**Consequences.** Two deployment configurations to test; tenant context plumbing is mandatory everywhere.

**Implementation record (Phase 2).** The pooled tier is built and tested: a non-owner, non-superuser application role, `FORCE ROW LEVEL SECURITY` on every tenant table, a transaction-local tenant setting, fail-closed and fail-loud behaviour, and a startup self-check that refuses to run if the role model is unsafe (`TenantIsolationIT`, `TenantIsolationApiIT`, `DatabaseSecurityIT`). The dedicated tier is **not** built or tested (post-build milestone 1, POST1-AC-05). **Residual risk, stated plainly:** the application role can set the tenant setting to any value, so RLS protects against missing or incorrect code paths, not against a fully compromised application process.


**Implementation record (final product completion, 2026-12-13; NFR-09).** Per-tenant keys are realised as keys derived per tenant by HKDF-SHA256 from the master key. Inputs: salt `continuum/tenant-data-key/v1`; info binds the key reference and the tenant id. Derived key versions carry a marker bit, and values sealed under a master version still open. A key-management service holding the master key remains pending (it needs a host). Dedicated tier: not built. Tests: `TenantKeysTest`, `PayloadCipherTest`.
---

## ADR-013 — Cloud provider and regions

**Status:** Deferred

**Context.** Data residency matters to the beachhead segment; provider choice has commercial and partnership implications beyond architecture.

**Decision.** Use only commodity managed services (relational DB, object storage, KMS, queue, container runtime) so that the application is portable across major providers. Decide the provider and initial regions before Post-build Milestone 1 (Pilot Readiness and Hardening), informed by design partners' residency requirements.

**Trigger to decide.** Signing the first design partner, or start of Post-build Milestone 1, whichever is earlier.

---

## ADR-014 — Claims are not observations: basis precedence and verification independence

**Status:** Accepted (domain decision), precedence algorithm clarified in Phase 2 (approved)

**Context.** Pillar 3's core promise.

**Decision.** Every fact carries a `basis` (`observed`, `asserted`, `derived`, `inferred`). Supersession precedence `observed > derived > asserted > inferred`. A human claim of completion never produces an observed fact. Verification requirements carry an independence rule enforced from identities. Where a connector read-back is available for a predicate, attestation cannot substitute without an approver-recorded exception. AI cannot perform any state transition.

**Alternatives.** Treat completion claims as state (the ticketing-system model): rejected; it is the failure mode the product exists to address.

**Consequences.** Some friction for action owners; this friction is the feature. UX must make the pending-verification state feel normal, not accusatory.

**Clarification (Phase 2, approved).** Precedence is `observed > derived > asserted > inferred`. A new fact supersedes an existing fact of the same key over their valid-time overlap **only** when its rank is higher, or when its rank is equal **and** it comes from the same source relationship (a newer report from the same source system; for assertions, a later assertion by the same person). Equal-ranked facts from different sources do **not** supersede each other, and lower-ranked facts never supersede higher-ranked ones; in both cases both facts are preserved, a conflict is recorded, and reads expose unresolved conflicts. Facts are never discarded to simplify current-state reads. (This replaces the Stage 1 draft rule "greater than or equal".)

**Observed facts (approved).** Only explicitly authorised source-system actors may write OBSERVED facts, and only for a source system they hold a grant for. A human assertion never becomes an observed fact. Every fact retains actor identity, source provenance and the policy rule that authorised the write.

**Personal-data erasure (approved).** Erasure is a narrowly scoped, authorised, audited database function; application roles receive no general UPDATE or DELETE. It clears personal content in applicable live storage and preserves structure and non-personal audit metadata. Limits (backups, WAL, replicas, dead tuples before vacuum, logs, external copies) are documented and demonstrated by test, not claimed away.

**Implementation record (Phase 2).** `PrecedenceRuleTest` covers all 32 combinations of new basis, existing basis and source relationship; `FactWriteIT` exercises each rule through the real write path; `BitemporalReferenceModelIT` verifies the whole behaviour against an independent model.

---

## ADR-015 — Declarative, non-Turing-complete rule language with named rule functions in code

**Status:** Accepted

**Context.** Administrators must author common rules (FR-C-10); evaluations must be reproducible (NFR-12); arbitrary code in rules is a security and audit risk.

**Decision.** Rules are declarative documents (YAML/JSON initially) over a constrained query vocabulary with time functions, freshness policies and verification templates. Complex logic is implemented as versioned, tested rule functions in the codebase and referenced by name. Dry-run and replay are first-class.

**Alternatives.** Embedded general-purpose scripting: rejected (reproducibility, safety). Rego/Cedar for rules: plausible; evaluated in Phase 3 as the expression layer if the constrained vocabulary proves limiting.

**Consequences.** Some rules will need engineering; the authoring surface stays safe.

**Implementation record (Phase 3).** Approved by the product owner. Rules are immutable JSON documents with a closed vocabulary: `fact`, `related`, `time` and `function` conditions; tests `eq`, `neq`, `in`, `exists`, `absent`, `before`, `after`; quantifiers `any`, `all`, `none`; bounded traversal; named, versioned rule functions registered in code (one exists). A validating parser refuses anything else, undefined names, unknown functions and oversize documents. Evaluation is a pure function of the rule, the root, a snapshot and an explicit time, with stable ordering, and produces a result hash. Activation is a separate audited act with an effective date. Dry-run and replay are first class. Rego and Cedar were **not** adopted. Five built-in rules ship. Verified by `RuleParserTest` (13), `RuleEvaluatorTest` (14), `BuiltInRulesIT`, `ReplayIT`. Usability of authoring by a non-engineer is **not verified** (P3-AC-09).

**Phase 5 cross-reference.** The rule engine stays deterministic and separate from AI enrichment. That separation is an explicit, build-enforced decision in ADR-022 (accepted and implemented in Phase 5): rules never read enrichment output, and AI never changes severity, assessments or any state.

---

## ADR-016 — API style: REST with OpenAPI plus outbound webhooks; GraphQL deferred

**Status:** Accepted

**Context.** API-first; customers' GRC and ITSM tools integrate via REST and webhooks; auditors need exports.

**Decision.** Versioned REST API described by OpenAPI; resource-oriented endpoints for memory (with explicit temporal query parameters), findings, investigations, actions, verifications, approvals, audit; outbound webhooks using the canonical event envelope; bulk export endpoints. GraphQL considered later for the UI if query flexibility becomes a bottleneck.

**Consequences.** Straightforward integration; temporal query parameters must be explicit and documented.

**Implementation record (Phase 2).** REST under `/api/v1`, 14 operations, code-first OpenAPI with a committed snapshot ([api/openapi.json](api/openapi.json)), RFC 9457 problem responses. Every operation is exercised by a contract test that validates real requests and responses, including errors, against the generated document (`OpenApiContractIT`). Outbound webhooks are not built (Phase 3).

**Implementation record (Phase 3).** The API now has 42 operations; the 13 Phase 2 paths and every Phase 2 schema in the snapshot are unchanged. Outbound finding webhooks are built under ADR-018. Every operation is exercised by a contract test (`OpenApiContractIT`, 42 of 42).

---

## ADR-017 — Raw payload encryption and the secret provider

**Status:** Accepted (product-owner decision at Phase 3 authorisation)

**Context.** SEC-24 requires raw event payloads to be encrypted and kept from rule and AI components. A key must never be in source or in the database, and a deployment must be able to rotate keys.

**Decision.** The entire received envelope is sealed with AES-256-GCM in application code before it is stored. Each payload gets a fresh random 96-bit nonce. The authenticated additional data is `tenant | source | event`. The database stores the ciphertext, the nonce, the **key reference** and the **key version**, never a key. Keys are obtained through one interface, `SecretProvider`, newest version first; the shipped implementation reads configuration supplied by the environment or a mounted secret. Production refuses to start without a 256-bit key. Reading a raw payload requires `integration.rawevent.read` (`integration_admin`, `auditor_readonly`) and is audited, including denied attempts. Rule evaluation has no code path to the payload.

**Alternatives.** Database-level column encryption: rejected (keys visible to the database). Storing nothing raw: rejected (FR-C-01 requires the raw payload to be retrievable).

**Consequences.** Rotation is by adding a key version. Removing a version makes payloads sealed under it unreadable, which is an access control, not erasure. **Limits:** no secrets manager or KMS is integrated; one reference serves all tenants; old events are not re-encrypted; raw payloads are outside Phase 2 erasure (SR-16, SR-17). **Revisit when** a KMS is chosen or erasure must cover raw events (per-tenant or per-subject keys).

---

## ADR-018 — Connector authentication and outbound webhook security

**Status:** Accepted (product-owner decision at Phase 3 authorisation)

**Context.** SEC-23 requires inbound webhooks to be authenticated by signature or mutual TLS with replay protection and rate limiting. Phase 2 authenticates every caller with a bearer token. Outbound webhooks introduce server-side request forgery risk.

**Decision.**
- **Connector API calls** use OAuth2 client-credentials bearer tokens, validated like every other token (signature, issuer, audience, expiry). In addition the token must carry the ingest scope and the scope of the specific source, the caller must be that source's registered system actor, and the tenant comes only from the token.
- **Inbound webhooks** use HMAC-SHA256 over `timestamp + "." + body`, a bounded timestamp, a secret per source with any configured version accepted (rotation without downtime), per-source rate limiting before verification, a uniform 401, and no persistence before the signature verifies. A bearer token is **not** accepted in place of the signature.
- **Outbound webhooks** are signed the same way, idempotent per subscription, finding and version, retried with exponential backoff, and restricted: exact-host allowlist, HTTPS, no credentials in the URL, resolved addresses must be public, no redirects, response body never read, destination re-validated before every delivery.

**Alternatives.** Mutual TLS: deferred until a real connector needs it. A shared static API key: rejected.

**Consequences.** Replay inside the window is harmless because the dedup key makes it a duplicate. The rate limiter is per instance. DNS rebinding is not stopped in code (SR-20). **Revisit when** a real connector is added or the deployment gains a gateway.

---

## ADR-019 — Findings, replay and the assessment vocabulary

**Status:** Accepted by the product owner on 2026-11-13 (implemented in Phase 3)

**Context.** A finding must be explainable and reproducible, must not claim more than it knows, and must not pre-empt Phase 4.

**Decision.** A finding is a stable identity plus immutable versions. Its current state is its latest version. The assessment vocabulary is `OPEN_ASSESSED`, `STALE_PENDING_REASSESSMENT` and `CONDITION_NOT_CURRENTLY_OBSERVED`; it deliberately contains nothing like "resolved" or "verified", which belong to Phase 4. Equivalent results attach to the open finding; a recurrence after clearing is a new episode linked to its predecessor. A finding is represented in memory by a `FINDING` entity whose derived `finding_state` fact depends on the facts the evaluation cited, so Phase 2 staleness propagation applies unchanged. Confidence is a documented deterministic heuristic over fact basis, confidence, freshness and unknowns; it is not a probability. Replay re-evaluates stored evaluations at their stored valid, known and evaluation times and compares result hashes; it never re-runs ingestion. A dry-run evaluates a rule version over a historical window, and a database check forbids recording a run that changed live finding versions.

**Consequences.** Re-observing a fact can add one version with the same assessment (the evidence is refreshed). Linkage between records is reported as linkage, never causation. **Revisit when** Phase 4 defines what an investigation does with a finding.


**Revision (final product completion, 2026-12-13; FR-I-10, product-owner decision "Reopen by rule").** When the condition behind a closed investigation is observed again, the investigation now reopens by rule. It records `REOPENED_BY_RULE`, keeps the earlier closure in its history and tells the owner. Previously it only started a new finding episode. The assessment vocabulary and the deterministic rules are unchanged: the rule engine still only records findings, and the reopening is done by the investigation module from the finding event. Tests: `SignatureCriteriaEvidenceIT`.
---

## ADR-020 — AI enrichment runtime: an in-process `enrichment` module with model calls outside database transactions

**Status:** Accepted and implemented (Phase 5, 2026-11-16; the product owner's implementation mandate of 2026-11-15 incorporated the design-review corrections below). Implementation: `com.continuum.enrichment`, `com.continuum.platform.ai`, `TwoPhaseOutboxHandler`, `OutboxCheckpoints`, migration V023.

**Context.** ADR-001 and ADR-010 require AI in-process in the Java monolith; the product owner confirmed this on 2026-11-15 (no Python service, no separate AI service). SYSTEM_ARCHITECTURE driver D3 requires the AI reasoning service to be a module separate from the rule engine, while its section 3 had placed it inside the change-intelligence module. The outbox runs every handler inside one tenant transaction as `system:continuum`, with one handler per event type; a model call takes seconds and must not hold a database transaction. SEC-54 requires AI actors to be denied every state transition by policy.

**Decision.**
- A new module `enrichment` (the AI reasoning service) beside `intelligence`, plus `platform.ai` for the provider abstraction, tenant AI policy and budgets.
- Enrichment is triggered by a new event, `intelligence.finding.recorded`, published by the finding service in the finding's own transaction. It is processed by a **two-phase outbox handler**:
  - *prepare*, in a tenant transaction and audited: build the package, route, reserve budget;
  - *call*, outside any transaction and without tenant data access: invoke the provider;
  - *complete*, in a tenant transaction and audited: validate, persist, settle.
- Handlers may declare their actor. Enrichment runs as a dedicated system actor, `system:continuum-ai`, holding only the role `ai_system`.

**Alternatives.**
- A separate AI job queue: rejected, as a second queue mechanism beside ADR-005.
- Calling the model inside the handler transaction: rejected (held connections, a blocked tenant queue).
- Placing AI inside `intelligence`: rejected (D3, ADR-022).
- A Python or separate AI service: excluded by the product owner and ADR-010.

**Consequences.** A small, default-preserving extension of the platform outbox, plus one additive event in `intelligence`. Findings never wait for AI. Every AI step is attributable to a named process. Retries and fallback use delayed outbox events.

**Design-review corrections, implemented (2026-11-16).**
- *Ownership and leases:* every provider attempt is an `enrichment.invocation` row with a lease token and expiry; an attempt that can no longer complete (its worker crashed, its delivery failed, or its lease expired) is closed as `OUTCOME_UNKNOWN` by the next delivery before a new attempt starts, and a late completion of a closed attempt is discarded. Outbox acknowledgement and failure are fenced by the claim's attempt number, so a stale worker cannot acknowledge a newer claim.
- *Budget under uncertainty:* a reservation precedes every call and is never released merely because no response was recorded. `OUTCOME_UNKNOWN`, timeouts, 5xx and lost responses are charged at the full reservation (`ESTIMATED_CONSERVATIVE`); only a failure the provider certainly did not process (`NOT_BILLED`, for example 429 or a connection refusal) releases it. Settlement is idempotent (one terminal ledger entry per invocation). Retries and fallbacks reserve again, so they can never bypass the budget. The next attempt after an unknown outcome is marked `duplicate_call_risk`.
- *Kill switches:* checked in the trigger, in prepare and again in complete; a response that arrives after a switch was turned off is recorded as `DISCARDED_KILLED`, charged, and never shown.
- *Crash tests:* `BudgetIT` crashes the process (an `Error` at an exact checkpoint) after the reservation, after the provider accepted the request, after the response and after completion, and asserts conservative accounting and idempotent recovery in each case.

**Revisit when.** AI workload needs its own scaling or isolation (ADR-001's extraction trigger), or several application instances need shared circuit and ordering state.

---

## ADR-021 — Hybrid model-provider strategy: two hosted commercial providers, an optional local provider and a deterministic stub

**Status:** Accepted and implemented (Phase 5, 2026-11-16). Adapters: `GeminiModelProvider`, `GroqModelProvider`, `OllamaModelProvider` (optional), `StubModelProvider`; one egress client `ModelHttpClient`; catalogue in `continuum.ai.catalogue` with every hosted entry `CANDIDATE` until a recorded evaluation run approves it. The live adapters are tested against recorded provider responses; no live-provider run has been executed yet (see the acceptance report).

**Context.** ADR-007 requires at least two commercial providers and a stub. The product owner chose a hybrid, multi-provider strategy with Gemini and Groq as hosted candidates and Ollama as a local candidate, without committing to models or versions. SEC-16 and SEC-41 require per-tenant provider choice and residency, and T5 requires minimising what crosses the provider boundary.

**Decision.**
- **Providers:** Gemini (Google) and Groq are the two commercial providers. Ollama is an optional local provider: it is not counted toward ADR-007's two, and it is not on the acceptance path unless it passes the same gates. A deterministic stub with fault modes serves CI and the demonstration.
- **Adapters:** plain HTTPS/JSON adapters with no vendor SDKs, through one egress client.
- **Catalogue:** models are entries in a platform-operator catalogue (pinned model id, price, limits, status `CANDIDATE`, `APPROVED` or `RETIRED`). An entry becomes `APPROVED` only after a recorded evaluation run meets the gates (statement compliance of at least 95%, schema validity, zero PII leakage, latency).
- **Routing:** tenant policy routes each capability through an ordered list of catalogue keys, with fallback, circuit breakers and budget reservation.
- **Data handling:** unpaid or free tiers are allowed for synthetic data only. Real tenant data requires the provider's verified terms (items V1 to V6), and residency requires regional endpoints (Vertex AI) or the local provider.

**Alternatives.**
- One provider: rejected by ADR-007.
- Vendor SDKs: larger dependency surface, version churn, and features that must not be used (tool calling); rejected for Phase 5.
- A gateway product or library abstraction (for example Spring AI): acceptable later as an adapter, not as the abstraction (ADR-007).

**Consequences.** Model ids and prices are configuration changed by deployment. Provider terms and catalogues change and must be re-verified. The local provider's quality and latency depend on hardware.

**Revisit when.** A provider's terms, quality or availability change; or a tenant requires a provider not listed.

---

## ADR-022 — Deterministic rules and AI enrichment stay separate

**Status:** Accepted and implemented (Phase 5, 2026-11-16). It makes explicit what driver D3, FR-C-06, ADR-014 and SEC-54 already require. Enforced by ArchUnit rules A1 to A9 in `ArchitectureTest`, the source scan `NoRawPayloadAccessInAiTest`, 53 explicit policy DENY rules for role `ai_system` plus one wildcard DENY of `enrichment.system` for people (V023; corrected 2026-11-17, the text said 59) checked by `AiActorPolicyIT`, and the behavioural test `EnrichmentNeverChangesStateIT`. SEC-44 was amended accordingly: AI writes Enrichment records only, no facts of any basis (D5-04).

**Context.** Rule outputs must be reproducible (NFR-12) and severity rule-derived (FR-C-06). AI output is probabilistic and advisory.

**Decision.**
- **Rules never see AI:** rules, findings, assessments and severity are computed only by the deterministic rule engine (ADR-015, ADR-019). No module other than `enrichment` and its own API reads enrichment data, and the rule engine never does.
- **AI never writes state:** AI writes nothing outside schema `enrichment`. In Phase 5 that means no facts of any basis (D5-04), and no change to findings, investigations, actions, approvals, verification or outcomes.
- **Humans apply suggestions:** a person, through the existing authorised commands, is the only way a suggestion (scope, narrative) can change anything.
- **Enforcement:** build-time rules (ArchUnit) plus explicit policy DENY rules for role `ai_system`.

**Alternatives.** Using AI output as a rule input (for example AI-adjusted severity): rejected, since it breaks reproducibility and FR-C-06.

**Consequences.** AI cannot improve rule precision automatically; any improvement goes through engineering (FR-E-03, SEC-46).

**Revisit when.** Never for severity and state. A future, explicitly approved feature that lets humans promote an AI suggestion would go through existing human commands, not through AI.

---

## ADR-023 — Outbox lanes: remote calls never share a lane with deterministic processing

**Status:** Proposed (post-audit engineering, 2026-11-17); implemented; awaiting product-owner review.

**Context.** The Phase 5 release-readiness audit confirmed that model-provider calls ran on the same outbox worker as rule evaluation. Each tenant's events were processed one after the other, and the worker waited for every tenant before claiming the next batch, so a provider that answered slowly (up to the 30-second request timeout, per call, in batches of up to 100 events) delayed normalisation, rule evaluation and finding creation. That contradicts P5-AC-04 ("finding creation is never blocked by provider outage") and NFR-05. Outbound webhook delivery had the same shape (a synchronous HTTP call on the core worker).

**Decision.** Each outbox handler declares a lane (`OutboxLane`). Handlers that wait on a remote service (every `TwoPhaseOutboxHandler`, which is the AI invoke handler, and webhook delivery) declare `EXTERNAL`; everything else is `CORE`.

* The core lane claims only core event types and keeps the Phase 3 behaviour (tenant affinity, per-tenant order).
* The external lane claims only external event types, on its own scheduler thread and its own bounded pool (`continuum.outbox.external.parallelism`, default 4). It claims only as many events as it has free slots, at most `continuum.outbox.external.per-tenant-limit` (default 2) per tenant per claim, and does not wait for running calls before claiming again. Events beyond that capacity stay PENDING in the outbox: the outbox table is the lane's durable queue, so backpressure loses nothing.
* Ordering per partition key holds within a lane. AI invoke events are partitioned per request (`enrichment:<requestId>`) and webhook deliveries per subscription; no core event uses those keys.
* Delivery guarantees are unchanged: claim leases, fencing by attempt number, `processed_event` idempotency, two-phase prepare/call/complete, and redelivery after a crash.
* A handler can close the state it owns when its event is parked as DEAD (`OutboxHandler.onDead`, run in its own audited command `<commandType>.dead`). The AI invoke handler uses it so that a request whose deliveries all failed becomes FAILED (`DELIVERY_FAILED`), with unfinished attempts charged as OUTCOME_UNKNOWN, instead of staying in progress forever.
* Metrics: `continuum.outbox.external.in_flight`, `continuum.outbox.external.pending`, `continuum.outbox.external.processed`.

**Consequences.** A slow or failing provider can delay only other external work. Evidence: `OutboxLaneIsolationIT` (a stub that really sleeps 12 s per call; findings are created in about 1.4 s while every external slot waits; one model call and one enrichment per finding). Limits: lanes are per process (a single worker instance, as for ADR-005 ordering); fairness between tenants is per claim, not a weighted scheduler; a webhook endpoint and a model provider share the external lane's slots.

## ADR-024: Self-service demonstration sandboxes

**Status:** Proposed and implemented (2026-11-17); awaiting product-owner review. **Not deployed.**

**Context.** Reviewers must be able to explore CONTINUUM at a public address without an account and without the owner guiding them. The existing demonstration was a test harness (`ConsoleEnvironmentIT`, a sign-in file of long-lived tokens) for one machine. The demonstration must not weaken authentication, authorisation, tenant isolation or separation of duties, must not expose credentials, and must not let visitors damage the baseline or each other.

**Decision.**
- **One sandbox tenant per visitor**, created by `DemoSandboxService` (package `com.continuum.demo`) and seeded by `DemoScenario` through the real services. The developer environment uses the same seeder, so there is one scenario implementation.
- **Provisioning** uses the existing `continuum_provisioner` login, whose only privilege is `platform.provision_tenant`. Sandbox tenants are bound to the demonstration issuer only.
- **Exactly two anonymous endpoints**, and they exist only with `continuum.demo.enabled=true`:
  - creating a sandbox, rate-limited and capped;
  - exchanging the sandbox's 256-bit secret (stored as a SHA-256 hash) for a token of one of its nine predefined personas.
- **Tokens** are signed with the demonstration key, which the API trusts through `public-key-location`. They are ordinary bearer tokens: every other endpoint, role and rule is unchanged.
- **The synthetic identity provider** of a sandbox is operated through `/api/v1/demo/idp/**`, with a token of that sandbox only.
- **`DemoGuard`** refuses to start the demonstration with the `prod` profile or with an organisation's OpenID Connect issuer configured: a demonstration is always its own deployment, with its own database.
- **The console** keeps the sandbox id and secret in its signed httpOnly cookie, and tokens on its server. It adds the public introduction (`/`), the demonstration introduction (`/demo`), the DEMO strip with persona switching, the guided tour, a fresh start, and exit.

**Consequences.**
- **Isolation, roles and audit are those of the product.** This is tested in `DemoSandboxIT` (isolation, secret, personas, roles, the identity provider), `DemoGuardAndLimitsTest`, and `09-public-demo.spec.ts` (including the guided path from approval to closure).
- **Limits:**
  - sandboxes live in one API process (an API restart ends them);
  - a single API instance;
  - capacity until the database is reset;
  - the AI is the deterministic stub.
- **New code path:** the provisioner login is used at run time by a demonstration deployment only.

## ADR-025: An `assurance` bounded context with a versioned control-test registry

**Status:** **Accepted and implemented in AP-2** (2026-12-03). Approval basis: the "CONTINUUM - AP-2: CORE ASSURANCE ENGINE" brief, which states these working decisions. This is **not** a formal ADR review by the product owner; a formal review of this ADR is still recommended. No formal spike was run; the registry was chosen at build time because set-level tests do not fit the entity-centric rule language, and it is versioned (the registry, not hard-coded checks): `com.continuum.assurance.domain.TestRegistry`, tests PA-01..PA-06 version 1, executed by a pure `AssuranceEngine`. The rule language was not extended.

**Context.** The new direction needs set-level, deterministic tests over populations (compare an assessed population with independent HR and identity populations, check counts, duplicates, freshness). The existing rule language (ADR-015) is entity-centric: a rule starts from a root entity and follows relationships. Audit F3 and F4: no population model or test registry exists; whether the rule language can express population tests is **not verified**.

**Decision (proposed).** Add one bounded context, `assurance`, inside the modular monolith (ADR-001). Control tests are versioned, declarative documents (population definition, join keys, thresholds, freshness policy) bound to **named, side-effect-free functions in code**, the pattern ADR-015 already uses for rule functions. Results are hashed and replayable. Entity-centric checks (`R-ACCESS-001`, `R-ACCESS-002`) continue to run in the rule engine, and the assurance run may invoke them and cite their findings.

**Alternatives considered.**
1. **Extend the rule language with set operations.** One engine and one replay path; but it widens a language approved as deliberately small and non-Turing-complete, and rule evaluation is organised around one root entity. Rejected as the default; reconsidered if a Phase 2 spike shows the extension is small.
2. **A separate service or batch framework.** Violates the "no unnecessary infrastructure" rule and ADR-001; rejected.
3. **Hard-coded Java checks without a registry.** Fastest, but tests would not be versioned, parameterised or replayable. Rejected.

**Consequences.** A new module and boundary rules (ArchUnit) are needed; the registry adds a second place where deterministic logic lives, so both must share the hashing and replay conventions. Rule documents and test documents are reviewed the same way (RULE_AUTHORING_GUIDE to be extended).

## ADR-026: Retaining imported evidence content

**Status:** **Accepted and implemented in AP-2: option A** (2026-12-03). Approval basis: the "CONTINUUM - AP-2: CORE ASSURANCE ENGINE" brief, which states these working decisions. This is **not** a formal ADR review by the product owner; a formal review of this ADR is still recommended. Implemented as `assurance.evidence` / `assurance.evidence_content` (V029): AES-256-GCM sealing through `SecretBox` (key ref `assuranceevidence`, AAD bound to tenant, evidence id and SHA-256), a size cap (5 MiB), reads through the `continuum_payload` role only, behind the `EvidenceStore` interface so object storage can replace it. Retention, legal hold and a controlled purge function (`assurance.purge_evidence`, role `continuum_eraser`) were built. A purge removes the content and the HR/identity records derived from it; findings and the immutable assessment version still contain account and employee identifiers (pseudonymisation of derived results is deferred and required before real personal data).

**Context.** `memory.evidence` is `REFERENCE_ONLY` by a CHECK constraint (V007); `hash_verified` is always false. `SYSTEM_ARCHITECTURE.md` §4.5 describes an encrypted object store that was never built. Independent assurance must test the *evidence the assessment relied on*, and an audit trail must still be able to show it later.

**Options.**
| Option | Pros | Cons |
|---|---|---|
| A. Encrypted content in PostgreSQL behind a dedicated role (as for `continuum_payload`) | No new infrastructure (ADR-001/005 spirit); transactional with the rest; one backup | Database growth; large files are poor fit; per-tenant key scoping must be built |
| B. Encrypted object store (S3 or equivalent), hash in PostgreSQL | Scales; cheap; matches the original design | New infrastructure and a second consistency domain; cloud provider decision (ADR-013 is Deferred) |
| C. Hash-only, customer holds the bytes | Smallest personal-data footprint | CONTINUUM cannot re-test or reconstruct; weakest for "preserve original evidence" |

**Recommendation.** **A** for Assurance Phase 2 behind an interface that permits **B** later, with a size cap per item stated in the ingest contract; revisit when the first design partner's export sizes are known (Q4). Content hash is computed by CONTINUUM on receipt and compared with any declared hash; a mismatch is `EVIDENCE_UNVERIFIABLE`. Retention and erasure of content are included (Q8).

**Consequences.** A forward migration replaces the `REFERENCE_ONLY` constraint (never an edit of V007); the erasure function and the startup security verifier must cover the new table and role.

## ADR-027: Submitted assessments are immutable, versioned aggregates whose claims are ASSERTED

**Status:** **Accepted and implemented in AP-2** (2026-12-03). Approval basis: the "CONTINUUM - AP-2: CORE ASSURANCE ENGINE" brief, which states these working decisions. This is **not** a formal ADR review by the product owner; a formal review of this ADR is still recommended.

**Context.** An AI-generated assessment is a claim by an AI actor (ADR-014: claims are not observations). Audit F2: no such concept exists.

**Decision (proposed).** A SubmittedAssessment is stored as immutable versions; each version owns its claims and evidence links; a re-submission creates version n+1 linked to n. Claims are attributed to a SYSTEM actor representing the submitting source and are never OBSERVED facts. Submitted text is untrusted input (schema-validated, size-bounded, never executed, never sent to a model without the existing controls).

**Alternatives.** Mutable assessment records (rejected: breaks reconstruction); storing the assessment only as evidence (rejected: claims could not be tested individually); modelling claims only as memory facts (rejected as the sole form: tests need a stable list and counts per version; an ASSERTED fact is still written for visibility, OQ-A1).

**Consequences.** Two representations (rows and ASSERTED facts) must stay consistent; an invariant test covers it.

## ADR-028: Human review disposition on assurance results (accept, reject, qualify)

**Status:** **Accepted and implemented in AP-2** (2026-12-03). Approval basis: the "CONTINUUM - AP-2: CORE ASSURANCE ENGINE" brief, which states these working decisions. This is **not** a formal ADR review by the product owner; a formal review of this ADR is still recommended. Dispositions are ACCEPT, REJECT, QUALIFY, stored as signed `assurance.review` records; a second review supersedes the first (append-only); the machine verdict is never changed; the user who submitted the assessment cannot review it (409 SELF_REVIEW).

**Context.** Audit F10: approvals and outcomes exist, but no human can record agreement, disagreement or qualification on a finding or verdict.

**Decision (proposed).** A ReviewDisposition is a human, reasoned, signed decision record (V027 pattern) attached to a finding or a verdict. REJECT and QUALIFY require a reason. A disposition never alters a deterministic result. The submitting SYSTEM actor cannot review; separation of duties follows ADR-014 and ADR-011. A finding may open an investigation through the existing path; closure still requires independent verification.

**Alternatives.** Reuse `OutcomeKind` (rejected: its values describe investigation closure, not agreement); free-text notes only (rejected: not machine-checkable, not replayable).

**Consequences.** One additional `decision_type` and signed record type; policy template rules for a reviewer role (an existing product role such as GRC manager or auditor is expected to suffice, to be confirmed).

## ADR-029: Programme phase naming (AP-1 … AP-4)

**Status:** **Accepted and in use** (2026-12-03). Approval basis: the "CONTINUUM - AP-2: CORE ASSURANCE ENGINE" brief, which states these working decisions. This is **not** a formal ADR review by the product owner; a formal review of this ADR is still recommended. Audit F15; question Q6.

**Context.** `PHASE_ROADMAP.md` names Phases 1–5 (implemented) and two post-build milestones. The new brief names Phase 1–4 differently. The repository also holds `PHASE2_*`–`PHASE5_*` reports under the old numbering.

**Decision (proposed).** The assurance programme uses the prefix **AP**: AP-1 Foundation (this phase), AP-2 Core Assurance Engine, AP-3 Intelligence and Investigation, AP-4 Production Readiness and Validation. Legacy phases keep their names and documents. Deliverable file names requested in the brief are used as given (`PHASE_1_WORKFLOW.md`, `PHASE_1_REPORT.md`) and state "AP-1" in their header.

**Alternatives.** Renumber legacy phases (rejected: breaks references in 49 documents and the record); use the brief's numbers unqualified (rejected: ambiguous in every report).

## ADR-030: Retrospective record of the product-evolution decisions (2026-11-18)

**Status:** Implemented; **recorded retrospectively** so the core ADR set is complete (audit F14).

**Context.** Under the product owner's two-prompt mandate of 2026-11-18, decisions were taken and implemented that this log did not record. Their rationale is in [PRODUCT_EVOLUTION_BLUEPRINT.md](PRODUCT_EVOLUTION_BLUEPRINT.md) and the documents named below.

| Decision | Where recorded |
|---|---|
| CONTINUUM issues its own ES256 access tokens bound to server-side sessions and memberships; accounts with Argon2id and TOTP; OIDC sign-in; a separate `identity` schema reachable only by `continuum_identity`; product roles are bundles of policy roles; removal and suspension are append-only events (V025, V026) | [AUTHENTICATION_AND_IDENTITY.md](AUTHENTICATION_AND_IDENTITY.md) |
| ECDSA P-256 signatures over canonical JSON `cjson-1`, requested by database triggers and signed outside any transaction; local keystore or AWS KMS; key rotation and revocation; replayable decision records that never re-ask a model (V027) | [CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md](CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md) |
| OpenAI and Anthropic adapters; organisation-held, write-only, sealed provider keys as append-only events (V028); model catalogue remains operator configuration | [AI_PROVIDER_ARCHITECTURE.md](AI_PROVIDER_ARCHITECTURE.md) |
| The authenticated product is not hosted; the reviewer demo is deployed from `main` after CI through GitHub OIDC and a restricted SSM document | [CICD_ARCHITECTURE.md](CICD_ARCHITECTURE.md), [ENVIRONMENT_CONFIGURATION.md](ENVIRONMENT_CONFIGURATION.md) |

Status of acceptance is as in [PRODUCTION_READINESS.md](PRODUCTION_READINESS.md): implemented and tested in isolated environments; not production-ready; deployment automation not yet operational.

## ADR-031: Control families (AP-3 decisions D1 and D6, with the family abstraction of M1)

**Status:** **Accepted by the product owner (AP-3 design approval, 2026-12-07).** Implemented: M1 (family abstraction), M2 (user access recertification) and M3 (assurance-to-investigation link, D6).

**Numbering note.** The AP-3 design report proposed ADR-030 to 033. ADR-030 already exists (retrospective record, 2026-11-18), so the AP-3 decisions are recorded as **ADR-031 to ADR-034**. Nothing existing was renumbered.

**Context.** The AP-2 pipeline was hard-wired to privileged access review: the assessment parser accepted one `controlFamily`, claim evaluation inside the engine named PA tests, the registry held one family, and a run did not record its family.

**Decision.**
1. **D1:** the second family is **User Access Recertification** (`USER_ACCESS_RECERTIFICATION`, tests AR-01 to AR-07, M2). It evaluates the review process and reviewer decisions, reuses HR and identity snapshots, and keeps the shared verdict table and signed-decision behaviour unchanged.
2. **Abstraction (M1):** a `ControlFamily` (domain, pure) declares its key, the claim types it accepts, the snapshot kinds it requires, its versioned tests and its claim-to-test evaluation. A `ControlFamilies` registry holds the closed, compiled-in set and builds the `TestRegistry`; it fails at start-up if a test's family differs from its owner or an id is duplicated. Family-specific assessment sections are parsed by an `AssessmentCodec` per family; the envelope, claims, evidence references, immutability, hashing and tokenisation stay shared. Orchestration (`RunService`, `ReviewService`, replay, erasure) is shared and selects tests, claim evaluation and codec through the assessment version's family.
3. A version and a run **record their family** (`control_family`, migration V031, default `PRIVILEGED_ACCESS_REVIEW` so every AP-2 row stays valid). Replay uses the pinned test versions and the version's family, so AP-2 results reproduce byte for byte.
4. **D6:** investigations reuse the existing `investigation` module; AP-3 adds only an append-only assurance-to-investigation link (M3). There is no second lifecycle.

**Alternatives considered.** A separate pipeline per family (rejected: duplicates evidence, review, replay, erasure); a generic expression language for tests (rejected, as in ADR-025); dynamic plugin loading (rejected: no executable content from outside the build).

**Consequences.** Adding a family is one `ControlFamily`, one codec, its tests and (when it needs a new input) a snapshot kind; the shared pipeline is not edited. M1 does **not** yet generalise the run-start API, which still takes an HR and an identity snapshot id; M2 adds a family-aware, additive form. Until then only families whose required kinds are HR and IDENTITY can be run, and the service refuses others explicitly.

## ADR-032: Live connectors deliver snapshots through a new capability; Microsoft Entra ID first (AP-3 decisions D2 and D3)

**Status:** **Accepted by the product owner (AP-3 design approval, 2026-12-07); implemented in M4 (Entra ID read-only snapshot source, manual sync) and completed on 2026-12-15 with the scheduled sync (V042; a real-directory check has not been done).**

**Decision.**
1. **D3:** a new `SnapshotSource` interface sits **beside** connector contract v1. Contract v1 (frozen, tag `connector-contract-v1`) is not edited; existing connectors and consumers are untouched. A snapshot source returns a complete population or fails; it never returns a partial one.
2. **D2:** the first live source is **Microsoft Entra ID, read-only, identity population only** (users, `accountEnabled`, directory role assignments) through Microsoft Graph with application permissions limited to reading users and directory role assignments. It is tested against an in-process HTTP stub (paging, throttling, retries, errors). No production credential is used without explicit approval.
3. A fetch hands its population to the **existing import path** (`PopulationService`), so evidence hashing, provenance (`sourceSystem`, connector version, directory id, `asOf` = fetch completion), validation, tokenisation, retention and audit are unchanged. Tenant context is explicit; credentials come from the `SecretProvider` and fail closed.
4. A failed, throttled-out or incomplete synchronisation records a failure and produces **no snapshot**; it is never read as an empty or clean population, and health and lag are visible.
5. **D7:** real HR data stays out of bounds; HR continues to arrive by import of synthetic or approved test data.

**Consequences.** One additional connector class and a scheduler; no new infrastructure. A real directory is needed for a final manual check, which cannot otherwise be claimed.

## ADR-033: Bounded AI assistance for assurance (AP-3 decision D4)

**Status:** **Accepted by the product owner (AP-3 design approval, 2026-12-07); implemented (final gap closure, 2026-12-07).** The dedicated capability `ASSURANCE_EXPLANATION` explains a finished run through the existing gateway, policy, budget, citation and trace machinery. Assurance is read only through a neutral read-only port (`platform.explain.ExplanationSource`, implemented by `assurance.app.RunExplanationSource`), so enrichment still has no dependency on assurance and assurance still has none on AI (ArchUnit, `AssuranceAiBoundaryIT`, `AssuranceExplanationIT`). Subject kind `ASSURANCE_RUN`; citations are alias kind `T` (one item of the run); migration V035. The AI actor remains denied every assurance action; the request is authorised against `assurance.run.read` for the requesting person. Deterministic explanation is unchanged and works with AI off.

**Decision.** AI may produce **plain-language summaries and explanations** of a finished run or investigation through the existing `enrichment` gateway (ADR-020, ADR-022), on the deterministic stub unless a separate, recorded decision approves a live provider. Every statement cites finding or evidence identifiers or is labelled a hypothesis; the output is stored apart from results and is visibly marked AI-generated and advisory. AI cannot choose tests or inputs, set a verdict, or approve, reject or qualify; AI actors are denied every assurance write action. Provider failure leaves deterministic assurance unaffected. An architecture test asserts the assurance engine has no dependency on `enrichment`. Narrative-claim extraction (roadmap 3.4) remains deferred.

## ADR-034: Staleness and human-started reassessment (AP-3 decision D5)

**Status:** **Accepted by the product owner (AP-3 design approval, 2026-12-07); implemented in M3 (read-time staleness, human-started reassessment recording differences, V033).**

**Decision.** A run records the inputs it depended on. It is reported **stale**, never silently current, when: a newer snapshot of the same kind and source exists; the status of evidence it used changed; a newer version of a test it used exists; or a relevant organisational change occurred after its as-of time. **Stale, inconclusive and unsupported are different states** and are shown separately. Reassessment is **started by a person** in AP-3; it creates a **new run** and records the exact differences (inputs, test versions, verdict, findings added and removed). The original run, its signed review and the evidence provenance are never modified or replaced. A linked investigation's conclusion is flagged through the existing flagged-conclusion mechanism, preserving the earlier closure. An AI explanation never overrides a deterministic result.

## Completion-pass implementation records (Phase 3)

- **ADR-012 and ADR-017 (tenancy, raw payload protection).** A third database role, `continuum_payload`, was added (migration V020, `ops/db/00-roles.sql`). The ciphertext of a raw event is stored in `integration.raw_payload`: the application role can insert it and cannot read it; only the payload role can read it, one tenant at a time under row-level security. This makes P3-4's "rule evaluation never reads raw payloads" a database rule for code on the application connection. Limit: one JVM; the payload pool is reachable from `integration` code only by build-time rules, not at runtime. No change to the decision itself.
- **ADR-011 (authorisation, audited rollout).** A policy rollout is now also recorded in the hash-chained audit log by the tenant's system actor (migration V021, `PolicyRolloutAuditHandler`).
- **ADR-005 (outbox).** The worker processes a claimed batch with tenant affinity (`continuum.outbox.parallelism`); per-tenant order, idempotency and audit are unchanged.
- **ADR-003 (no graph database).** The 9M dry-run showed that hub entities make an unfiltered incoming read expensive; the response was a predicate filter and an index (V019), not a graph store. ADR-003's revisit trigger (variable-depth traversal, or join-based neighbourhood queries exceeding NFR-08 at volume) was not shown to be met: the finding was an unselective read, and NFR-08 itself was not measured at 9M events.

## Decision summary

| ADR | Topic | Status |
|---|---|---|
| 001 | Modular monolith, event-driven internals | Accepted |
| 002 | Relational bitemporal fact store | Accepted, revised (Phase 2: immutable facts, insert-only supersession) |
| 003 | No graph database initially | Accepted |
| 004 | No vector store initially | Accepted |
| 005 | Outbox + DB-backed queue | Accepted; used in Phase 3 (delayed events, drain loop) |
| 006 | Hash-chained audit with anchoring | Accepted, clarified (Phase 2: limits stated; anchoring deferred) |
| 007 | Model-provider abstraction | Accepted as direction (D-7); implemented in Phase 5 (`platform.ai`) |
| 008 | No agent framework | Accepted as direction (D-7); implemented in Phase 5 (fixed pipeline, no tool calling, no repair loop) |
| 009 | CloudEvents envelope | **Approved by the product owner (Phase 3)**; implemented in Phase 3 |
| 010 | Language/runtime: Java 21 + Spring Boot, PostgreSQL, Next.js + TypeScript frontend | Accepted (user-approved) |
| 011 | Policy-as-data authorisation, central Java boundary | Accepted (D-3 approved); engine selection deferred; audited rollout for existing tenants (Phase 3) |
| 012 | Pooled + dedicated tenancy | Accepted |
| 013 | Cloud provider/regions | Deferred |
| 014 | Claims ≠ observations; independence | Accepted, precedence clarified (Phase 2) |
| 015 | Declarative rule language | **Approved by the product owner (Phase 3)**; implemented in Phase 3 |
| 016 | REST + webhooks | Accepted; outbound webhooks implemented in Phase 3 |
| 017 | Raw payload encryption and the secret provider | Accepted (product-owner decision, Phase 3) |
| 018 | Connector authentication and webhook security | Accepted (product-owner decision, Phase 3) |
| 019 | Findings, replay and the assessment vocabulary | Accepted by the product owner (2026-11-13); implemented in Phase 3 |
| 020 | AI enrichment runtime: `enrichment` module, two-phase model calls, AI system actor | **Accepted and implemented** (Phase 5, with the design-review corrections) |
| 021 | Hybrid model providers: Gemini and Groq, optional Ollama, stub | **Accepted and implemented** (Phase 5; no live-provider run executed yet) |
| 022 | Deterministic rules and AI enrichment stay separate | **Accepted and implemented** (Phase 5) |
| 023 | Outbox lanes: remote calls (AI, webhooks) on their own lane | Proposed and implemented (post-audit, 2026-11-17); awaiting product-owner review |
| 024 | Self-service demonstration sandboxes | Proposed and implemented (2026-11-17); not deployed; awaiting product-owner review |
| 025 | `assurance` bounded context with a versioned control-test registry | **Accepted, implemented (AP-2)**; basis: AP-2 brief |
| 026 | Retaining imported evidence content | **Accepted, implemented (AP-2), option A**; basis: AP-2 brief |
| 027 | Submitted assessments: immutable versions, claims ASSERTED | **Accepted, implemented (AP-2)**; basis: AP-2 brief |
| 028 | Human review disposition (accept, reject, qualify) | **Accepted, implemented (AP-2)**; basis: AP-2 brief |
| 029 | Programme phase naming AP-1 to AP-4 | **Accepted, in use**; basis: AP-2 brief |
| 030 | Retrospective record of the 2026-11-18 product-evolution decisions | Implemented; recorded retrospectively |
| 031 | Control families; second family User Access Recertification (D1, D6) | **Accepted (AP-3 approval 2026-12-07)**; M1 abstraction implemented |
| 032 | Snapshot capability beside connector contract v1; Entra ID first (D2, D3, D7) | **Accepted**; implemented against a stub; live directory PENDING EXTERNAL ACCESS |
| 033 | Bounded AI assistance for assurance (D4) | **Accepted, implemented** (final gap closure; stub provider) |
| 034 | Staleness and human-started reassessment (D5) | **Accepted, implemented** (M3) |
