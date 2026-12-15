# CONTINUUM — Domain Model

| Field | Value |
|---|---|
| Document | DOMAIN_MODEL.md |
| Status | Specification v0.4.0: Phase 3 implemented; P3-AC-04 COMPLETE (9M dry-run, run R12-C); P3-AC-09 WAIVED (product-owner decision); Phase 3 ACCEPTED WITH DOCUMENTED PRODUCT-OWNER WAIVER OF P3-AC-09 (2026-11-14); Phase 2 conditionally accepted; D-7 and ADR-019 accepted and connector contract v1 frozen by product-owner decision (2026-11-13), tagged at the release |
| Version | 0.4.0 |
| Date | 2026-11-12 |
| Related | [PRODUCT_REQUIREMENTS.md](PRODUCT_REQUIREMENTS.md), [SYSTEM_ARCHITECTURE.md](SYSTEM_ARCHITECTURE.md), [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md) |

> **Freeze note (2026-12-13).** This is the specification, not a description of the frozen code. Some terms here are not implemented as written (for example the `two_person` independence rule, `scheduled` verification timing, and some finding and currency states). The differences are listed in [DOMAIN_MODEL_EXPLAINED.md](DOMAIN_MODEL_EXPLAINED.md) section 10; where the two disagree, the code and that section are authoritative.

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

---

## 11. Assurance domain (added in Assurance Phase 1, 2026-12-02; proposed, not implemented)

Sections 1–10 describe the implemented model and are unchanged. This section adds the concepts the independent-assurance direction needs. **None exists in code yet**; names are provisional until Assurance Phase 2 design. Existing terms ([§1](#1-glossary)) keep their meaning; in particular, an **Assessment** here is an *imported control assessment*, which is not the finding assessment state (`OPEN_ASSESSED` …) of ADR-019. To avoid the collision, the proposed aggregate is named **SubmittedAssessment**.

### 11.1 Terminology

| Term | Meaning |
|---|---|
| **SubmittedAssessment** | A control assessment produced outside CONTINUUM (typically by an AI system) and submitted for independent evaluation. Immutable once stored; a re-submission is a new **version** |
| **Claim** | A single checkable statement made by the SubmittedAssessment (for example "the population is 500 accounts", "every account was reviewed", "no terminated person holds access"). A claim is ASSERTED by the source; it is never a fact (ADR-014) |
| **EvidenceItem** | The existing `Evidence` entity, extended to retain content and verify its hash (ADR-026) and to link versions |
| **PopulationSnapshot** | A complete list of in-scope records (for example privileged accounts) from one source system as of a stated time, with record count and content hash. Registered as OBSERVED facts plus an evidence item |
| **ControlTest** | A versioned, deterministic, side-effect-free test definition: what it compares, with which keys and thresholds, under which freshness policy |
| **TestRun** | One execution of a set of ControlTests for one SubmittedAssessment version, pinned to a (valid time, known time) pair; has a result hash and is replayable |
| **TestResult** | The outcome of one ControlTest within a run, with the records it examined and its evidence links |
| **Discrepancy** | A specific, evidenced mismatch found by a test (for example a terminated person's account enabled), with a class from §11.3 |
| **EvidenceLimitation** | A stated reason the evidence cannot support a claim (stale, missing, unverifiable hash, unreadable, out of scope) |
| **AssuranceFinding** | A statement, linked to claims, results and evidence, that a claim is supported, contradicted, unsupported or indeterminate. Uses linkage language, never causation or compliance (ADR-019 rule) |
| **AssuranceVerdict** | The overall, derived state of a SubmittedAssessment version (§11.4). Derived deterministically from the findings; never set by AI |
| **ReviewDisposition** | A human reviewer's decision on a finding or verdict: accept, reject, or qualify, with reasons. A signed decision record |

### 11.2 Relationships

```mermaid
erDiagram
  SUBMITTED_ASSESSMENT ||--|{ ASSESSMENT_VERSION : "has versions"
  ASSESSMENT_VERSION ||--|{ CLAIM : "makes"
  ASSESSMENT_VERSION }o--o{ EVIDENCE_ITEM : "cites"
  POPULATION_SNAPSHOT ||--|| EVIDENCE_ITEM : "is held as"
  POPULATION_SNAPSHOT }o--|| SOURCE_SYSTEM : "comes from"
  ASSESSMENT_VERSION ||--o{ TEST_RUN : "evaluated by"
  TEST_RUN ||--|{ TEST_RESULT : "contains"
  CONTROL_TEST ||--o{ TEST_RESULT : "produces"
  TEST_RESULT ||--o{ DISCREPANCY : "finds"
  TEST_RESULT }o--o{ EVIDENCE_LIMITATION : "may state"
  TEST_RUN ||--o{ ASSURANCE_FINDING : "yields"
  ASSURANCE_FINDING }o--|{ CLAIM : "concerns"
  ASSURANCE_FINDING ||--o{ REVIEW_DISPOSITION : "reviewed by"
  ASSURANCE_FINDING }o--o| INVESTIGATION : "may open"
  ASSESSMENT_VERSION }o--|| CONTROL : "assesses"
```

An `ASSESSMENT_VERSION` also supersedes its predecessor (`version n+1` references `n`). `CONTROL`, `PERSON`, `IDENTITY_ACCOUNT`, `SOURCE_SYSTEM`, `INVESTIGATION` and `EVIDENCE` are the existing entities.

### 11.3 Discrepancy classes for the privileged access workflow

| Class | Meaning |
|---|---|
| `POPULATION_COUNT_MISMATCH` | The claimed count differs from the count in the cited evidence, or from the independent snapshot |
| `POPULATION_INCOMPLETE` | Accounts present in the independent source (privileged, enabled, as of the stated date) are missing from the assessed population |
| `POPULATION_UNEXPECTED_MEMBER` | The assessed population contains a record absent from the independent source |
| `DUPLICATE_RECORD` | The same account or person appears more than once |
| `TERMINATED_HOLDER_ENABLED` | A person whose employment had ended on or before the as-of date holds an enabled account |
| `UNMATCHED_ACCOUNT` | An account cannot be resolved to an expected person (no match, or a match awaiting review) |
| `ORPHAN_PRIVILEGED_ACCOUNT` | A privileged account has no holder |
| `EVIDENCE_STALE` | An input is older than the freshness policy allows relative to the as-of date |
| `EVIDENCE_UNVERIFIABLE` | A cited item cannot be retrieved or its content hash does not match |
| `CLAIM_NOT_TESTABLE` | A claim has no deterministic test (it is reported, not ignored) |
| `INTERNAL_INCONSISTENCY` | The assessment contradicts itself (for example, counts that do not add up) |

### 11.4 Lifecycles and invariants

**SubmittedAssessment version:** `RECEIVED → VALIDATED → EVIDENCE_PENDING → READY → TESTED → UNDER_REVIEW → REVIEWED`, with terminal side states `REJECTED_INPUT` (failed validation, with reasons), `STALE` (memory changed under a tested result and a re-run is pending), `SUPERSEDED` (a later version exists). Transitions are specified in [PHASE_1_WORKFLOW.md](PHASE_1_WORKFLOW.md) §4.

**Claim outcome (per claim):** `SUPPORTED`, `CONTRADICTED`, `UNSUPPORTED` (no sufficient evidence), `INDETERMINATE` (evidence stale or unverifiable), `NOT_TESTABLE`.

**AssuranceVerdict (derived):**

| Verdict | Rule (deterministic) |
|---|---|
| `INDEPENDENTLY_SUPPORTED` | Every claim is `SUPPORTED` and no evidence limitation or discrepancy is open |
| `NOT_SUPPORTED` | At least one claim is `CONTRADICTED` |
| `SUPPORTED_WITH_QUALIFICATIONS` | No claim is `CONTRADICTED`; some are `UNSUPPORTED`, `INDETERMINATE` or `NOT_TESTABLE`, or limitations are stated |
| `CANNOT_BE_DETERMINED` | Required evidence is missing, so the mandatory tests could not run |

**ReviewDisposition:** `ACCEPT` (the reviewer agrees with CONTINUUM's finding), `REJECT` (the reviewer disagrees, reasons required), `QUALIFY` (agrees in part; the stated qualification travels with the decision). A disposition never changes a deterministic result; it adds a human decision beside it.

**Proposed invariants** (each to be enforced in code or by the database and tested):

1. A SubmittedAssessment version, its claims and its evidence links are never edited; a change is a new version.
2. A Claim never produces an OBSERVED fact (extends invariant 2).
3. The verdict is a pure function of the findings of one TestRun; AI output cannot appear in its inputs.
4. A TestRun records its valid time, known time, test versions and input hashes, and rerunning with the same record gives the same result hash.
5. Every Discrepancy and every verdict cites evidence or states an EvidenceLimitation; nothing is concluded without a source.
6. Every ReviewDisposition has a human actor, a reason (mandatory for REJECT and QUALIFY) and a signed decision record; the reviewer cannot be the SYSTEM actor that submitted the assessment.
7. All new records carry `tenant_id`; no cross-tenant link exists.
8. Evidence whose stored content does not match its recorded hash is `EVIDENCE_UNVERIFIABLE` and is never used as a test input.

### 11.5 Open modelling questions

| ID | Question | Default |
|---|---|---|
| OQ-A1 | Is a Claim a row, or a fact with basis ASSERTED about the assessment entity? | Row in `assurance`, with an ASSERTED fact for memory visibility (to be confirmed in Assurance Phase 2 design) |
| OQ-A2 | How is "as-of" chosen when an assessment states a period instead of a date? | Use the period end as valid time and record the period; flag when the period exceeds the freshness policy |
| OQ-A3 | Does a privileged account's `privileged` attribute come only from the identity source, or may the assessment's own definition scope the population? | The independent source's definition decides; the assessment's definition is compared, and a difference is a discrepancy |
| OQ-A4 | Can one assessment cover several controls? | One control per assessment version in Assurance Phase 2 |

## AP-2 addendum: assurance aggregates (2026-12-03)

| Concept | Meaning | Mutability |
|---|---|---|
| Evidence item | A preserved file: logical reference, purpose, sensitivity, SHA-256 computed by CONTINUUM, integrity status (VERIFIED, TAMPERED, UNREADABLE, PURGED), retention and legal hold | Content immutable; status and hold recorded as events |
| Population snapshot | An HR or identity CSV imported as evidence plus canonical rows and ingestion issues, with an as-of time | Immutable |
| Assessment version | A submitted assessment, schema v1; a change creates version n+1; an identical resubmission returns the existing version | Immutable |
| Claim | A statement inside a version. Always **ASSERTED**; never an observed fact | Immutable |
| Assurance run | One execution of the pinned tests over one version and two snapshots; holds results, claim outcomes, findings, reconciliation entries, verdict and result hash | Immutable |
| Review | ACCEPT, REJECT or QUALIFY by a human, separate from the verdict; a later review supersedes | Append-only |
| Replay | A re-execution on the pinned inputs and test versions: EQUIVALENT, DIFFERENT or UNAVAILABLE | Append-only |
| Deletion record | Proof that content was purged (existence record: no content, no personal data) | Append-only |

Verdict decision table (first match wins): confirmed discrepancy or control failure -> UNSUPPORTED; any inconclusive test or indeterminate claim -> INCONCLUSIVE; any other finding -> QUALIFIED; otherwise SUPPORTED.

## AP-3 addendum: control families, change intelligence, live source (2026-12-07)

New concepts: `ControlFamily` (closed set PRIVILEGED_ACCESS_REVIEW, USER_ACCESS_RECERTIFICATION); snapshot kind REVIEW_DECISION and table `review_decision_record` (V032); `assurance_run.decision_snapshot_id`; run evidence status baselines and assurance-to-investigation links (V033); reassessment record holding tokens and ids only (V033); snapshot source configuration and fetch log (V034). Currency (CURRENT/STALE/INCONCLUSIVE/UNSUPPORTED), verdict and `reassessable` are three separate things; staleness is computed at read time and never stored.
