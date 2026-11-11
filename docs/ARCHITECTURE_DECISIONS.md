# CONTINUUM — Architecture Decision Records

| Field | Value |
|---|---|
| Document | ARCHITECTURE_DECISIONS.md |
| Status | Phase 1 decision update 1 applied, awaiting approval |
| Version | 0.2.0 |
| Date | 2026-11-12 |
| Related | [SYSTEM_ARCHITECTURE.md](SYSTEM_ARCHITECTURE.md), [DOMAIN_MODEL.md](DOMAIN_MODEL.md), [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md) |

Status values: **Accepted** (recommended and considered settled for Phases 2–5 unless the user objects), **Proposed** (requires explicit approval before Phase 2), **Deferred** (deliberately not decided; trigger conditions stated). Each ADR records context, decision, alternatives, consequences, and the condition under which it should be revisited.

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

---

## ADR-002 — Relational database with append-only, bitemporal fact tables as the memory store

**Status:** Accepted

**Context.** Pillar 1 requires per-fact provenance, valid-time and transaction-time queries, immutability, strict tenancy, transactional consistency with investigations, and auditability. Pilot scale is modest (NFR-06).

**Decision.** Use a mature relational database (PostgreSQL, approved in ADR-010; see ADR-013 for hosting provider) with: an entity registry; append-only fact tables carrying `valid_from/valid_to/recorded_at/superseded_at`; a conclusion-dependency table; materialised current-state views; row-level security by tenant. Bitemporal logic is encapsulated in the Memory module's query API.

**Alternatives.**
- *Event-sourced store with projections.* Considered seriously; raw events are in fact stored append-only (FR-C-01). Rejected as the *primary* memory model because queries over facts with valid-time semantics are more natural on fact tables than on replayed event streams, and auditors reason in facts, not events.
- *Purpose-built bitemporal database (e.g., XTDB-class systems).* Attractive semantics; rejected for now due to ecosystem maturity, operational familiarity, tenancy tooling (RLS) and hiring. Revisit if bitemporal query complexity becomes the dominant engineering cost.
- *Document database.* Rejected: weak transactional guarantees across the investigation/memory boundary and weaker tenancy enforcement.

**Consequences.** Query complexity lives in one module; fact-table growth must be managed (partitioning, retention tiers; TR-03); property-based tests required for supersession invariants.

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

---

## ADR-005 — Transactional outbox with database-backed queue; broker deferred

**Status:** Accepted

**Context.** Reliable, ordered, idempotent background processing is required (NFR-03). Pilot throughput is ~10⁵ events/day/tenant.

**Decision.** Domain writes and outbox rows commit in one transaction; a dispatcher moves outbox rows to a database-backed job queue with per-tenant and per-entity ordering keys; workers process with idempotency keys and retries. The queue is behind an interface.

**Alternatives.** Kafka/Pulsar/NATS from the start: rejected for pilot as operational overhead without need; SQS-class managed queues: acceptable later but would couple to a provider before ADR-013 is decided.

**Consequences.** Simple operations; one fewer system; throughput ceiling in the low thousands of jobs/second, well above pilot need.

**Revisit when.** Sustained throughput exceeds ~500 jobs/s, or cross-region fan-out, or external consumers need a streaming interface.

---

## ADR-006 — Hash-chained, append-only audit log with external anchoring

**Status:** Accepted

**Context.** Tamper evidence is required (NFR-01), including against CONTINUUM operators.

**Decision.** Per-tenant append-only audit table with sequence numbers and `hash = H(prev_hash ‖ canonical(record))`; database roles for the application have no UPDATE/DELETE on it; periodic export of chain-head anchors to a customer-visible/customer-controlled location; a verification utility recomputes the chain.

**Alternatives.** Blockchain/ledger databases (e.g., QLDB-class): rejected as provider-coupling and operational complexity for a property achievable with hash chaining. WORM object storage for audit exports: complementary, adopt in Post-build Milestone 1.

**Consequences.** Tamper *evidence*, not tamper *prevention*; anchoring frequency is a tenant setting; canonicalisation of records must be stable.

**Revisit when.** A customer or regulator requires third-party timestamping or a specific ledger technology.

---

## ADR-007 — Model-provider abstraction with ≥2 providers and a deterministic stub

**Status:** Accepted

**Context.** Vendor neutrality, provider risk (TR-10), per-tenant AI policy and residency (SEC-16, SEC-41).

**Decision.** All model calls go through `invoke(templateId, templateVersion, contextPackage, constraints)` returning structured output and a trace. Implement adapters for at least two commercial providers and a deterministic stub for CI. Templates are versioned in the repository. Provider selection is per tenant and per capability.

**Alternatives.** Direct SDK calls in domain code: rejected (lock-in, untestable). Third-party gateway products: acceptable later as an adapter, not as the abstraction.

**Consequences.** Slight indirection cost; strong testability; enables AI kill-switch per tenant.

**Revisit when.** Never for the abstraction itself; adapters are added as needed.

---

## ADR-008 — No general agent framework; fixed, auditable enrichment pipeline

**Status:** Accepted

**Context.** Vision forbids a generic agent platform; AI must be explainable and side-effect free; agent frameworks encourage open-ended tool loops that are hard to audit and budget.

**Decision.** Enrichment is a fixed sequence: build context package (code) → invoke model (ADR-007) → validate schema and citations (code) → store Enrichment. No autonomous loops, no tool-calling in Phases 2–5. Multi-step reasoning, if later required, is implemented as explicit, named steps with recorded traces and per-step budgets, not as an open-ended agent.

**Alternatives.** Adopt an agent framework: rejected now; re-evaluate only for bounded, high-value tasks (e.g., multi-source evidence gathering) once the fixed pipeline is proven and measured.

**Consequences.** Lower capability ceiling for AI in early phases; far higher auditability; predictable cost.

**Revisit when.** A measured gap exists that a bounded multi-step process would close, and the trace/budget model for it is designed.

---

## ADR-009 — CloudEvents-compatible canonical event envelope

**Status:** Accepted

**Context.** Vendor-neutral ingestion needs a stable envelope; CloudEvents is a widely adopted, provider-neutral specification.

**Decision.** Wrap all inbound and outbound events in a CloudEvents-compatible envelope with CONTINUUM extension attributes (tenant, source system, connector version, dedup key, subject references, canonical type). Payload schemas per canonical type are versioned.

**Alternatives.** Bespoke envelope: rejected (no benefit). Vendor-specific formats passed through: rejected (couples rules to vendors).

**Consequences.** Interoperable with common brokers and webhook tooling; small envelope overhead.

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

---

## ADR-011 — Authorisation as policy-as-data evaluated by a policy engine

**Status:** Proposed — approve approach; engine selection in Phase 2

**Context.** Fine-grained authorisation with scopes, impact classes and relationship conditions (SEC-50..56).

**Decision (approach).** Represent roles, scopes and separation-of-duty rules as versioned policy data; evaluate at the application boundary through a single policy decision point with a stable interface; log decisions for high-impact operations. Candidate engines: an embedded policy language (Cedar-class or OPA/Rego-class) or a relationship-based system (OpenFGA/Zanzibar-class). Candidate engines must offer a JVM-embeddable or low-latency integration path (ADR-010). Start with the embedded policy language for simplicity; relationship-based authorisation is a possible later step if scope hierarchies become deep.

**Alternatives.** Hard-coded role checks: rejected (unauditable, drifts). Database-only RLS: insufficient for action-level and relationship conditions (RLS remains a second line of defence).

**Consequences.** Policies are testable artefacts; a small learning curve for the policy language.

---

## ADR-012 — Tenancy: pooled with row-level security by default; dedicated tier available

**Status:** Accepted

**Context.** Strong isolation (NFR-02) with economical operations for mid-sized customers; some customers will demand physical separation.

**Decision.** Default pooled tier: shared database, `tenant_id` on every row, database-enforced RLS bound to a per-request tenant context, per-tenant encryption keys for evidence and sensitive columns. Dedicated tier: separate database (and optionally object store and keys) per tenant, same application code. Isolation tests in CI (SEC-13).

**Alternatives.** Dedicated-only: rejected (cost at low ARPA, operational sprawl). Pooled-only: rejected (blocks customers with hard requirements).

**Consequences.** Two deployment configurations to test; tenant context plumbing is mandatory everywhere.

---

## ADR-013 — Cloud provider and regions

**Status:** Deferred

**Context.** Data residency matters to the beachhead segment; provider choice has commercial and partnership implications beyond architecture.

**Decision.** Use only commodity managed services (relational DB, object storage, KMS, queue, container runtime) so that the application is portable across major providers. Decide the provider and initial regions before Post-build Milestone 1 (Pilot Readiness and Hardening), informed by design partners' residency requirements.

**Trigger to decide.** Signing the first design partner, or start of Post-build Milestone 1, whichever is earlier.

---

## ADR-014 — Claims are not observations: basis precedence and verification independence

**Status:** Accepted (domain decision)

**Context.** Pillar 3's core promise.

**Decision.** Every fact carries a `basis` (`observed`, `asserted`, `derived`, `inferred`). Supersession precedence `observed > derived > asserted > inferred`. A human claim of completion never produces an observed fact. Verification requirements carry an independence rule enforced from identities. Where a connector read-back is available for a predicate, attestation cannot substitute without an approver-recorded exception. AI cannot perform any state transition.

**Alternatives.** Treat completion claims as state (the ticketing-system model): rejected; it is the failure mode the product exists to address.

**Consequences.** Some friction for action owners; this friction is the feature. UX must make the pending-verification state feel normal, not accusatory.

---

## ADR-015 — Declarative, non-Turing-complete rule language with named rule functions in code

**Status:** Accepted

**Context.** Administrators must author common rules (FR-C-10); evaluations must be reproducible (NFR-12); arbitrary code in rules is a security and audit risk.

**Decision.** Rules are declarative documents (YAML/JSON initially) over a constrained query vocabulary with time functions, freshness policies and verification templates. Complex logic is implemented as versioned, tested rule functions in the codebase and referenced by name. Dry-run and replay are first-class.

**Alternatives.** Embedded general-purpose scripting: rejected (reproducibility, safety). Rego/Cedar for rules: plausible; evaluated in Phase 3 as the expression layer if the constrained vocabulary proves limiting.

**Consequences.** Some rules will need engineering; the authoring surface stays safe.

---

## ADR-016 — API style: REST with OpenAPI plus outbound webhooks; GraphQL deferred

**Status:** Accepted

**Context.** API-first; customers' GRC and ITSM tools integrate via REST and webhooks; auditors need exports.

**Decision.** Versioned REST API described by OpenAPI; resource-oriented endpoints for memory (with explicit temporal query parameters), findings, investigations, actions, verifications, approvals, audit; outbound webhooks using the canonical event envelope; bulk export endpoints. GraphQL considered later for the UI if query flexibility becomes a bottleneck.

**Consequences.** Straightforward integration; temporal query parameters must be explicit and documented.

---

## Decision summary

| ADR | Topic | Status |
|---|---|---|
| 001 | Modular monolith, event-driven internals | Accepted |
| 002 | Relational bitemporal fact store | Accepted |
| 003 | No graph database initially | Accepted |
| 004 | No vector store initially | Accepted |
| 005 | Outbox + DB-backed queue | Accepted |
| 006 | Hash-chained audit with anchoring | Accepted |
| 007 | Model-provider abstraction | Accepted |
| 008 | No agent framework | Accepted |
| 009 | CloudEvents envelope | Accepted |
| 010 | Language/runtime: Java 21 + Spring Boot, PostgreSQL, Next.js + TypeScript frontend | Accepted (user-approved) |
| 011 | Policy-as-data authorisation | **Proposed — approve approach** |
| 012 | Pooled + dedicated tenancy | Accepted |
| 013 | Cloud provider/regions | Deferred |
| 014 | Claims ≠ observations; independence | Accepted |
| 015 | Declarative rule language | Accepted |
| 016 | REST + webhooks | Accepted |
