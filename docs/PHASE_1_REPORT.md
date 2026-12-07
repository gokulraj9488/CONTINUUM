# CONTINUUM — Assurance Phase 1 (AP-1) Report

| Field | Value |
|---|---|
| Document | PHASE_1_REPORT.md |
| Date | 2026-12-02 |
| Repository | `main` = `origin/main` = `9da365d`; documentation work on local branch `phase-1-foundation` (uncommitted, not pushed) |
| Scope | Foundation and architectural alignment. **Documents only**; application code, migrations, configuration and dependencies unchanged |

## 1. Executive summary

The repository is a substantial, working implementation of the **earlier** CONTINUUM direction (memory, change intelligence, investigation, AI enrichment, signatures, identity, CI/CD), not a blank template. Most of it is reusable for the new direction. What the new direction needs and the repository lacks is the **assurance layer itself**: a way to receive an AI-generated assessment, retain and verify the evidence it relied on, compare populations independently, run versioned deterministic tests, derive a verdict, and record a human accept / reject / qualify decision.

The most important finding is that **evidence content is not preserved**: evidence is reference-only by a database constraint, while the architecture document describes an encrypted object store that was never built. Independent assurance cannot proceed without a decision on that.

Eight documents were created or updated. Six architecture decisions are recorded (five new proposals, one retrospective record). **No proposal is approved**, so AP-2 is **NOT READY** to start until the decisions in §6 are made.

## 2. Actual repository status (verified)

See [REPOSITORY_AUDIT.md](REPOSITORY_AUDIT.md) for evidence. In brief:

| Area | Status |
|---|---|
| Implemented and (per earlier recorded runs) tested | Tenant isolation, bitemporal memory, rules and findings, investigation with independent verification, AI enrichment safety controls, signatures and decision records, identity and roles |
| Partial | Evidence (reference-only), freshness (per rule input), reconciliation (entity resolution and two rules), human review (approvals and outcomes only) |
| Missing | Assessment import, population model and validation, control-test registry, assurance findings and verdict, accept / reject / qualify disposition |
| Not accepted or not observed | Legacy Phase 5 (CI never read; live-model evaluation and human rating never run; no live model ever called); GitHub Actions runs of this code; any deployment through the automated path; any real user session |
| Documentation drift | Identity, trust and AI-credential work absent from the core architecture, domain, ADR, security and roadmap documents; evidence-store description contradicts code; legacy phase numbering collides with the new programme |

## 3. Decisions made

Phase 1 **made no binding decision**. It proposes the following, each with alternatives and consequences in [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md):

| ADR | Proposal | Needs approval |
|---|---|---|
| 025 | New `assurance` bounded context inside the monolith with a versioned control-test registry (rule engine unchanged for entity-centric checks) | Yes |
| 026 | Retain imported evidence content: encrypted in PostgreSQL behind a dedicated role, with an interface that allows an object store later | **Yes, first** |
| 027 | Submitted assessments are immutable versions; claims are ASSERTED, never facts | Yes |
| 028 | Human review disposition (accept, reject, qualify) as signed decision records | Yes |
| 029 | Programme phases named AP-1 to AP-4 | Yes |
| 030 | Retrospective record of the 2026-11-18 product-evolution decisions | Record only (already implemented) |

**Stack.** Recommendation: **keep** Java 21 / Spring Boot / PostgreSQL / Next.js. Reasons from evidence: the platform controls the new workflow needs (row-level security, append-only bitemporal storage, outbox, signatures) already exist and are tested on this stack; the workflow is relational set comparison, which PostgreSQL does well; changing the stack would discard that work and add risk without a demonstrated requirement. No graph database, vector store, broker, agent framework or new service is proposed.

## 4. Changes made

| File | Change |
|---|---|
| `docs/REPOSITORY_AUDIT.md` | **New** |
| `docs/PRODUCT_ALIGNMENT.md` | **New** |
| `docs/PHASE_1_WORKFLOW.md` | **New** |
| `docs/IMPLEMENTATION_ROADMAP.md` | **New** |
| `docs/PHASE_1_REPORT.md` | **New** (this file) |
| `docs/SYSTEM_ARCHITECTURE.md` | **Appended** section 14 (current versus proposed architecture, data flow, security boundaries, integration, migration requirements) and a correction note beside §4.5. No text removed |
| `docs/DOMAIN_MODEL.md` | **Appended** section 11 (assurance domain: terms, relationships, discrepancy classes, lifecycles, invariants, open questions). No text removed |
| `docs/ARCHITECTURE_DECISIONS.md` | **Appended** ADR-025 to ADR-030 and six rows in the decision summary. No ADR altered |

Preserved untouched: all other documents, including `PRODUCT_VISION.md`, `MASTER_PRODUCT_SPEC.md`, `PHASE_ROADMAP.md` and the legacy phase reports. `git diff --numstat` shows 272 insertions and 0 deletions to tracked files; no file outside `docs/` changed.

**Deliberately not changed:** `PRODUCT_VISION.md` (an "auditor replacement" boundary and the assurance pillar should be added once the direction is approved; recorded in PRODUCT_ALIGNMENT §3) and `PHASE_ROADMAP.md` (cross-reference to the new roadmap to be added with approval).

## 5. Tests and validation performed

| Check | Result |
|---|---|
| `git status -sb`, `git fetch`, `git ls-remote` on `main` | `main` = `origin/main` = `9da365d` |
| Repository inspection by reading and `grep` over `src/`, `console/`, `ops/`, `.github/`, `docs/` | Findings in the audit |
| Referenced paths and markdown links in the seven edited or new documents | 95 references checked; the only unresolved were this report (then unwritten) and two workflow files that exist under `.github/workflows/` |
| `git diff --check` and code-fence balance | Clean |
| Contradiction check between workflow, domain model and architecture (state names, verdict names, discrepancy classes, ADR numbers) | Consistent after review; manual, not automated |
| `git diff` outside `docs/` | None |
| **Not run:** the build, any unit, integration or browser test, any scan | Phase 1 changes no code, so no suite was run. All test statements in the documents are **recorded** results of the 2026-11-18 engagement, labelled as such |

## 6. Unresolved decisions requiring your approval

1. **ADR-026 (evidence content storage), first.** Option A (PostgreSQL, encrypted, dedicated role), B (object store) or C (hash-only). Recommendation A.
2. **ADR-025:** registry for population-level tests, or extend the rule language. Recommendation: registry, with a time-boxed spike first.
3. **ADR-027 and ADR-028:** immutable assessment versions with ASSERTED claims; accept / reject / qualify as signed decision records.
4. **ADR-029:** AP-1…AP-4 naming.
5. **Q3:** structured assessment input first, narrative extraction deferred.
6. **Q4:** which HR and identity export formats the first design partner will provide (needs customer input).
7. **Q7:** keep AP-2 deterministic-only, and decide later whether Phase 5 acceptance is a prerequisite for AI assistance.
8. **Q8:** retention and erasure of imported personal data (HR and identity records).
9. Whether to update `PRODUCT_VISION.md` and `PHASE_ROADMAP.md` to the new direction now.

## 7. Risks that could affect later phases

| Risk | Effect |
|---|---|
| Evidence not retained (R1) | AP-2 cannot start |
| No live model ever called; Phase 5 not accepted (R2) | AI assistance in AP-3 is unproven |
| Real exports unseen (R6, Q4) | Snapshot handling may need rework |
| No user observed; usability criteria were waived (R3) | Findings may be unclear to reviewers |
| CI never read; deployment automation never run (R4) | An AP-2 release cannot be approved under the gates of the roadmap until closed |
| Audit chain not anchored (R5) | Absence of records is not detectable by a database administrator |
| One flaky integration test with unknown cause | Noise in gates; to be diagnosed or quarantined with an owner |

## 8. Phase 2 prerequisites

1. Decisions 1–4 and 7 of §6 made and the ADRs set to Accepted.
2. Answers to Q3, Q4 (or an explicit decision to proceed on synthetic exports), Q8.
3. A GitHub Actions run of the current `main` read and green (or a written waiver).
4. Agreement that AP-2 is deterministic-only.
5. Branch `phase-1-foundation` reviewed and merged (this phase changed documents only; merging to `main` runs CI and the deployment workflow, which would deploy a documentation-only change to the reviewer demo if automation is configured — merge outside review hours).

## 9. Readiness

**Phase 2: NOT READY.** Evidence: ADR-025 to ADR-029 are *Proposed*; ADR-026 blocks the first work package and has no decision; Q4 and Q8 are open; legacy CI gap (P5-AC-01) is unresolved. Nothing technical prevents Phase 2 once the decisions are made: the platform controls it depends on are implemented and were tested.
