# CONTINUUM — Phase 3 Acceptance Report

| Field | Value |
|---|---|
| Document | PHASE3_ACCEPTANCE_REPORT.md |
| Phase | 3: Continuous Change Intelligence |
| Status | **Submitted for review. Phase 3 is NOT declared accepted.** Technically: P3-AC-01 to 08 are COMPLETE (P3-AC-02 with stated limits; **P3-AC-04 is now COMPLETE**: the full 9,000,000-event, 360-slice dry-run passed every assertion in run R12-C after two runs were interrupted by an infrastructure failure; **P3-AC-08 is now enforced by the database**). **P3-AC-09 is NOT VERIFIED** (it needs a real non-engineer; none was simulated). Decided by the product owner on 2026-11-13 and recorded: D-7 accepted, ADR-019 accepted, CC-1 freeze connector contract v1, CC-2 defer causationid. Still outstanding: P3-AC-09 (a real participant) and the product owner's final approval |
| Specification baseline | Started from v0.3.0; Phase 3 delivers v0.4.0 (see [MASTER_PRODUCT_SPEC.md](MASTER_PRODUCT_SPEC.md) section 15) |
| Evidence | [PHASE3_TEST_REPORT.md](PHASE3_TEST_REPORT.md), [PHASE3_SECURITY_REVIEW.md](PHASE3_SECURITY_REVIEW.md), [PHASE3_DATABASE_DESIGN.md](PHASE3_DATABASE_DESIGN.md) |
| Reproduce | `mvn -B clean verify` (Docker required). Benchmarks: see the test report, section 6 |

Statuses use only COMPLETE, PARTIAL, BLOCKED and NOT VERIFIED. COMPLETE means the criterion **as written** is met by executed
evidence. The official criteria in [PHASE_ROADMAP.md](PHASE_ROADMAP.md) were not changed.

---

## 1. Official acceptance criteria

| ID | Status | Evidence |
|---|---|---|
| **P3-AC-01** A scripted termination scenario produces a Finding for `R-ACCESS-001` with all AC-02 fields | **COMPLETE** | `SignatureScenarioIT.aTerminationWithAnEnabledAccountProducesAnEvidenceLinkedFindingThatCanBeTraced`: the HRIS termination event, ingested through HTTP and the outbox, produces a finding naming rule `R-ACCESS-001` version 1, the person, the account, the linked control, an obligation and a risk, and an explicit freshness statement about the account's state; the triggering event, supporting facts, relationship paths, reasoning and the stored evaluation are retrievable; the account is still observed as enabled (nothing was changed). Also `ConnectorIT` (the same scenario through the connector contract) |
| **P3-AC-02** Event-to-finding p95 < 5 min at 100,000 events/day synthetic load | **COMPLETE** (with stated limits) | **One hour, 10 tenants, each at 100,000 events a day (1.157 events a second per tenant, 41,667 requests including 3 percent redelivered and 1 percent invalid), through the real endpoint and the real worker with six tenant-affine threads: 40,252 events accepted, 0 transport errors, 11.18 events a second accepted and processed (the backlog after the last request drained in 0.6 s). Event-to-finding (terminations, n=1,169) p50 0.19 s, p95 0.47 s, p99 0.75 s, max 1.19 s; event-to-normalised p95 0.20 s.** The queue stayed flat in all 60 windows of the hour (depth never above 32, oldest-event lag never above 1.8 s), where the earlier single-thread run had grown to depth 2,199. No retries, no dead events. A second 20-minute 10-tenant run with whole-database integrity checks (test report 6.9): 13,391 events, p95 0.38 s, and every check 0: no lost or stuck event, no duplicate event, no duplicate finding, no cross-tenant fact or handling, no ordering violation. Resources (sampled every 30 s): PostgreSQL container mean 45 percent of one core (max 85), the application process mean 23 percent of one core (working set mean 277 MB), so the machine had large headroom. **What changed:** an outbox batch is processed with tenant affinity (one tenant's events one after another in claim order, different tenants in parallel); measured capacity rose from about 8.5 events a second to 26.6 in a burst. Tests: `OutboxParallelIT`. **Limits, stated:** one hour on one machine, not a 24-hour soak; synthetic event mix with unequal tenant shares (the largest tenant had 35 percent of the events); latency percentiles are per run, not per tenant (per-tenant event counts were proportional to share and no tenant's events were left unprocessed); database connection use was not instrumented (pools of 20 and 8; the run log, searched, contains no connection-acquisition or pool timeout error); a single application instance; and 100,000 a day is an ingestion rate, which says nothing about the five-year history (a pilot-readiness item) |
| **P3-AC-03** Replaying the same raw events against the same rule version yields identical findings | **COMPLETE** | `ReplayIT.replayReproducesEveryStoredEvaluationAndEveryFindingExactly`: every stored live evaluation re-evaluated at its stored valid, known and evaluation times has the identical result hash, and every finding's content hash matches; two replays have the same deterministic report hash; nothing live changes. Result hashes are independent of fact order (`RuleEvaluatorTest`, 25 shuffles). **Interpretation, stated:** replay re-evaluates the recorded triggers over immutable memory; it does not re-run ingestion, which would write facts. A tampered result is detected and explained (`aReplayDetectsAChangedResultAndSaysWhatChanged`) |
| **P3-AC-04** Dry-run of a new rule version against 90 days of synthetic history produces a report and zero live findings | **COMPLETE** | **Run R12-C (test report 6.12), 9,000,000 events for one tenant, 90 days, 360 six-hour slices, 24 at a time, on the optimised read path (commit `3fc540d`; harness commit `47055c5`): every assertion passed, BUILD SUCCESS.** 5,448,336 evaluations (5,672,620 trigger facts) in 8,291 s (2.30 h), 657 evaluations a second; 235,306 would-create findings against 235,304 expected by the generator (0 expected-but-unmatched, 2 matched-but-unexpected, both flips within seconds of the window edge and explained, **0 unexplained**); independent oracle **400 of 400**; report identical across 6-hour, 4-hour and single-transaction runs; **zero live mutation** (facts 14,073,562 unchanged; derived conclusions, findings, finding versions and outbox 0 unchanged; audit records +362 = start, 360 slices, finish); `truncated` false; 0 errors. PostgreSQL used a mean of 9 cores; the benchmark JVM a mean of 1.3 cores and 298 MB. **Path to the result, stated plainly.** Mechanism and safety: `ReplayIT` (dry-run reports and touches nothing live; sliced equals single-pass). Scale: 200,000 events passed every assertion; 1,000,000 events passed every assertion after the harness oracle defect was corrected (400 of 400, run again). **The first optimisation-free attempt was stopped at 180 of 360 slices** (322 to 44 evaluations a second, hub fan-in; test report 6.11, retained); the completion pass changed the read path (a predicate on the read and index V019, with an equivalence test against the unrestricted read) and found and fixed a defect on the way (an incoming read of a many-valued relationship collapsed different subjects into one entry). **Two 9M dry-runs were interrupted by an infrastructure failure, not by the product**: R12-A at 80 of 360 slices (13:40) and R12-B at 240 of 360 (16:36), each time every connection to PostgreSQL broke at the same instant and the Docker engine API stopped answering while PostgreSQL itself kept running; they are preserved and classified INTERRUPTED — INFRASTRUCTURE FAILURE and are neither a pass nor a failure of P3-AC-04. The 2 h 38 min history load of R12-A was valid, survived, and was **reused** (copied to a backup volume first; crash recovery clean; 92 B-tree indexes structurally checked; the stored facts, entities and supersessions asserted equal to what the generator re-derives from its seed: 14,073,562, 1,326,275 and 5,273,846) so only the dry-run was rerun. **Caveats:** one tenant, one machine, one application instance, synthetic data; R12-C reached PostgreSQL by the Docker VM's address instead of the localhost port forwarding that failed twice; the dry-run did not checkpoint, so an interruption restarts from slice 1 (follow-up task [PHASE3_FUTURE_DRYRUN_CHECKPOINTING_TASK.md](PHASE3_FUTURE_DRYRUN_CHECKPOINTING_TASK.md), not started); the harness does not assert slice-window contiguity at 9M (shown by the sliced-equals-single-pass tests). Evidence: [benchmarks/r12c-9m-dry-run-complete/](benchmarks/r12c-9m-dry-run-complete/), [r12a](benchmarks/r12a-interrupted-9m-dry-run.md), [r12b](benchmarks/r12b-interrupted-9m-dry-run/) |
| **P3-AC-05** Duplicate events and repeated terminations create no duplicate findings | **COMPLETE** | `SignatureScenarioIT.duplicateEventsAndRepeatedTerminationsNeverCreateASecondFinding` (an exact redelivery is a duplicate; a second event reporting the same termination links to the same finding, which has one identity), `EventIngestionIT` (duplicate delivery, conflicting key), `concurrentDeliveryOfTheSameEventYieldsExactlyOneEvent` (8 threads, one event), `ConcurrentIngestionIT`. Re-observing a fact can add one version to the same finding; it never creates a second finding. The benchmark's 3 percent redelivered duplicates were all recognised |
| **P3-AC-06** Findings carry an explicit freshness statement when an input observed fact is older than the rule's freshness policy | **COMPLETE** | `SignatureScenarioIT.aStaleObservationAddsAFreshnessStatementAndANewVersion`: after three days the finding states in words that the account's state was last observed longer ago than the rule's policy and may have changed, and its confidence falls. Every finding also carries a statement that an observation was within policy. Unit evidence in `RuleEvaluatorTest` |
| **P3-AC-07** Connector health degradation is reflected in finding unknowns within one polling interval | **COMPLETE** | `ConnectorIT.aDegradedSourceShowsUpAsAnUnknownWithinOnePollingCycleAndClearsOnRecovery` and `aSourceThatIsDownIsNeitherPolledNorReadBack`: one cycle that probes a degraded source produces a `SOURCE_DEGRADED` unknown on the open finding (also with no read-back, which exposed and fixed a defect), and recovery removes it. Within one cycle is demonstrated; wall-clock polling in a deployment was not exercised |
| **P3-AC-08** Raw payloads are inaccessible to rule evaluation code paths (SEC-24) | **COMPLETE** (database-enforced, with a stated residual) | **Database boundary (migration V020):** the encrypted payload is in `integration.raw_payload`; the application role (`continuum_app`, which rule evaluation runs as) can insert and **cannot read** it, the worker and provisioner roles cannot read it, and only a separate role `continuum_payload`, on its own connection pool, can read it, one tenant at a time under row-level security (`RawPayloadIsolationIT`: the application role is refused `select`, `update` and `delete` by PostgreSQL and a payload read by the payload role is refused for another tenant; the startup verifier (`DatabaseSecurityVerifier`) refuses to start if either role's privileges drift). **Static and runtime:** an ArchUnit rule allows `intelligence` to depend on exactly one integration service (event identity and type, no payload); `NoRawPayloadAccessInIntelligenceTest` forbids the raw store, cipher and integration SQL in intelligence sources; `Snapshot` exposes no payload method; raw reads need `integration_admin` or `auditor_readonly` and are audited including denials. **Residual limit (stated, category 3, a pilot item):** the payload pool and the application pool live in the same JVM, so code with a reference to the payload pool could still read; only package rules and review keep `intelligence` away from it. A separate process or service for the payload reader would close it and is not built. Not claimed: a KMS, per-tenant keys, mutual TLS (security review section 7) |
| **P3-AC-09** Rule authoring by a non-engineer in under one hour from documentation alone | **NOT VERIFIED** | No session has been held. The guide ([RULE_AUTHORING_GUIDE.md](RULE_AUTHORING_GUIDE.md), whose complete example rule is parsed by a test) and the session procedure with an empty results sheet ([PHASE3_USABILITY_SESSION.md](PHASE3_USABILITY_SESSION.md)) are ready. A person who did not build the system must run it. Prepared for it: a one-command session environment, a task script, a participant task card, a facilitator checklist and an evidence template (`ops/usability/`, [PHASE3_USABILITY_SESSION.md](PHASE3_USABILITY_SESSION.md) section 9); the environment is smoke-tested (`UsabilitySessionEnvironmentIT`), **no participant was simulated, no engineer or Claude acted as a participant, and no result was recorded**. **Smallest remaining work:** one session with a real non-engineer, which only a person can provide |

**Exit gate (PHASE_ROADMAP): "all P3-AC pass; connector contract frozen at v1; approval."** Not met, and not for engineering reasons: **P3-AC-09 is NOT VERIFIED** (a real participant is required), and approval has not been given. The connector contract (v1, read-only; [CONNECTOR_CONTRACT_V1.md](CONNECTOR_CONTRACT_V1.md)) was **frozen by the product owner on 2026-11-13** (CC-1; the tag `connector-contract-v1` goes on the merge commit), and D-7, ADR-019 and CC-2 were decided the same day ([PHASE3_DECISION_REGISTER.md](PHASE3_DECISION_REGISTER.md)).

## 2. The directive's fifteen proposed outcomes

| # | Outcome | Status | Evidence |
|---|---|---|---|
| 1 | Canonical event schema validation | COMPLETE | `EventIngestionIT` (ten refusal codes, versions, unknown attributes and fields), `EnvelopeParser` |
| 2 | Tenant-safe ingestion | COMPLETE | Tenant from token or verified signature only; mismatch refused; `TenantIsolationApiIT` (24 new operations) |
| 3 | Idempotent event processing | COMPLETE | Dedup key, fact idempotency keys, processed-event record, concurrent delivery test |
| 4 | Source provenance preserved | COMPLETE | Every fact carries source, actor and the event id as record reference; exact event-to-fact links |
| 5 | Entity resolution with uncertainty | COMPLETE | `MatchClassifierTest`, `EventIngestionIT` (exact, strong, ambiguous, confirm, reject) |
| 6 | Deterministic rule evaluation | COMPLETE | `RuleEvaluatorTest`, result hashes, replay |
| 7 | Evidence-linked findings | COMPLETE | `SignatureScenarioIT` |
| 8 | Cross-entity consequence analysis | COMPLETE | Paths from account to asset, control, risk, policy and obligation, with unknowns; linkage, not causation |
| 9 | Finding deduplication | COMPLETE | See P3-AC-05 |
| 10 | Conclusion staleness propagation | COMPLETE | Derived `finding_state` facts depend on cited facts; the Phase 2 handler flags them and reassessment follows (`SignatureScenarioIT`) |
| 11 | Deterministic event replay | COMPLETE | See P3-AC-03 |
| 12 | Synthetic termination scenario | COMPLETE | See P3-AC-01 |
| 13 | Concurrent ingestion and failure recovery | COMPLETE | `ConcurrentIngestionIT`, retry and dead-letter tests, benchmark with 8 client threads and no errors |
| 14 | Security and tenant-isolation tests | COMPLETE | [PHASE3_SECURITY_REVIEW.md](PHASE3_SECURITY_REVIEW.md) |
| 15 | Performance against NFR-06 | PARTIAL | See P3-AC-02 and the test report, section 6 |

## 3. Work packages

| WP | Status | Notes |
|---|---|---|
| WP0 plan | Done | [PHASE3_STAGE1_PLAN.md](PHASE3_STAGE1_PLAN.md) |
| WP1 canonical events | Done | Seven person and identity types |
| WP2 durable ingestion | Done | Encrypted, signed, idempotent; entitlement revocation is a documented permanent failure |
| WP3 entity resolution | Done | No merge operation |
| WP4 rule engine | Done | Five rules |
| WP5 change detection and consequences | Done | Time-based evaluation through delayed outbox events |
| WP6 findings, webhooks | Done | Webhooks minimal and restricted |
| WP7 dry-run and replay | Done | Full-volume 9M dry-run completed in run R12-C (P3-AC-04 COMPLETE); two earlier 9M dry-runs interrupted by infrastructure failure and preserved; durable checkpointing is a recorded follow-up |
| WP8 connectors | Done | Synthetic only; read-back records no evidence artefact |
| WP9 security, performance | Done, with measured limits | 10 tenants at the NFR-06 mean rate held for one hour with the parallel worker (P3-AC-02); the dry-run read path now completes 9M events (predicate read, index V019); raw payloads isolated by a database role (V020); policy rollouts audited in the hash chain (V021) |
| WP10 documentation | Done | |

## 4. Known limitations and deferred requirements

**Limits of what was built (details in the security review)**
- Raw payloads are append-only ciphertext outside Phase 2 erasure; one payload key reference serves all tenants; no secrets manager or KMS (SR-16, SR-17).
- Mutual TLS is not implemented for inbound webhooks; HMAC is (SR-15). Webhook rate limiting is per instance.
- DNS rebinding between the destination check and the connection is not stopped in code (SR-20).
- A trusted source-issued identifier links an account to a person without a human (SR-24).
- Rule evaluation is isolated from raw payloads **by the database** for code on the application connection (SR-23 closed to category 3: one JVM holds both pools; see P3-AC-08).
- Entitlement revocation events are recorded as permanent mapping failures; the memory model cannot end a relationship's validity.
- *(Closed in the completion pass)* Policy rollouts are recorded in the hash-chained audit log as well as the insert-only table (SR-19; V021).
- Read-back records an observed fact but no evidence artefact. Connector cursors are in memory.
- The outbox worker is a single application instance (tenant-affine parallel threads inside it); per-partition ordering depends on it (SR-27).
- A dry-run does not checkpoint: an interruption restarts it from slice 1 ([PHASE3_FUTURE_DRYRUN_CHECKPOINTING_TASK.md](PHASE3_FUTURE_DRYRUN_CHECKPOINTING_TASK.md)). The envelope has no causation identifier (CC-2: deferred by the product owner, 2026-11-13). The raw-payload roles script (`ops/db/00-roles.sql`) must be re-run on an existing database before upgrading to V020.
- Confidence is a documented heuristic, not a calibrated probability.

**Requirements not met**
- P3-AC-09 (above). P3-AC-04 and P3-AC-08 are met; P3-AC-02 is met with the limits stated in its row.
- The five-year history benchmark (pilot readiness), concurrent read load during ingestion, a 24-hour soak, multi-instance operation, real connectors.

**Decision status**
- ADR-009 and ADR-015 were approved by the product owner and implemented. ADR-017 and ADR-018 record decisions the product owner approved. ADR-019 was accepted by the product owner on 2026-11-13. **D-7 was accepted on 2026-11-13** for ADRs 001 to 008, 012 and 014 to 016 as a set (ADR-007 and ADR-008 as direction only, implementation in Phase 5).

## 5. Documents delivered or updated

Added in the completion pass: [CONNECTOR_CONTRACT_V1.md](CONNECTOR_CONTRACT_V1.md) (freeze candidate), [PHASE3_DECISION_REGISTER.md](PHASE3_DECISION_REGISTER.md), [PHASE3_AUDIT_MATRIX.md](PHASE3_AUDIT_MATRIX.md), [PHASE3_BUILT_IN_RULES.md](PHASE3_BUILT_IN_RULES.md), [PHASE3_FUTURE_DRYRUN_CHECKPOINTING_TASK.md](PHASE3_FUTURE_DRYRUN_CHECKPOINTING_TASK.md), the interrupted-run records under [benchmarks/](benchmarks/r12a-interrupted-9m-dry-run.md).

New (earlier): [PHASE3_IMPLEMENTATION.md](PHASE3_IMPLEMENTATION.md), [PHASE3_DATABASE_DESIGN.md](PHASE3_DATABASE_DESIGN.md), [PHASE3_SECURITY_REVIEW.md](PHASE3_SECURITY_REVIEW.md),
[PHASE3_TEST_REPORT.md](PHASE3_TEST_REPORT.md), [PHASE3_FUTURE_PERFORMANCE_TASK.md](PHASE3_FUTURE_PERFORMANCE_TASK.md), this report, [RULE_AUTHORING_GUIDE.md](RULE_AUTHORING_GUIDE.md), [PHASE3_USABILITY_SESSION.md](PHASE3_USABILITY_SESSION.md), benchmark outputs under [benchmarks/](benchmarks/r3-steady-nfr06.txt).
Updated: [PHASE3_STAGE1_PLAN.md](PHASE3_STAGE1_PLAN.md), [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md), [SYSTEM_ARCHITECTURE.md](SYSTEM_ARCHITECTURE.md),
[MASTER_PRODUCT_SPEC.md](MASTER_PRODUCT_SPEC.md), [PRODUCT_REQUIREMENTS.md](PRODUCT_REQUIREMENTS.md) (NFR-06 ruling), [PHASE_ROADMAP.md](PHASE_ROADMAP.md) (status only),
[api/openapi.json](api/openapi.json), `CHANGELOG.md`, `README.md`.

## 6. Recommendation

**NOT READY FOR PHASE 3 ACCEPTANCE: specific blockers remain (P3-AC-09 and the final approval), none of them engineering work that can be done without a person.** Phase 3 must not be declared complete while an official criterion is unverified or approvals are outstanding.

What is solid and now closed: the deterministic pipeline works end to end and is reproducible; every event is stored encrypted, processed exactly once and traceable to the finding it produced; replay and dry-run change nothing live; **the full 9,000,000-event dry-run completed with every assertion passing (P3-AC-04)**;
**raw payloads are unreadable by the application role at the database (P3-AC-08)**; policy rollouts are in the tamper-evident audit chain; tenant isolation, authentication, replay protection, SSRF protection and log hygiene are tested; Phase 2 guarantees are unchanged.

What stops acceptance, each with the single next action:

1. **P3-AC-09 NOT VERIFIED.** Next action (human): find one real non-engineer and run one session with `ops/usability/` and [PHASE3_USABILITY_SESSION.md](PHASE3_USABILITY_SESSION.md) section 9; record the result honestly, pass or fail. Nothing was simulated.
2. **Decisions: none outstanding.** D-7, ADR-019, CC-1 (freeze v1) and CC-2 (deferred) were decided on 2026-11-13 and recorded; the freeze tag is placed on the merge commit at the merge.
3. **Approval** of the phase by the product owner, after P3-AC-09 passes.

P3-AC-02 is COMPLETE with stated limits (one hour at 10 tenants, one machine, no 24-hour soak). Security limitations that remain open, with severity and category (1 acceptance blocker, 2 must close before acceptance, 3 deferred pilot blocker), are in [PHASE3_SECURITY_REVIEW.md](PHASE3_SECURITY_REVIEW.md) sections 6 and 7: none is category 1 or 2.

**Closing the remaining items is prepared:** the decisions on one page ([PHASE3_DECISIONS_FOR_APPROVAL.md](PHASE3_DECISIONS_FOR_APPROVAL.md)), a one-page session run sheet ([usability/P3_AC_09_RUNSHEET.md](usability/P3_AC_09_RUNSHEET.md)), a blank contract freeze record ([CONNECTOR_CONTRACT_V1.md](CONNECTOR_CONTRACT_V1.md) section 11) and the acceptance record with every engineering fact filled in and the human items marked OUTSTANDING ([PHASE3_ACCEPTANCE_RECORD.md](PHASE3_ACCEPTANCE_RECORD.md)). The product owner's decisions are now recorded (2026-11-13). It is still NOT READY until a real participant passes P3-AC-09 and the product owner gives the final approval.

Phase 4 has not been started.
