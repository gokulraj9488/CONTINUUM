# CONTINUUM — System Architecture

| Field | Value |
|---|---|
| Document | SYSTEM_ARCHITECTURE.md |
| Status | Specification v0.6.0: **Phase 5 AI enrichment implemented** (sections 2.1, 3, 3.1, 5, 5.2, 8, 10, 12 and 13 describe the implemented architecture; [PHASE5_IMPLEMENTATION_SPEC.md](PHASE5_IMPLEMENTATION_SPEC.md), [PHASE5_ACCEPTANCE_REPORT.md](PHASE5_ACCEPTANCE_REPORT.md)); Phase 4 ACCEPTED and released (`phase4-complete`, 2026-11-15); Phase 3 ACCEPTED WITH DOCUMENTED PRODUCT-OWNER WAIVER OF P3-AC-09 (2026-11-14); Phase 2 conditionally accepted |
| Version | 0.4.0 |
| Date | 2026-11-12 |
| Related | [DOMAIN_MODEL.md](DOMAIN_MODEL.md), [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md), [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md), [PHASE_ROADMAP.md](PHASE_ROADMAP.md) |

This document describes the proposed modular, vendor-neutral architecture. Major decisions are recorded with rationale and alternatives in [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md); this document references them as ADR-nnn and does not repeat the trade-off analysis.

---

## 1. Architectural drivers

Derived from [PRODUCT_REQUIREMENTS.md](PRODUCT_REQUIREMENTS.md), in priority order:

| # | Driver | Consequence for architecture |
|---|---|---|
| D1 | Bitemporal, provenance-per-fact memory with point-in-time queries (FR-M-02..06) | A transactional store with strong consistency and expressive temporal querying. Append-only fact tables. |
| D2 | Tamper-evident audit and strict tenant isolation (NFR-01, NFR-02) | Hash-chained audit log; tenant_id on every row with row-level security; isolation tests in CI. |
| D3 | Deterministic rules separated from probabilistic AI (Vision §8) | Rule engine and AI reasoning service are separate modules with separate inputs/outputs; AI cannot call state transitions. |
| D4 | Event-driven, durable, idempotent processing (FR-C-01, NFR-03) | Transactional outbox; at-least-once delivery; idempotency keys on events and commands. |
| D5 | Vendor neutrality for sources and model providers (FR-X-01, FR-E-04) | Canonical connector contract; canonical event envelope; model-provider abstraction with stub provider. |
| D6 | Human-in-the-loop with fine-grained authorisation (FR-I-11, FR-A-02) | Authorisation decided at the application boundary by a policy engine; approvals as first-class records. |
| D7 | Achievable initial implementation by a small team | Modular monolith with enforced module boundaries, deployable as one unit, splittable later (ADR-001). |
| D8 | Observability (NFR-10) | OpenTelemetry-style tracing across ingestion → rule → AI → investigation; per-tenant metrics. |

## 2. Architectural style

**Modular monolith, event-driven internally, API-first externally** (ADR-001).

- One deployable application (plus workers) containing well-bounded modules with explicit interfaces.
- Modules communicate through an in-process command/event bus backed by a durable outbox; the same events can be published externally.
- Module boundaries follow the three pillars plus platform concerns, so that any module can be extracted into a service when scale or team structure requires, without changing contracts.
- No module reaches into another's tables. Cross-module reads go through the module's query API.

This is chosen over microservices-first because the team is small, the domain is still being learned, and the most difficult problems (temporal semantics, verification semantics, authorisation) are *domain* problems, not scaling problems. It is chosen over an unstructured monolith because the pillars have different consistency and scaling profiles and we expect to separate them.

## 2.1 Implementation stack (ADR-010)

| Area | Choice | Notes |
|---|---|---|
| Backend | Java 21, Spring Boot | One modular monolith; API and workers share the codebase. |
| Database | PostgreSQL | Bitemporal fact tables, RLS, outbox and job queue (ADR-002, ADR-005). |
| Data access | Explicit SQL via Spring `JdbcClient`, Flyway migrations; no ORM for temporal, investigation, verification or audit data | Bitemporal SQL must stay visible and reviewable. Optional jOOQ later. |
| API | REST with OpenAPI (ADR-016) | OpenAPI is the contract between backend and frontend. |
| Background processing | Java workers using the transactional outbox | PostgreSQL-backed queue; no broker in Phases 2–5 (ADR-005). |
| Frontend | Next.js + TypeScript, separate client | Introduced in Phase 4; consumes the public REST API like any other client. |
| AI | In-process inside the monolith behind the provider abstraction | No separate Python AI service, no microservices in Phase 2 (ADR-010); confirmed by the product owner for Phase 5 (2026-11-15). Implemented in Phase 5: module `enrichment` plus `platform.ai`, hybrid providers (Gemini, Groq, optional Ollama, stub) over plain HTTPS/JSON adapters (ADR-020, ADR-021). |

The stack choice does not change the domain model, security requirements, acceptance criteria or pillars.

## 3. Logical architecture

```mermaid
flowchart TB
  subgraph External["Customer estate"]
    HRIS[HRIS]
    IDP[Identity provider]
    GRCP[GRC platform]
    ITSM[Ticketing / ITSM]
    SIEM[Security tooling]
  end

  subgraph Edge["Edge"]
    GW[API gateway<br/>authn, rate limits, tenant routing]
    WH[Webhook receiver]
  end

  subgraph Core["CONTINUUM core (modular monolith)"]
    direction TB
    subgraph Integ["Integration module"]
      CONN[Connector runtime<br/>+ connector SDK]
      NORM[Normaliser<br/>canonical event schema]
      RB[Read-back service]
    end
    subgraph Mem["Memory module (Pillar 1)"]
      FACT[Fact store<br/>bitemporal, append-only]
      ENTR[Entity registry +<br/>entity resolution]
      CONC[Conclusion and<br/>dependency index]
      EVS[Evidence store<br/>metadata + object refs]
      PIT[Point-in-time query API]
    end
    subgraph CI["Change intelligence module (Pillar 2)"]
      RULE[Deterministic rule engine<br/>versioned rules, dry-run, replay]
      FIND[Finding service<br/>dedup, severity]
    end
    subgraph ENR["Enrichment module (Pillar 2, AI; Phase 5, ADR-020/022)"]
      AIR[AI reasoning service<br/>enrichment, bounded, cited]
    end
    subgraph Inv["Investigation module (Pillar 3)"]
      INVS[Investigation service<br/>state machine, guards]
      ACTS[Action and approval service]
      VERS[Verification service<br/>independence rules, scheduling]
    end
    subgraph Plat["Platform module"]
      AUTHZ[Authorisation policy engine]
      AUD[Audit log<br/>hash-chained]
      TEN[Tenant and config service]
      JOBS[Job scheduler and<br/>outbox dispatcher]
      LLM[Model-provider abstraction]
      OBS[Observability]
    end
  end

  subgraph Data["Data plane"]
    PG[(Relational store<br/>per-tenant RLS)]
    OBJ[(Object store<br/>evidence blobs, encrypted)]
    Q[(Durable queue /<br/>outbox tables)]
    SEC[(Secrets manager)]
  end

  subgraph Clients["Clients"]
    UI[Operator console / UI]
    API[Public REST API + outbound webhooks]
    EXT[Customer tools<br/>GRC, ITSM]
  end

  HRIS --> WH
  IDP --> WH
  GRCP --> WH
  ITSM --> WH
  SIEM --> WH
  WH --> CONN
  CONN <--> HRIS
  CONN <--> IDP
  CONN --> NORM --> FACT
  RB <--> CONN
  FACT --> ENTR
  FACT --> CONC
  FACT --> RULE --> FIND --> AIR
  AIR --> LLM
  FIND --> INVS
  INVS --> ACTS
  INVS --> VERS --> RB
  VERS --> FACT
  INVS --> AUD
  ACTS --> AUD
  VERS --> AUD
  RULE --> AUD
  AIR --> AUD
  AUTHZ -.enforces.-> GW
  GW --> API
  UI --> GW
  EXT --> API
  API --> EXT
  Core --> PG
  EVS --> OBJ
  JOBS --> Q
  CONN --> SEC
  LLM --> SEC
```

### 3.1 Module responsibilities and interfaces

| Module | Owns | Exposes (commands / queries / events) | Never does |
|---|---|---|---|
| **Integration** | Connector runtime and SDK, raw event log, normalisation, read-back, (later) write-back | `IngestRawEvent`, `ReadBack(entityRef, predicate)`, events `RawEventReceived`, `EventNormalised` | Interpret business meaning; create findings |
| **Memory** | Entities, facts, relationships, conclusions, evidence metadata, entity resolution, point-in-time query | `RecordFact`, `SupersedeFact`, `RecordConclusion`, `ResolveEntity`, `QueryAsOf(validTime, txTime)`, events `FactRecorded`, `FactSuperseded`, `ConclusionStale` | Evaluate rules; call AI |
| **Change intelligence** | Rules, rule evaluations, findings | `EvaluateRules(trigger)`, `DryRunRule`, `ReplayEvents`, events `FindingCreated` (implemented as `intelligence.finding.changed`; Phase 5 adds `intelligence.finding.recorded` for enrichment, published in the same transaction) | Mutate investigations; perform actions; read AI output (ADR-022) |
| **Enrichment** (Phase 5) | AI enrichment: context packages, model invocations, validated Enrichment records, ratings and corrections | `RequestEnrichment`, read enrichments and traces; consumes `intelligence.finding.recorded` | Change severity, findings, investigations, approvals, verification, outcomes or facts; call a provider except through `platform.ai` (ADR-020, ADR-022, SEC-54) |
| **Investigation** | Investigations, actions, claims, approvals, verification requirements/results, outcomes | `CreateInvestigation`, `RequestAction`, `ClaimAction`, `RequestApproval`, `Decide`, `RunVerification`, `RecordOutcome`, `Reopen`, events `InvestigationStateChanged`, `VerificationCompleted` | Call AI directly for transitions; write observed facts (it asks Memory via Verification → Read-back) |
| **Platform** | Tenants, users, roles, authorisation policy, audit, jobs/outbox, model-provider abstraction, tenant AI policy and budgets (`platform.ai`, Phase 5), observability | `Authorise(actor, action, resource)`, `AppendAudit`, `Schedule`, `Invoke(model, prompt, context)` (`ModelGateway`) | Contain domain logic |

### 3.2 Enforcing boundaries in a monolith

- Each module is a separate Java package (or Maven/Gradle module) with a published interface; an architecture test (ArchUnit and/or Spring Modulith verification, selected in Phase 2) fails the build on cross-module use of internals.
- Each module owns its schema namespace; foreign keys across modules reference opaque IDs only, with referential integrity enforced within modules and via events across them.
- Integration tests run each module against the others' published contracts.

## 4. Pillar 1 — Memory architecture

### 4.1 Storage choice

A relational database with append-only fact tables and bitemporal columns (ADR-002). Entities are rows in a registry; attributes and relationships are rows in fact tables. Current-state views are materialised for performance; history is the source of truth.

A property-graph database is **not** used initially (ADR-003). The relationship model in [DOMAIN_MODEL.md §4](DOMAIN_MODEL.md#4-relationships) has shallow traversal depth for the Phase 2–5 use cases (typically ≤ 3 hops: Person → Account → Asset → Control), which relational joins handle well, and the bitemporal and tenancy requirements are far better served by a mature transactional store. A graph projection can be derived from the fact tables later if traversal needs grow (trigger conditions in ADR-003).

A vector store is **not** required for Pillar 1 (ADR-004). "Similar historical findings" in enrichment is initially served by structured similarity (same rule, same entity types, same controls) and full-text search. Embedding-based retrieval over policy documents is deferred to when document-heavy obligations enter scope.

### 4.2 Fact and supersession tables (implemented in Phase 2)

> **Revised in Phase 2 (approved).** The earlier draft placed `superseded_at` and `superseded_by` on the fact row. That is an UPDATE and contradicts append-only storage, so it was replaced by an insert-only supersession table that records the overlap interval. The authoritative description is [PHASE2_DATABASE_DESIGN.md](PHASE2_DATABASE_DESIGN.md); the migrations are the source of truth.

```
fact(                                   -- immutable
  tenant_id, fact_id, kind,
  subject_entity_id, subject_type, predicate, object_entity_id, object_type, value jsonb,
  valid_period tstzrange,               -- valid time, half-open [from, to), finite start
  recorded_at,                          -- transaction time
  basis, basis_rank, confidence, time_precision,
  source_system_key, source_relationship, source_record_ref, idempotency_key,
  actor_id, actor_type, authorisation_ref, command_id, content_hash,
  erased_at, erasure_request_id)        -- only ever set by the controlled erasure function

fact_supersession(                      -- insert-only
  superseded_fact_id, superseding_fact_id, overlap tstzrange, reason, recorded_at,
  actor_id, authorisation_ref, command_id)

fact_conflict(existing_fact_id, new_fact_id, overlap, kind, recorded_at, command_id)   -- insert-only
```

Connector and mapping version columns and the normalised-event reference arrive with connectors in Phase 3.

Indexes: `(tenant_id, subject_entity_id, predicate)` for entity-centric reads and the write-path candidate lookup; `(tenant_id, object_entity_id)` for incoming relationships; a partial unique index for idempotency; `(tenant_id, superseded_fact_id)` on supersession. No further index was required by the Phase 2 benchmark.

### 4.3 Point-in-time query semantics

`QueryAsOf(validAt, knownAt)` classifies facts whose `valid_period` contains `validAt`: **effective** when recorded at or before `knownAt` and no supersession recorded at or before `knownAt` has an overlap containing `validAt`; **superseded** when such a supersession exists; **learned later** when recorded after `knownAt`. Convenience modes: `CURRENT` = `(now, now)`; `WORLD_AT(T)` = `(T, now)` (what we now know was true at T); `KNEW_AT(T)` = `(T, T)` (what we believed at T); `AS_OF(valid, known)`. Results always label which mode was used (FR-M-04) and expose unresolved conflicts.

### 4.4 Conclusion dependency index

`conclusion_dependency(tenant_id, conclusion_fact_id, input_fact_id)`. When a fact is superseded the command publishes `memory.fact.superseded` through the outbox in the same transaction; a worker handler inserts a `conclusion_stale_flag` for every dependent conclusion (implemented and tested in Phase 2). Re-evaluation of rule-derived conclusions by the Change Intelligence module, and human review of AI-inferred ones, belong to later phases.

### 4.5 Evidence

> **Correction note (Assurance Phase 1, 2026-12-02).** The paragraph below describes the intended design. In the code, evidence is `REFERENCE_ONLY` (a CHECK constraint in V007) and no object store exists; see section 14.1 and ADR-026 (proposed). *Update (final completion, 2026-12-13):* evidence content is now retained in PostgreSQL, sealed with AES-256-GCM: assurance evidence since V029 and memory evidence since V038 (`RETAINED` kind, hash computed on write and re-verified on read). There is still no object store.


Evidence metadata lives in the relational store; blobs live in an object store with server-side encryption and per-tenant key scoping. Every blob is content-hashed; the hash is in the metadata row and in the audit record that introduced it.

## 5. Pillar 2 — Change intelligence pipeline

```mermaid
sequenceDiagram
  autonumber
  participant C as Connector
  participant I as Ingestion (Integration)
  participant M as Memory
  participant R as Rule engine
  participant F as Finding service
  participant A as AI reasoning
  participant O as Outbox / jobs

  C->>I: event (webhook or poll)
  I->>I: persist RawEvent (immutable), ack to source
  I->>I: normalise (mapping vN) → NormalisedEvent
  I->>M: RecordFact with provenance
  M-->>O: FactRecorded
  O->>R: trigger rules subscribed to predicate/entity type
  R->>M: QueryAsOf(current) for rule inputs
  alt freshness policy requires live state
    R->>I: ReadBack(entity, predicate)
    I->>C: query
    C-->>I: snapshot
    I->>M: RecordFact (observed) + Evidence(snapshot)
  end
  R->>R: evaluate (deterministic) → RuleEvaluation trace
  R->>F: condition met → CreateFinding
  F->>F: dedup against open findings/investigations
  F-->>O: intelligence.finding.recorded (same transaction as the finding version)
  O->>A: prepare (tenant transaction, AI actor): policy, budget, routing
  A->>M: structured context retrieval (facts, relationships, history) under RLS
  A->>A: call the model outside any transaction (provider abstraction)
  A->>A: complete (tenant transaction): validate schema and citations
  A-->>A: store Enrichment (cited statements, hypotheses, uncertainty), linked to the finding by reference; the finding itself is never changed
```

### 5.1 Deterministic rule engine

- Rules are declarative documents (initially JSON/YAML; a small DSL may follow) with: trigger (predicates/entity types), condition (a constrained query over memory with time functions), freshness policy, severity, linked GRC object selectors, verification template, and dedup key.
- Rule definitions are versioned; each evaluation records the version.
- Dry-run and replay evaluate rules against historical events without emitting live findings (FR-C-11).
- The rule language is intentionally **not** Turing-complete in Phase 3; complex logic is implemented as named, tested "rule functions" in code, referenced by rules. This keeps rule authoring safe for administrators and keeps evaluation reproducible (NFR-12).

Example (conceptual) for `R-ACCESS-001`:

```yaml
rule: R-ACCESS-001
version: 3
trigger:
  - fact: Person.employment_status
condition:
  all:
    - Person.employment_status == "terminated"
    - now() >= Person.employment_end + grace("24h")
    - exists IdentityAccount a where Person holds a and a.enabled == true
freshness:
  IdentityAccount.enabled: { max_age: "1h", else: readback }
severity: high
links:
  controls: [ by_tag("access-revocation") ]
  obligations: via controls
  risks: via controls
verification_template:
  predicate: "IdentityAccount.enabled == false"
  method: connector_readback
  independence: source_not_claimant
  timing: immediate
  periodic: { every: "7d", for: "30d" }
dedup_key: [Person.id, IdentityAccount.id, rule]
```

### 5.2 AI reasoning service

Scope: enrichment only (consequence analysis, similar cases, scope suggestions, draft narratives). Properties:

- **Bounded context**: the service builds a structured context package from memory (entity neighbourhood, linked GRC objects, recent findings) with explicit size budgets; it never receives raw connector payloads containing unnecessary PII.
- **Citation validation**: model output is required in a structured schema where each statement carries fact/evidence IDs or `hypothesis: true`. A post-processor rejects statements citing IDs not in the context package. Rejected statements are logged, not shown.
- **No side effects**: the service has read access to memory and write access only to `Enrichment` records.
- **Provider abstraction** (ADR-007): prompts are templates versioned in the repo; invocation goes through a provider interface with implementations for at least two providers and a deterministic stub for tests.
- **Budgeting**: per-tenant token and cost budgets; enrichment degrades gracefully (finding stands without enrichment) when budget or provider is unavailable.
- **No agent framework** (ADR-008): the enrichment flow is a fixed, auditable sequence (retrieve → prompt → validate → store), not an autonomous loop. Multi-step tool use may be introduced later for specific, bounded tasks with recorded traces.

**Phase 5 implementation (2026-11-16).** Full design in [PHASE5_IMPLEMENTATION_SPEC.md](PHASE5_IMPLEMENTATION_SPEC.md), security in [PHASE5_AI_SECURITY_MODEL.md](PHASE5_AI_SECURITY_MODEL.md) and [PHASE5_SECURITY_REVIEW.md](PHASE5_SECURITY_REVIEW.md). What was built differs from the design in these points: every attempt holds a lease token and an attempt that can no longer complete is closed as `OUTCOME_UNKNOWN` and charged at its reservation (never released); outbox acknowledgement is fenced by the claim's attempt number; the output schema is enforced by an in-house strict validator (no new library); free text is excluded unless the platform operator permits it in addition to the tenant policy; the similar-case score uses severity as the stand-in for the privileged flag.

| Aspect | Implemented design |
|---|---|
| Placement | Module `enrichment`, separate from `intelligence` (driver D3; ADR-020, ADR-022); provider abstraction, tenant AI policy and budgets in `platform.ai` |
| Trigger | `intelligence.finding.recorded`, published in the finding transaction; capabilities chosen by tenant policy; once per finding episode unless bindings change or the enrichment is stale |
| Execution | Two-phase outbox handler as `system:continuum-ai` (role `ai_system`): prepare in a tenant transaction, model call outside any transaction, complete in a tenant transaction. Each phase is one audited command |
| Context | Built in Java from read-only APIs under RLS, `KNEW_AT` the build time; allow-listed fields; no raw payloads; personal values pseudonymised or redacted; free text excluded by default and labelled untrusted when included; typed aliases (`N`, `I`, `A`, `R`, `V`, `O`, `F`, `E`, `X`) instead of UUIDs; size caps; SHA-256 of what was sent |
| Capabilities | Consequence analysis, similar cases (deterministic structured scoring, top 5), scope suggestion, draft narrative (human request only) |
| Validation | Strict JSON, JSON-schema validation, then citation validation against the exact package. Uncited, foreign, wrong-type or undeclared references reject the statement, and an output with no valid claim is rejected. Only validated statements are stored |
| Providers | Gemini and Groq (commercial), optional local Ollama, deterministic stub; deterministic routing with fallback, circuit breakers, pinned model ids from a catalogue (ADR-021) |
| Budget | Per-tenant monthly token and cost caps with reservation and settlement; near-limit and exhausted states with visible notices; findings unaffected |
| Writes | Only the `enrichment` schema and the usage ledger; no facts of any basis (D5-04, SEC-44 amended) |

## 6. Integration and connector model

### 6.1 Connector contract

A connector implements some or all of:

| Capability | Interface | Notes |
|---|---|---|
| `events` | push (webhook into receiver) or pull (scheduled poll with cursor) | Must supply a dedup key per event. |
| `readback` | `read(entityType, externalRef, predicates[]) → snapshot` | Must return observation time and raw payload; stored as Evidence. |
| `writeback` | `perform(actionType, params) → receipt` | Disabled by default; not before Post-build Milestone 1 and subject to approval (D-5); always behind approval policy (FR-X-04). |
| `health` | `probe() → status, lastSuccess, lag` | Feeds freshness statements. |
| `mapping` | declarative mapping from source schema to canonical event/fact types, versioned | Changing a mapping creates a new version; old events keep their version. |

### 6.2 Canonical event envelope

Events are wrapped in a CloudEvents-compatible envelope (ADR-009) with CONTINUUM extensions: `tenant_id`, `source_system_id`, `connector_version`, `dedup_key`, `occurred_at`, `received_at`, `subject_refs[]` (source record references), `canonical_type` (e.g., `person.employment.terminated`, `identity.account.state_changed`), and `payload`.

Canonical event types for Phases 2–5 (initial set): `person.employment.started|changed|terminated`, `identity.account.created|state_changed|entitlement_changed|deleted`, `grc.control.changed`, `grc.risk.changed`, `grc.obligation.changed`, `ticket.created|closed`.

### 6.3 Synthetic connectors

Phases 2–5 use synthetic HR and IdP connectors (FR-X-02): deterministic, scriptable scenario players that implement the full contract (events, read-back, health). They are not mocks; they are reference implementations of the contract and part of the test suite.

### 6.4 Implementation in Phase 3

The integration and change-intelligence modules are implemented as bounded packages of the monolith ([PHASE3_IMPLEMENTATION.md](PHASE3_IMPLEMENTATION.md)).

- **Envelope names.** CloudEvents requires lowercase alphanumeric extension names, so the architecture's snake_case attributes appear as `sourcesystem`, `connectorversion`, `dedupkey`, `subjectrefs` and `tenantid`; `occurred_at` is the standard `time` and `canonical_type` is the standard `type`. `received_at` is set by the server. `tenantid` is an untrusted assertion that must match the authenticated tenant.
- **Two entry points.** An authenticated API (client-credentials token with the ingest scope and the source's own scope, caller must be the source's registered actor) and a signed webhook (HMAC over timestamp and body). Both converge on one transaction that stores the raw event encrypted, records its first state and queues normalisation, and only then acknowledge.
- **Pipeline.** `integration.event.received` → normalisation (mapping, identity resolution, observed facts as the source's actor) → `memory.fact.recorded` → rule evaluation → finding version → `intelligence.finding.changed` → webhook delivery. A superseded input fact flags the finding's conclusion, announced as `memory.conclusion.flagged`, which drives reassessment. Delayed outbox events evaluate time conditions and back off webhook retries.
- **Read-only connectors.** The connector contract (v1) has events, read-back, health and mapping, and no write method. Read-back records an observed fact as the source's actor; health probes are an insert-only history and a degraded source shows up as an explicit unknown on findings.
- **Replay.** Replay re-evaluates stored evaluations at their stored valid, known and evaluation times and compares result hashes. It never re-runs ingestion.
- **Consistency.** Each stage is its own transaction and its own audit record, idempotent through the outbox's processed-event record and the stage's own constraints. Ordering across events is not assumed: facts take the event's occurrence time as valid time, and a late event is bounded at the next known change.

## 7. Pillar 3 — Investigation and verification runtime

- The Investigation service implements the state machine in [DOMAIN_MODEL.md §6](DOMAIN_MODEL.md#6-investigation-lifecycle-state-machine) with guards evaluated in code (deterministic) and authorisation checks per transition.
- The Verification service subscribes to `ActionClaimed` and to scheduled triggers; it resolves the verification requirement's predicate into a read-back or an attestation task; it enforces independence rules by comparing actor identities and source identities; it writes `VerificationResult` and, for read-backs, records the observed fact into Memory via the normal fact path (so verification evidence is also memory).
- Approvals capture a **decision package snapshot**: the set of evidence and summary rendered to the approver at decision time, stored as Evidence, so that later changes to memory cannot retroactively alter what the approver saw.

## 8. Platform services

| Service | Design |
|---|---|
| **Authorisation** | Policy decision point evaluating (actor, action, resource, context) with tenant-scoped RBAC and attribute conditions (impact class, scope). Policies as data, versioned. See [SECURITY_AND_TRUST.md §5](SECURITY_AND_TRUST.md#5-authorisation-model) and ADR-011. |
| **Audit log** | Append-only table per tenant with sequence number and hash chain (`hash = H(prev_hash ‖ record)`); periodic anchor hashes exported to customer-controlled storage (ADR-006). Verification tool recomputes the chain. |
| **Jobs and outbox** | Transactional outbox pattern: domain writes and outbox rows commit together; a dispatcher publishes to a durable queue; workers process with idempotency keys. Initial queue is database-backed; a dedicated broker is introduced when throughput requires (ADR-005). |
| **Model-provider abstraction** | Interface `invoke(templateId, templateVersion, context, constraints) → structured output + trace`. Providers configured per tenant. Stub provider for CI. Phase 5 realisation: `platform.ai` with `ModelProvider` (no tenant context, no database), `ModelGateway` (policy, kill switches, routing, budget), a platform-operator model catalogue, and one egress client `ModelHttpClient` (ADR-007, ADR-021). |
| **Tenant and config** | Tenant registry; isolation tier (pooled with RLS by default, dedicated database for an upper tier, ADR-012); retention and AI policy per tenant. |
| **Observability** | Traces span connector → memory → rule → AI → investigation with tenant and correlation IDs; metrics for latency (NFR-04/05), rule evaluation counts, finding rates, verification outcomes, AI cost and citation rejection rate; structured logs with PII redaction. |

## 9. Deployment view

```mermaid
flowchart LR
  subgraph Region["Cloud region (per data-residency choice)"]
    LB[Load balancer / WAF]
    subgraph App["Application tier (stateless, autoscaled)"]
      API1[API + UI backend]
      WRK[Workers: ingestion, rules, AI, verification, scheduler]
    end
    subgraph DataTier["Data tier"]
      PGP[(Primary relational DB<br/>pooled tenants, RLS)]
      PGD[(Dedicated DBs<br/>upper-tier tenants)]
      OBJ[(Object store)]
      KMS[(KMS / secrets)]
    end
    MON[Telemetry backend]
  end
  Internet((Customers and connectors)) --> LB --> API1
  API1 --> PGP
  API1 --> PGD
  WRK --> PGP
  WRK --> PGD
  WRK --> OBJ
  API1 --> KMS
  WRK --> KMS
  App --> MON
  WRK <--> ModelProviders((Model providers<br/>via abstraction))
```

- Single-region per tenant; regions added per residency demand (NFR-13).
- Stateless app tier; all state in the data tier.
- Workers are Java processes from the same Spring Boot codebase with different entrypoints, so module boundaries remain in-process until extraction is justified.
- Cloud provider is not fixed in Phase 1 (ADR-013); the design uses only commodity services (managed relational DB, object storage, KMS, queue) available from all major providers.

## 10. Data flow and consistency

- **Ingestion is the only writer of `observed` facts** (through Memory's API). Verification read-backs go through ingestion so that verification evidence and memory stay consistent.
- **Rules read a consistent snapshot** (transaction-time cut) so that evaluation is reproducible.
- **AI reads, never writes domain facts.** It writes only `Enrichment` records (Phase 5, D5-04; SEC-44 amended). A person applies a suggestion through the ordinary authorised commands; the AI actor is explicitly denied every one of them.
- **Investigations are strongly consistent** within the relational store; cross-module effects (e.g., outcome → memory update) go through the outbox and are eventually consistent within seconds, with idempotent handlers.

## 11. Cross-cutting: explainability trace

Every finding and enrichment can render a trace tree:

```
Finding F-123 (R-ACCESS-001 v3, severity high)
├── RuleEvaluation RE-9 at 2026-03-10T09:02Z
│   ├── input Fact f-1 Person E.employment_status=terminated (observed, HRIS, event ev-77)
│   ├── input Fact f-2 Person E holds IdentityAccount A (derived, resolution conf=high)
│   ├── input Fact f-3 A.enabled=true (observed, IdP read-back, snapshot S1 09:01Z)
│   └── linked Control C-AC-07, Obligation O-SOX-302, Risk R-12 (GRC import 2026-01-15)
└── Enrichment EN-4 (provider X, model vY, template consequence/v2)
    ├── "A grants access to Asset X (critical)" → cites f-5, f-6
    ├── "E held privileged role until 2026-03-09" → cites f-7
    ├── "2 similar findings in last 90 days" → cites F-88, F-101
    └── hypothesis: "HR→IdP sync lag; check connector health" (uncited)
```

## 12. Technical risks and trade-offs

| ID | Risk / trade-off | Mitigation |
|---|---|---|
| TR-01 | **Bitemporal complexity** leaks into every query and bug surface. | Encapsulate in Memory module; single query API with explicit modes; property-based tests on supersession invariants. |
| TR-02 | **Entity resolution errors** cause wrong findings (false positives harm trust). | Confidence-gated: low confidence → review finding, not access finding (OQ-D3); human-confirmed matches stored as asserted facts. |
| TR-03 | **Fact-table growth** (every attribute change is a row). | Partition by tenant and time; materialised current-state views; retention tiers; measured at pilot scale (NFR-06). |
| TR-04 | **Rule language expressiveness vs safety.** | Non-Turing-complete declarative rules + named rule functions in code; replay testing. |
| TR-05 | **AI hallucination or uncited claims.** | Structured output with mandatory citations; post-validation rejects uncited non-hypothesis statements; enrichment never affects severity or state. |
| TR-06 | **Verification loops** (inconclusive forever). | Retry policy with escalation to human; connector health surfaced; approver-recorded substitution path. |
| TR-07 | **Pooled multi-tenancy breach via a query bug.** | RLS at DB level as a second line; tenant context mandatory in every repository call; automated cross-tenant tests. |
| TR-08 | **Modular monolith erodes into a ball of mud.** | Build-time boundary enforcement; module contract tests; extraction readiness review each phase. |
| TR-09 | **Database-backed queue becomes a bottleneck.** | Outbox abstraction allows swapping to a broker; throughput thresholds defined in ADR-005. |
| TR-10 | **Model-provider dependency** (pricing, deprecation, availability). | Abstraction with two providers and a stub; graceful degradation. |
| TR-11 | **Connector brittleness** against real systems. | Contract-first with synthetic reference implementations; connector conformance suite; health and freshness as first-class data. |
| TR-12 | **Write-back temptation** (customers want CONTINUUM to "just fix it"). | Explicit non-goal until Post-build Milestone 1 at the earliest; approval policy and audit mandatory when introduced. |
| TR-13 | **Provider terms, regions and catalogues change** (training use, retention, residency, model deprecation). | Pinned model ids and a catalogue with status; verification items before real data; free tiers only for synthetic data; regional endpoints or a local provider for residency (ADR-021). |
| TR-14 | **Holding database resources during model calls.** | Model calls run outside any transaction through a two-phase outbox handler, with timeouts below the outbox lease (ADR-020). |

## 13. What is deliberately not decided yet

| Item | Reason | Decide by |
|---|---|---|
| Programming language / runtime | **Decided**: Java 21 + Spring Boot, PostgreSQL, Next.js + TypeScript frontend (ADR-010, Accepted). | Decided |
| Cloud provider | Commodity services only; choice depends on design-partner residency and commercial factors. | Before Post-build Milestone 1 (Pilot Readiness and Hardening) |
| Dedicated message broker | Not needed at pilot scale; outbox abstraction keeps the option. | When ADR-005 thresholds are reached |
| Graph projection | Not needed for ≤3-hop queries. | When ADR-003 triggers are reached |
| UI framework | **Decided**: Next.js + TypeScript as a separate client (ADR-010), introduced in Phase 4 for the minimal operator console. | Decided |
| Embedding retrieval | Not needed for structured Phase 5 data (ADR-004). Proposed trigger and test: [PHASE5_IMPLEMENTATION_SPEC.md](PHASE5_IMPLEMENTATION_SPEC.md) section 7.8. | When the trigger is met, in a new ADR |
| Model ids and versions | Pinned as `CANDIDATE` catalogue entries (`gemini-3.5-flash-lite`, `gemini-3.6-flash`, `openai/gpt-oss-120b`, `openai/gpt-oss-20b`, verified against provider documentation on 2026-11-15); none `APPROVED` until a recorded live evaluation run meets the gates (ADR-021). | At the first live evaluation run (needs paid provider access, D5-05) |

---

## 14. Assurance Phase 1 alignment (added 2026-12-02)

This section was added in Assurance Phase 1. It separates what **exists**, what is **proposed**, and what **migration** the proposal needs. Nothing in sections 1–13 was removed; where they disagree with the code, section 14.1 says so. Proposals here become decisions only through the ADRs they cite ([ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md) ADR-025 to ADR-029, all **Proposed**).

### 14.1 Current architecture (verified against the repository, 2026-12-02)

| Statement | Reality |
|---|---|
| Section 4.5: blobs live in an encrypted object store, hashes verified | **Not implemented.** `memory.evidence` is `REFERENCE_ONLY` by a CHECK constraint (V007) and `hash_verified` is never true. Only metadata, a declared hash and a source reference are stored. Raw *event* payloads are encrypted (ADR-017) but are not evidence blobs. *Since closed:* V029 (assurance) and V038 (memory) retain sealed content in PostgreSQL with computed, re-verified hashes; reference-only registration remains available and is labelled |
| Section 3 module list | Two further modules exist beyond that list: `trust` (signatures, key registry, decision records; V027) and `platform.identity` (accounts, sessions, memberships; V025, V026), plus organisation-held AI credentials (V028). They are described in [CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md](CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md), [AUTHENTICATION_AND_IDENTITY.md](AUTHENTICATION_AND_IDENTITY.md) and [AI_PROVIDER_ARCHITECTURE.md](AI_PROVIDER_ARCHITECTURE.md) |
| Authentication | Two token issuers feed one resource server: an organisation's OIDC issuer (`prod`), or CONTINUUM's own ES256 tokens (`product` profile); the demonstration uses its own key. All resolve to (tenant, actor) the same way, and policy-as-data decides |
| Deployment | One API process (worker inside), PostgreSQL, console; the reviewer demo runs on one EC2 instance behind Caddy. The authenticated product is not hosted |
| Signing | Records are signed by database trigger → outbox → two-phase handler; local key or AWS KMS (KMS not configured) |

Boundaries enforced by ArchUnit today (44 rules) include: platform does not depend on domain modules; `internal` packages are private; controllers do not touch persistence; only the gateway reaches model providers; outbound HTTP only in the model client, webhook delivery and OIDC; `integration` and `intelligence` communicate through the outbox.

### 14.2 Proposed target architecture

**One new bounded context, `assurance`, inside the existing modular monolith** (ADR-025). No new service, broker, store or runtime dependency is proposed for Assurance Phase 2.

```mermaid
flowchart LR
  SRC["AI system / GRC platform<br/>(assessment + evidence references)"] -->|"assessment.submitted<br/>connector contract v1"| ING["integration<br/>(envelope, HMAC, raw payload)"]
  EXP["HR and identity exports<br/>(population snapshots)"] -->|"population.snapshot.submitted"| ING
  ING -->|outbox| ASSR["assurance<br/>import, claims, populations,<br/>reconciliation, control tests,<br/>assurance findings, review"]
  ASSR -->|"facts (ASSERTED for claims,<br/>OBSERVED for snapshots)"| MEM["memory<br/>(bitemporal facts, evidence)"]
  MEM --> ASSR
  ASSR -->|"set-level tests + existing rules"| INT["intelligence<br/>(rules, findings, replay)"]
  ASSR -->|"optional, cited, advisory"| ENR["enrichment<br/>(AI, off by default)"]
  ASSR -->|"review decisions"| INV["investigation<br/>(actions, approvals, verification)"]
  ASSR --> TRU["trust<br/>(signatures, decision records)"]
  MEM -. "fact change" .-> STAL["staleness<br/>(flag affected assessments)"]
  STAL --> ASSR
```

| Concern | Proposed design | ADR |
|---|---|---|
| Where tests run | A **versioned control-test registry** inside `assurance`: each test is a declarative, parameterised document (population definition, join keys, thresholds, freshness policy) bound to a **named, side-effect-free function in code**, the same pattern as ADR-015's rule functions. Results are hashed and replayable. Entity-centric checks keep using the rule engine | 025 |
| Evidence content | Retain imported evidence bytes, encrypted, hash-verified on write, in the **same PostgreSQL database** for Assurance Phase 2 (a separate role, as `continuum_payload` does for raw payloads), with an interface that lets an object store replace it later. Decision required first | 026 |
| Imported assessment | A new aggregate with immutable versions (an imported assessment is never edited; a re-import is a new version linked to the old). Its claims are ASSERTED by a SYSTEM actor representing the source and are never facts (ADR-014) | 027 |
| Human review | A review disposition (accept, reject, qualify) is a human decision recorded as a signed decision record; approval rules and separation of duties are reused | 028 |
| Naming | Programme phases are prefixed AP-1…AP-4 so they cannot be confused with legacy Phases 1–5 | 029 |
| AI | Not on the Assurance Phase 2 critical path. Phase 3 may add cited, advisory capabilities (for example narrative-claim extraction) through the existing `enrichment` module and gateway; no change to the AI safety model | 022 (unchanged) |

### 14.3 Data flow and consistency

1. A submission arrives as a connector-contract event (HMAC, timestamp, replay protection) and its raw payload is stored encrypted, exactly as for existing events.
2. A handler (outbox, tenant-scoped, idempotent) creates the assessment version, its claims and evidence links in one transaction, and registers population snapshots as OBSERVED facts with the snapshot's *valid time* (the as-of date the exporter states) and `recorded_at` (when CONTINUUM learned them).
3. The assurance run is **deterministic and reproducible**: it reads memory **as of** an explicit (valid time, known time) pair and records both, so rerunning later with the same pair gives the same result hash. Reading "now" is permitted only as a separate, labelled run.
4. Findings, test results and the verdict are append-only rows; a change of memory marks affected runs stale and may enqueue a re-run; it never edits a past result.
5. Every state change is an audited command, and review decisions are signed decision records, as elsewhere.

### 14.4 Security boundaries (unchanged, extended)

- **Untrusted input.** A submitted assessment, its narrative, its evidence and any AI-generated text are untrusted: schema-validated, size-bounded, never executed, never sent to a model without the existing pseudonymisation and citation controls. They are data, not instructions.
- Imported evidence is personal data (HR and identity records). Retention class and sensitivity are required on registration (already in `memory.evidence`); erasure must cover content (open question Q8).
- New actions follow the policy-as-data pattern: submit, read, run, review. The AI actor receives explicit DENY rules for all of them, as for every other new action (an existing test enumerates actions).
- Tenant isolation is unchanged: every new table carries `tenant_id` with forced row-level security and append-only triggers; the startup verifier already checks any table with a `tenant_id` column.

### 14.5 Integration strategy

Connector contract v1 stays frozen. New event types are additive (the catalogue supports multiple supported majors). A population export is submitted as an event with a hash and either inline rows (bounded) or an evidence reference. Real HRIS / IdP connectors remain out of scope until the exports of a design partner are known (Q4); a documented CSV/JSON export contract and the existing synthetic sources are the test fixtures.

### 14.6 Error handling, observability, testing, deployment

- **Errors:** problem-details responses without stack traces (existing). Import failures are explicit states with machine-readable reasons ([PHASE_1_WORKFLOW.md](PHASE_1_WORKFLOW.md) §6), never silent drops.
- **Observability:** structured logs with correlation ids (existing), Micrometer meters, the audit chain; add per-run counters (tests run, discrepancies by class, evidence rejected) and a run duration histogram. No new telemetry stack is proposed.
- **Testing:** the quality gates and phase gates are in [IMPLEMENTATION_ROADMAP.md](IMPLEMENTATION_ROADMAP.md) §4–5.
- **Deployment:** unchanged (modular monolith, one API process). Expected load for a privileged access review (hundreds to low tens of thousands of accounts) fits one process; a benchmark is a Phase 4 gate, not an assumption.

### 14.7 Migration requirements (for Assurance Phase 2; none are made in Phase 1)

| Change | Kind | Notes |
|---|---|---|
| New schema `assurance`, tables for assessment, assessment version, claim, population snapshot, test definition, test run, test result, discrepancy, assurance finding, review | Additive migration (V029 onward) | RLS and append-only triggers as for V022 |
| Evidence content storage | Additive | Needs ADR-026 decision; `storage_status = 'REFERENCE_ONLY'` is a CHECK constraint, so enabling stored content requires a deliberate, reviewed constraint change (a forward migration, never an edit of V007). *Done:* V038 is that forward migration for memory evidence |
| `evidence_type` values | Additive | The CHECK list (`DOCUMENT`, `SCREENSHOT`, `CONNECTOR_SNAPSHOT`, `LOG_EXTRACT`, `ATTESTATION`, `OTHER`) may suffice; population exports map to `CONNECTOR_SNAPSHOT` (to be confirmed in design) |
| Policy template rules and actions | Additive | Roll out to existing tenants through the audited `roll_out_policy_template` |
| Signed record types and decision type | Additive | Extend the trigger list and `decision_type` CHECK |
| Core documents | Documentation | Reconcile section 4.5 and add the Prompt-2 modules to section 3 when Assurance Phase 2 starts |

## AP-2 addendum: the `assurance` bounded context (2026-12-03)

`com.continuum.assurance` is a module of the modular monolith with the same layering as the others (`domain` pure; `app`; `persistence`; `api`). ArchUnit rules enforce: the domain package has no framework, database, network or platform dependency; the API does not touch the database; only `assurance.persistence` uses a `DataSource`; no other module uses assurance persistence; assurance has no dependency on AI, enrichment, integration, intelligence, investigation or memory.

- **Schema:** `assurance` (V029): 22 tables, forced row-level security on every table, append-only triggers, a purge guard, a review guard, and signature triggers for four record types. The application role has no UPDATE, DELETE or TRUNCATE on them, and no SELECT on `evidence_content`.
- **Evidence content:** sealed with AES-256-GCM (`SecretBox`, key reference `assuranceevidence`); read only through the payload role; behind the `EvidenceStore` interface (PostgreSQL today, object storage later).
- **Engine:** `AssuranceEngine` is pure and deterministic; tests are `ControlTest` implementations registered in `TestRegistry` by (id, version); aggregation is a decision table; every result carries a hash.
- **API:** 24 endpoints under `/api/v1/assurance`, each with authorisation (13 `ASSURANCE_*` actions, policy rules 300-362), a cross-tenant test case, and an audit record. A request-size filter requires a declared Content-Length and caps the body.
- **Trust:** four new signed record types (evidence item, assessment version, run, review) in `TrustRepository.SIGNABLE`.

## AP-3 M1 addendum: control families inside `assurance` (2026-12-07, ADR-031)

The assurance pipeline is family-aware. `domain.ControlFamily` (pure) declares a family's key, accepted claim types, required snapshot kinds, versioned tests and claim-to-test evaluation; `domain.ControlFamilies` is the closed, compiled-in set and builds the single `TestRegistry` (start-up fails on a mis-wired family). `domain.PrivilegedAccessReview` is the AP-2 family, its claim evaluation moved unchanged out of the engine. In `app`, `AssessmentParser` reads the shared envelope and delegates the family section to an `AssessmentCodec` (one per family, paired and checked by `AssessmentCodecs`). `RunService` selects tests, claim evaluation and codec through the assessment version's family; the verdict table, review, signing, replay and erasure are shared. Migration V031 adds `control_family` to `assessment_version` and `assurance_run` (default `PRIVILEGED_ACCESS_REVIEW`, no row rewritten). Known limit: the run-start API still takes an HR and an identity snapshot id; other families are refused with `FAMILY_SNAPSHOTS_UNSUPPORTED` until M2 adds an additive, family-aware form.

## AP-3 addendum: control families, change intelligence, live source (2026-12-07)

AP-3 as built: `assurance.source` (SnapshotSource, EntraIdSnapshotSource; the only new outbound HTTP, allow-listed in ArchUnit with HTTPS-or-loopback enforcement, no redirects, paging links pinned to the configured host); `assurance.app` RunCurrencyService, ReassessmentService, AssuranceInvestigationService, SnapshotSourceService; `assurance` uses `investigation` only through its services (ArchUnit); `investigation` and `enrichment` never depend on `assurance`. New endpoints (all in docs/api/openapi.json): GET runs/{id}/staleness, POST runs/{id}/reassess, GET runs/{id}/reassessments, POST runs/{id}/findings/{n}/investigation, POST investigations/{id}/findings, GET investigations/{id}/explanation, PUT sources/entra-id, GET sources, POST sources/entra-id/sync, GET sources/entra-id/fetches. Migrations V032, V033, V034. Final gap closure adds V035 and the neutral port `platform.explain.ExplanationSource` (implemented by `assurance.app.RunExplanationSource`, read-only, tokens only): `enrichment` reads an assurance run through the port, so `enrichment` still has no dependency on `assurance` and `assurance` has none on `platform.ai` or `enrichment`. New capability ASSURANCE_EXPLANATION (subject kind ASSURANCE_RUN, alias kind `T`, template `assurance_explanation/v1`, locked in `templates.lock`). `POST /api/v1/demo/sandboxes/{id}/org-change` (demo sandbox only) publishes a synthetic revised HR export through the ordinary import.
