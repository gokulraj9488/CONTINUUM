# CONTINUUM — Phase Roadmap

| Field | Value |
|---|---|
| Document | PHASE_ROADMAP.md |
| Status | Specification v0.6.0: **Phase 5 implemented on `phase5-ai-intelligence` (criteria unchanged; dispositions in [PHASE5_ACCEPTANCE_REPORT.md](PHASE5_ACCEPTANCE_REPORT.md): after the release-readiness audit and the post-audit engineering pass of 2026-11-17: P5-AC-03, 05, 06, 07 PASS locally; P5-AC-04 PASS locally on the wall clock after the outbox-lane fix (ADR-023), not yet run in CI; P5-AC-01 BLOCKED until a CI run; P5-AC-02 NOT RUN (needs a live provider and paid access); P5-AC-08 NOT RUN (needs human reviewers); the exit gate is not met; acceptance awaits the product owner)**; Phase 4 ACCEPTED (2026-11-15) WITH A DOCUMENTED PRODUCT-OWNER WAIVER OF P4-AC-09 AND DEFERRED ADDITIVE BACKEND IMPROVEMENTS, released as `phase4-complete`. Earlier: Specification v0.4.0: Phase 3 implemented; P3-AC-04 COMPLETE (9M dry-run, run R12-C), P3-AC-08 database-enforced, P3-AC-09 WAIVED by the product owner (P3-AC-02 COMPLETE with stated limits); Phase 3 ACCEPTED WITH DOCUMENTED PRODUCT-OWNER WAIVER OF P3-AC-09 (2026-11-14); Phase 2 conditionally accepted; D-7 and ADR-019 accepted and connector contract v1 frozen by product-owner decision (2026-11-13), tagged at the release |
| Version | 0.6.1 |
| Date | 2026-11-12 |
| Related | [PRODUCT_REQUIREMENTS.md](PRODUCT_REQUIREMENTS.md), [SYSTEM_ARCHITECTURE.md](SYSTEM_ARCHITECTURE.md), [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md), [MASTER_PRODUCT_SPEC.md](MASTER_PRODUCT_SPEC.md) |

**Approved roadmap structure (decision R-1).** The controlling product-building roadmap has **five major phases**. After the five phases, two **post-build milestones** take the product from a complete synthetic demonstration to real systems and real customers. The post-build milestones are the next stage; they are **not** prerequisites for the five-phase synthetic product demonstration.

| Stage | Name | Nature |
|---|---|---|
| Phase 1 | Product Foundation | Specification (complete; decision update 1 awaiting approval) |
| Phase 2 | Persistent Memory Core and Platform | Product build |
| Phase 3 | Continuous Change Intelligence | Product build |
| Phase 4 | Persistent Investigation and Independent Verification | Product build |
| Phase 5 | AI Enrichment and Complete Product Demonstration | Product build; ends with the complete synthetic termination-to-verified-outcome demonstration |
| Post-build Milestone 1 | Pilot Readiness and Hardening | Real-system readiness (acceptance IDs `POST1-AC-*`) |
| Post-build Milestone 2 | Design-Partner Pilot and Market Validation | Market validation (acceptance IDs `POST2-AC-*`) |

Each phase and milestone has objectives, scope, explicit exclusions, measurable acceptance criteria and an exit gate. Durations are **estimates for a team of 3–5 engineers plus product**, not commitments. Nothing begins without explicit approval of the previous exit gate. The implementation stack is fixed by ADR-010 (Java 21, Spring Boot, PostgreSQL; Next.js + TypeScript frontend from Phase 4).

```mermaid
gantt
  title CONTINUUM roadmap (indicative)
  dateFormat YYYY-MM-DD
  axisFormat %b %Y
  section Five product phases
  Phase 1 Product Foundation                                 :done, p1, 2026-11-01, 4w
  Phase 2 Persistent Memory Core and Platform                :p2, after p1, 9w
  Phase 3 Continuous Change Intelligence                     :p3, after p2, 9w
  Phase 4 Persistent Investigation and Independent Verification :p4, after p3, 9w
  Phase 5 AI Enrichment and Complete Product Demonstration   :p5, after p4, 9w
  section Post-build milestones
  Post-build 1 Pilot Readiness and Hardening                 :pb1, after p5, 9w
  Post-build 2 Design-Partner Pilot and Market Validation    :pb2, after pb1, 13w
```

---

## Phase 1 — Product Foundation

**Objective.** Establish identity, boundary, domain, architecture, security posture, competitive position and roadmap so that later phases do not redesign them.

**Status.** Complete. Decision update 1 (ADR-010 and roadmap structure) is recorded in [MASTER_PRODUCT_SPEC.md §10 and §15](MASTER_PRODUCT_SPEC.md#10-decisions-requiring-approval-before-phase-2) and awaits user approval.

**Deliverables.** Nine specification documents in `/docs`: product definition, requirements, domain model, architecture, security, competitive analysis, roadmap, decision records and the master specification.

**Exit gate.** User approval of the completion report in [MASTER_PRODUCT_SPEC.md](MASTER_PRODUCT_SPEC.md), with decisions on the open items listed there (D-1, D-3, D-4, D-5, D-6, D-7; D-2 and R-1 are approved).

---

## Phase 2 — Persistent Memory Core and Platform

**Objective.** A working, tested implementation of Pillar 1 (bitemporal memory, provenance, conclusion dependencies and staleness) and the platform substrate (tenant isolation, audit, authentication, authorisation), with no connectors, rules or investigations yet.

**Scope.**
- Java 21 + Spring Boot repository and build (ADR-010), module-boundary enforcement (ADR-001), CI with isolation and invariant tests against a real PostgreSQL. Explicit SQL for bitemporal access; no ORM for temporal data. No frontend, no separate AI service, no microservices.
- Relational schema for tenants, users, roles, entities, bitemporal facts, relationships, conclusions and dependencies, evidence metadata, audit log (ADR-002, ADR-006, ADR-012).
- Memory module API: record/supersede facts, relationships, conclusions; point-in-time queries in the three modes; entity resolution with confidence; tombstoning.
- Platform: tenant context plumbing, RLS, authentication via OIDC (one provider), authorisation policy decision point with initial roles (ADR-011), hash-chained audit log and verifier utility, outbox and job queue (ADR-005), structured logging and tracing.
- REST API (ADR-016) for memory and audit; OpenAPI published.
- Synthetic data generator for a realistic organisation (people, org units, accounts, assets, controls, obligations, risks) with time-varying history.

**Out of scope.** Connectors, rules, findings, investigations, AI, UI.

**Acceptance criteria.**

| ID | Criterion | Measure |
|---|---|---|
| P2-AC-01 | Facts are append-only; attempts to update or delete fact rows via the application role fail. | Automated test. |
| P2-AC-02 | `current()`, `worldAt(T)`, `knewAt(T)` return correct results for a generated history with ≥ 10,000 supersessions, verified against a reference model. | Property-based test suite passes; 0 discrepancies. |
| P2-AC-03 | Supersession precedence by basis is enforced (DOMAIN_MODEL §5.3). | Tests for each precedence pair. |
| P2-AC-04 | Conclusion staleness: superseding an input fact flags all dependent conclusions within 5 s at pilot scale. | Test with 1,000 dependents. |
| P2-AC-05 | Point-in-time entity-centric query p95 < 2 s over synthetic 5-year history at NFR-06 scale. | Benchmark report. |
| P2-AC-06 | Every API endpoint rejects cross-tenant access; CI isolation suite passes with 100% endpoint coverage. | CI gate. |
| P2-AC-07 | Audit chain verifier detects a single-byte modification anywhere in a 100,000-record chain. | Test. |
| P2-AC-08 | Tombstoning removes personal content and leaves structural history queryable; audit record created. | Test. |
| P2-AC-09 | OpenAPI document validates and every endpoint is covered by contract tests. | CI gate. |
| P2-AC-10 | Threat model (SECURITY_AND_TRUST §1) reviewed and updated; no open critical findings. | Review record. |

**Status (Phase 2 build complete, awaiting acceptance).** Implemented and verified; see [PHASE2_ACCEPTANCE_REPORT.md](PHASE2_ACCEPTANCE_REPORT.md). The criteria below are unchanged. Evidence status: P2-AC-01, 02, 03, 04, 06, 07, 08, 09, 10 COMPLETE; **P2-AC-05 PARTIAL** (entity scale and latency measured, the 100,000 events/day rate not generated; needs a product-owner ruling). Exit gate approval and ADR set acceptance (D-7) remain with the product owner. Phase 3 was subsequently built; see its status below.

**Exit gate.** All P2-AC pass; architecture review confirms module boundaries hold; approval to proceed.

---

## Phase 3 — Continuous Change Intelligence

**Status (Phase 3 ACCEPTED WITH DOCUMENTED PRODUCT-OWNER WAIVER OF P3-AC-09, 2026-11-14).** Implemented and verified (426 tests passing in the final build, SpotBugs 0, 24 ArchUnit rules); see [PHASE3_ACCEPTANCE_REPORT.md](PHASE3_ACCEPTANCE_REPORT.md). The criteria below are unchanged. Evidence status: P3-AC-01, 03, 05, 06, 07 COMPLETE; **P3-AC-02 COMPLETE with stated limits** (one hour, 10 tenants at the NFR-06 rate, p95 event-to-finding 0.47 s; one machine, no 24-hour soak); **P3-AC-04 COMPLETE** (the full 9,000,000-event, 360-slice dry-run passed every assertion in run R12-C: oracle 400 of 400, zero unexplained discrepancies, deterministic, zero live mutation; two earlier 9M dry-runs were interrupted by an infrastructure failure and are preserved as such); **P3-AC-08 COMPLETE, enforced by the database** (migration V020; residual: one JVM); **P3-AC-09 WAIVED — PRODUCT OWNER DECISION** (no independent usability session was held, none was simulated, and no independent usability success is claimed; see PHASE3_P3_AC_09_DISPOSITION.md). Exit gate: every P3-AC passed except P3-AC-09, which the product owner waived on 2026-11-14; the connector contract v1 was frozen on 2026-11-13 (CC-1; tag `connector-contract-v1`), the causation identifier deferred (CC-2), D-7 and ADR-019 accepted (decision register); the product owner approved the closure on 2026-11-14. Phase 4 starts from the tag `phase3-complete`.

**Objective.** Events flow from synthetic connectors through normalisation into memory; deterministic rules produce findings with evidence and freshness policies, with replay and dry-run; detection is entirely AI-independent; no investigations yet.

**Scope.**
- Connector contract and SDK (SYSTEM_ARCHITECTURE §6); canonical event envelope (ADR-009); canonical event types for person and identity domains.
- Synthetic HR and IdP connectors implementing events, read-back and health, with scripted scenarios.
- Raw event persistence, normalisation with versioned mappings, dedup.
- Rule engine (ADR-015): declarative rules, versioning, dry-run, replay sandbox, evaluation traces; freshness policy with read-back.
- Finding service: creation, severity, GRC linkage, unknowns and freshness statements, dedup against open findings.
- Initial rule set: `R-ACCESS-001` (terminated person with enabled account) plus at least four others exercising different patterns (e.g., privileged account with no owner; control owner left; vendor contract expired with active integration; entity-resolution review).
- API and outbound webhooks for findings.

**Out of scope.** AI enrichment, investigations, real connectors, UI.

**Acceptance criteria.**

| ID | Criterion | Measure |
|---|---|---|
| P3-AC-01 | A scripted termination scenario produces a Finding for `R-ACCESS-001` with all AC-02 fields (PRODUCT_REQUIREMENTS §7). | E2E test. |
| P3-AC-02 | Event-to-finding p95 latency < 5 min (NFR-04) at 100,000 events/day synthetic load. | Load test report. |
| P3-AC-03 | Replaying the same raw events against the same rule version yields identical findings (NFR-12). | Determinism test. |
| P3-AC-04 | Dry-run of a new rule version against 90 days of synthetic history produces a report and zero live findings. | Test. |
| P3-AC-05 | Duplicate events and repeated terminations create no duplicate findings (AC-11). | Test. |
| P3-AC-06 | Findings carry an explicit freshness statement when any input observed fact is older than the rule's freshness policy. | Test. |
| P3-AC-07 | Connector health degradation is reflected in finding unknowns within one polling interval. | Test. |
| P3-AC-08 | Raw payloads are inaccessible to rule evaluation code paths (SEC-24). | Static check + test. |
| P3-AC-09 | Rule authoring by a non-engineer: a rule-author persona creates and activates a simple rule from documentation alone in under one hour. | Usability session (internal). |

**Exit gate.** All P3-AC pass; connector contract frozen at v1; approval to proceed.

---

## Phase 4 — Persistent Investigation and Independent Verification

**Status: ACCEPTED (2026-11-15) WITH A DOCUMENTED PRODUCT-OWNER WAIVER OF P4-AC-09 AND DEFERRED ADDITIVE BACKEND IMPROVEMENTS; released as tag `phase4-complete`.** Phase 4 backend implemented on the branch `phase4-investigations` (starting point: tag `phase3-complete`): persistent investigations, ownership, claims, approvals, independent verification, reopening and the deterministic demonstration; 453 tests in the verified build (190 unit and architecture, 263 integration), SpotBugs 0, 31 ArchUnit rules. A minimal operator console is built and tested against the real backend (36 browser tests, see [CONSOLE_SCOPE_AND_API_MAPPING.md](CONSOLE_SCOPE_AND_API_MAPPING.md)). **P4-AC-09 is WAIVED, PRODUCT OWNER DECISION** (no usability session held; not a pass). Accepted with that waiver and deferred additive backend improvements ([PHASE4_ACCEPTANCE_REPORT.md](PHASE4_ACCEPTANCE_REPORT.md)). See [PHASE4_IMPLEMENTATION_PLAN.md](PHASE4_IMPLEMENTATION_PLAN.md) section 7 for the executed results and the limits. The criteria below are unchanged.

**Objective.** Findings become investigations; action requests, completion claims, approvals, verification requirements and independent outcome verification work end to end under state-machine enforcement; a minimal operator console exists.

**Scope.**
- Investigation module: state machine with guards (DOMAIN_MODEL §6), templates, ownership, scope, evidence, timeline.
- Actions, claims, approvals with decision-package snapshots.
- Verification service: requirements, methods (`connector_readback`, `independent_attestation`, `document_evidence`), independence enforcement (SEC-50..52), scheduling, retries, periodic re-verification, reopen rules.
- Outcomes including `risk_accepted` with expiry and automatic reopening.
- Minimal operator console: finding queue, investigation view with trace tree, action/claim/verification flows, approvals inbox, audit view. (Next.js + TypeScript, a separate client of the REST/OpenAPI contract, per ADR-010.)
- Export of investigation record (JSON; PDF may follow).

**Out of scope.** AI enrichment, real connectors, dashboards beyond basics.

**Acceptance criteria.**

| ID | Criterion | Measure |
|---|---|---|
| P4-AC-01 | AC-04 through AC-08 and AC-10 of the signature use case pass with synthetic connectors (without AI). | E2E test. |
| P4-AC-02 | Closure as `resolved_verified` is impossible while any required verification is not `verified`; attempted bypass via API is rejected and audited. | Test. |
| P4-AC-03 | Claimant cannot verify own action; requester cannot approve own request; owner cannot risk-accept own investigation. | Policy tests. |
| P4-AC-04 | Verification `failed` reopens the action and notifies the assignee within 1 minute. | Test. |
| P4-AC-05 | Verification `inconclusive` follows retry policy and escalates after max attempts. | Test. |
| P4-AC-06 | Risk acceptance expiry reopens the investigation automatically. | Time-travel test. |
| P4-AC-07 | Approval decision package snapshot is immutable and matches what was rendered. | Test. |
| P4-AC-08 | Point-in-time query for a mid-investigation timestamp returns the correct historical state (AC-09). | Test. |
| P4-AC-09 | Operator console: an analyst persona completes J2–J4 with synthetic data in a moderated session without engineering assistance. | Usability session. |
| P4-AC-10 | Full investigation export validates against a published schema and contains every evidence hash. | Test. |

**Exit gate.** All P4-AC pass; approval to proceed.

---

## Phase 5 — AI Enrichment and Complete Product Demonstration

**Status (IMPLEMENTED, 2026-11-16; acceptance awaiting the product owner).** On 2026-11-15 the product owner chose Java 21 / Spring Boot inside the monolith (no Python or separate AI service), a hybrid multi-provider model strategy, and the full scope below, then mandated the implementation with the design-review corrections (personal-data protection, budget accounting under uncertain outcomes, two-phase outbox execution with leases, the AI security boundary, evaluation integrity). The result and the honest disposition of every criterion are in [PHASE5_ACCEPTANCE_REPORT.md](PHASE5_ACCEPTANCE_REPORT.md), [PHASE5_TEST_REPORT.md](PHASE5_TEST_REPORT.md), [PHASE5_SECURITY_REVIEW.md](PHASE5_SECURITY_REVIEW.md) and [PHASE5_EVALUATION_REPORT.md](PHASE5_EVALUATION_REPORT.md). Two criteria need things engineering cannot supply: P5-AC-02 needs a live provider run with paid access (NOT RUN), and P5-AC-08 needs named internal reviewers (HUMAN VERIFICATION PENDING). Design documents: [PHASE5_IMPLEMENTATION_SPEC.md](PHASE5_IMPLEMENTATION_SPEC.md), [PHASE5_ACCEPTANCE_MATRIX.md](PHASE5_ACCEPTANCE_MATRIX.md) (traceability and proposed measurement definitions, D5-08), [PHASE5_AI_SECURITY_MODEL.md](PHASE5_AI_SECURITY_MODEL.md), and ADR-020 to ADR-022 (accepted and implemented; ADR-023, outbox lanes, proposed and implemented 2026-11-17). The objective, scope and acceptance criteria below are unchanged. Known dependencies outside engineering: P5-AC-01 requires a CI run: the workflow `.github/workflows/ci.yml` exists but has never run, because the branch has not been pushed (D5-10); P5-AC-02 requires paid provider access and a spend ceiling (D5-05); P5-AC-08 requires named internal reviewers (D5-09).

**Objective.** Add bounded, cited AI enrichment with reasoning traces and quality evaluation, implemented in-process in the Java monolith (ADR-010); complete the synthetic termination-to-verified-outcome demonstration including AI. This phase ends the five-phase product build.

**Scope.**
- Model-provider abstraction with two adapters and stub (ADR-007); per-tenant AI policy (SEC-41).
- Enrichment pipeline (ADR-008): context packaging, consequence analysis, similar cases (structured), scope suggestion, draft narratives; citation validation; budgets.
- Reasoning trace rendering in console (SYSTEM_ARCHITECTURE §11).
- Human rating/correction capture (FR-E-03).
- Internal evaluation harness for enrichment quality (engineering tooling, not product).
- Conclusion staleness surfacing in console.

**Out of scope.** Autonomous multi-step AI, write-back, conversational interface.

**Acceptance criteria.**

| ID | Criterion | Measure |
|---|---|---|
| P5-AC-01 | All twelve signature-use-case criteria (PRODUCT_REQUIREMENTS §7) pass in CI with synthetic connectors and the stub provider. | CI gate. |
| P5-AC-02 | With a live provider, ≥ 95% of enrichment statements either cite valid in-context IDs or are labelled hypothesis; uncited non-hypothesis statements are rejected 100% of the time. | Evaluation harness over ≥ 200 synthetic findings. |
| P5-AC-03 | Enrichment never alters severity or state; attempts are impossible by construction (no code path) and policy-denied (SEC-54). | Static check + policy test. |
| P5-AC-04 | Finding-to-enrichment p95 < 10 min; finding creation is never blocked by provider outage. | Test with provider fault injection. |
| P5-AC-05 | Switching provider per tenant requires no code change and is audited. | Test. |
| P5-AC-06 | Context packages contain no raw payloads and respect tenant PII redaction policy. | Test with seeded PII canaries. |
| P5-AC-07 | Per-tenant AI budget exhaustion degrades gracefully with a visible notice. | Test. |
| P5-AC-08 | Internal reviewers rate ≥ 70% of consequence-analysis enrichments as "useful and correct" on a synthetic set. | Blind rating session (internal; not customer validation). |

**Exit gate.** All P5-AC pass; demo of the full signature use case recorded; approval to proceed.

---

## Post-build Milestone 1 — Pilot Readiness and Hardening

**Position in the roadmap.** Follows Phase 5. Not a prerequisite for the Phase 5 synthetic demonstration.

**Objective.** Make the system safe to connect to a design partner's real (read-only) systems and to operate in production.

**Scope.**
- Cloud provider and region selection (ADR-013); production deployment; backups and disaster-recovery validation (SEC-61, SEC-62).
- First real connectors (two: one HRIS, one IdP, chosen with design partner), built on the frozen contract and validated against the synthetic conformance suite.
- Security: penetration test, dependency scanning gates (SEC-80), signed builds (SEC-81), audit anchoring export (SEC-31), break-glass process (SEC-55), privacy impact assessment for the signature use case (SEC-74).
- Operational monitoring: dashboards for NFR-10 metrics; alerting; per-tenant cost tracking.
- Dedicated-tenant deployment validation (SEC-11, ADR-012).
- Dashboards for PE-06 (open investigations, unverified closures, stale conclusions, verification SLAs).
- Operational documentation: administrator guide, API guide, runbooks, security whitepaper draft.

**Acceptance criteria.**

| ID | Criterion | Measure |
|---|---|---|
| POST1-AC-01 | Real HRIS and IdP connectors pass the conformance suite and run read-only against a design partner sandbox for 14 days without data loss. | Operational report. |
| POST1-AC-02 | External penetration test: no open high/critical findings. | Report. |
| POST1-AC-03 | Restore drill meets RPO ≤ 1 h, RTO ≤ 8 h. | Drill record. |
| POST1-AC-04 | Audit anchors are exported to a customer-visible location on schedule and verify. | Test with partner. |
| POST1-AC-05 | Isolation suite passes in both pooled and dedicated configurations. | CI gate. |
| POST1-AC-06 | PIA completed and accepted by design partner's privacy function. | Sign-off. |
| POST1-AC-07 | Availability ≥ 99.5% over a 30-day pre-pilot soak. | Monitoring. |

**Exit gate.** All POST1-AC pass; design-partner agreement signed; approval to begin pilot.

---

## Post-build Milestone 2 — Design-Partner Pilot and Market Validation

**Position in the roadmap.** Follows Post-build Milestone 1.

**Objective.** Validate the differentiation hypothesis and the value hypotheses with real organisations.

**Scope.**
- Run CONTINUUM read-only with 1–3 design partners against their HR and identity systems; operate the signature use case and at least two other rule patterns.
- Validate the differentiation and customer-value assumptions; collect quantitative and qualitative evidence against the validation items in [MASTER_PRODUCT_SPEC.md §9](MASTER_PRODUCT_SPEC.md#9-assumptions-requiring-customer-validation).
- Measure real-world change-to-investigation latency.
- Obtain auditor feedback on investigation exports.
- Validate assumptions A-01 through A-10.
- Make a documented go/no-go decision on general availability.

**Acceptance criteria.**

| ID | Criterion | Measure |
|---|---|---|
| POST2-AC-01 | ≥ 1 design partner reports a real unverified closure or stale conclusion caught by CONTINUUM that their process missed. | Documented case with partner confirmation. |
| POST2-AC-02 | Median change-to-investigation latency measured and compared with partner's self-reported baseline. | Report. |
| POST2-AC-03 | ≥ 1 partner's internal or external auditor reviews an investigation export and gives written feedback on evidentiary sufficiency. | Feedback record. |
| POST2-AC-04 | Point-in-time queries used by partner at least weekly for a real purpose. | Usage telemetry + interview. |
| POST2-AC-05 | Assumptions A-01..A-10 each marked validated, refuted or inconclusive with evidence. | Validation report. |
| POST2-AC-06 | Competitive research items CR-1..CR-3 completed from primary sources. | Report. |

**Exit gate.** Go/no-go decision on general availability direction; revised vision if hypotheses are refuted.

---

## Cross-phase gates

Every phase and post-build milestone exit requires:
1. All phase acceptance criteria met with evidence linked from the phase report.
2. Threat model and security checklist updated (SEC-83).
3. ADR log updated; no undocumented technology introduced.
4. Module-boundary and isolation suites green.
5. Explicit user approval recorded.

## Dependencies and sequencing rationale

- Memory (Phase 2) precedes everything because rules, findings and verification all read and write facts.
- Change intelligence (Phase 3) precedes investigations (Phase 4) because investigations are created from findings; building investigations first would tempt manual-only flows.
- AI (Phase 5) is deliberately last among the pillars so that the deterministic path is proven and AI's contribution can be measured against it rather than assumed.
- Real connectors (Post-build Milestone 1) follow a connector contract frozen at the Phase 3 exit and validated by synthetic connectors, to avoid shaping the core around one vendor's quirks.
- The two post-build milestones follow the five-phase build. They are the next stage after the complete synthetic demonstration, not prerequisites for it.

## AP-3 addendum: control families, change intelligence, live source (2026-12-07)

AP-3 status: M1 families, M2 recertification, M3 investigation and change intelligence, M4 Entra read-only source are implemented and locally verified (see AP_3_TEST_RESULTS.md). Final gap closure (2026-12-07): the demo is integrated into the real sandbox and guided tour (Playwright-verified); the dedicated ASSURANCE_EXPLANATION AI capability is implemented (stub provider). Not done: scheduled sync, a real-directory check (PENDING EXTERNAL ACCESS, procedure in AP_3_ENTRA_VALIDATION.md), verified CI. AP-4 has not been started.
