# CONTINUUM — Phase 3 Acceptance Report

| Field | Value |
|---|---|
| Document | PHASE3_ACCEPTANCE_REPORT.md |
| Phase | 3: Continuous Change Intelligence |
| Status | **Submitted for review. Phase 3 is NOT declared complete and NOT accepted.** Two official criteria are not closed: **P3-AC-04 is PARTIAL** (the full 9,000,000-event dry-run was started and stopped at 180 of 360 slices) and **P3-AC-09 is NOT VERIFIED** (no real non-engineer session has been held). P3-AC-02 is COMPLETE with stated limits; P3-AC-01, 03, 05, 06, 07 and 08 are COMPLETE |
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
| **P3-AC-04** Dry-run of a new rule version against 90 days of synthetic history produces a report and zero live findings | **PARTIAL** | **Proven:** the mechanism and its safety, `ReplayIT.aDryRunOfANewRuleVersionReportsWhatItWouldFindAndTouchesNothingLive` and `aSlicedParallelDryRunGivesTheSameReportAsOnePassAndChangesNothingLive` (report, would-create and already-live counts, samples, sandbox evaluations never linked to a finding, live finding versions unchanged, the sliced report hash equal to the single-pass hash). **Measured at scale (test report 6.11):** *200,000 events, 90 days, 360 slices, 8 threads: every assertion passed* (5,354 would-create findings = 5,354 independently expected, generator oracle 400 of 400, 0 unexplained discrepancies, report hash equal across 6-hour, 4-hour and single-transaction runs, zero live mutation), 706.7 evaluations a second. *1,000,000 events, 90 days, 360 slices, 8 threads: all 360 slices ran* (1,129 s, 535.4 evaluations a second; 26,175 would-create = 26,175 expected, 0 unexplained discrepancies, facts, findings, finding versions and outbox unchanged), **but that run's own oracle assertion failed (399 of 400)** because of a defect in the harness: the oracle sample included a termination the generator had placed before the window start (143 such terminations exist), which a dry-run over the window never sees. The oracle was corrected afterwards and the 1M run was **not repeated**, so it is not a fully passing run and its determinism check did not execute. A thread comparison on the first five days of that history only (22,970 evaluations, a partial window, not an acceptance run) gave 531, 770, 829 and 994 evaluations a second at 6, 12, 16 and 20 threads. **The criterion as decided (90 days at 100,000 events a day, 9,000,000 events for one tenant) was started and NOT completed.** History loaded with the bulk loader: 9,000,000 events, 662,500 persons, 14,073,562 facts, 5,273,846 supersessions, in 6,893 s. The dry-run (360 slices of 6 hours, 24 at a time) was **stopped at 180 of 360 slices after 7 h 22 min**, with 2,132,441 evaluations, by the product owner's decision. Throughput fell from 322 to 44 evaluations a second (20 slices took 13 minutes at the start and 112 minutes at the end). At the last rate the remaining half would take about 21 hours or more (ARITHMETIC, NOT MEASURED). **Bottleneck, measured on the running database:** PostgreSQL CPU (mean 871 percent of one core, p95 1,253; the application 19 percent of one core). About 20 of 24 sessions ran the same point-in-time fact read of a hub asset: about 12,500 incoming `grants_access_to` facts per asset (a 0.2 percent page sample, approximate), fetched with no predicate filter and two correlated supersession sub-selects per row, repeated for every evaluation, with fan-in growing as the window advances. Indexes exist and statistics were fresh. **At the time of stopping:** facts 14,073,562 (unchanged from the load), live findings 0, outbox 0, run results 0, 181 audited slice commands all SUCCESS. No report hash, oracle comparison or determinism check exists for the 9M history, and none is claimed. The evaluation read path was **not** modified in this closure. **Smallest remaining work:** the scoped performance task in [PHASE3_FUTURE_PERFORMANCE_TASK.md](PHASE3_FUTURE_PERFORMANCE_TASK.md) (predicate pushdown, supersession visibility without per-row sub-selects, shared hub reads, then a 9M rerun including a 1.9-hour reload) |
| **P3-AC-05** Duplicate events and repeated terminations create no duplicate findings | **COMPLETE** | `SignatureScenarioIT.duplicateEventsAndRepeatedTerminationsNeverCreateASecondFinding` (an exact redelivery is a duplicate; a second event reporting the same termination links to the same finding, which has one identity), `EventIngestionIT` (duplicate delivery, conflicting key), `concurrentDeliveryOfTheSameEventYieldsExactlyOneEvent` (8 threads, one event), `ConcurrentIngestionIT`. Re-observing a fact can add one version to the same finding; it never creates a second finding. The benchmark's 3 percent redelivered duplicates were all recognised |
| **P3-AC-06** Findings carry an explicit freshness statement when an input observed fact is older than the rule's freshness policy | **COMPLETE** | `SignatureScenarioIT.aStaleObservationAddsAFreshnessStatementAndANewVersion`: after three days the finding states in words that the account's state was last observed longer ago than the rule's policy and may have changed, and its confidence falls. Every finding also carries a statement that an observation was within policy. Unit evidence in `RuleEvaluatorTest` |
| **P3-AC-07** Connector health degradation is reflected in finding unknowns within one polling interval | **COMPLETE** | `ConnectorIT.aDegradedSourceShowsUpAsAnUnknownWithinOnePollingCycleAndClearsOnRecovery` and `aSourceThatIsDownIsNeitherPolledNorReadBack`: one cycle that probes a degraded source produces a `SOURCE_DEGRADED` unknown on the open finding (also with no read-back, which exposed and fixed a defect), and recovery removes it. Within one cycle is demonstrated; wall-clock polling in a deployment was not exercised |
| **P3-AC-08** Raw payloads are inaccessible to rule evaluation code paths (SEC-24) | **COMPLETE** (with a stated limit) | Static: an ArchUnit rule allows `intelligence` to depend on exactly one integration service (event identity and type, no payload); `NoRawPayloadAccessInIntelligenceTest` forbids the raw store, cipher and integration SQL in any intelligence source. Runtime: `Snapshot` exposes no payload method (`RuleEvaluatorTest`); raw reads need `integration_admin` or `auditor_readonly` and are audited including denials (`EventIngestionIT`). **Limit:** one database role serves all modules, so the database cannot enforce this; isolation is by package boundary and tests (SR-23) |
| **P3-AC-09** Rule authoring by a non-engineer in under one hour from documentation alone | **NOT VERIFIED** | No session has been held. The guide ([RULE_AUTHORING_GUIDE.md](RULE_AUTHORING_GUIDE.md), whose complete example rule is parsed by a test) and the session procedure with an empty results sheet ([PHASE3_USABILITY_SESSION.md](PHASE3_USABILITY_SESSION.md)) are ready. A person who did not build the system must run it. **Smallest remaining work:** one session with a non-engineer |

**Exit gate (PHASE_ROADMAP): "all P3-AC pass; connector contract frozen at v1; approval."** Not met: P3-AC-04 is PARTIAL and P3-AC-09
is NOT VERIFIED. The connector contract (v1, read-only) is implemented and ready to freeze; freezing is for the product owner.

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
| WP7 dry-run and replay | Done | Full-volume dry-run started and stopped at 180 of 360 slices (P3-AC-04 PARTIAL) |
| WP8 connectors | Done | Synthetic only; read-back records no evidence artefact |
| WP9 security, performance | Done, with measured limits | 10 tenants at the NFR-06 mean rate held for one hour with the parallel worker (P3-AC-02); dry-run read path does not scale to 9M events |
| WP10 documentation | Done | |

## 4. Known limitations and deferred requirements

**Limits of what was built (details in the security review)**
- Raw payloads are append-only ciphertext outside Phase 2 erasure; one payload key reference serves all tenants; no secrets manager or KMS (SR-16, SR-17).
- Mutual TLS is not implemented for inbound webhooks; HMAC is (SR-15). Webhook rate limiting is per instance.
- DNS rebinding between the destination check and the connection is not stopped in code (SR-20).
- A trusted source-issued identifier links an account to a person without a human (SR-24).
- Rule evaluation is isolated from raw payloads by package boundary and tests, not by the database (SR-23).
- Entitlement revocation events are recorded as permanent mapping failures; the memory model cannot end a relationship's validity.
- Policy rollouts are recorded in an insert-only table, not the hash chain (SR-19).
- Read-back records an observed fact but no evidence artefact. Connector cursors are in memory.
- The outbox worker is a single application instance (tenant-affine parallel threads inside it); per-partition ordering depends on it (SR-27).
- The dry-run read path does not scale to the 9,000,000-event history: see P3-AC-04 and [PHASE3_FUTURE_PERFORMANCE_TASK.md](PHASE3_FUTURE_PERFORMANCE_TASK.md).
- Confidence is a documented heuristic, not a calibrated probability.

**Requirements not met**
- P3-AC-04 at full volume (stopped at 180 of 360 slices) and P3-AC-09 (above). P3-AC-02 is met with the limits stated in its row.
- The five-year history benchmark (pilot readiness), concurrent read load during ingestion, a 24-hour soak, multi-instance operation, real connectors.

**Decision status**
- ADR-009 and ADR-015 were approved by the product owner and implemented. ADR-017 and ADR-018 record decisions the product owner approved. ADR-019 is awaiting acceptance. **D-7 remains open** for ADRs 001 to 008, 012 and 014 to 016 as a set.

## 5. Documents delivered or updated

New: [PHASE3_IMPLEMENTATION.md](PHASE3_IMPLEMENTATION.md), [PHASE3_DATABASE_DESIGN.md](PHASE3_DATABASE_DESIGN.md), [PHASE3_SECURITY_REVIEW.md](PHASE3_SECURITY_REVIEW.md),
[PHASE3_TEST_REPORT.md](PHASE3_TEST_REPORT.md), [PHASE3_FUTURE_PERFORMANCE_TASK.md](PHASE3_FUTURE_PERFORMANCE_TASK.md), this report, [RULE_AUTHORING_GUIDE.md](RULE_AUTHORING_GUIDE.md), [PHASE3_USABILITY_SESSION.md](PHASE3_USABILITY_SESSION.md), benchmark outputs under [benchmarks/](benchmarks/r3-steady-nfr06.txt).
Updated: [PHASE3_STAGE1_PLAN.md](PHASE3_STAGE1_PLAN.md), [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md), [SYSTEM_ARCHITECTURE.md](SYSTEM_ARCHITECTURE.md),
[MASTER_PRODUCT_SPEC.md](MASTER_PRODUCT_SPEC.md), [PRODUCT_REQUIREMENTS.md](PRODUCT_REQUIREMENTS.md) (NFR-06 ruling), [PHASE_ROADMAP.md](PHASE_ROADMAP.md) (status only),
[api/openapi.json](api/openapi.json), `CHANGELOG.md`, `README.md`.

## 6. Recommendation

**NOT READY FOR PHASE 3 ACCEPTANCE.** Phase 3 must not be declared complete while an official criterion is unverified.

What is solid: the deterministic pipeline works end to end and is reproducible; every event is stored encrypted, processed exactly once, and
traceable to the finding it produced; replay and dry-run change nothing live; tenant isolation, authentication, replay protection, SSRF
protection and log hygiene are tested; Phase 2 guarantees are unchanged and all Phase 2 tests still pass.

What stops acceptance, with the smallest remaining work:

1. **P3-AC-09 NOT VERIFIED.** Run one usability session with a real non-engineer using the procedure provided and the session environment
   (`-Pusability`, [PHASE3_USABILITY_SESSION.md](PHASE3_USABILITY_SESSION.md)). Nothing has been simulated or recorded.
2. **P3-AC-04 PARTIAL.** The full 9,000,000-event dry-run was stopped at 180 of 360 slices because the evaluation read path degrades with hub fan-in
   (322 to 44 evaluations a second). Smallest remaining work: the scoped task in [PHASE3_FUTURE_PERFORMANCE_TASK.md](PHASE3_FUTURE_PERFORMANCE_TASK.md),
   then a complete 9M rerun, or a product-owner decision on a reference volume (the 200,000-event run passed every assertion; the 1,000,000-event run needs a rerun with the corrected oracle to count as passing).

P3-AC-02 is closed as COMPLETE with stated limits (one hour at 10 tenants, one machine, no 24-hour soak). Security limitations that remain open and
their severity, impact and remediation are in [PHASE3_SECURITY_REVIEW.md](PHASE3_SECURITY_REVIEW.md) section 6; none blocks the synthetic acceptance
criteria, several block a pilot.

Phase 4 has not been started. D-7 remains open.
