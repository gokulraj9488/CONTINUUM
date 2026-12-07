# CONTINUUM — Product Requirements

| Field | Value |
|---|---|
| Document | PRODUCT_REQUIREMENTS.md |
| Status | Specification v0.4.0: Phase 3 implemented; P3-AC-04 COMPLETE (9M dry-run, run R12-C); P3-AC-09 WAIVED (product-owner decision); Phase 3 ACCEPTED WITH DOCUMENTED PRODUCT-OWNER WAIVER OF P3-AC-09 (2026-11-14); Phase 2 conditionally accepted; D-7 and ADR-019 accepted and connector contract v1 frozen by product-owner decision (2026-11-13), tagged at the release |
| Version | 0.4.0 |
| Date | 2026-11-12 |
| Related | [PRODUCT_VISION.md](PRODUCT_VISION.md), [DOMAIN_MODEL.md](DOMAIN_MODEL.md), [SYSTEM_ARCHITECTURE.md](SYSTEM_ARCHITECTURE.md), [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md), [PHASE_ROADMAP.md](PHASE_ROADMAP.md) |

Requirement identifiers are stable and referenced from other documents. Priority uses MoSCoW: **M** must (required for the signature use case end-to-end), **S** should (required for a credible pilot), **C** could (post-pilot), **W** won't (explicit non-goal for the foreseeable horizon).

---

## 1. Product boundary

### 1.1 In scope

| Area | Scope statement |
|---|---|
| Organisational memory | A bitemporal, provenance-tracked store of GRC-relevant entities, relationships, facts and conclusions, with point-in-time query. |
| Change intelligence | Ingestion of events from connected systems; normalisation; entity resolution; deterministic rule evaluation; bounded AI consequence analysis; structured findings. |
| Investigation lifecycle | Creation, ownership, evidence, impact analysis, remediation actions, approvals, verification requirements, outcome, closure, reopening, full history. |
| Verification | First-class verification requirements and results, with independence rules. |
| Integration | Vendor-neutral connector framework for inbound events and read-back queries; optional authorised write-back in later phases. |
| Explainability | Every finding, conclusion and recommendation references its evidence and states uncertainty. |
| Platform | Multi-tenant, API-first, event-driven, auditable, observable. |

### 1.2 Explicit non-goals (W)

| ID | Non-goal | Rationale |
|---|---|---|
| NG-01 | Replacing the customer's GRC system of record (risk register, policy library, control library) | Vision §5. Customers keep their register; CONTINUUM references and enriches it. Revisit per OQ-V2. |
| NG-02 | Acting as an identity governance, PAM, SOAR or ITSM system | CONTINUUM requests and verifies actions; it is not the primary executor. |
| NG-03 | Framework-breadth compliance automation (hundreds of frameworks, thousands of automated tests) | That is the established compliance-automation market. Not our proposition. |
| NG-04 | A general-purpose AI chatbot or "ask anything" assistant | Conversational query over memory may exist as a feature; it is never positioned as the product. |
| NG-05 | LLM evaluation, observability, red-teaming or agent-building tooling as a customer-facing capability | Explicitly excluded by vision. Internal evaluation harnesses are engineering tooling only. |
| NG-06 | Autonomous high-impact remediation performed by AI | AI never disables accounts, changes configuration, or declares risks resolved on its own authority. |
| NG-07 | Regulatory content publishing (a curated, maintained library of regulations) | CONTINUUM stores the customer's obligations; it does not author or license regulatory content. May integrate with content providers later. |
| NG-08 | Vendor-specific "deep" integrations that bind the domain model to one suite | Vendor neutrality is a pillar. All integrations go through the canonical connector contract. |
| NG-09 | Real-time (sub-second) detection or inline enforcement | CONTINUUM is a near-real-time investigative layer (minutes), not a control plane. |

## 2. Personas

| ID | Persona | Responsibilities | Primary needs from CONTINUUM |
|---|---|---|---|
| PE-01 | **GRC / Compliance Manager** (primary buyer and daily user) | Owns the compliance programme; answers to audit and regulators; tracks control effectiveness; coordinates remediation across IT, HR and business owners. | Know what changed that matters; have investigations scoped and evidenced; be confident that "closed" means verified; produce audit-ready history. |
| PE-02 | **Risk / Compliance Analyst / Investigator** | Works findings and investigations day to day; gathers evidence; drafts impact analyses; chases action owners. | Fast, explainable triage; evidence pre-collected; clear next actions; no duplicate investigations. |
| PE-03 | **Control / Action Owner** (e.g., IAM administrator, HR operations, cloud engineer) | Performs remediation; attests completion. | Minimal friction: clear request, clear acceptance criteria, ability to mark done and attach evidence; not blamed when verification is pending. |
| PE-04 | **Approver** (e.g., Head of Security, Data Protection Officer, Risk Committee delegate) | Authorises high-impact actions, risk acceptances, exceptions, and investigation closures above threshold. | Concise, evidence-linked decision packages; a record of what they approved and on what basis. |
| PE-05 | **Internal Auditor** | Tests controls; reviews investigation quality; needs point-in-time reconstruction. | "What was true on date X"; evidence chain; immutability guarantees; separation between claim and verification. |
| PE-06 | **CISO / Head of Risk** (executive sponsor) | Accountable for risk posture; reports to board/regulators. | Trends: open investigations, unverified closures, stale conclusions, time-to-verify; defensible narrative. |
| PE-07 | **Platform / Integration Administrator** | Configures tenants, connectors, rules, roles; manages credentials. | Safe connector setup; least-privilege credentials; rule authoring with testing; observability. |
| PE-08 | **External Auditor / Regulator** (read-only, scoped) | Examines evidence for specific controls and periods. | Scoped, time-boxed, read-only access to investigation and verification records; export. |
| PE-09 | **MSP / Consultant operator** (future segment) | Runs GRC for multiple client organisations. | Multi-tenant console; cross-tenant isolation guarantees; per-client reporting. (Architecturally supported; UX deferred.) |

## 3. Primary user journeys

Each journey is written as a sequence that the product must support. Journeys J1–J4 are the signature use case decomposed by persona. J5–J8 extend it.

### J1 — Change detected and findings produced (system-driven)
1. HR connector emits `person.employment.terminated` for employee E, effective date D.
2. CONTINUUM normalises the event, resolves E to a Person entity in memory, records the fact with provenance.
3. Rule `R-ACCESS-001` ("terminated person must have no enabled identity accounts after D + grace") evaluates. Identity connector read-back (or last-known state) shows account A enabled.
4. A **Finding** is created: rule violated, entities (E, A), related controls, obligations, risks, last evidence, confidence, unknowns (e.g., "account enablement state is from a snapshot 6h old").
5. AI consequence analysis (bounded) enriches the finding: which assets A has access to, whether E held privileged roles, whether similar findings occurred for this HR→IdP path recently, suggested investigation scope. Each enrichment statement references evidence or is marked as hypothesis.

### J2 — Triage and investigation creation (PE-02)
1. Analyst sees finding in the queue with severity derived by rule (deterministic) and AI-suggested priority (advisory, labelled).
2. Analyst reviews reasoning trace and evidence links; can accept, reject (false positive with reason), or merge into an existing investigation.
3. On accept, an **Investigation** is created with owner, scope (entities), linked finding(s), initial hypothesis, and required verification(s) derived from the rule's verification template.
4. All of the above is recorded in audit history.

### J3 — Remediation, approval and verification (PE-03, PE-04, system)
1. The investigation generates a **Remediation Action**: "Disable account A", assigned to the IAM admin, with acceptance criteria ("account A reports `enabled=false` from identity provider").
2. If the action is classed high-impact by policy, an **Approval** is requested from PE-04 before the action is actioned. (For the signature use case, disabling a leaver's account is typically pre-approved by standing policy; the approval path must still exist.)
3. IAM admin performs the change in the identity system and marks the action **Completed**, optionally attaching a screenshot or ticket reference. This is recorded as a **claim**.
4. CONTINUUM creates or activates the **Verification Requirement**: method = connector read-back of the identity provider; independence rule = source must not be the claimant.
5. Verification executes (immediately and/or on schedule). Result: `verified` (account disabled), `failed` (still enabled), or `inconclusive` (connector unavailable).
6. On `verified`, the investigation can proceed to closure. On `failed`, the action is reopened and the owner notified. On `inconclusive`, a retry policy applies and a human may substitute an independent attestation with a recorded justification.

### J4 — Closure and memory update (PE-02, system)
1. Analyst records the **Outcome** (`resolved_verified`) with a closing summary.
2. CONTINUUM updates organisational memory: account A's state fact is superseded by the verified observation; the conclusion "E has active access" is marked superseded; the control's effectiveness evidence receives a new data point; the investigation becomes a durable, queryable record.
3. No prior fact is deleted. A point-in-time query for the day before closure still returns "account enabled; investigation open".

### J5 — Point-in-time reconstruction (PE-05)
1. Auditor asks: "On 2026-03-31, which terminated employees had enabled accounts, and what was CONTINUUM's assessment at that time?"
2. CONTINUUM answers from bitemporal memory: facts valid on that date as known on that date (or as known now, with the distinction made explicit), with the investigations and conclusions then in force.

### J6 — Conclusion staleness (system, PE-02)
1. A new event changes an input fact (e.g., the control "access revoked within 24h" is re-scoped to 4h).
2. All conclusions depending on the prior fact are flagged **potentially outdated** with a reason.
3. Analyst reviews flagged conclusions; some are re-evaluated automatically by rules, some require investigation.

### J7 — Risk acceptance / exception (PE-04)
1. An investigation cannot be remediated (e.g., account must stay enabled for 30 days for legal hold).
2. Approver records a **Risk Acceptance** outcome with expiry; investigation closes with outcome `risk_accepted`, not `resolved`.
3. On expiry, the investigation is automatically reopened for re-verification.

### J8 — Connector and rule administration (PE-07)
1. Administrator registers a connector (synthetic HR, synthetic IdP) with least-privilege credentials, chooses event subscriptions and read-back capabilities.
2. Administrator authors or enables a rule, tests it against historical events in a dry run, and activates it.
3. Changes to connectors and rules are themselves audited and versioned.

## 4. Functional requirements

### 4.1 Pillar 1 — Persistent Organisational Memory

| ID | Requirement | Pri |
|---|---|---|
| FR-M-01 | The system shall store entities of the types defined in [DOMAIN_MODEL.md](DOMAIN_MODEL.md) (Person, Identity Account, Asset, Vendor, Obligation, Policy, Control, Risk, Incident, Evidence, Assessment, and relationships). | M |
| FR-M-02 | Every stored fact shall carry: source system, source record reference, ingestion timestamp (transaction time), validity interval in the world (valid time), confidence class, and the actor or process that recorded it. | M |
| FR-M-03 | Facts shall never be physically deleted or overwritten. Corrections and changes create new versions that supersede prior versions, which remain queryable. | M |
| FR-M-04 | The system shall support point-in-time queries of two kinds: (a) "as the world was at time T" (valid-time) and (b) "as we knew it at time T" (transaction-time), and shall make the kind explicit in results. | M |
| FR-M-05 | The system shall store **conclusions** (derived assertions such as "Person E has no active access") with explicit references to the facts and rules/reasoning they depend on. | M |
| FR-M-06 | When a fact that a conclusion depends on is superseded, the conclusion shall be flagged as potentially outdated, with the triggering change recorded. | M |
| FR-M-07 | The system shall perform entity resolution across sources (e.g., HR employee ID ↔ IdP user ↔ email) with a recorded, reviewable match confidence; low-confidence matches require human confirmation before they drive findings. | M |
| FR-M-08 | Relationships between entities shall be first-class, typed, directional, and temporal (e.g., `Person -holds-> IdentityAccount [valid 2021-03-01, ∞)`). | M |
| FR-M-09 | The system shall support soft "tombstoning" for legally required erasure (e.g., data-subject deletion) while preserving a non-identifying audit stub. | S |
| FR-M-10 | The system shall expose memory through a versioned API with filtering by entity type, relationship, time, and provenance. | M |
| FR-M-11 | Memory shall support attaching **Evidence** artefacts (documents, screenshots, connector snapshots) with content hash and retention class. | M |
| FR-M-12 | Memory shall support importing the customer's existing obligations, policies, controls and risks from a GRC system of record or structured file, with the source retained as provenance. | S |

### 4.2 Pillar 2 — Continuous Change Intelligence

| ID | Requirement | Pri |
|---|---|---|
| FR-C-01 | The system shall ingest events from connectors through a canonical event envelope ([SYSTEM_ARCHITECTURE.md §6](SYSTEM_ARCHITECTURE.md#6-integration-and-connector-model)) and persist the raw payload immutably before any processing. | M |
| FR-C-02 | The system shall normalise events into domain facts and record the mapping used (connector version, mapping version). | M |
| FR-C-03 | The system shall evaluate deterministic rules against new facts and existing memory. Rules are versioned, testable in dry-run mode, and their evaluations are logged with inputs and outputs. | M |
| FR-C-04 | A rule evaluation that detects a condition of interest shall produce a **Finding** containing: rule reference, triggering facts, affected entities, linked controls/obligations/risks, severity (rule-derived), evidence references, and explicit unknowns. | M |
| FR-C-05 | The system shall perform AI consequence analysis on findings to propose: additional affected entities, likely impact on controls/risks, similar historical findings, and a suggested investigation scope. Every proposed statement shall cite memory evidence or be labelled as a hypothesis. | M |
| FR-C-06 | AI-produced content shall be visually and structurally distinguishable from rule-produced and human-produced content, and shall never alter the rule-derived severity. | M |
| FR-C-07 | The system shall de-duplicate findings against open findings and investigations on the same entities and rule, and shall surface the relationship rather than create duplicates. | M |
| FR-C-08 | The system shall support scheduled **read-back** queries to connectors to refresh state facts (e.g., account enablement) independent of event arrival. | M |
| FR-C-09 | The system shall record connector health and data freshness, and shall attach freshness to any finding that depends on possibly stale state. | M |
| FR-C-10 | Rules shall be expressible without code changes by an administrator (declarative rule definition) for the common pattern "entity in state X AND related entity in state Y AND time condition". | S |
| FR-C-11 | The system shall support event replay (re-processing historical raw events against a new rule version) in a sandbox that does not create live findings. | S |

### 4.3 Pillar 3 — Persistent Investigation & Outcome Verification

| ID | Requirement | Pri |
|---|---|---|
| FR-I-01 | An **Investigation** shall be created from one or more findings, or manually, and shall have: owner, status, scope entities, hypothesis, linked findings, evidence, actions, approvals, verifications, outcome, and a complete history. | M |
| FR-I-02 | Investigation status shall follow the state machine in [DOMAIN_MODEL.md §6](DOMAIN_MODEL.md#6-investigation-lifecycle-state-machine). Transitions are guarded by rules and authorisation. | M |
| FR-I-03 | **Remediation Actions** shall have an assignee, acceptance criteria, due date, and a state of `requested`, `in_progress`, `completed_claimed`, `verified`, `verification_failed`, `withdrawn`. | M |
| FR-I-04 | A `completed_claimed` action shall be recorded as a claim attributed to the claimant and shall not by itself change any state fact in memory. | M |
| FR-I-05 | **Verification Requirements** shall define: what must be true, verification method (connector read-back, independent human attestation, document evidence, external attestation), independence rule, and timing (immediate, scheduled, periodic). | M |
| FR-I-06 | A verification shall be rejected if it violates the independence rule (e.g., verifier is the claimant; evidence source is the claimant's unstructured statement when a connector is available). | M |
| FR-I-07 | A **Verification Result** shall record method, source, evidence snapshot, timestamp, result (`verified`, `failed`, `inconclusive`), and the actor/process. | M |
| FR-I-08 | An investigation shall not transition to outcome `resolved_verified` unless all required verifications have result `verified`. | M |
| FR-I-09 | Other closure outcomes shall be supported: `risk_accepted` (with approver, justification, expiry), `false_positive` (with reason), `duplicate` (with reference), `superseded` (with reference), `not_applicable` (with reason). | M |
| FR-I-10 | Closed investigations shall be reopenable by rule (e.g., re-verification failure, risk acceptance expiry, new contradicting event) or by an authorised human, preserving prior closure history. | M |
| FR-I-11 | **Approvals** shall be required for actions and outcomes classified high-impact by tenant policy; approval records shall capture the decision package shown to the approver at decision time. | M |
| FR-I-12 | AI shall be permitted to draft action descriptions, impact analyses and closing summaries, always labelled as drafts, and never to transition investigation state. | M |
| FR-I-13 | Investigations shall support periodic re-verification after closure for controls that require ongoing assurance (e.g., account remains disabled after 30 days). | S |
| FR-I-14 | Investigation templates shall allow tenants to define standard scope, actions and verifications for recurring finding types. | S |
| FR-I-15 | Investigations shall support export (PDF/JSON) of the full evidentiary record for auditors. | S |

### 4.4 Integration

| ID | Requirement | Pri |
|---|---|---|
| FR-X-01 | A connector contract shall define: authentication, event subscription or polling, read-back queries, optional write-back actions, health reporting, and schema mapping. | M |
| FR-X-02 | The initial implementation shall include **synthetic** HR and identity connectors that emit realistic events and answer read-back queries, with scriptable scenarios (e.g., "terminate E; account stays enabled; disable after N minutes"). | M |
| FR-X-03 | Connectors for real systems are added only after the connector contract is stable and tested against synthetic connectors; the first real targets will be selected based on design-partner estates (candidate list: an HRIS, an IdP, a ticketing system). | S |
| FR-X-04 | Write-back actions (CONTINUUM performing changes in external systems) shall be disabled by default and, when enabled, require per-action approval policy and full audit. | C |
| FR-X-05 | The system shall expose outbound webhooks and a REST API so customers' existing tools (GRC, ITSM) can receive findings and investigation updates. | S |

### 4.5 Explainability and reasoning

| ID | Requirement | Pri |
|---|---|---|
| FR-E-01 | Every finding, conclusion, AI enrichment and recommendation shall include a reasoning trace listing: inputs (fact/evidence IDs), the rule or model invocation, model provider and version (for AI), prompt template version, and output. | M |
| FR-E-02 | AI outputs shall include a structured uncertainty statement (what is unknown, what assumption was made). | M |
| FR-E-03 | Users shall be able to rate or correct AI outputs; corrections are stored as human-authored facts/annotations and are used to improve prompts or rules through an engineering process, not through autonomous self-modification. | S |
| FR-E-04 | The model provider shall be swappable per tenant and per capability through an abstraction layer; no domain logic depends on a specific provider. | M |

### 4.6 Administration and tenancy

| ID | Requirement | Pri |
|---|---|---|
| FR-A-01 | The system shall support multiple tenants with strict isolation of data, configuration, credentials and AI context. | M |
| FR-A-02 | Roles and permissions shall be configurable per tenant with least-privilege defaults ([SECURITY_AND_TRUST.md §5](SECURITY_AND_TRUST.md#5-authorisation-model)). | M |
| FR-A-03 | All configuration changes (rules, connectors, roles, policies) shall be versioned and audited. | M |
| FR-A-04 | The system shall provide tenant-scoped dashboards: open findings, open investigations by state, unverified closures, stale conclusions, verification SLAs, connector health. | S |

## 5. Non-functional requirements

| ID | Requirement | Target (initial) | Pri |
|---|---|---|---|
| NFR-01 | **Auditability**: all state changes in investigations, actions, verifications, approvals and configuration are recorded in an append-only, tamper-evident audit log. | Hash-chained log; the verification tool detects modification, deletion or reordering of records **inside** the chain. Detecting tail truncation or a complete rewrite by someone with database write access requires external anchoring of the head hash (post-build milestone 1). The chain is not claimed to be tamper-proof on its own. *(Wording revised in Phase 2.)* | M |
| NFR-02 | **Tenant isolation**: no query path can return another tenant's data. | Enforced at data layer (row-level security) and application layer; automated isolation tests in CI. | M |
| NFR-03 | **Event durability**: no accepted event is lost. | At-least-once delivery with idempotent processing; raw event persisted before acknowledgement. | M |
| NFR-04 | **Latency** (event to finding) for rule-only paths. | p95 < 5 minutes at pilot scale. | S |
| NFR-05 | **Latency** (finding to AI enrichment). | p95 < 10 minutes; enrichment is asynchronous and never blocks finding creation. | S |
| NFR-06 | **Scale** (pilot): | 10 tenants; 10,000 persons per tenant; 50,000 identity accounts per tenant; 100,000 events/day per tenant; 5 years of history. **Product-owner ruling (Phase 3): the event figure is an ingestion rate (about 1.16 events a second per tenant), not an assumption that one event is one fact. Facts per event are measured. The five-year history is a pilot-readiness test and is not satisfied by an ingestion benchmark.** | S |
| NFR-07 | **Availability** | 99.5% for API and ingestion (pilot); design path to 99.9%. | S |
| NFR-08 | **Point-in-time query performance** | p95 < 2 s for entity-centric queries over 5 years of history at pilot scale. | S |
| NFR-09 | **Data protection** | Encryption in transit and at rest; per-tenant key separation; PII minimisation; configurable retention; see [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md). | M |
| NFR-10 | **Observability** | Structured logs, metrics and traces per tenant; connector health; rule evaluation metrics; AI invocation metrics (latency, cost, failure, citation rate). | M |
| NFR-11 | **Model-provider independence** | Any capability can be switched between at least two providers without domain code changes; tested in CI with a stub provider. | M |
| NFR-12 | **Deterministic reproducibility** | Given the same raw events and rule versions, rule outputs are reproducible. AI outputs are recorded, not expected to be reproducible. | M |
| NFR-13 | **Data residency** | Tenant data can be pinned to a region; initial regions to be decided (see [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md) ADR-013). | S |
| NFR-14 | **Accessibility** | UI conforms to WCAG 2.1 AA. | S |

## 6. Temporal memory, provenance and auditability requirements (consolidated)

These are the requirements that most distinguish CONTINUUM from a conventional application and are restated for emphasis.

1. **Bitemporality.** Every fact has valid time (when true in the world) and transaction time (when recorded). Both are queryable. Rationale: an auditor needs "what did you know and when did you know it"; an investigator needs "what was actually true".
2. **Immutability of history.** Supersession, never deletion. Legal erasure uses tombstoning (FR-M-09) that removes personal content while preserving structural history.
3. **Provenance granularity.** Provenance is per fact, not per record. A Person record may have a name from HR, an email from the IdP, and a role from a manual import; each attribute knows its source.
4. **Claims vs observations.** Facts carry a `basis` of `observed` (connector/system read), `asserted` (human statement), `derived` (rule output), or `inferred` (AI output). Verification logic treats these differently.
5. **Conclusion dependency tracking.** Derived assertions record their inputs; invalidation propagates as "flag for review", never as silent recomputation of history.
6. **Audit log independence.** The audit log is a separate, append-only, hash-chained structure. It records who/what/when/why for every state transition and configuration change. It is not the same thing as the bitemporal fact history (which is domain data), although they are cross-referenced.
7. **Reasoning traces are evidence.** Rule evaluations and AI invocations are recorded with inputs, versions and outputs, and are retained under the same retention policy as the findings they produced.

## 7. Acceptance criteria for the signature use case (end-to-end)

The signature use case is accepted when, using synthetic connectors in a single tenant:

| # | Criterion |
|---|---|
| AC-01 | A termination event for Person E is ingested, the raw event is retrievable, and a Person fact with provenance is created or updated. |
| AC-02 | Within the NFR-04 latency, a Finding is created citing rule `R-ACCESS-001`, Person E, Identity Account A, the linked Control, at least one Obligation and one Risk, and an explicit freshness statement about A's state. |
| AC-03 | AI enrichment attaches to the Finding asynchronously, every enrichment statement either cites a memory entity/evidence ID or is labelled hypothesis, and the enrichment does not alter rule severity. |
| AC-04 | An analyst creates an Investigation from the Finding; the Investigation has an owner, scope, and a Verification Requirement of method `connector_readback` with independence rule `source != claimant`. |
| AC-05 | A Remediation Action is assigned; the assignee marks it `completed_claimed`; memory still shows A as enabled (claim does not alter observed state). |
| AC-06 | Verification runs; while the synthetic IdP still reports enabled, result is `failed`, the Action reopens and the owner is notified. |
| AC-07 | After the synthetic IdP reports disabled, verification result is `verified`, with evidence snapshot stored. |
| AC-08 | The Investigation is closed with outcome `resolved_verified`; attempting closure before AC-07 is rejected by the system. |
| AC-09 | A point-in-time query for a timestamp between AC-05 and AC-07 returns A as enabled and the Investigation as open; a query for "now" returns A as disabled and the Investigation closed. |
| AC-10 | The audit log contains every transition above, each attributable to a human user or a named system process, and the audit chain validates. |
| AC-11 | A second termination event for the same person does not create a duplicate investigation; it links to the existing one. |
| AC-12 | A user with `auditor_readonly` role can read all of the above and cannot modify anything; a user from another tenant can read none of it. |

## 8. Open requirement questions

| ID | Question | Default assumption until resolved |
|---|---|---|
| OQ-R1 | Should the initial release include a user interface, or API + minimal operator console only? | Minimal operator console in Phase 4; full UI deferred. |
| OQ-R2 | Which real connectors come first after synthetic ones? | Decided with design partners; architecture does not depend on this. |
| OQ-R3 | Should CONTINUUM host a customer's full control library if they have no GRC tool? | No (NG-01), pending OQ-V2. |
| OQ-R4 | Is conversational query over memory in scope for the pilot? | Not in pilot; read-model API only. |

## AP-3 addendum: control families, change intelligence, live source (2026-12-07)

- **AP3-R1** A second control family (user access recertification) with tests AR-01..07 and a reviewer-decision snapshot kind.
- **AP3-R2** Persistent investigation reusing the investigation module, with finding links, provenance and human ownership.
- **AP3-R3** Deterministic staleness with stated reasons; STALE, INCONCLUSIVE and UNSUPPORTED are distinct; staleness never changes a verdict or signed decision.
- **AP3-R4** Human-started reassessment that records differences and preserves history.
- **AP3-R5** Entra ID read-only source: pagination, rate limits, auth and expired credentials, retry/backoff; a partial sync is never a clean population; least privilege; no secrets in logs.
- **AP3-R6** AI explanation cannot influence a verdict (not fully delivered: see AP_3_DEMO_READINESS.md, known limitations).
