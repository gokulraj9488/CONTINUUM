# CONTINUUM — Implementation Roadmap (Assurance Programme AP-1 to AP-4)

| Field | Value |
|---|---|
| Document | IMPLEMENTATION_ROADMAP.md |
| Date | 2026-12-02 |
| Status | **Product frozen 2026-12-13: feature development complete; remaining AP-4 items are external validations (section 7).** History: AP-1 complete. **AP-2 implemented 2026-12-03 and awaiting product-owner review** (see [AP_2_IMPLEMENTATION_REPORT.md](AP_2_IMPLEMENTATION_REPORT.md)). **AP-3 design approved 2026-12-07 ([AP_3_DISCOVERY_AND_DESIGN.md](AP_3_DISCOVERY_AND_DESIGN.md), ADR-031 to 034); M1 (control-family abstraction) implemented — see [AP_3_M1_REPORT.md](AP_3_M1_REPORT.md); M2 onward not started** |
| Related | [PHASE_1_WORKFLOW.md](PHASE_1_WORKFLOW.md), [PRODUCT_ALIGNMENT.md](PRODUCT_ALIGNMENT.md), [SYSTEM_ARCHITECTURE.md](SYSTEM_ARCHITECTURE.md) §14 |

## 1. Naming and relation to the legacy roadmap

[PHASE_ROADMAP.md](PHASE_ROADMAP.md) remains the record of the legacy Phases 1–5 and the two post-build milestones; it is **not replaced**. This roadmap uses the prefix **AP** (ADR-029, proposed): **AP-1** Foundation (this phase), **AP-2** Core Assurance Engine, **AP-3** Intelligence and Investigation, **AP-4** Production Readiness and Validation. AP phases **build on** the legacy implementation; they do not rebuild it.

**Carried-over legacy obligations (not forgotten).** These are open items from the legacy phases that affect AP work: Phase 5 acceptance (P5-AC-01 CI read, P5-AC-02 live-model evaluation, P5-AC-08 human rating), conditional P2-AC-05, waived usability criteria, unconfigured deployment automation. Each is assigned to a gate below.

## 2. Phases

Effort is stated as ordered work packages, not durations: no estimate in this repository is based on a measured velocity, so none is invented.

### AP-2 — Core Assurance Engine

**Goal:** the privileged access workflow of [PHASE_1_WORKFLOW.md](PHASE_1_WORKFLOW.md), **deterministic only**, end to end on synthetic data.

| # | Work package | Depends on |
|---|---|---|
| 2.0 | **Decisions:** ADR-025, 026, 027, 028, 029 approved; Q1–Q4, Q6, Q7 answered | AP-1 review |
| 2.1 | Spike (time-boxed): can the rule language express T4–T6, or is the registry needed (ADR-025)? Record the result in the ADR before building | 2.0 |
| 2.2 | Evidence content storage and hash verification (ADR-026); forward migration; erasure and verifier coverage | 2.0 |
| 2.3 | `assurance` schema, aggregates and API for submission, versions, claims; event types `assessment.submitted`, `population.snapshot.submitted`; input validation | 2.2 |
| 2.4 | Population snapshots as evidence plus OBSERVED facts with explicit valid and known time | 2.2, 2.3 |
| 2.5 | Control-test registry and tests T1–T10; run pinning, result hashing, replay | 2.1, 2.4 |
| 2.6 | Findings, verdict derivation, wording rules | 2.5 |
| 2.7 | Review disposition and signed decision records (ADR-028); policy rules and actions rolled out through the audited path | 2.6 |
| 2.8 | Staleness: link fact changes to tested assessments; queue re-run | 2.5 |
| 2.9 | Console: submission status, assessment detail, findings with evidence, review; demo scenario built on the existing synthetic sources | 2.6, 2.7 |
| 2.10 | Documentation reconciliation: core documents updated to reflect the implemented design | all |


**AP-2 outcome (2026-12-03).** Work packages 2.2 to 2.7, 2.9 and 2.10 are implemented for the privileged access review workflow, deterministic only, on synthetic CSV data. Differences from the plan, stated plainly:

- The registry was built directly (no formal spike 2.1 was run; the registry was chosen at build time because set-level tests do not fit the entity-centric rule language); the tests are PA-01..PA-06, not T1-T10, and fewer than planned.
- Population snapshots are stored as encrypted evidence plus canonical rows in the `assurance` schema. They are **not** written as OBSERVED memory facts.
- Package 2.8 (staleness: link fact changes to tested assessments and queue a re-run) is **not** implemented. Evidence freshness is tested per run (PA-02) only.
- ADR approval basis is the AP-2 brief, not a formal ADR review.
- CI was not verified for AP-2 (private repository); the legacy P5-AC-01 gap is therefore still open.
- Pseudonymisation of derived results is implemented (V030, subject vault and erasure, see the security review §2). A real HR/identity connector, and staleness-triggered re-runs, remain out of scope; real HR data must not be processed until the security review's §2.5 limits are accepted by the data controller.

**Exit gate (all required):** WA-01 to WA-13 evidenced; quality gates of §4 met for every changed area; no AI call in the assurance path; ADR statuses updated; threat model and security checklist updated (legacy cross-phase gate 2); explicit product-owner approval.

### AP-3 — Intelligence and Investigation

**Goal:** make assurance persistent and connected: change intelligence over stored assessments, investigations from findings, and **bounded, optional** AI assistance.

| # | Work package | Depends on |
|---|---|---|
| 3.1 | Reassessment: a change to any input of a tested assessment re-runs it and reports what changed in the verdict and why | AP-2 exit |
| 3.2 | Findings open investigations through the existing path; closure requires independent verification; assurance results linked in the investigation export | AP-2 exit |
| 3.3 | Decision-record reconstruction of a whole assessment (inputs, versions, run, review) as one export | AP-2 exit |
| 3.4 | **AI assistance (off by default, per-tenant policy):** narrative-claim extraction and plain-language explanation through the existing `enrichment` module and gateway. Extracted claims are **proposals** a human confirms before they are tested; AI never alters a test input, result or verdict | AP-2 exit; **Phase 5 acceptance decision (Q7)** |
| 3.5 | Second control type (for example access recertification) to prove the registry generalises, only if the first design-partner conversation requires it | 3.1 |
| 3.6 | Evaluation harness for 3.4 (extraction precision and recall on a labelled fixture; the existing P5-AC-02 method) | 3.4 |

**Exit gate:** acceptance criteria written and approved at AP-3 start; all AP-2 gates still green; AI controls tested (§4 rows AI); if 3.4 ships, a recorded evaluation and a recorded decision on live-provider use; explicit approval.

### AP-4 — Production Readiness and Validation

**Goal:** make the product safe to put in front of a design partner. This phase absorbs the legacy Post-build Milestones 1 and 2 where they overlap; their scope is **not** re-decided here.

| # | Work package |
|---|---|
| 4.1 | Hosting decision and environment for the authenticated product (currently not hosted); backups with a tested restore; monitoring and alerting |
| 4.2 | CI read and green on GitHub for the release commit; deployment automation configured and observed; rollback rehearsed |
| 4.3 | Real connector for one HR and one identity source, driven by the design partner's actual export (Q4); data-quality handling |
| 4.4 | Independent security review or penetration test; dependency and image scanning in CI (images already scanned); secret store and KMS key |
| 4.5 | Performance validation at stated sizes (WA-14 bound confirmed); capacity and cost statement |
| 4.6 | Usability sessions with real reviewers (the legacy waivers are not carried forward); documentation for operators and reviewers |
| 4.7 | Design-partner validation plan with success measures agreed in advance |

**Exit gate:** quality gates §4 fully met on the release commit with evidence; open risks accepted in writing; explicit approval.

## 3. Dependencies (actual, not aspirational)

```
AP-1 review ──► decisions (ADR-025..029, Q1..Q7)
                   │
   evidence content (2.2) ──► intake (2.3) ──► snapshots (2.4) ──► tests (2.5) ──► findings (2.6) ──► review (2.7)
                                                         └────────────► staleness (2.8)             └──► console (2.9)
AP-2 exit ──► reassessment (3.1), investigations (3.2), reconstruction (3.3)
Phase 5 acceptance decision ──► AI assistance (3.4) ──► evaluation (3.6)
AP-3 exit ──► hosting, real connectors, security review, validation (AP-4)
```

Why this order: tests cannot be trusted before evidence is retained and verified; the independent populations must be stored with explicit time before any reconciliation is reproducible; AI is last because the deterministic path must exist first so AI's contribution can be measured against it (the same reasoning as legacy Phase 5, recorded in PHASE_ROADMAP.md).

## 4. Engineering quality gates

A gate says **what it protects** and **how it is checked**. No arbitrary coverage percentage is used; the checks target the failure each gate exists to prevent. Each gate applies to code changed in the phase.

| Gate | What it protects | Check (measurable) |
|---|---|---|
| Code quality | Maintainability and known bug classes | Spotless clean; SpotBugs 0 findings; ArchUnit rules green, including new rules for `assurance` boundaries (no dependency on `enrichment`, no controller access to persistence) |
| Domain integrity | Invariants of DOMAIN_MODEL §11.4 | One test per invariant, named after it; mutation attempts on append-only rows fail at the database |
| Database integrity | Reconstruction and isolation | Forward-only migrations; fresh and V024→latest upgrade tests; forced RLS on every `tenant_id` table (startup verifier); append-only triggers; CHECK constraints for state values |
| Data isolation | Tenant confidentiality | Cross-tenant case for **every** mapped endpoint (existing 100% coverage test fails when one is missing); RLS tests as `continuum_app` |
| Authentication and authorisation | Only permitted actors act | Policy rules for each new action with explicit AI-actor DENY (existing enumerating test); separation-of-duties tests |
| Input validation | Untrusted assessments cannot harm | Schema and size limits; fuzz or table-driven tests for each §6.2 code; no deserialisation of executable content; submitted text never interpreted |
| Evidence provenance | Evidence is what it claims to be | Hash computed by CONTINUUM equals stored; mismatch test; every finding resolves to evidence ids (query-level test); signatures verify |
| Reproducibility | A past result can be reconstructed | Same (valid, known) time and test versions give the same result hash (WA-06); replay detects tampering (WA-07) |
| Deterministic execution | Tests establish facts without AI | No provider on the assurance path (architecture test); no clock, random or network read inside a test function (static check plus tests with a fixed clock) |
| AI output validation (AP-3 onward) | AI cannot invent evidence | Existing citation and schema validation applies; extracted claims are proposals requiring human confirmation; adversarial and injection corpus; AI actor DENY rules |
| Test coverage | Regression protection where it matters | Every acceptance criterion has an automated test; every discrepancy class has a planted-defect fixture; coverage reported per package for review (a trend, not a target) |
| Integration testing | Components work together on real PostgreSQL | Testcontainers integration tests for the whole workflow; browser tests for review screens |
| Security testing | Known weaknesses | Image and dependency scan in CI; authentication and CSRF tests; independent review before AP-4 exit |
| Performance | Predictable behaviour at stated size | Benchmark on the target instance class recorded in the phase report; WA-14 bound set from it |
| Observability | Operability and audit | Run, test and discrepancy counters and run duration; correlation id on every log line; audit record for each transition |
| Documentation | Truth of the record | Core documents updated in the phase; every referenced path exists (checked); each claim is labelled verified, recorded or not verified |

## 5. Phase approval gates

A phase is **not approvable** until all of the following hold; the phase report states each with the command and result, and any missing item as a named exception requiring a written waiver.

1. Acceptance criteria of the phase met with linked evidence (not "implemented").
2. Quality gates of §4 met for changed areas.
3. `mvn -B clean verify` green on the release commit **and** a GitHub Actions run of that commit read and green (the legacy P5-AC-01 gap is closed before AP-2 exits, not after).
4. Security checklist and threat model updated; no weakening of an existing control.
5. ADR log current; no undocumented technology; every proposed ADR the phase relies on is accepted.
6. Known defects and flaky tests listed with owners (today: the unresolved flaky `WebhookIngestionIT` rate-limit test).
7. Explicit product-owner approval recorded.

## 6. Risks to the roadmap

| Risk | Effect | Mitigation |
|---|---|---|
| ADR-026 undecided | Blocks 2.2 and everything after | Decide at AP-1 review |
| Rule language insufficient for set-level tests | Larger AP-2 | Spike 2.1 before building; registry is the default |
| Real exports differ from synthetic ones | Rework of snapshot handling | A documented export contract in AP-2; real connector only in AP-4; design-partner input (Q4) early |
| Unresolved Phase 5 acceptance | AI assistance (3.4) cannot be justified | Keep AP-2 deterministic; decide Q7 before AP-3 |
| No observed users | Findings may be unreadable to reviewers | Usability sessions are in AP-4 and not waivable; informal reviewer feedback on AP-2 console recommended |
| Scope growth (several controls, write-back, frameworks) | Delays | Explicitly out of AP-2 (PHASE_1_WORKFLOW §1) |

## 7. Product freeze (2026-12-13)

Feature development is **complete and frozen**. The last in-scope gaps were built and tested locally in the final
completion work: FR-I-13 periodic re-verification, FR-I-14 investigation templates, FR-I-15 PDF export, FR-M-12 GRC
file import and FR-A-04 dashboard tiles (see [../CHANGELOG.md](../CHANGELOG.md) and
[RELEASE_READINESS_REPORT.md](RELEASE_READINESS_REPORT.md)). **No further feature-development phase is planned.**

What remains of AP-4 is not feature work. It is external validation that needs access, people or money the project
does not have at ₹0:

| AP-4 package | State at the freeze |
|---|---|
| 4.1 Hosting, backups, monitoring | Local hardened stack, encrypted backup and restore, and a local monitor are done (L1). Hosted production is not done. A ₹0 Render Free *showcase* is prepared, not deployed, and is not production hosting ([FREE_DEPLOYMENT_ASSESSMENT.md](FREE_DEPLOYMENT_ASSESSMENT.md)) |
| 4.2 CI and deployment | Workflows exist; never observed running (nothing pushed) |
| 4.3 Real connectors | Entra read-only source tested against a stub; GRC records by file import; no design-partner export yet |
| 4.4 Independent security review | Not done (self-review and scanners only) |
| 4.5 Performance at stated sizes | Local measurements only |
| 4.6 Usability sessions | Not held; operator and reviewer documentation is complete |
| 4.7 Design-partner validation | Not started |

Open items and their owners: [PRODUCT_LIMITATIONS.md](PRODUCT_LIMITATIONS.md),
[AP_4_RESIDUAL_RISK_ACCEPTANCE.md](AP_4_RESIDUAL_RISK_ACCEPTANCE.md) (the owner's decisions are still blank).
