# CONTINUUM — Product Alignment

| Field | Value |
|---|---|
| Document | PRODUCT_ALIGNMENT.md |
| Date | 2026-12-02 |
| Status | Assurance Phase 1 deliverable. Recommendations are marked; nothing here changes an approved decision |
| Related | [REPOSITORY_AUDIT.md](REPOSITORY_AUDIT.md), [PRODUCT_VISION.md](PRODUCT_VISION.md), [MASTER_PRODUCT_SPEC.md](MASTER_PRODUCT_SPEC.md) |

## 1. Previous direction versus current direction

| | Previous (documents v0.4–v0.6, implemented Phases 2–5) | Current (this brief) |
|---|---|---|
| One-line definition | A persistent GRC **intelligence layer**: memory, change intelligence, investigation | An **independent assurance and persistent intelligence layer for AI-generated GRC control work** |
| Core question | "What changed, what does it affect, and was the fix real?" | "Is this AI-generated control assessment supported by accurate, complete, current, traceable evidence?" |
| First workflow | Leaver / mover: a terminated person with an enabled account | Independent assurance of an AI-generated privileged access review |
| Unit of work | A **finding** raised by a rule over entities | An **assessment under review** (imported, with claims and evidence), producing assurance findings |
| Role of AI | Bounded advisory enrichment of findings | AI output is also an **untrusted input** to be tested; AI still assists only with bounded interpretation |
| Pillars | Memory, change intelligence, investigation | Independent assurance (new), memory, change intelligence and investigation |

**Reading of the change.** The earlier pillars are retained intact; the new direction adds a pillar and changes what the first customer-visible object is. The leaver scenario is the closest implemented relative of the new workflow: the same facts (HR status, IdP accounts, entity resolution, freshness, independent verification) are used, but the new workflow starts from someone else's *conclusion* rather than from a change event. **Nothing in the repository conflicts with the new direction except the items marked C in §2.**

## 2. Capability alignment matrix

Classes: **Verified** (implemented and verified by an executed test, recorded in [REPOSITORY_AUDIT.md](REPOSITORY_AUDIT.md) §2) · **Partial** · **Documented only** · **Missing** · **Conflicting** · **Investigate**.

| # | Requirement | Class | What exists | What is missing or conflicting |
|---|---|---|---|---|
| 1 | Independent assurance (the capability as a whole) | **Missing** | Components to build on (rows below) | A bounded context that takes an AI assessment as input and returns a verdict; see [SYSTEM_ARCHITECTURE.md](SYSTEM_ARCHITECTURE.md) §14 |
| 2 | Import of AI-generated assessments | **Missing** | Connector envelope and event catalogue (`integration/`) can carry a new event type | No assessment, claim or reference model (audit F2) |
| 3 | Evidence ingestion | **Partial** | Evidence registration API (`POST /api/v1/memory/evidence`), source-system events, encrypted raw payloads for events | Closed after this review: assurance evidence content is retained since V029 and memory evidence content since V038 (FR-M-11). Registering a reference only is still possible and is labelled as such |
| 4 | Evidence provenance | **Partial** | Evidence has source system, reference, capture time, declared hash; facts have basis, source and evidence links; signatures bind a record to a key | The hash is declared, never verified against content; no chain-of-custody from import to test (audit F1) |
| 5 | Population validation | **Missing** | — | Population definition, completeness and duplicate checks (audit F3) |
| 6 | Reconciliation (identity ↔ HR) | **Partial** | Entity resolution between source records and entities; `R-ACCESS-001` (terminated holder with enabled account) and `R-ACCESS-002` (privileged account with no holder) | Set-level comparison of two populations with categorised discrepancies (audit F3) |
| 7 | Deterministic control testing | **Partial** / **Investigate** | Declarative rule engine, replay, result hashes | No test registry; whether the rule language can express population-level tests is not verified (audit F4, ADR-025) |
| 8 | AI-assisted interpretation | **Verified** for enrichment of findings; **Missing** for assessment inputs | Four cited advisory capabilities, provider abstraction, validation, budgets | No capability that reads an assessment's narrative; no live-model evidence (audit R2) |
| 9 | Persistent organisational memory | **Verified** | Bitemporal facts, supersession, provenance basis, point-in-time reads, erasure | — |
| 10 | Bitemporal facts | **Verified** | `valid_period` + `recorded_at`; as-of-valid and as-known-at reads | Phase 2 acceptance is conditional on load (P2-AC-05) |
| 11 | Evidence freshness | **Partial** | Per-input freshness policies on rule inputs (e.g. `enabled` PT24H, `employment_status` P7D) | Freshness of imported evidence and of the assessment's reference date (audit F5) |
| 12 | Change intelligence | **Verified** for facts and rules; **Partial** for assessments | Rule re-evaluation on fact change; stale-conclusion flags | Changes cannot yet invalidate a stored assessment because none is stored (audit F8) |
| 13 | Investigation management | **Verified** | Investigations, actions, approvals, outcomes, notifications, export | Not yet connected to assurance findings |
| 14 | Distinguish requested / claimed / independently verified | **Verified** | `ActionState`, claim basis ASSERTED, `IndependenceRule` | — |
| 15 | Human review (accept / reject / qualify) | **Partial** | Approvals (APPROVED/REJECTED), outcomes, AI feedback ratings | No disposition on an assurance finding or assessment (audit F10) |
| 16 | Replayable decision records | **Verified** (3 decision types) | Signed records; replay re-checks fingerprints and re-runs deterministic rules | Assurance review type; assessment-level reconstruction (audit F11) |
| 17 | Multi-tenancy | **Verified** | RLS, roles, startup verification, cross-tenant tests | — |
| 18 | Security and auditability | **Verified** with stated limits | Hash-chained audit, signatures, least privilege, MFA, SSRF and CSRF controls | Chain not anchored; no penetration test; reviews are self-reviews |

**Conflicting items:** audit F1 (architecture document describes an evidence object store the code does not have) and F15 (phase numbering). Neither is a conflict of product direction.

## 3. Product boundaries (confirmed against the existing "is not" list)

| Brief says CONTINUUM is NOT… | Consistent with existing documents? |
|---|---|
| A replacement GRC platform | Yes: [PRODUCT_VISION.md](PRODUCT_VISION.md) §5 (with the existing note that it may act as a lightweight register where none exists; a Post-build Milestone 1 decision, still open) |
| A generic AI chatbot / autonomous agent platform | Yes: ADR-008, ADR-022 |
| An automated compliance evidence collector | Yes: §5 ("automated evidence collection is an input"). New implication: the product *consumes* evidence references and exports; it does not collect |
| A compliance dashboard without independent assurance | New emphasis; no conflict |
| An auditor replacement | New explicit boundary; add to vision and to the wording rules below |
| A system that treats AI output as proof | Consistent with ADR-014 (claims are not observations) and ADR-022; extended: an AI *assessment* is a claim by an AI actor and is tested like any other claim |

**Wording rules (carried into every screen and document).** The product says an assessment is "independently supported", "not supported", "contradicted", "cannot be determined" or "supported with qualifications" — never "compliant", "passed" or "approved by CONTINUUM". An assurance result is a statement about **evidence and tests**, not about regulatory compliance, and a human reviewer remains accountable. This continues the ADR-019 vocabulary rule (linkage, not causation).

## 4. Confirmed requirements

Requirements from the brief that are consistent with implemented decisions and need no approval:

1. Modular monolith, PostgreSQL, no graph or vector store, no agent framework (ADR-001, 003, 004, 008).
2. Deterministic code establishes facts; AI is advisory and cited (ADR-022).
3. Tenant isolation by row-level security; least-privilege roles (ADR-012).
4. Every conclusion traceable to evidence; replayable decisions (V027).
5. Human accountability for important decisions (approvals, separation of duties).

## 5. Unresolved questions (recorded, not guessed)

| ID | Question | Why it matters | Proposed handling |
|---|---|---|---|
| Q1 | Where do imported evidence bytes live: PostgreSQL (encrypted column), an object store, or customer-held with hash-only references? | Audit R1; changes the deployment model and data-protection duties | ADR-026 proposal; **needs approval before Assurance Phase 2** |
| Q2 | Can the declarative rule language express population-level tests, or is a separate versioned test registry needed? | Determines whether Phase 2 extends ADR-015 or adds a module | ADR-025 proposal; spike in Phase 2 week 1 is the evidence, but the **direction needs approval** |
| Q3 | What is the minimum structured input for an AI-generated assessment (schema)? Is narrative-only input in scope? | Narrative needs AI extraction, which is not deterministic | Recommend structured import first (see [PHASE_1_WORKFLOW.md](PHASE_1_WORKFLOW.md) §2); narrative extraction deferred to Assurance Phase 3 |
| Q4 | Which real HR and identity export formats will the first design partner provide? | Real populations differ from synthetic ones (audit R6) | Needs customer input; Phase 2 uses a documented CSV/JSON export contract |
| Q5 | Should "assurance verdict" ever be exposed through the webhook / API to the source GRC platform? | Write-back is a boundary decision (the product does not replace GRC) | Read-only export first; write-back deferred |
| Q6 | Phase naming: how are "Assurance Phase 1–4" distinguished from legacy Phases 1–5 and the two post-build milestones? | Audit F15; reports and ADRs will be confused otherwise | Recommend prefix **AP** (AP-1…AP-4); legacy phases keep their names |
| Q7 | Is Phase 5 acceptance (CI, live-model evaluation, human rating) a prerequisite for AI-assisted assurance, or is AI assistance in assurance kept off until accepted? | Audit R2 | Recommend: assurance Phase 2 is **deterministic only**; AI assistance waits for acceptance |
| Q8 | Retention and erasure of imported evidence containing personal data (HR and identity records) | Imported populations are personal data; V010 erasure covers facts and evidence metadata, not content | Part of ADR-026 |
| Q9 | Which regulatory frameworks, if any, does the first release name? | Wording rules in §3 avoid compliance claims, but customers will map to frameworks | Out of scope for foundation; record as a product question |

## 6. Illustrative figures

The example figures in the brief (500 accounts, 12 terminated holders, 8 unmatched accounts, 21-day-old HR evidence) are **illustrative**. This repository contains no measurement of how often assessments of AI systems are wrong and no claim is made here about product performance.
