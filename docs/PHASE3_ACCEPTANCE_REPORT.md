# CONTINUUM — Phase 3 Acceptance Report

| Field | Value |
|---|---|
| Document | PHASE3_ACCEPTANCE_REPORT.md |
| Phase | 3: Continuous Change Intelligence |
| Status | **Submitted for review. Phase 3 is NOT declared complete.** Two official criteria are not closed: P3-AC-04 is PARTIAL and P3-AC-09 is NOT VERIFIED. P3-AC-02 is PARTIAL |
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
| **P3-AC-02** Event-to-finding p95 < 5 min at 100,000 events/day synthetic load | **PARTIAL** | Measured through the real endpoint and worker. **10 tenants at the NFR-06 mean rate (11.15 events a second) for ten minutes: event-to-finding p95 129 s, p99 133 s, with no failures.** That window is not a steady state: the measured processing capacity (about 8.5 to 9.3 events a second) is below 11.6, the queue grew throughout (depth up to 2,199, lag up to 83 s), and a longer run would cross five minutes (about 36 minutes, ARITHMETIC). **4 tenants at the same per-tenant rate: event-to-finding p95 0.19 s with a flat queue (outbox lag p95 0.13 s, max depth 5) and no failures, so latency is stable when arrival is within capacity.** The capacity of one worker on this machine is about the mean NFR-06 load of 7 to 8 tenants, **below the pilot's 10**. The measurement is bound by database round trips of about 1.3 ms in this environment (test report 6.3); no 24-hour soak was run. **Smallest remaining work:** reduce queries per outbox row and/or add partition-affine parallel workers, then repeat the 10-tenant run for at least an hour and show a flat queue |
| **P3-AC-03** Replaying the same raw events against the same rule version yields identical findings | **COMPLETE** | `ReplayIT.replayReproducesEveryStoredEvaluationAndEveryFindingExactly`: every stored live evaluation re-evaluated at its stored valid, known and evaluation times has the identical result hash, and every finding's content hash matches; two replays have the same deterministic report hash; nothing live changes. Result hashes are independent of fact order (`RuleEvaluatorTest`, 25 shuffles). **Interpretation, stated:** replay re-evaluates the recorded triggers over immutable memory; it does not re-run ingestion, which would write facts. A tampered result is detected and explained (`aReplayDetectsAChangedResultAndSaysWhatChanged`) |
| **P3-AC-04** Dry-run of a new rule version against 90 days of synthetic history produces a report and zero live findings | **PARTIAL** | The mechanism is proven: `ReplayIT.aDryRunOfANewRuleVersionReportsWhatItWouldFindAndTouchesNothingLive` (report, would-create count, already-live count, samples, sandbox evaluations never linked to a finding, a database check that live finding versions are unchanged). At volume: in the benchmark, a dry-run over one tenant's history of 4,893 events (3,065 trigger facts, 2,638 evaluations, 508 matches) took 32.6 s (80.9 evaluations a second) with zero live finding mutations in every window; the replay of 2,692 evaluations reproduced all of them. **The criterion as decided (90 days at 100,000 events a day, 9,000,000 events for one tenant) was not run.** ARITHMETIC, NOT MEASURED: about 17 hours of evaluation at the measured rate, and about 12 days to create that history at the measured processing rate. **Smallest remaining work:** a bulk history loader that writes events and facts directly (as the Phase 2 loader did for facts) and a multi-hour run, or a product-owner decision on a smaller reference volume |
| **P3-AC-05** Duplicate events and repeated terminations create no duplicate findings | **COMPLETE** | `SignatureScenarioIT.duplicateEventsAndRepeatedTerminationsNeverCreateASecondFinding` (an exact redelivery is a duplicate; a second event reporting the same termination links to the same finding, which has one identity), `EventIngestionIT` (duplicate delivery, conflicting key), `concurrentDeliveryOfTheSameEventYieldsExactlyOneEvent` (8 threads, one event), `ConcurrentIngestionIT`. Re-observing a fact can add one version to the same finding; it never creates a second finding. The benchmark's 3 percent redelivered duplicates were all recognised |
| **P3-AC-06** Findings carry an explicit freshness statement when an input observed fact is older than the rule's freshness policy | **COMPLETE** | `SignatureScenarioIT.aStaleObservationAddsAFreshnessStatementAndANewVersion`: after three days the finding states in words that the account's state was last observed longer ago than the rule's policy and may have changed, and its confidence falls. Every finding also carries a statement that an observation was within policy. Unit evidence in `RuleEvaluatorTest` |
| **P3-AC-07** Connector health degradation is reflected in finding unknowns within one polling interval | **COMPLETE** | `ConnectorIT.aDegradedSourceShowsUpAsAnUnknownWithinOnePollingCycleAndClearsOnRecovery` and `aSourceThatIsDownIsNeitherPolledNorReadBack`: one cycle that probes a degraded source produces a `SOURCE_DEGRADED` unknown on the open finding (also with no read-back, which exposed and fixed a defect), and recovery removes it. Within one cycle is demonstrated; wall-clock polling in a deployment was not exercised |
| **P3-AC-08** Raw payloads are inaccessible to rule evaluation code paths (SEC-24) | **COMPLETE** (with a stated limit) | Static: an ArchUnit rule allows `intelligence` to depend on exactly one integration service (event identity and type, no payload); `NoRawPayloadAccessInIntelligenceTest` forbids the raw store, cipher and integration SQL in any intelligence source. Runtime: `Snapshot` exposes no payload method (`RuleEvaluatorTest`); raw reads need `integration_admin` or `auditor_readonly` and are audited including denials (`EventIngestionIT`). **Limit:** one database role serves all modules, so the database cannot enforce this; isolation is by package boundary and tests (SR-23) |
| **P3-AC-09** Rule authoring by a non-engineer in under one hour from documentation alone | **NOT VERIFIED** | No session has been held. The guide ([RULE_AUTHORING_GUIDE.md](RULE_AUTHORING_GUIDE.md), whose complete example rule is parsed by a test) and the session procedure with an empty results sheet ([PHASE3_USABILITY_SESSION.md](PHASE3_USABILITY_SESSION.md)) are ready. A person who did not build the system must run it. **Smallest remaining work:** one session with a non-engineer |

**Exit gate (PHASE_ROADMAP): "all P3-AC pass; connector contract frozen at v1; approval."** Not met: P3-AC-02 and P3-AC-04 are PARTIAL and P3-AC-09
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
| WP7 dry-run and replay | Done | Full-volume dry-run not run |
| WP8 connectors | Done | Synthetic only; read-back records no evidence artefact |
| WP9 security, performance | Done, with measured limits | Capacity below 10 tenants at the NFR-06 mean rate |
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
- The outbox worker is a single instance and its throughput is the measured limit; per-partition ordering depends on it.
- Confidence is a documented heuristic, not a calibrated probability.

**Requirements not met**
- P3-AC-02 sustained at 10 tenants, P3-AC-04 at full volume, P3-AC-09 (above).
- The five-year history benchmark (pilot readiness), concurrent read load during ingestion, a 24-hour soak, multi-instance operation, real connectors.

**Decision status**
- ADR-009 and ADR-015 were approved by the product owner and implemented. ADR-017 and ADR-018 record decisions the product owner approved. ADR-019 is awaiting acceptance. **D-7 remains open** for ADRs 001 to 008, 012 and 014 to 016 as a set.

## 5. Documents delivered or updated

New: [PHASE3_IMPLEMENTATION.md](PHASE3_IMPLEMENTATION.md), [PHASE3_DATABASE_DESIGN.md](PHASE3_DATABASE_DESIGN.md), [PHASE3_SECURITY_REVIEW.md](PHASE3_SECURITY_REVIEW.md),
[PHASE3_TEST_REPORT.md](PHASE3_TEST_REPORT.md), this report, [RULE_AUTHORING_GUIDE.md](RULE_AUTHORING_GUIDE.md), [PHASE3_USABILITY_SESSION.md](PHASE3_USABILITY_SESSION.md), benchmark outputs under [benchmarks/](benchmarks/r3-steady-nfr06.txt).
Updated: [PHASE3_STAGE1_PLAN.md](PHASE3_STAGE1_PLAN.md), [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md), [SYSTEM_ARCHITECTURE.md](SYSTEM_ARCHITECTURE.md),
[MASTER_PRODUCT_SPEC.md](MASTER_PRODUCT_SPEC.md), [PRODUCT_REQUIREMENTS.md](PRODUCT_REQUIREMENTS.md) (NFR-06 ruling), [PHASE_ROADMAP.md](PHASE_ROADMAP.md) (status only),
[api/openapi.json](api/openapi.json), `CHANGELOG.md`, `README.md`.

## 6. Recommendation

**NOT READY FOR PHASE 3 ACCEPTANCE.** Phase 3 must not be declared complete while an official criterion is unverified.

What is solid: the deterministic pipeline works end to end and is reproducible; every event is stored encrypted, processed exactly once, and
traceable to the finding it produced; replay and dry-run change nothing live; tenant isolation, authentication, replay protection, SSRF
protection and log hygiene are tested; Phase 2 guarantees are unchanged and all Phase 2 tests still pass.

What stops acceptance, with the smallest remaining work:

1. **P3-AC-09 NOT VERIFIED.** Run one usability session with a non-engineer using the procedure provided.
2. **P3-AC-04 PARTIAL.** The full 9,000,000-event dry-run needs a bulk history loader and a multi-hour run, or a product-owner decision on a reference volume.
3. **P3-AC-02 PARTIAL.** Latency is within five minutes in the measured windows, but one worker's capacity here is below 10 tenants at the NFR-06 rate.
   Reduce queries per outbox row and add partition-affine workers, then hold the 10-tenant load for an hour.

Phase 4 has not been started. D-7 remains open.
