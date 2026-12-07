# CONTINUUM — Master Product Specification

| Field | Value |
|---|---|
| Document | MASTER_PRODUCT_SPEC.md |
| Status | Specification v0.4.0: Phase 3 implemented; P3-AC-04 COMPLETE (9M dry-run, run R12-C); P3-AC-09 WAIVED (product-owner decision); Phase 3 ACCEPTED WITH DOCUMENTED PRODUCT-OWNER WAIVER OF P3-AC-09 (2026-11-14); Phase 2 conditionally accepted; D-7 and ADR-019 accepted and connector contract v1 frozen by product-owner decision (2026-11-13), tagged at the release |
| Version | 0.4.0 |
| Date | 2026-11-12 |
| Authority | This document is the authoritative reference for all subsequent phases. Where another document conflicts with it, this document governs and the other must be corrected. |

---

## 0. How to use this specification

| Need | Read |
|---|---|
| Why the product exists, what it is and is not | [PRODUCT_VISION.md](PRODUCT_VISION.md) |
| What it must do, for whom, with what acceptance criteria | [PRODUCT_REQUIREMENTS.md](PRODUCT_REQUIREMENTS.md) |
| The language, entities, relationships, temporal model and state machines | [DOMAIN_MODEL.md](DOMAIN_MODEL.md) |
| How it is built: modules, pipeline, storage, deployment, risks | [SYSTEM_ARCHITECTURE.md](SYSTEM_ARCHITECTURE.md) |
| Security, privacy, tenancy, authorisation, AI controls | [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md) |
| What competitors do and what we may claim | [COMPETITIVE_POSITIONING.md](COMPETITIVE_POSITIONING.md) |
| Phases, scope, measurable exit criteria | [PHASE_ROADMAP.md](PHASE_ROADMAP.md) |
| Phase 2 Stage 1 audit, ADR matrix, implementation plan | [PHASE2_STAGE1_REVIEW.md](PHASE2_STAGE1_REVIEW.md) |
| What Phase 2 built, how to run it, decisions taken while building | [PHASE2_IMPLEMENTATION.md](PHASE2_IMPLEMENTATION.md) |
| The implemented schema, roles, RLS, facts, audit, erasure | [PHASE2_DATABASE_DESIGN.md](PHASE2_DATABASE_DESIGN.md) |
| Phase 2 security review, findings and limits | [PHASE2_SECURITY_REVIEW.md](PHASE2_SECURITY_REVIEW.md) |
| Phase 2 executed commands, results and benchmark | [PHASE2_TEST_REPORT.md](PHASE2_TEST_REPORT.md) |
| Phase 2 acceptance criteria with evidence | [PHASE2_ACCEPTANCE_REPORT.md](PHASE2_ACCEPTANCE_REPORT.md) |
| Phase 3 Stage 1 plan, requirements map, risks, decisions | [PHASE3_STAGE1_PLAN.md](PHASE3_STAGE1_PLAN.md) |
| What Phase 3 built, how to run it, decisions taken while building | [PHASE3_IMPLEMENTATION.md](PHASE3_IMPLEMENTATION.md) |
| The Phase 3 schema: events, resolution, rules, findings, webhooks | [PHASE3_DATABASE_DESIGN.md](PHASE3_DATABASE_DESIGN.md) |
| Phase 3 security review, findings and limits | [PHASE3_SECURITY_REVIEW.md](PHASE3_SECURITY_REVIEW.md) |
| Phase 3 executed commands, results and benchmark | [PHASE3_TEST_REPORT.md](PHASE3_TEST_REPORT.md) |
| Phase 3 acceptance criteria with evidence | [PHASE3_ACCEPTANCE_REPORT.md](PHASE3_ACCEPTANCE_REPORT.md) |
| How to write a rule; the usability session for P3-AC-09 | [RULE_AUTHORING_GUIDE.md](RULE_AUTHORING_GUIDE.md), [PHASE3_USABILITY_SESSION.md](PHASE3_USABILITY_SESSION.md) |
| Why each major technical choice was made | [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md) |

Identifier conventions used across documents: `FR-*`/`NFR-*` requirements, `PE-*` personas, `J*` journeys, `AC-*` signature-use-case acceptance criteria, `P{n}-AC-*` phase acceptance criteria, `SEC-*` security requirements, `ADR-*` decisions, `TR-*` technical risks, `OQ-*` open questions, `A-*` assumptions, `CR-*` competitive research items.

## 1. Product definition (summary)

CONTINUUM is a **vendor-neutral, persistent GRC intelligence layer**. It:

1. **Remembers** — maintains a bitemporal, provenance-per-fact model of the organisation's obligations, policies, controls, risks, incidents, evidence, assessments, assets, identities, people, vendors and their relationships, plus the conclusions drawn from them, with dependency tracking so that stale conclusions are flagged rather than silently trusted.
2. **Notices and understands** — ingests events from connected enterprise systems, resolves them to entities, evaluates deterministic rules, produces evidence-linked findings with explicit unknowns, and enriches them with bounded, cited AI consequence analysis.
3. **Follows through** — turns findings into owned investigations with actions, approvals and verification requirements; enforces the distinction between *action requested*, *action completed (claimed)* and *outcome independently verified*; records outcomes; reopens when the world contradicts the record; updates memory without erasing history.

It works **alongside** existing GRC, HR, identity, security and compliance systems and is explicitly not a replacement system of record, not an identity/SOAR/ITSM executor, not a compliance-automation evidence collector, not a chatbot, and not an AI evaluation or agent platform ([PRODUCT_REQUIREMENTS.md §1.2](PRODUCT_REQUIREMENTS.md#12-explicit-non-goals-w)).

The signature use case (employee termination → active account detected → investigation → remediation → independent verification → closure → memory update) is the acceptance test for Phases 2–5 and is specified in twelve testable criteria ([PRODUCT_REQUIREMENTS.md §7](PRODUCT_REQUIREMENTS.md#7-acceptance-criteria-for-the-signature-use-case-end-to-end)).

## 2. Target customer problem

The organisation already holds the facts in separate systems but lacks a layer that holds them together over time, correlates changes across them, and refuses to treat a claim of completion as evidence of outcome. Three failure modes: **memory loss** (P1), **change blindness** (P2) and **closure illusion** (P3), defined in [PRODUCT_VISION.md §2](PRODUCT_VISION.md#2-the-problem). These are stated as practitioner patterns and are assumptions A-01..A-03 below until validated.

## 3. Initial customer segment

### 3.1 Evaluation of candidate segments

| Criterion | Mid-sized regulated organisations (≈1,000–10,000 staff) | Large global enterprises | GRC consultancies / MSPs |
|---|---|---|---|
| Pain intensity for P1–P3 | High: multiple systems, thin GRC teams (2–15 people), regulator exposure, frequent audits. [ASSUME] | High but partly mitigated by incumbent platforms and larger teams. [ASSUME] | High across clients but indirect; the MSP feels tooling pain, the client feels risk. [ASSUME] |
| Incumbent entrenchment | Moderate: often a lightweight GRC tool or spreadsheets; HR and IdP are modern SaaS. | Strong: ServiceNow / MetricStream / OneTrust / Archer with multi-year contracts and platform teams. | Mixed; MSPs often use their own tooling plus clients' systems. |
| Sales cycle and access | 3–9 months; buyer is Head of Compliance / CISO; technical approval achievable with read-only integration. [ASSUME] | 9–24 months; procurement, security review, platform-team alignment; high integration burden. | Channel-like; can be fast for the MSP, but each client deployment is a separate security review. |
| Integration surface needed for value | Small: one HRIS, one IdP, optionally one GRC tool. | Large: many HR instances, multiple directories, federated GRC. | Multi-tenant from day one; heterogeneous per client. |
| Fit with architecture now | Good: pooled tenancy, two connectors, synthetic-validated contract. | Needs dedicated tier, many connectors, enterprise SSO/SCIM, residency; Post-build Milestone 1 or later. | Needs multi-tenant operator UX (PE-09); architecture supports it, UX deferred. |
| Competitive pressure | Vanta/Drata-class tools are present for compliance automation; they do not position as cross-system investigation memory. [ASSUME] | Incumbents are building AI inside their platforms; vendor-neutral pitch is harder when the estate is single-vendor. | Few direct competitors as an MSP operating layer; but the MSP's clients' incumbents still matter. |
| Risk | Willingness to pay for an additional layer must be proven. | Long cycle starves a small company; risk of being out-built by incumbents. | Dependence on MSP channel economics and on MSPs' willingness to standardise. |

### 3.2 Recommendation

**Beachhead: mid-sized regulated organisations** (financial services, insurance, healthcare, energy/utilities, regulated SaaS) with a modern HRIS, a modern IdP, a small accountable GRC team, and recurring external audit obligations.

Reasons:
1. The signature use case delivers value with two connectors, which is achievable in Post-build Milestone 1.
2. The buyer is reachable and accountable for exactly the outcome CONTINUUM verifies.
3. Entrenchment is moderate, so a vendor-neutral *layer* is a credible purchase rather than a platform replacement fight.
4. The pooled-tenancy, read-only-connector architecture fits their security review posture.
5. Learning from this segment generalises: large enterprises are the same problem with more connectors and a dedicated tier; MSPs are the same product with a multi-client console.

**Preserved long-term vision.** Large enterprises via incumbent-platform integration (import registers, push findings/outcomes) and dedicated tenancy; MSPs via multi-tenant operator experience. Both are architecturally provided for now (ADR-012, PE-09, vendor-neutral connector contract) and are not on the Phase 2–7 critical path.

**Requires approval:** OQ-V1.

## 4. Personas and journeys (pointer)

Nine personas (PE-01..PE-09) and eight journeys (J1..J8) are defined in [PRODUCT_REQUIREMENTS.md §2–3](PRODUCT_REQUIREMENTS.md#2-personas). The primary daily user is the GRC/Compliance Manager (PE-01) and the Analyst (PE-02); the primary economic buyer is PE-01 or the CISO/Head of Risk (PE-06).

## 5. Domain model (pointer and key commitments)

[DOMAIN_MODEL.md](DOMAIN_MODEL.md) defines the glossary, 30+ entity types, 14 relationship types, the fact structure, and three state machines. The commitments that must not drift:

- **Facts are bitemporal and append-only** with per-fact provenance and a `basis` of `observed | asserted | derived | inferred`.
- **Supersession precedence** `observed > derived > asserted > inferred`; a claim never supersedes an observation; AI inference never supersedes anything but prior inference.
- **Conclusions track dependencies** and are flagged stale on input change.
- **Investigation closure as `resolved_verified` requires all required verifications `verified`** under enforced independence rules.
- **AI never performs a state transition.**

## 6. Architecture (summary of major decisions)

| Decision | Choice | ADR |
|---|---|---|
| Style | Modular monolith, five modules (Integration, Memory, Change Intelligence, Investigation, Platform), event-driven via transactional outbox, API-first | 001, 005, 016 |
| Memory store | Relational database, append-only bitemporal fact tables, RLS by tenant; no graph DB, no vector DB initially, with stated triggers to revisit | 002, 003, 004 |
| Rules vs AI | Declarative, non-Turing-complete rule engine produces findings and severity; AI enrichment is a fixed, cited, side-effect-free pipeline behind a provider abstraction; no agent framework | 007, 008, 015 |
| Verification | Claims ≠ observations; independence rules enforced from identities; read-back preferred over attestation | 014 |
| Audit | Append-only, hash-chained per tenant, anchors exported to customer-visible storage | 006 |
| Tenancy | Pooled with RLS by default; dedicated tier available; per-tenant keys | 012 |
| Integration | Canonical connector contract (events, read-back, write-back off by default, health, versioned mapping); CloudEvents envelope; synthetic connectors as reference implementations | 009 |
| Authorisation | Policy-as-data at a single decision point; RBAC with scopes and separation-of-duty conditions | 011 (proposed) |
| Language / stack | **Approved:** Java 21 + Spring Boot backend, PostgreSQL, Next.js + TypeScript frontend (UI phase), REST with OpenAPI, Java outbox workers, explicit SQL for bitemporal queries, no Python AI service or microservices in Phase 2 | 010 (accepted) |
| Cloud | Provider deferred to Post-build Milestone 1 with commodity-services constraint | 013 (deferred) |

Technical risks TR-01..TR-12 and their mitigations are in [SYSTEM_ARCHITECTURE.md §12](SYSTEM_ARCHITECTURE.md#12-technical-risks-and-trade-offs).

## 7. Security, privacy and trust (summary)

Nine threat classes and ~60 requirements (SEC-01..SEC-83) in [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md). The non-negotiables: tenant context on every operation; read-only connectors by default; separation of duties enforced from identity; AI as an untrusted-boundary consumer of structured, minimised context with no write authority beyond enrichment; tamper-evident audit visible to the customer; data-subject erasure by tombstoning.

## 8. Competitive position (summary)

[COMPETITIVE_POSITIONING.md](COMPETITIVE_POSITIONING.md) documents MetricStream, ServiceNow, Vanta, RegScale and OneTrust with a strict evidence labelling scheme. Key facts that constrain our claims:

- Vanta documents automatic verification of deprovisioning for integrated systems (open beta, Feb 2026). We must not claim outcome verification is unique to us.
- ServiceNow CAM documents indicator-driven automatic findings and agentic workflows with provider choice.
- OneTrust announced CORIE, a shared "intelligence layer" (Sept 2026); scope relative to cross-vendor estates is unverified.
- RegScale markets Rego-based policy evaluation and low-human-intervention remediation.

Differentiation **hypothesis**: the combination of bitemporal memory with conclusion staleness, cross-system consequence analysis over a vendor-neutral estate, and a general independence-enforced verification model, delivered as a layer alongside incumbents. Validation path: CR-1..CR-3 (primary-source research) and A-01..A-10 (customer validation).

## 9. Assumptions requiring customer validation

| ID | Assumption | How to validate | Phase / milestone |
|---|---|---|---|
| A-01 | Mid-sized regulated organisations experience "closure illusion" (tasks closed, risk unresolved) often enough to pay to prevent it. | 10–15 structured interviews with PE-01/PE-06; ask for recent examples; count. | 2–3 |
| A-02 | Point-in-time reconstruction ("what did we know on date X") is a recurring, costly need (audits, incidents, regulator queries). | Interviews; ask how they answer it today and how long it takes. | 2–3 |
| A-03 | Cross-system correlation of changes is done manually or not at all in the segment. | Interviews; map their current HR→IdP→GRC flow. | 2–3 |
| A-04 | Buyers will accept a vendor-neutral *layer* in addition to their existing tools rather than demanding consolidation. | Interviews; probe budget and tool-sprawl objections. | 3–4 |
| A-05 | Read-only connectors to HRIS and IdP are approvable by the segment's security teams within a pilot timeframe. | Design-partner security reviews. | PB-1 |
| A-06 | Action owners (IAM admins) will tolerate the "claimed, pending verification" state without rejecting the tool. | Pilot observation; interview PE-03. | PB-2 |
| A-07 | Auditors will accept CONTINUUM's investigation and verification record as control evidence. | Auditor review of export (POST2-AC-03). | PB-2 |
| A-08 | The pilot rule set (five patterns) covers enough of the segment's recurring concerns to demonstrate value beyond offboarding. | Interviews to rank candidate rule patterns; pilot usage. | 3, PB-2 |
| A-09 | AI enrichment adds decision value beyond deterministic findings (not just narrative polish). | A/B exposure in pilot; analyst ratings; time-to-triage. | PB-2 |
| A-10 | Customers prefer human-in-the-loop verification over autonomous remediation for this class of finding. | Interviews; compare reactions to RegScale-style autonomy framing. | 3–4 |

No customer interviews, market validation or enterprise integrations have been conducted. None are claimed anywhere in these documents.

## 10. Decisions requiring approval before Phase 2

### 10.1 Approved decisions

| ID | Decision | Approved outcome | Where |
|---|---|---|---|
| D-2 | Implementation language and runtime | **Approved:** Java 21 + Spring Boot, PostgreSQL, REST with OpenAPI, modular monolith, Java workers with transactional outbox; Next.js + TypeScript frontend introduced in the UI phase. Bitemporal SQL stays explicit (no ORM). No Python AI service, no microservices in Phase 2. | ADR-010 (Accepted) |
| R-1 | Roadmap structure | **Approved:** five major product phases (Phase 1 Product Foundation; Phase 2 Persistent Memory Core and Platform; Phase 3 Continuous Change Intelligence; Phase 4 Persistent Investigation and Independent Verification; Phase 5 AI Enrichment and Complete Product Demonstration) plus two post-build milestones (Post-build Milestone 1 Pilot Readiness and Hardening; Post-build Milestone 2 Design-Partner Pilot and Market Validation). The post-build milestones follow the five phases and are not prerequisites for the synthetic product demonstration. | [PHASE_ROADMAP.md](PHASE_ROADMAP.md) |
| D-1 | Beachhead segment | **Approved:** mid-sized regulated organisations. | §3 |
| D-3 | Authorisation approach | **Approved:** policy-as-data evaluated through a central Java-compatible authorisation boundary; decisions explicit, deterministic, testable and auditable; no heavyweight policy engine without a demonstrated need. ADR-011 text still names engine candidates and needs revision to match (see [PHASE2_STAGE1_REVIEW.md](PHASE2_STAGE1_REVIEW.md) F-4). | ADR-011 |
| D-4 | GRC register | **Approved:** no replacement GRC system of record in the initial product; CONTINUUM operates alongside existing GRC platforms. | OQ-V2, NG-01 |
| D-5 | Write-back | **Approved:** read-only integrations initially; no autonomous remediation; human operators execute changes in their existing systems. | OQ-V3, FR-X-04 |
| D-6 | Pilot UI | **Approved:** minimal operator console introduced in Phase 4; no large dashboard in Phase 2. | OQ-R1 |

#### Approved in the Phase 2 execution directive (recorded in the ADRs)

| ID | Decision | Approved outcome | Where |
|---|---|---|---|
| P2-1 | Fact immutability | Fact rows immutable; supersession is an insert-only record preserving the overlap interval and provenance; application roles cannot UPDATE or DELETE facts. | ADR-002 |
| P2-2 | Fact precedence | `observed > derived > asserted > inferred`. A fact supersedes only when its rank is higher, or equal from the same source relationship. Equal rank from a different source, and lower rank, never supersede: both facts are preserved and conflicts are exposed. | ADR-014 |
| P2-3 | Personal-data erasure | Narrowly scoped, authorised, audited database function; no general UPDATE or DELETE for application roles; backup, WAL archive, replica, log, external-system, platform-actor-record and dead-tuple limits documented; universal or regulatory-complete erasure is not claimed. | ADR-014, database design §9 |
| P2-4 | Authorisation | Policy-as-data through a central Java authorisation boundary; no heavyweight engine without a demonstrated need; engine choice deferred. | ADR-011 |
| P2-5 | Audit integrity | Append-only, hash-chained; a hash chain is not claimed to detect every modification, full rewrite or tail truncation; external anchoring is a later milestone. | ADR-006 |
| P2-6 | Observed facts | Only explicitly authorised source-system actors write OBSERVED facts; human assertions never become observed; actor, source and authorisation retained on every fact. | ADR-014 |
| P2-7 | Defaults | One audit record per command; evidence metadata only (no blob store); tenant from a validated token claim; Maven and a documented base package (`com.continuum`). | Implementation notes |

#### Approved in the Phase 3 execution authorisation (recorded in the ADRs)

| ID | Decision | Approved outcome | Where |
|---|---|---|---|
| P3-1 | ADR-009, the CloudEvents-compatible envelope | Approved. D-7 for the other ADRs was accepted on 2026-11-13 | ADR-009 |
| P3-2 | ADR-015, the declarative rule language | Approved | ADR-015 |
| P3-3 | Connector authentication | OAuth2 client-credentials tokens for connector API calls (signature, issuer, audience, expiry, connector scopes, tenant binding, rotation, TLS). A bearer token alone does not satisfy SEC-23 for inbound webhooks: those use HMAC (or mutual TLS) with replay protection and rate limiting, and unauthenticated events are refused before persistence | ADR-018 |
| P3-4 | Raw payload encryption | Application-level AES-256-GCM; keys from a secrets manager or KMS, never hardcoded; key reference and version stored; unique nonces; additional data binding tenant, source and event; rotation and access controls documented; rule evaluation never reads raw payloads; `integration_admin` added, `auditor_readonly` preserved | ADR-017 |
| P3-5 | Dry-run volume | P3-AC-04 means 90 days at 100,000 events a day per tenant (9 million events). If the machine cannot do it, the exact tested volume is reported and the criterion is not silently weakened. **Met in run R12-C (test report 6.12): 9,000,000 events, 360 slices, every assertion** | PHASE3_TEST_REPORT |
| P3-6 | Rule authoring usability | P3-AC-09 stays NOT VERIFIED until a real non-engineer completes it unaided in under an hour. **Waived by the product owner on 2026-11-14 (WAIVED — PRODUCT OWNER DECISION; not verified, no independent success claimed)** | PHASE3_USABILITY_SESSION |
| P3-7 | Outbound finding webhooks | Included: HMAC signing, destination allowlists, SSRF protection, timestamp and replay protection, retry with backoff, delivery status, idempotency, audit, secret-provider credentials | ADR-018 |
| P3-8 | Platform | `fact.recorded` published transactionally beside `fact.superseded`; an audited, versioned policy rollout for existing tenants | ADR-005, ADR-011 |
| P3-9 | NFR-06 | The 100,000 events a day is an **ingestion rate**; facts per event are measured, never assumed. The five-year history requirement is a pilot-readiness item and is not satisfied by the Phase 3 ingestion benchmark | PHASE3_TEST_REPORT |

### 10.2 Outstanding decisions (not approved; remain open)

**Future decision, not yet raised for approval: transaction-time semantics.** Phase 2 records `recorded_at` from the application clock, not the commit instant. If stronger semantics are ever required, the product owner must choose a mechanism; see [PHASE2_DATABASE_DESIGN.md section 5.3](PHASE2_DATABASE_DESIGN.md#53-temporal-queries). No change is made now.

| ID | Decision | Recommendation | Where |
|---|---|---|---|
| D-7 | Acceptance of all "Accepted" ADRs other than ADR-010 (001–009, 012, 014–016) | Decision matrix and recommendations are in [PHASE2_STAGE1_REVIEW.md §3](PHASE2_STAGE1_REVIEW.md#3-d-7-adr-decision-matrix): accept 001, 003, 004, 005, 007, 008, 009, 012, 015, 016; accept with revision or clarification 002, 006, 014. **Accepted by the product owner on 2026-11-13** (ADR-007 and ADR-008 as direction only, implementation deferred to Phase 5). | ADR log |

**D-7 was accepted by the product owner on 2026-11-13** (the set; ADR-007 and ADR-008 as direction only, implemented in Phase 5). Until then it remained formally open, and the following describes that earlier state. The Phase 2 directive approved the specific revisions above and the technology direction, which cover ADR-001, 002, 003, 004, 005, 006, 010, 011, 012, 014 and 016 as implemented. It did not approve D-7 as a set. ADR-007, ADR-008, ADR-009 and ADR-015 were **not implemented** in Phase 2 and remain only recommended. See the ADR log for what each record says was built.

Phase 2 Stage 1 raised spec conflicts and blockers (B1 to B5); the product owner's directive resolved B1 to B5 as recorded above, and B1 (a real PostgreSQL) was confirmed working before any code was written.

## 11. Contradictions and tensions identified

| # | Tension | Resolution adopted |
|---|---|---|
| C-1 | "Vendor-neutral layer, not a system of record" (NG-01) vs. customers in the beachhead who have no GRC tool and would want CONTINUUM to hold their control library. | Hold imported/entered GRC objects as memory (needed anyway) but do not build register-management workflows (policy approval cycles, risk scoring methodologies) before Post-build Milestone 1. Flagged as D-4. |
| C-2 | "Human-in-the-loop verification" vs. market direction toward autonomous remediation (RegScale framing, Vanta auto-deprovisioning). | Keep posture; treat as positioning choice validated by A-10. Write-back behind approval policy remains possible later (D-5). |
| C-3 | "Explainable AI with citations" vs. usefulness of hypotheses that cannot be cited. | Allow uncited statements only when explicitly labelled hypothesis; never allow them to affect severity or state. |
| C-4 | "Do not lock in a stack" vs. need to start Phase 2 coding. | Relational DB and commodity services are decided with rationale; the language is decided (D-2, Java 21 + Spring Boot, ADR-010); cloud is deferred with a trigger. |
| C-5 | Signature use case overlaps with Vanta's documented offboarding verification. | Keep the use case (it exercises all pillars and is implementable with synthetic data) but position the general model, not the use case, as the product; documented in COMPETITIVE_POSITIONING §2.3 and §5. |
| C-6 | Bitemporal rigour vs. implementation complexity for a small team. | Encapsulate in the Memory module; property-based tests; accept the cost because it is the product's identity (Pillar 1). |

## 12. Phase 1 responsibility checklist

| # | Responsibility | Status | Evidence |
|---|---|---|---|
| 1 | Define the target customer problem and initial customer segment | Done | PRODUCT_VISION §2, §6; this document §2–3 |
| 2 | Establish the product boundary and explicit non-goals | Done | PRODUCT_VISION §5; PRODUCT_REQUIREMENTS §1 |
| 3 | Define the main user personas and their responsibilities | Done | PRODUCT_REQUIREMENTS §2 |
| 4 | Describe the primary user journeys | Done | PRODUCT_REQUIREMENTS §3 |
| 5 | Create the domain glossary and conceptual domain model | Done | DOMAIN_MODEL §1–2 |
| 6 | Define the core entities and their relationships | Done | DOMAIN_MODEL §3–4 |
| 7 | Establish requirements for temporal memory, provenance and auditability | Done | PRODUCT_REQUIREMENTS §4.1, §6; DOMAIN_MODEL §5 |
| 8 | Define the event-to-investigation lifecycle | Done | DOMAIN_MODEL §6–8; SYSTEM_ARCHITECTURE §5, §7 |
| 9 | Document security, privacy, tenancy and access-control requirements | Done | SECURITY_AND_TRUST |
| 10 | Propose a modular, vendor-neutral architecture | Done | SYSTEM_ARCHITECTURE |
| 11 | Identify major technical risks and architectural trade-offs | Done | SYSTEM_ARCHITECTURE §12; ARCHITECTURE_DECISIONS |
| 12 | Define measurable acceptance criteria for each future phase | Done | PHASE_ROADMAP (P2–P7 AC tables); PRODUCT_REQUIREMENTS §7 |
| 13 | Identify assumptions requiring customer validation | Done | This document §9; COMPETITIVE_POSITIONING §4, §8 |

Strict-instruction compliance: no application features implemented; no placeholder code generated (one illustrative rule definition and one conceptual table shape appear as specification examples only); stack decisions explained or deferred; vision unchanged; no duplication of an existing GRC platform; no unsupported competitive claims (labelled scheme used); no invented interviews, validation or integrations; unresolved decisions marked (D-1..D-7, OQ-*, ADR Proposed/Deferred); three pillars intact.

## 13. Change control for this specification

- Any change to the three pillars, the non-goals, the beachhead segment, or the claims/observations model requires a new version of this document and explicit user approval.
- ADRs are added, never edited in substance; a superseding ADR references the one it replaces.
- Phase exit reports are appended as links in §14.

## 14. Phase exit reports

| Phase | Report | Approved on |
|---|---|---|
| 1 | This document, §10–12, with decision update 1 (§15) | pending |
| 2 | [PHASE2_ACCEPTANCE_REPORT.md](PHASE2_ACCEPTANCE_REPORT.md) | pending: awaiting product-owner acceptance |

## 15. Change log

| Version | Date | Change |
|---|---|---|
| 0.1.0 | 2026-11-12 | Initial Phase 1 specification. |
| 0.2.0 | 2026-11-12 | Decision update 1: (a) ADR-010 finalised as Accepted with Java 21 + Spring Boot, replacing the TypeScript/Node.js recommendation (D-2 approved); (b) roadmap reconciled to five major phases plus two post-build milestones (R-1 approved); former Phase 6 and Phase 7 reclassified as Post-build Milestone 1 and Post-build Milestone 2 with acceptance criteria renamed from P6-AC-* to POST1-AC-* and P7-AC-* to POST2-AC-*, content unchanged; (c) version and status headers updated across all nine documents. No change to pillars, non-goals, domain model, security requirements or acceptance criteria. D-1, D-3, D-4, D-5, D-6 and D-7 remain open. |
| 0.2.1 | 2026-11-12 | Phase 2 kickoff: D-1, D-3, D-4, D-5, D-6 recorded as approved. D-7 remains open with a decision matrix in PHASE2_STAGE1_REVIEW.md. No ADR text changed yet; revisions to ADR-002, ADR-006, ADR-011 and ADR-014 are proposed and await approval. |
| 0.3.0 | 2026-11-12 | Phase 2 implemented. Decisions P2-1 to P2-7 recorded; ADR-002, 006, 011 and 014 revised and ADR implementation records added; domain model and system architecture updated to the insert-only supersession model; NFR-01 wording corrected; Phase 2 documents added (implementation, database design, security review, test report, acceptance report). D-7 remains open. No change to the pillars, non-goals or product positioning. After the product owner's final audit (2026-11-12) the Phase 2 reports were corrected without a version change: P2-AC-05 clarified, recorded-time semantics, JWT audience guard and tests, uniform erasure limits, and the version headers of the nine specification documents aligned to 0.3.0. |
| 0.4.0 | 2026-11-12 | Phase 3 implemented. Decisions P3-1 to P3-9 recorded; ADR-009 and ADR-015 approved by the product owner and implemented; ADR-017, ADR-018 and ADR-019 added; implementation records added to ADR-001, 005, 009, 011, 015 and 016; system architecture section 6.4 added; Phase 3 documents added (implementation, database design, security review, test report, acceptance report, rule authoring guide, usability session procedure). P3-AC-04 was PARTIAL at that first closure (now COMPLETE, see the completion pass below) and P3-AC-09 is NOT VERIFIED, so Phase 3 is not declared complete. D-7 remains open. No change to the pillars, non-goals or product positioning. | Completion pass: migrations V019 to V021 (predicate index, raw-payload isolation by a database role, policy rollout in the audit chain); P3-AC-04 completed at 9M events (run R12-C); P3-AC-08 database-enforced; connector contract v1 proposed for freeze; decision register added. P3-AC-09 NOT VERIFIED and approvals outstanding, so Phase 3 is not accepted. Product-owner decisions of 2026-11-13: D-7 and ADR-019 accepted; CC-1 freeze connector contract v1; CC-2 causationid deferred. Phase 3 accepted on 2026-11-14 with a documented product-owner waiver of P3-AC-09 (no independent usability session); release tag `phase3-complete`.

### Assurance engine addendum (AP-2, 2026-12-03)

The product now contains an independent assurance engine for **privileged access review**. Specification summary (detail: [AP_2_IMPLEMENTATION_REPORT.md](AP_2_IMPLEMENTATION_REPORT.md)):

- **Inputs:** a structured assessment (schema version 1; claims, reviewed accounts, evidence references), evidence files (text, size-capped, sealed), and synthetic HR and identity CSV populations.
- **Outputs:** a run with per-test results, per-claim outcomes (SUPPORTED, CONTRADICTED, INDETERMINATE, NOT_TESTABLE), findings with an explanation and the data that shows it, and one verdict: SUPPORTED, QUALIFIED, UNSUPPORTED or INCONCLUSIVE. There are no scores. SUPPORTED is never produced with missing, corrupt or stale evidence.
- **Human review:** ACCEPT, REJECT or QUALIFY, separate from the verdict; the submitter cannot review.
- **Replay:** pinned to the test versions used; reports EQUIVALENT, DIFFERENT or UNAVAILABLE (a purged item or missing test version is detected, not ignored).
- **Out of scope:** other control families, live connectors, AI assistance, staleness-triggered re-runs. (Pseudonymisation of derived results and personal-data erasure are in scope and implemented: V030, `docs/AP_2_SECURITY_REVIEW.md` §2.)

## AP-3 addendum: control families, change intelligence, live source (2026-12-07)

**Second control family.** Besides privileged access review, CONTINUUM tests **user access recertification** (AR-01..AR-07) from HR, identity and reviewer-decision snapshots, with the same verdicts, review, signing, replay and erasure.
**Investigation of findings.** A person opens a persistent investigation from a finding; findings link append-only; an explainability view assembles why it was opened, what changed and the human decisions. **Change intelligence.** A run is reported stale (newer snapshot, changed evidence, newer test version, org change) at read time; a person may start a reassessment, which creates a new run and records differences and never alters history or a signed decision. **Live source.** A read-only Microsoft Entra ID source delivers a complete population through the existing import path; a partial sync never becomes evidence (manual sync only). **AI** stays bounded: it cannot reach assurance results or verdicts. A dedicated advisory capability, ASSURANCE_EXPLANATION, explains a finished run in plain language: verified facts (each citing an item of the run), AI interpretation (labelled not verified) and suggestions for a person. It never alters the run, a test, evidence or a signed decision, and the deterministic explanation works without it. The public demo sandbox and its guided tour now include the recertification run, an investigation, the explanation, a controlled organisational change, staleness and reassessment (synthetic data). The real Entra directory check is PENDING EXTERNAL ACCESS (`AP_3_ENTRA_VALIDATION.md`).
