# CONTINUUM — Domain Model

| Field | Value |
|---|---|
| Document | DOMAIN_MODEL.md |
| Status | Specification v0.4.0: Phase 3 implemented; P3-AC-04 COMPLETE (9M dry-run, run R12-C); P3-AC-09 WAIVED (product-owner decision); Phase 3 ACCEPTED WITH DOCUMENTED PRODUCT-OWNER WAIVER OF P3-AC-09 (2026-11-14); Phase 2 conditionally accepted; D-7 and ADR-019 accepted and connector contract v1 frozen by product-owner decision (2026-11-13), tagged at the release |
| Version | 0.4.0 |
| Date | 2026-11-12 |
| Related | [PRODUCT_REQUIREMENTS.md](PRODUCT_REQUIREMENTS.md), [SYSTEM_ARCHITECTURE.md](SYSTEM_ARCHITECTURE.md), [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md) |

This document defines the ubiquitous language, the conceptual model, the core entities and relationships, the temporal and provenance model, and the lifecycle state machines. It is conceptual: it does not prescribe tables or classes, although it is written so that a relational implementation follows directly (see ADR-002).

---

## 1. Glossary

Terms are grouped by pillar. Within CONTINUUM documents and code, these words have exactly these meanings.

### 1.1 Memory terms

| Term | Definition |
|---|---|
| **Entity** | A thing the organisation cares about with a stable identity over time: a Person, an Identity Account, a Control, a Risk, etc. Entities have types from the catalogue in §3. |
| **Fact** | A single atomic assertion about an entity or relationship (e.g., "Identity Account A has `enabled = true`"), with provenance and bitemporal validity. The unit of memory. |
| **Attribute fact** | A fact that assigns a value to an attribute of one entity. |
| **Relationship fact** | A fact that asserts a typed, directional relationship between two entities over a validity interval. |
| **Basis** | The epistemic kind of a fact: `observed` (read from a system), `asserted` (stated by a human), `derived` (produced by a deterministic rule), `inferred` (produced by AI). |
| **Provenance** | The record of where a fact came from: source system, source record reference, connector and mapping version, ingesting process, recording actor. |
| **Valid time** | The interval during which a fact is (was) true in the world. |
| **Transaction time** | The instant at which CONTINUUM recorded the fact. Never changes. In the Phase 2 implementation it is taken from the application clock, not from the database commit instant; see PHASE2_DATABASE_DESIGN section 5.3 for the consequences and the future decision. |
| **Supersession** | The act of recording a newer fact that replaces an older one for the same subject and attribute. The older fact is closed, never deleted. |
| **Conclusion** | A derived or inferred assertion whose dependencies on input facts and on a rule or reasoning invocation are recorded, so that it can be flagged when inputs change. |
| **Stale conclusion** | A conclusion at least one of whose inputs has been superseded since the conclusion was recorded. |
| **Evidence** | An artefact (document, screenshot, connector snapshot, log extract, attestation) stored with content hash, source and time, that supports facts, findings, verifications or approvals. |
| **Snapshot** | Evidence of type "connector read-back result at time T", stored verbatim. |
| **Entity resolution** | Determining that records from different sources refer to the same entity; produces a `resolves_to` relationship with match confidence. |
| **Tombstone** | A replacement for a fact's personal content when erasure is legally required; preserves structure (that a fact existed, its type, its times) while removing content. |

### 1.2 Change intelligence terms

| Term | Definition |
|---|---|
| **Source system** | An external system CONTINUUM integrates with (HRIS, IdP, GRC platform, ticketing, cloud). |
| **Connector** | The CONTINUUM component that integrates with a source system: receives or polls events, answers read-back queries, optionally performs write-back actions. |
| **Raw event** | An event exactly as received from a connector, persisted immutably with receipt time. |
| **Normalised event** | A raw event mapped into the canonical event schema and linked to zero or more facts it produced. |
| **Read-back** | A query from CONTINUUM to a connector to obtain current state (e.g., "is account A enabled?"). Produces `observed` facts and a snapshot. |
| **Rule** | A versioned, deterministic, declarative condition over memory that, when satisfied, produces a Finding. |
| **Rule evaluation** | A recorded execution of a rule with its inputs, version and result. |
| **Finding** | A structured, evidence-linked statement that a condition of interest holds, produced by a rule, carrying severity, affected entities, linked GRC objects and explicit unknowns. |
| **Enrichment** | AI-produced, advisory content attached to a Finding or Investigation (consequence analysis, suggested scope, similar cases), each statement cited or marked hypothesis. |
| **Consequence analysis** | The subset of enrichment that proposes what else may be affected by the change and why. |
| **Severity** | Rule-derived classification of a finding's importance. Deterministic. |
| **Priority** | Suggested ordering for human attention. May incorporate AI input; always labelled. |

### 1.3 Investigation terms

| Term | Definition |
|---|---|
| **Investigation** | A long-lived, owned record that captures the pursuit of a finding (or a manually raised concern) through evidence, analysis, action, approval, verification and outcome. |
| **Owner** | The human accountable for driving an investigation to an outcome. |
| **Scope** | The set of entities an investigation concerns. |
| **Hypothesis** | The investigation's current working statement of what is wrong and why. |
| **Remediation action** | A request for a human (or, in later phases, an authorised automated process) to change the world. Has acceptance criteria. |
| **Claim** | An actor's statement that an action is complete. Recorded with basis `asserted`. Never changes observed state. |
| **Approval** | A recorded authorisation decision by a person with the required role, capturing the decision package shown to them. |
| **Verification requirement** | A specification of what must be independently confirmed before an outcome can be recorded, including method and independence rule. |
| **Verification result** | The recorded outcome of attempting a verification: `verified`, `failed`, `inconclusive`, with evidence. |
| **Independence rule** | A constraint on who or what may supply verification evidence relative to who performed the action. |
| **Outcome** | The terminal classification of an investigation: `resolved_verified`, `risk_accepted`, `false_positive`, `duplicate`, `superseded`, `not_applicable`. |
| **Reopening** | Returning a closed investigation to an active state, by rule or by authorised human, with the prior closure preserved. |

### 1.4 GRC domain terms (as used by CONTINUUM)

| Term | Definition |
|---|---|
| **Obligation** | A requirement the organisation must meet, from a regulation, contract, standard or internal mandate. |
| **Policy** | An internal statement of intent that implements one or more obligations. |
| **Control** | A specific, testable mechanism that enforces a policy (e.g., "access revoked within 24h of termination"). |
| **Risk** | A potential adverse outcome, with likelihood and impact, mitigated by controls. |
| **Incident** | A realised adverse event. |
| **Assessment** | A point-in-time evaluation of a control, risk or vendor, with result and evidence. |
| **Asset** | A system, application, dataset or infrastructure component. |
| **Identity account** | A login principal in a system (user account, service account). |
| **Person** | A human associated with the organisation (employee, contractor). |
| **Vendor** | A third-party organisation providing goods or services. |
| **Organisational unit** | A department, team, legal entity or region. |

### 1.5 Platform terms

| Term | Definition |
|---|---|
| **Tenant** | A customer organisation's isolated partition of CONTINUUM. All domain data belongs to exactly one tenant. |
| **Actor** | A human user or a named system process that performs an operation. Every audit record has an actor. |
| **Audit record** | An append-only, hash-chained entry recording an operation (who, what, when, why, before/after references). Distinct from fact history. |
| **Reasoning trace** | The recorded inputs, versions and outputs of a rule evaluation or AI invocation. |

## 2. Conceptual model

```mermaid
flowchart LR
  subgraph Sources["Connected systems"]
    HR[HRIS]
    IDP[Identity provider]
    GRC[GRC platform]
    ITSM[Ticketing]
  end

  subgraph Memory["Pillar 1 — Organisational memory"]
    ENT[Entities and relationships]
    FACTS[Bitemporal facts<br/>with provenance]
    CONC[Conclusions<br/>with dependencies]
    EVID[Evidence]
  end

  subgraph Change["Pillar 2 — Change intelligence"]
    RAW[Raw events]
    NORM[Normalised events]
    RULES[Deterministic rules]
    FIND[Findings]
    ENR[AI enrichment]
  end

  subgraph Inv["Pillar 3 — Investigation and verification"]
    INV[Investigations]
    ACT[Remediation actions]
    APPR[Approvals]
    VER[Verification requirements<br/>and results]
    OUT[Outcomes]
  end

  HR --> RAW
  IDP --> RAW
  GRC --> RAW
  ITSM --> RAW
  RAW --> NORM --> FACTS
  FACTS --> ENT
  FACTS --> RULES --> FIND
  FIND --> ENR
  ENR -.cites.-> EVID
  FIND --> INV
  INV --> ACT --> APPR
  ACT --> VER
  VER -- read-back --> IDP
  VER --> OUT
  OUT --> FACTS
  OUT --> CONC
  RULES --> CONC
  AUD[(Audit log)]
  INV -.-> AUD
  ACT -.-> AUD
  VER -.-> AUD
```

## 3. Entity catalogue

Entities are grouped by the pillar that owns them. All entities carry: `tenant_id`, `entity_id` (stable, opaque), `entity_type`, and are described by facts rather than by mutable columns. The "key attributes" column lists attributes that will typically be present as facts.

### 3.1 Organisational entities (memory)

| Entity | Key attributes (as facts) | Notes |
|---|---|---|
| **Person** | display name, employment status, employment start/end, employer org unit, manager, employment type, source identifiers | The HR view of a human. Resolution to identity accounts is a relationship, not an attribute. |
| **IdentityAccount** | account identifier, system (Asset), enabled flag, privileged flag, last login, account type (user/service) | Observed primarily from IdPs and application directories. |
| **Asset** | name, type (application, system, dataset, infrastructure), criticality, data classification, owner (Person or OrgUnit) | Systems that accounts grant access to and that controls protect. |
| **Vendor** | legal name, services provided, risk tier, contract dates, owner | Third parties. |
| **OrganisationalUnit** | name, type, parent, region, legal entity | Hierarchy via relationships. |
| **Obligation** | identifier, source (regulation, standard, contract), text reference, jurisdiction, effective dates | Customer's obligations, imported or entered; not a regulatory content library. |
| **Policy** | title, version, owner, effective dates, status | |
| **Control** | identifier, description, type (preventive/detective/corrective), frequency, owner, implementation status, last assessed, effectiveness rating | The pivotal GRC entity for findings. |
| **Risk** | title, category, inherent/residual ratings, owner, status, treatment | |
| **Incident** | title, occurred at, detected at, severity, status | |
| **Assessment** | subject (Control/Risk/Vendor), performed at, performed by, result, method | |
| **Evidence** | type, content hash, storage reference, captured at, captured by, source, retention class, sensitivity | Artefacts; referenced by facts, findings, verifications, approvals. |
| **SourceRecord** | source system, external identifier, raw reference | The thing an entity resolves from. |

### 3.2 Change intelligence entities

| Entity | Key attributes | Notes |
|---|---|---|
| **SourceSystem** | name, type, vendor, environment | Catalogue of integrated systems. |
| **Connector** | source system, version, capabilities (events / read-back / write-back), credentials reference, health, last successful sync | |
| **RawEvent** | connector, received at, payload (immutable), payload hash, dedup key | Append-only. |
| **NormalisedEvent** | raw event ref, canonical type, occurred at, subject entity refs, mapping version, produced fact refs | |
| **Rule** | identifier, version, definition (declarative), severity mapping, verification template, status (draft/active/retired), author | Versioned. |
| **RuleEvaluation** | rule version, trigger (event or schedule), input fact refs, result, duration, evaluated at | Reasoning trace for rules. |
| **Finding** | rule evaluation ref, severity, status (open/accepted/rejected/merged), affected entity refs, linked control/obligation/risk refs, evidence refs, unknowns, freshness statement | |
| **Enrichment** | finding or investigation ref, kind (consequence / similar cases / scope suggestion / draft text), statements[] each with citations or hypothesis flag, model provider/version, prompt template version, token/cost metrics, human rating | AI output. Advisory. |

### 3.3 Investigation entities

| Entity | Key attributes | Notes |
|---|---|---|
| **Investigation** | title, owner, status, scope entity refs, hypothesis, linked finding refs, template ref, opened at, closed at, outcome ref, priority | |
| **RemediationAction** | investigation ref, description, assignee, acceptance criteria, due at, impact class, state, claim ref | |
| **Claim** | action ref, claimant, claimed at, statement, attached evidence refs | Basis `asserted`. |
| **Approval** | subject (action / outcome / exception), approver, decision, decided at, decision package snapshot (evidence refs, summary shown), justification | |
| **VerificationRequirement** | investigation ref, action ref (optional), predicate (what must be true), method, independence rule, timing, retry policy, status | |
| **VerificationResult** | requirement ref, attempted at, method used, source, actor/process, result, evidence/snapshot ref, failure reason | |
| **Outcome** | investigation ref, kind, recorded by, recorded at, summary, approval ref (if required), expiry (for risk acceptance) | |
| **InvestigationEvent** | investigation ref, kind (state change, comment, evidence added, assignment, etc.), actor, at, payload | The investigation's own timeline; mirrored to the audit log. |

### 3.4 Platform entities

| Entity | Key attributes |
|---|---|
| **Tenant** | name, region, isolation tier, retention policy, AI policy (allowed providers, data-handling settings) |
| **User** | tenant, identity, roles, status |
| **Role / Permission** | see [SECURITY_AND_TRUST.md §5](SECURITY_AND_TRUST.md#5-authorisation-model) |
| **AuditRecord** | tenant, sequence, actor, operation, subject refs, at, before/after refs, previous hash, hash |
| **ReasoningTrace** | kind (rule / ai), inputs, versions, outputs, at; referenced by RuleEvaluation and Enrichment |

## 4. Relationships

Relationships are relationship facts: typed, directional, temporal, with provenance. The catalogue below is the initial set; it is extensible per tenant with governance.

```mermaid
erDiagram
  PERSON ||--o{ IDENTITY_ACCOUNT : holds
  PERSON }o--|| ORG_UNIT : member_of
  PERSON }o--o| PERSON : reports_to
  IDENTITY_ACCOUNT }o--|| ASSET : grants_access_to
  ASSET }o--o| PERSON : owned_by
  ASSET }o--o{ VENDOR : provided_by
  CONTROL }o--o{ POLICY : implements
  POLICY }o--o{ OBLIGATION : satisfies
  CONTROL }o--o{ RISK : mitigates
  CONTROL }o--o{ ASSET : protects
  CONTROL ||--o{ ASSESSMENT : assessed_by
  RISK }o--o{ ASSET : affects
  INCIDENT }o--o{ RISK : realises
  EVIDENCE }o--o{ CONTROL : supports
  FINDING }o--o{ CONTROL : concerns
  FINDING }o--o{ PERSON : affects
  FINDING }o--o{ IDENTITY_ACCOUNT : affects
  FINDING }o--|| RULE_EVALUATION : produced_by
  INVESTIGATION }o--o{ FINDING : opened_from
  INVESTIGATION ||--o{ REMEDIATION_ACTION : contains
  INVESTIGATION ||--o{ VERIFICATION_REQUIREMENT : requires
  REMEDIATION_ACTION ||--o| CLAIM : completed_by
  REMEDIATION_ACTION ||--o{ APPROVAL : authorised_by
  VERIFICATION_REQUIREMENT ||--o{ VERIFICATION_RESULT : attempted_as
  INVESTIGATION ||--o| OUTCOME : concluded_with
  CONCLUSION }o--o{ FACT : depends_on
  CONCLUSION }o--o| RULE_EVALUATION : derived_by
  CONCLUSION }o--o| ENRICHMENT : inferred_by
```

Relationship type definitions (initial set):

| Relationship | From → To | Temporal | Typical source |
|---|---|---|---|
| `holds` | Person → IdentityAccount | yes | Entity resolution (HR ID ↔ IdP user) |
| `member_of` | Person → OrganisationalUnit | yes | HRIS |
| `reports_to` | Person → Person | yes | HRIS |
| `grants_access_to` | IdentityAccount → Asset | yes | IdP, application directories |
| `owned_by` | Asset → Person / OrgUnit | yes | CMDB, manual |
| `provided_by` | Asset → Vendor | yes | Vendor register |
| `implements` | Control → Policy | yes | GRC import |
| `satisfies` | Policy → Obligation | yes | GRC import |
| `mitigates` | Control → Risk | yes | GRC import |
| `protects` | Control → Asset | yes | GRC import, manual |
| `supports` | Evidence → Control / Fact / Finding / Verification | no (point in time) | Any |
| `concerns` / `affects` | Finding → Control / Person / IdentityAccount / Asset | no | Rule engine |
| `depends_on` | Conclusion → Fact | no | Rule engine, AI layer |
| `resolves_to` | Entity → SourceRecord | yes | Entity resolution, with confidence |

## 5. Temporal and provenance model

### 5.1 Fact structure

Every fact, whether attribute or relationship, has this shape:

| Field | Meaning |
|---|---|
| `fact_id` | Opaque, unique. |
| `tenant_id` | Owning tenant. |
| `subject` | Entity reference (attribute fact) or (from, to) pair (relationship fact). |
| `predicate` | Attribute name or relationship type. |
| `value` | Typed value (attribute fact) or null (relationship fact; existence is the value). |
| `valid_period` | Valid time: a half-open interval `[from, to)` with a finite start. An open end means "still true". |
| `recorded_at` | Transaction time. Immutable. Assigned from the application clock, not the commit instant. |
| supersession | **Not a field of the fact.** A fact is never edited. Supersession is a separate insert-only record naming the superseded fact, the superseding fact and the overlap interval (revised in Phase 2; see below). The superseded fact remains queryable. |
| `basis` | `observed`, `asserted`, `derived`, `inferred`. |
| `confidence` | Class: `certain` (system of record read), `high`, `medium`, `low`. For `observed` facts this is normally `certain`; for entity-resolution-dependent facts it inherits the match confidence. |
| `provenance` | Source system, source record ref, connector + mapping version, normalised event ref (if any), recording actor/process, evidence refs. |
| `freshness_at` | For `observed` facts, the time of the observation (may differ from `valid_from` when a snapshot discovers a state that began earlier). |

### 5.2 Why bitemporal

```mermaid
gantt
  title Account A enabled flag — two timelines
  dateFormat YYYY-MM-DD HH:mm
  axisFormat %d %H:%M
  section World (valid time)
  enabled = true            :a1, 2026-03-01 09:00, 2026-03-10 14:30
  enabled = false           :a2, 2026-03-10 14:30, 2026-03-12 00:00
  section CONTINUUM knowledge (transaction time)
  knew enabled=true (snapshot)      :b1, 2026-03-10 08:00, 2026-03-10 15:05
  claim disabled (asserted)         :b2, 2026-03-10 14:40, 2026-03-10 15:05
  knew enabled=false (verified)     :b3, 2026-03-10 15:05, 2026-03-12 00:00
```

Between 14:30 and 15:05 on 10 March the account was in fact disabled, but CONTINUUM's observed knowledge still said enabled; a human claim said disabled. Only at 15:05 did read-back verification produce an `observed` fact with `valid_from = 14:30` (if the IdP reports the change time) and `recorded_at = 15:05`. An auditor asking "what did CONTINUUM know at 14:50?" gets the honest answer: an enabled observation 6h50m old and an unverified claim.

### 5.3 Supersession rules

> **Revised in Phase 2 (approved).** The earlier rule 2 ("by basis precedence when times are equal") was ambiguous. The rules below are the implemented and tested ones.

1. A new fact N of the same key (`tenant`, `subject`, `predicate`, plus the related object for many-valued relationships) supersedes an existing fact O **only for the overlap of their effective valid time**; non-overlapping history stays intact. Supersession is recorded as an insert-only row with the overlap interval; O is never edited.
2. Precedence is `observed (4) > derived (3) > asserted (2) > inferred (1)`. N supersedes O when its rank is **higher**, or when its rank is **equal and it comes from the same source relationship** (a newer report from the same source system; for assertions, a later assertion by the same person).
3. Equal-ranked facts from **different** sources do not supersede each other, and a **lower-ranked** fact never supersedes a higher-ranked one. In both cases both facts are preserved, a **conflict** is recorded, and every read exposes unresolved conflicts (status DISPUTED, or the lower-ranked fact listed as contested). Facts are never discarded to simplify current-state reads.
4. A claim never supersedes an observation. An AI inference never supersedes anything but an inference from the same source.
5. Correction of a recording error is a new fact (and, where precedence allows, a supersession), never an edit. Personal-data erasure is the single controlled exception to immutability and clears content, never structure.

### 5.4 Conclusions and staleness

A conclusion is a `derived` or `inferred` fact plus a dependency list. The runtime maintains an index from fact → dependent conclusions. On supersession of a fact:

- Each dependent conclusion receives an insert-only stale flag recording the causing (superseding) fact; flags are unique per conclusion and cause, so flagging is idempotent.
- If the conclusion was produced by a rule that is still active, the rule is re-evaluated; the new evaluation supersedes the conclusion and the stale flag is cleared or the conclusion is confirmed.
- If the conclusion was produced by AI, it stays flagged until a human or a subsequent rule evaluation resolves it. AI is not automatically re-run on staleness in the initial phases (cost and loop-risk control; see ADR-008).

## 6. Investigation lifecycle state machine

```mermaid
stateDiagram-v2
  [*] --> Proposed : finding accepted / manual raise
  Proposed --> Open : owner assigned
  Open --> Investigating : analysis started
  Investigating --> AwaitingApproval : high-impact action proposed
  AwaitingApproval --> AwaitingAction : approved
  AwaitingApproval --> Investigating : rejected
  Investigating --> AwaitingAction : action requested (pre-approved)
  AwaitingAction --> ActionClaimed : assignee marks completed
  ActionClaimed --> AwaitingVerification : verification scheduled
  AwaitingVerification --> Verified : all required verifications = verified
  AwaitingVerification --> AwaitingAction : verification failed (action reopened)
  AwaitingVerification --> AwaitingVerification : inconclusive → retry
  Verified --> Closed : outcome resolved_verified recorded
  Investigating --> Closed : outcome false_positive / duplicate / not_applicable / superseded
  AwaitingAction --> AwaitingApproval : risk acceptance proposed
  AwaitingApproval --> Closed : outcome risk_accepted (approved)
  Closed --> Open : reopened (rule or authorised human)
  Closed --> [*]
```

### 6.1 Transition guards (deterministic)

| Transition | Guard |
|---|---|
| → `Closed` with `resolved_verified` | Every `VerificationRequirement` with `required = true` has latest result `verified`. No open `RemediationAction`. |
| → `Closed` with `risk_accepted` | An `Approval` by a user holding `risk_acceptor` for the relevant impact class exists, with justification and expiry. |
| → `Closed` with `false_positive` | A reason is recorded; the originating Finding is marked `rejected`; the rule evaluation is annotated for rule tuning. |
| `ActionClaimed` → `AwaitingVerification` | A `Claim` exists with claimant ≠ null. |
| `AwaitingVerification` → `Verified` | Verification results satisfy the independence rule (see §7). |
| `Closed` → `Open` (rule) | A rule such as "re-verification failed", "risk acceptance expired", or "contradicting observed fact recorded for a scope entity" fired. |
| Any AI-initiated transition | **Forbidden.** AI may create draft content and recommendations only. |

### 6.2 Remediation action states

`requested` → `in_progress` → `completed_claimed` → (`verified` | `verification_failed` → `requested`) ; any → `withdrawn` (with reason, by owner or approver).

### 6.3 Finding states

`open` → `accepted` (investigation created or linked) | `rejected` (false positive, with reason) | `merged` (linked to existing investigation).

## 7. Verification model

Verification is where CONTINUUM departs from task-tracking tools. A verification requirement has:

| Field | Values |
|---|---|
| `predicate` | A rule-expressible condition over memory, e.g. `IdentityAccount(A).enabled == false` observed with freshness ≤ 1h. |
| `method` | `connector_readback` (preferred when available), `independent_attestation` (a human not involved in the action attests, with evidence), `document_evidence` (artefact reviewed by someone not the claimant), `external_attestation` (auditor/vendor letter). |
| `independence_rule` | `source_not_claimant` (default), `source_is_system_of_record`, `two_person`, `none` (only allowed for low-impact classes, must be justified in the template). |
| `timing` | `immediate` (on claim), `scheduled` (at T), `periodic` (every N days for M days after closure). |
| `retry_policy` | For `inconclusive`: interval and max attempts before escalation. |
| `required` | Whether closure as `resolved_verified` depends on it. |

Method preference is enforced: if a `connector_readback` is possible for the predicate (a connector with read-back capability exists for the relevant entity), a human attestation **cannot** substitute without an approver-recorded exception.

## 8. Signature use case walk-through in domain terms

```mermaid
sequenceDiagram
  autonumber
  participant HR as HR connector (synthetic)
  participant ING as Ingestion
  participant MEM as Memory
  participant RUL as Rule engine
  participant AI as AI enrichment
  participant AN as Analyst (PE-02)
  participant IAM as IAM admin (PE-03)
  participant IDP as IdP connector (synthetic)
  participant VER as Verification service

  HR->>ING: person.employment.terminated (E, effective D)
  ING->>MEM: RawEvent (immutable) → NormalisedEvent → Fact(E.employment_status=terminated, valid_from=D, basis=observed)
  MEM->>RUL: fact recorded (trigger)
  RUL->>MEM: query Person E holds IdentityAccount A, A.enabled?, freshness?
  RUL->>IDP: read-back A (optional, if freshness policy demands)
  IDP-->>RUL: A.enabled=true (snapshot S1)
  RUL->>MEM: Finding F (R-ACCESS-001, E, A, Control C-AC-07, Obligation O-SOX-302, Risk R-12, evidence S1, unknowns)
  MEM-->>AI: Finding F created (async)
  AI->>MEM: Enrichment - A grants_access_to Asset X (critical) [cites fact], E was privileged [cites fact], 2 similar findings in 90d [cites], hypothesis - HR→IdP sync delay
  AN->>MEM: accept F → Investigation I (owner AN, scope {E, A, X}, VerificationRequirement VR: A.enabled==false via connector_readback, source_not_claimant)
  AN->>MEM: RemediationAction RA "Disable A" → IAM (acceptance: VR predicate)
  IAM->>IDP: disables A (outside CONTINUUM)
  IAM->>MEM: Claim on RA (completed_claimed, basis=asserted)
  MEM->>VER: RA claimed → run VR
  VER->>IDP: read-back A
  IDP-->>VER: A.enabled=false (snapshot S2)
  VER->>MEM: VerificationResult verified (S2), Fact(A.enabled=false, basis=observed) supersedes S1 fact, Conclusion "E has active access" → stale → re-evaluated → superseded
  AN->>MEM: Outcome resolved_verified, Investigation I → Closed
  MEM->>MEM: Audit records for every step, hash-chained
```

## 9. Invariants

These hold at all times and are enforced in code and tested:

1. No fact is ever deleted or edited. A fact leaves the current view only because an insert-only supersession row covers its valid time; the single exception to immutability is the controlled clearing of personal content during erasure, which never changes structure, time, basis or actor.
2. A `Claim` never produces an `observed` fact.
3. An `inferred` fact never supersedes an `observed`, `derived` or `asserted` fact.
4. An investigation with outcome `resolved_verified` has all required verifications `verified`, and the verification sources satisfy their independence rules.
5. Every Finding references exactly one RuleEvaluation; every Enrichment references a model invocation trace.
6. Every state transition on Investigation, RemediationAction, VerificationRequirement and Outcome produces an AuditRecord with a human or named-process actor.
7. All entities, facts, events and records carry a `tenant_id`, and no cross-tenant relationship facts exist.

## 10. Open modelling questions

| ID | Question | Default |
|---|---|---|
| OQ-D1 | Should Finding severity be a tenant-configurable function of Control criticality and Asset criticality, or fixed per rule? | Fixed per rule in Phase 3; configurable mapping in Phase 5. |
| OQ-D2 | Do we model "Control effectiveness over time" as a derived time series from verification results, or leave it to the customer's GRC tool? | Derived time series stored as conclusions (cheap, valuable for J5); not surfaced as "control rating" to avoid duplicating the register. |
| OQ-D3 | Entity resolution: should unresolved source records be allowed to drive findings? | No; low-confidence resolution produces a `resolution_review` finding instead. |
| OQ-D4 | Granularity of valid time for HR events (date vs timestamp). | Timestamp, with date-only sources normalised to 00:00 in tenant timezone and flagged `time_precision = day`. |
