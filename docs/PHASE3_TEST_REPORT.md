# CONTINUUM — Phase 3 Test Report

| Field | Value |
|---|---|
| Document | PHASE3_TEST_REPORT.md |
| Status | Records commands that were executed and their actual results. Updated in the completion pass (sections 2 to 4, 6.12, 7 to 9); section 6.11 is retained as the historical record |
| Related | [PHASE3_ACCEPTANCE_REPORT.md](PHASE3_ACCEPTANCE_REPORT.md), [PHASE3_SECURITY_REVIEW.md](PHASE3_SECURITY_REVIEW.md), [PHASE2_TEST_REPORT.md](PHASE2_TEST_REPORT.md) |

Every number here was produced by a command run on the machine described below and copied from its output. Nothing is
estimated unless it is labelled **ARITHMETIC, NOT MEASURED**. Where something was not tested, it says so.

---

## 1. Environment

| Item | Value |
|---|---|
| Machine | One Windows 11 Home workstation, 12 logical CPUs |
| Java and build | JDK 21.0.11 (the default `java` on the PATH is 25; the build uses `JAVA_HOME`), Apache Maven 3.9, Spring Boot 4.1.2 |
| Database | PostgreSQL 16.4 in a Docker container (Docker Desktop, 3.5 GiB of memory for the VM), started by Testcontainers. `shared_buffers` 128 MB, `work_mem` 4 MB, `max_connections` 100, `effective_cache_size` 4 GB, `wal_level` replica, `synchronous_commit` on. The test container runs with `fsync` off, as in Phase 2 |
| Application roles in the tests | `continuum_app` (non-owner, non-superuser), `continuum_worker` (outbox only), `continuum_provisioner`. A superuser connection is used only to inspect storage and simulate tampering, never by the application |
| Outbox worker | One application instance. Batch size 100, poll interval 1 s in production configuration, six tenant-affine threads (`continuum.outbox.parallelism`). The worker keeps claiming batches while a full batch comes back |
| Identity provider | None. Tokens are signed locally; one test class serves a discovery document and keys from a local stand-in |
| Data | Synthetic only |

## 2. Commands and results

| # | Command | Result |
|---|---|---|
| 1 | `mvn -B clean verify` (JDK 21, Docker running; full build: compile, unit tests, Spotless check, SpotBugs, packaging, integration tests). **Run once, on the committed code of the completion branch (`phase3-completion`, after the benchmark runs, on an idle machine), with no source change after it; only documentation changed afterwards** | **BUILD SUCCESS**, 11 min 41 s, finished 2026-11-13 19:29 (+05:30). Unit and architecture tests: **178 run, 0 failures, 0 errors, 0 skipped**. Integration tests: **248 run, 0 failures, 0 errors, 0 skipped**. **Total 426 tests** (406 at the start of the completion pass, 20 added). ArchUnit: **24 rules passing**. SpotBugs: **BugInstance size is 0**. Spotless check passed (225 files clean) |
| 1a | `FullVolumeDryRunIT` at 200,000, 1,000,000 and 9,000,000 events on the optimised code (`-Pbenchmark`, frozen copy of the working tree, one at a time) | 200,000: PASS; 1,000,000 (corrected oracle): PASS; **9,000,000: run R12-A interrupted (infrastructure), run R12-B interrupted (infrastructure), run R12-C PASS, 360 of 360 slices, every assertion**. Section 6.12 and `docs/benchmarks/r12*` |
| 2 | `mvn -B -o -q spotless:apply` (before the build) | Applied; no remaining formatting differences |
| 3 | `mvn -B verify -Pbenchmark -Dbench.phases=... -Dbench.tenants=... -Dbench.worker=drain` (four runs plus the round-trip probe, from a frozen copy of the project, one at a time) | Outputs in section 6 and under `docs/benchmarks/`; the benchmark is tagged and excluded from the normal build |
| 4 | `python tools/test_summary.py` (earlier build); the final tables in sections 3 and 4 were produced from the per-class lines of `scan-output/verify-final.log` | Totals above |
| 5 | `mvn -B verify -Pusability -Dit.test=UsabilitySessionEnvironmentIT` (a 44-second smoke run of the P3-AC-09 session environment, not part of the build, no participant) | The environment started (`SESSION ENVIRONMENT READY`), wrote its four files, `GET /api/v1/intelligence/findings` with the generated token returned two findings of `R-ACCESS-001` (the seeded leavers with enabled accounts, one CRITICAL and one HIGH), the same request without a token returned 401, and the environment stopped when the STOP file appeared. This validates the environment only; **it is not a usability session** |

Output of the final build is kept in `scan-output/verify-final.log` (not committed). The `ERROR` lines in that log are expected: they come from tests that
deliberately make handlers fail (dead-letter tests) and from production-profile start-up guard tests that must refuse to start.

Limits of the scans: dependency advisories were not rescanned in this phase (no dependency was added; the Guava pin from Phase 2
stands). SpotBugs runs on main code only.

## 3. Unit and architecture tests (no Docker)

| Class | Tests | Failures | Errors | Skipped | Time (s) |
|---|---:|---:|---:|---:|---:|
| ArchitectureTest | 24 | 0 | 0 | 0 | 5.0 |
| NoHardcodedSecretsTest | 5 | 0 | 0 | 0 | 0.4 |
| NoMutationSqlTest | 2 | 0 | 0 | 0 | 0.2 |
| NoRawPayloadAccessInIntelligenceTest | 3 | 0 | 0 | 0 | 0.2 |
| integration.PayloadCipherTest | 6 | 0 | 0 | 0 | 0.4 |
| intelligence.RuleEvaluatorTest | 14 | 0 | 0 | 0 | 1.0 |
| intelligence.RuleParserTest | 14 | 0 | 0 | 0 | 0.1 |
| memory.MatchClassifierTest | 7 | 0 | 0 | 0 | 0.0 |
| memory.app.ValueCodecTest | 3 | 0 | 0 | 0 | 0.0 |
| memory.domain.FactContentHashTest | 3 | 0 | 0 | 0 | 0.0 |
| memory.domain.FactResolverTest | 11 | 0 | 0 | 0 | 0.1 |
| memory.domain.PrecedenceRuleTest | 37 | 0 | 0 | 0 | 0.1 |
| memory.domain.ValidPeriodTest | 6 | 0 | 0 | 0 | 0.0 |
| platform.ProductionGuardsTest | 6 | 0 | 0 | 0 | 1.0 |
| platform.audit.internal.AuditHasherTest | 5 | 0 | 0 | 0 | 0.0 |
| platform.audit.internal.CanonicalJsonTest | 7 | 0 | 0 | 0 | 0.0 |
| platform.authz.internal.PolicyEvaluatorTest | 11 | 0 | 0 | 0 | 0.0 |
| platform.config.ContinuumPropertiesTest | 5 | 0 | 0 | 0 | 0.7 |
| platform.security.LogSanitiserTest | 3 | 0 | 0 | 0 | 0.0 |
| platform.security.ProductionJwtDecoderTest | 6 | 0 | 0 | 0 | 3.6 |
| **Total** | **178** | **0** | **0** | **0** | **12.9** |

## 4. Integration tests on real PostgreSQL

| Class | Tests | Failures | Errors | Skipped | Time (s) |
|---|---:|---:|---:|---:|---:|
| integration.ConcurrentIngestionIT | 2 | 0 | 0 | 0 | 51.9 |
| integration.ConnectorIT | 6 | 0 | 0 | 0 | 10.6 |
| integration.EventIngestionIT | 18 | 0 | 0 | 0 | 8.5 |
| integration.PipelineSecurityIT | 3 | 0 | 0 | 0 | 2.7 |
| integration.RawPayloadIsolationIT | 8 | 0 | 0 | 0 | 1.5 |
| integration.WebhookIngestionIT | 8 | 0 | 0 | 0 | 10.8 |
| intelligence.BuiltInRulesIT | 5 | 0 | 0 | 0 | 6.4 |
| intelligence.PredicateReadEquivalenceIT | 4 | 0 | 0 | 0 | 73.7 |
| intelligence.ReplayIT | 5 | 0 | 0 | 0 | 26.1 |
| intelligence.SignatureScenarioIT | 6 | 0 | 0 | 0 | 9.4 |
| intelligence.WebhookDeliveryIT | 8 | 0 | 0 | 0 | 13.1 |
| memory.BitemporalQueryIT | 12 | 0 | 0 | 0 | 2.6 |
| memory.BitemporalReferenceModelIT | 2 | 0 | 0 | 0 | 251.2 |
| memory.ErasureIT | 13 | 0 | 0 | 0 | 8.0 |
| memory.FactEventsOutboxIT | 2 | 0 | 0 | 0 | 0.4 |
| memory.FactWriteIT | 29 | 0 | 0 | 0 | 9.4 |
| memory.ImmutabilityIT | 9 | 0 | 0 | 0 | 3.0 |
| memory.StalenessIT | 7 | 0 | 0 | 0 | 40.6 |
| platform.ApiIT | 15 | 0 | 0 | 0 | 4.0 |
| platform.AuditIT | 18 | 0 | 0 | 0 | 19.2 |
| platform.DatabaseSecurityIT | 6 | 0 | 0 | 0 | 4.0 |
| platform.MigrationAndPrivilegeIT | 3 | 0 | 0 | 0 | 0.1 |
| platform.OpenApiContractIT | 4 | 0 | 0 | 0 | 11.3 |
| platform.OutboxDrainIT | 1 | 0 | 0 | 0 | 3.7 |
| platform.OutboxIT | 16 | 0 | 0 | 0 | 3.5 |
| platform.OutboxParallelIT | 1 | 0 | 0 | 0 | 4.1 |
| platform.PolicyRolloutAuditIT | 2 | 0 | 0 | 0 | 0.6 |
| platform.PolicyRolloutIT | 6 | 0 | 0 | 0 | 1.7 |
| platform.ProductionAudienceJarIT | 3 | 0 | 0 | 0 | 25.3 |
| platform.ProductionJarIT | 1 | 0 | 0 | 0 | 8.8 |
| platform.ProvisioningIT | 7 | 0 | 0 | 0 | 0.7 |
| platform.TenantIsolationApiIT | 2 | 0 | 0 | 0 | 8.0 |
| platform.TenantIsolationIT | 16 | 0 | 0 | 0 | 3.9 |
| **Total** | **248** | **0** | **0** | **0** | **628.9** |

All reports: **426 tests (178 unit and architecture, 248 integration), 0 failed or errored.**

### 4.1 What the new test classes prove

| Class (tests) | Proves |
|---|---|
| `EventIngestionIT` (18) | Encrypted at rest with a 96-bit nonce and key reference; provenance (source, actor, record reference); duplicates and conflicting keys; tenant taken from the token only; connector scopes and the registered-actor rule; forged, expired and missing tokens stored nothing; suspended sources; ten refusal codes recorded without payload; exact, strong and ambiguous identity matches; late events; entitlement revocation as a permanent failure; transient failure, retry, recovery and dead letters; raw payload access by role with every attempt audited; concurrent identical delivery yields one event |
| `WebhookIngestionIT` (8) | HMAC acceptance; bad signature, tampered body, stale and future timestamps, unknown tenant and source, and suspended source are indistinguishable 401s with nothing stored; a bearer token is no substitute; another tenant's secret fails; in-window replay is a duplicate and out-of-window is refused; rotation without downtime; no sending for another source; rate limiting |
| `SignatureScenarioIT` (6) | The signature scenario end to end through HTTP and the outbox: finding with event, facts, paths, rule version, unknowns and freshness; duplicate and repeated terminations create one finding; stale observation adds a freshness statement; clearing is never "resolved"; recurrence is a new linked episode; missing governance links become explicit unknowns |
| `BuiltInRulesIT` (5) | The other four rules; delayed time-based evaluation without any event; rule versioning and activation |
| `ReplayIT` (5) | Replay reproduces every evaluation and finding; a tampered result is detected and explained; a dry-run reports and changes nothing live; a sliced parallel dry-run (3 hours by 4 and 5 hours by 2) gives the same report hash as one pass and changes nothing live; refusals |
| `OutboxParallelIT` (1) | Tenant-affine parallel worker: 4 tenants of 20 interleaved events, parallelism 4; each tenant's events are processed in order, each under its own tenant context |
| `ConnectorIT` (6) | Read-only contract; polled scenario is idempotent; read-back catches a change no event announced; a degraded or down source shows up as an unknown and clears on recovery |
| `WebhookDeliveryIT` (8) | Signed delivery with idempotency key; retry with backoff; give-up; redirects not followed; disabled subscription; blocked at delivery when the host resolves to loopback; forbidden destinations refused; rotated secret used |
| `ConcurrentIngestionIT` (2) | 80 distinct events from 8 threads each accepted and normalised once; events for the same person in any arrival order give the same history |
| `PipelineSecurityIT` (3) | Audit chain valid across the pipeline; no personal content in audit or logs; no key, secret, token or payload in the logs; no readable name in the outbox, audit, processing log or rejections |
| `PolicyRolloutIT` (6) | Versioned, idempotent, recorded rollout; earlier versions untouched; other tenants unaffected; the application role cannot run it; a rolled-out permission takes effect on the next request |
| `OutboxDrainIT` (1) | A backlog is cleared without waiting a poll interval per batch |
| `RawPayloadIsolationIT` (8) | **P3-AC-08, at the database.** With raw SQL on real connections: the application role is refused SELECT, COUNT, UPDATE and DELETE on `integration.raw_payload`; the payload role reads only its tenant's rows and has no other privilege; the worker and provisioner roles are refused; rule versions, evaluations and findings cannot be changed by the application role; the startup verifier refuses a drifted privilege model |
| `PredicateReadEquivalenceIT` (4) | The predicate read returns exactly what the unrestricted read returns, for every entity, direction, valid time, known time and predicate (more than 1,000 comparisons) on a hub of 41 and 401 grants, with supersessions, an ended and a late control, and a second tenant; the stored rule gives identical outcome, hash, cited facts and trace; the restricted read uses the new index and examines 3 index entries |
| `PolicyRolloutAuditIT` (2) | A rollout is a record in the hash-chained audit log (operator, versions, rules added, SHA-256 of the reason) and the chain verifies |
| `FactEventsOutboxIT` (2) | `fact.recorded` and `fact.superseded` are in the outbox keyed by the fact; a failed write leaves neither the fact nor an event |
| `TenantIsolationApiIT`, `OpenApiContractIT`, `MigrationAndPrivilegeIT` (now 001 to 021), `ProvisioningIT` (81 template rules) | Extended, not relaxed (section 8) |

New unit tests: `EnvelopeParser` and `PayloadCipherTest` (6), `MatchClassifierTest` (7), `RuleParserTest` (14, including that every
complete rule in the authoring guide parses), `RuleEvaluatorTest` (14), `ProductionGuardsTest` (6),
`NoRawPayloadAccessInIntelligenceTest` (3), twelve new `ArchitectureTest` rules (24 in all).

## 5. Evidence printed by the tests

- **P3-AC-08 (static):** the source scan reports zero mentions of the raw event store, cipher or integration SQL in the
  intelligence package, and the only `integration` import in it is the provenance service.
- **OpenAPI:** `P2-AC-09 evidence: 42 of 42 operations covered by contract tests`. 24 new paths; the 13 Phase 2 paths and all Phase 2
  schemas are unchanged.
- **Cross-tenant coverage:** the discovered-endpoint test found every mapped endpoint and every one has a case (a new endpoint
  without one fails the build).

## 6. Performance and amplification (NFR-06, WP9)

> **Update after the acceptance-closure sprint.** Sections 6.1 to 6.8 were measured with the single-threaded outbox worker and
> are kept as the history of the investigation. Their statement that one worker's capacity is below 10 tenants is **superseded**
> by sections 6.9 to 6.11, measured with the tenant-affine parallel worker (commit `e70ebc7`).

**100,000 events a day per tenant is an ingestion rate**, about 1.16 events a second. The benchmark pushes synthetic events through
the real HTTP endpoint and the real outbox worker and measures what happens. It never assumes one event is one fact. The event mix
is a **synthetic assumption**: 40 percent account state changes, 25 percent entitlement grants, 20 percent employment changes, 6
percent joiners (each with an account and a grant), 5 percent terminations, about 3 percent redelivered duplicates and 1 percent
invalid events. Tenants have unequal shares on purpose. The harness is `IngestionBenchmarkIT` (`-Pbenchmark`); runs came from a
frozen copy of the project, one at a time.

### 6.1 Runs

| Measurement | Burst, one batch a second (before the throughput changes) | Burst, backlog drained as fast as possible | Steady, 10 tenants at the NFR-06 mean rate | Steady, 4 tenants at the NFR-06 mean rate |
|---|---:|---:|---:|---:|
| Events accepted (duplicates, invalid) | 3849 (109, 42) | 9644 (256, 101) | 6689 (180, 75) | 2679 (78, 21) |
| Send phase | 24.8 s | 59.7 s | 599.9 s | 599.9 s |
| **Accepted rate** | **155.02 events/s** | **161.52 events/s** | **11.15 events/s** | **4.47 events/s** |
| Time to drain after the last request | 552.4 s | 1072.3 s | 116.5 s | 0.5 s |
| **Sustained end to end (accept to processed)** | **6.67 events/s** (576098/day) | **8.52 events/s** (736078/day) | **9.34 events/s** (806769/day) | **4.46 events/s** (385519/day) |
| HTTP acknowledge latency p50 / p95 / p99 | 46.60 / 70.87 / 93.71 ms | 45.17 / 66.80 / 86.08 ms | 26.99 / 38.13 / 48.60 ms | 26.04 / 34.15 / 40.71 ms |
| Event to normalised p50 / p95 / p99 | not comparable (priming included) | 256.79 / 464.57 / 483.44 s | 30.90 / 66.42 / 70.38 s | 0.07 / 0.12 / 0.13 s |
| **Event to finding (terminations) p50 / p95 / p99 / max** | **304.76 / 465.52 / 527.10 / 527.10 s** (n=94) | **599.59 / 929.13 / 1006.94 / 1008.64 s** (n=246) | **63.51 / 129.09 / 132.61 / 134.56 s** (n=211) | **0.15 / 0.19 / 0.22 / 0.22 s** (n=84) |
| Outbox lag (oldest due event) p50 / p95 / max | 263.45 / 303.70 / 313.89 s | 494.30 / 572.85 / 578.68 s | 44.65 / 79.11 / 83.05 s | 0.03 / 0.13 / 0.21 s |
| Outbox queue depth p95 / max | 7058.00 / 7287.00 | 17888.00 / 18436.00 | 2084.00 / 2199.00 | 3.00 / 5.00 |
| **Facts per accepted event (all facts)** | **1.454** | **1.494** | **1.525** | **1.507** |
| Outbox rows / audit records per event | 3.05 / 4.09 | 3.10 / 4.14 | 3.19 / 4.23 | 3.18 / 4.22 |
| Database growth per event | 9649.9 bytes (920.3 MB per 100,000) | 9684.5 bytes (923.6 MB per 100,000) | 9719.2 bytes (926.9 MB per 100,000) | 9433.5 bytes (899.6 MB per 100,000) |
| Failures, retries, dead events | 0 errors; 0 retries; 0 dead | 0 errors; 0 retries; 0 dead | 0 errors; 0 retries; 0 dead | 0 errors; 0 retries; 0 dead |

All runs: 8 client threads over HTTP to the real endpoint with a bearer token carrying the connector scopes; one outbox worker; a primed population of 100 persons with accounts per tenant that is **not** part of the measured window; the measured window is the stream that follows. Events per tenant are unequal on purpose (shares 1, 1/2, 1/3 and so on). The steady runs pace requests at the stated per-tenant rate; the burst runs send as fast as the server accepts. No transport or server errors occurred in any run.

The first run used the Phase 2 worker as it was (one batch of 100 per second) and an earlier version of the harness whose event-to-normalised percentiles included the priming events, so those percentiles are not compared. Its other figures are valid. It is shown as the starting point; the throughput changes made afterwards are described in 6.5.

### 6.2 What the measurements say

**Ingestion is not the constraint; processing is.** The endpoint acknowledged about 161.52 events a second (66.80 ms at p95) while the processing worker handled about 8.52 to 9.34 events a second end to end. An accepted event is durable at once, so a backlog is safe, but it delays findings. The backlog is visible as outbox lag.

**The NFR-06 mean rate is about 1.16 events a second per tenant.** At that rate with 10 tenants (11.6 events a second) the arrival rate was 11.15 events a second and the measured processing capacity was about 9.34. The queue therefore grew throughout the ten minutes (depth up to 2199.00, lag up to 83.05 s) and was cleared 116.5 s after the last request. In that window the event-to-finding **p95 was 129.09 s and p99 132.61 s, below the five-minute limit**. **This is not a steady state:** the arrival rate exceeded capacity, so a longer run would eventually exceed five minutes. ARITHMETIC, NOT MEASURED: the lag grew by roughly 83.05 s in ten minutes, which implies the five-minute limit would be crossed after about 36 minutes of the same load.

**Within capacity the latency is stable.** With 4 tenants at the same per-tenant rate (4.47 events a second arriving, against about 8.52 of capacity) the queue did not grow: outbox lag p95 0.13 s (max 0.21 s), event-to-finding p95 0.19 s and p99 0.22 s.

**Measured capacity of one worker on this machine: about 8.52 to 9.34 events a second, which is the mean NFR-06 load of about 7 to 8 tenants.** It is **below** the pilot's 10 tenants. This is the principal performance finding of Phase 3.

### 6.3 Why the worker is slow, and what was and was not done

The database is a container behind Docker Desktop's port forwarding, and the worker runs a sequence of dependent queries for each outbox row. During the runs both the application process and the database used a small fraction of their CPU: the worker was waiting on round trips. Database round trip (select 1, application connection, n=3000): p50=1.283 ms  p95=1.894 ms  p99=2.455 ms  max=28.065 ms. About 20 to 30 outbox rows a second were processed, so each row costs roughly 35 to 50 ms, which is on the order of tens of round trips. The structural fix is fewer queries per row, more parallelism, or a database closer to the application; the absolute figures here depend on this environment and should not be read as production capacity in either direction.

Changes made after the first run: a per-transaction authorisation memo, a cache of parsed rules, an early exit for facts no active rule listens to, and a worker that keeps claiming batches while a full batch comes back. They improved sustained processing from 6.67 to about 8.52 events a second (the first run used the older harness). Parallel workers with partition affinity (to keep per-partition ordering) and a smaller per-event query count are the next levers; neither was built, and a message broker was not introduced.

### 6.4 Facts per event (measured, not assumed)

| Canonical type | Events | Mapped facts | Facts per event |
|---|---:|---:|---:|
| `identity.account.created` | 388 | 1552 | 4.000 |
| `identity.account.entitlement_changed` | 1864 | 1866 | 1.001 |
| `identity.account.state_changed` | 2537 | 2537 | 1.000 |
| `person.employment.changed` | 1208 | 1208 | 1.000 |
| `person.employment.started` | 388 | 1940 | 5.000 |
| `person.employment.terminated` | 304 | 608 | 2.000 |

**Overall in the measured window: 1.525 facts per accepted event** (10204 facts created for 6689 events, including the derived finding conclusions). The mix of event types is a synthetic assumption, so the overall ratio is only as good as that mix; the per-type ratios are properties of the mappings. The measured ratio was 1.494 in the burst run and 1.525 in the steady run.

Other amplification, per accepted event: **3.19 outbox rows** and **4.23 audit records**, because every handler is its own audited command.

### 6.5 Database growth (steady run, measured)

| Table | Growth (bytes) | Per event |
|---|---:|---:|
| `integration.raw_event` | 6373376 | 952.8 |
| `integration.event_processing` | 3530752 | 527.8 |
| `integration.event_fact_link` | 2080768 | 311.1 |
| `memory.fact` | 6676480 | 998.1 |
| `memory.fact_supersession` | 1507328 | 225.3 |
| `memory.entity` | 237568 | 35.5 |
| `memory.identity_key` | 548864 | 82.1 |
| `memory.entity_match` | 131072 | 19.6 |
| `memory.conclusion_dependency` | 679936 | 101.6 |
| `intelligence.evaluation` | 4972544 | 743.4 |
| `intelligence.finding` | 204800 | 30.6 |
| `intelligence.finding_version` | 1523712 | 227.8 |
| `platform.outbox` | 12271616 | 1834.6 |
| `platform.audit_record` | 19947520 | 2982.1 |
| `platform.processed_event` | 4325376 | 646.6 |
| **Total of the listed tables** | **65011712** | **9719.2 bytes (926.9 MB per 100,000 events)** |

More than half of the growth is operational (the outbox, the audit chain and the processed-event record: roughly 5 KB an event), not memory. Retention or partitioning of those three tables is a pilot-readiness need.

### 6.6 Dry-run and replay at the measured volume (P3-AC-04)

### Dry-run and replay over this run's history (one tenant: 4893 events)
Dry-run of R-ACCESS-001: 3065 trigger facts considered, 2638 evaluations, 508 matches in 32.6 s -> 80.9 evaluations/s, 12.35 ms per evaluation. Live finding versions unchanged in every window.
ARITHMETIC, NOT MEASURED: 9,000,000 events (90 days at 100,000/day) at 0.626 trigger facts per event would take about 16.7 hours at this single-tenant rate.
Replay of R-ACCESS-001: 2692 stored evaluations re-evaluated in 38.7 s (69.5/s); identical=2692 different=0; finding content checked=168 identical=168.

**What was tested:** a dry-run of one rule over the history created by the run (one tenant, 4,893 events, 3,065 trigger facts), with zero live finding mutations in every window, and a replay that reproduced every stored evaluation and every finding. **What was not tested:** 90 days at 100,000 events a day, which is 9,000,000 events for one tenant. At the measured rate that is about 17 hours of evaluation alone, and at the measured ingestion-to-processing rate it would take about 12 days to create the history. The full-volume dry-run was therefore **not run**; the criterion is reported PARTIAL with the volume actually tested, and not weakened.

### 6.7 Pilot-readiness sizing from the measured ratio (ARITHMETIC, NOT MEASURED)

The product owner ruled that the five-year history test belongs to pilot readiness and must use the resulting data volume. From the measured figures: 100,000 events a day for five years is 182,500,000 events per tenant. At the measured 1.525 facts per event that is about **278 million facts per tenant**, roughly 250 times the 1.1 million per tenant of the Phase 2 history benchmark, and at the measured growth of about 9.5 KB per event about **1.8 TB per tenant** including the operational tables. Ten tenants multiply that by ten. This sizing is arithmetic from one synthetic mix and one run; it is the input for the pilot-readiness benchmark, not a result.

### 6.8 What this does and does not show

- **Shows:** the real ingestion path accepts and durably stores events at about 160 a second; every accepted event is processed exactly once with no failures or dead letters under load; the facts-per-event ratio and growth per event; event-to-finding latency at the NFR-06 mean rate for 4 tenants (stable) and 10 tenants (within the limit for a ten-minute window).
- **Does not show:** sustained operation of 10 tenants at the NFR-06 rate (capacity is below it here); behaviour over 24 hours; multi-instance operation; concurrent read load during ingestion (the Phase 2 harness measures reads separately); production hardware; the five-year history; real event mixes.
- **One machine, one database container, synthetic events.** Absolute numbers depend on this hardware and on the Docker port forwarding.


### 6.9 The parallel worker and the one-hour, 10-tenant run (P3-AC-02)

**Where the time went (statement profile, `pg_stat_statements`, 9,595 outbox rows):** 33.6 statements per outbox row including
ingestion traffic. The largest per-row costs were the audit-chain advisory lock (2.6 calls, 3.5 ms a row in total), the
authorisation reads (about ten per row: roles, rules, grants, policy version) and the audit insert and chain read. The database
spent about 8 ms a row; the worker took 35 to 50 ms a row, so it was **waiting on round trips, not on the database CPU**
(PostgreSQL averaged under half a core). The fix that fits that diagnosis is parallelism, not fewer features.

**Change:** a claimed batch is processed with tenant affinity. Each tenant's events run one after another in claim order on one
thread; different tenants run in parallel (`continuum.outbox.parallelism`, default 6). The claim already allows at most one pending
event per partition key in a batch, tenants share no transaction, so order, idempotency and audit are as before. Pools were sized
for it (application 20, worker 8, two idle). Not changed: the single worker instance (SR-27). Not built: queries per row were not
reduced (the authorisation memo is per transaction; caching policy across transactions would change when a permission takes
effect, which the policy model does not allow silently).

| Measurement | Single thread, 10 tenants, 10 min (6.1) | Six tenant-affine threads, 10 tenants, **60 min** | Six threads, 10 tenants, 20 min with integrity checks |
|---|---:|---:|---:|
| Requests planned (accepted, duplicate, invalid, errors) | 6,944 (6,689, 180, 75, 0) | 41,667 (40,252, 1,056, 359, 0) | 13,889 (13,391, 358, 140, 0) |
| Accepted rate | 11.15 events/s | **11.18 events/s** | 11.16 events/s |
| Drain after the last request | 116.5 s | **0.6 s** | 0.5 s |
| Outbox lag p50 / p95 / max | growing to 83 s | **0.13 / 0.47 / 1.82 s** | 0.10 / 0.41 / 0.97 s |
| Queue depth p95 / max | max 2,199 | **13 / 32** | 11 / 24 |
| Event to finding p50 / p95 / p99 / max | 63.5 / 129.1 / 132.6 / 134.6 s | **0.19 / 0.47 / 0.75 / 1.19 s** (n=1,169) | 0.17 / 0.38 / 0.54 / 0.73 s (n=407) |
| Event to normalised p95 | 66.4 s | 0.20 s | 0.17 s |
| Retries, dead events | 0, 0 | **0, 0** | 0, 0 |
| Facts per accepted event | 1.525 | 1.589 | 1.563 |
| Outbox rows / audit records per event | 3.19 / 4.23 | 3.59 / 4.62 | not compared |
| Database growth per event | 9,719 bytes | 11,011 bytes (1,050 MB per 100,000) | not compared |
| Findings created | n/a | 2,739 | 694 |

**Queue depth over time (60 equal windows of the hour, maximum in each):** between 10 and 32 events in every window, and lag
between 0.4 and 1.8 s in every window, with no upward trend: the queue stayed bounded and flat for the whole hour (the full series
is in `docs/benchmarks/r5-steady-10tenants-1h.txt`). **Resources** (sampled every 30 s, `r5-resources-sampler.txt`): PostgreSQL
container 45 percent of one core on average (p95 59, max 85), 305 MB memory on average (max 569); the application process 23
percent of one core (working set mean 277 MB, max 464 MB). The machine, a 12-thread workstation with a 3.5 GB Docker VM, was far
from saturated. A burst capacity measurement with the parallel worker (10 tenants, 4,000 events in 23.6 s) sustained 26.6 events a
second end to end against 8.5 before.

**Per-tenant throughput.** Accepted events per tenant followed the intended unequal shares (14,091; 7,081; 4,915; 3,676; 3,109;
2,674; 2,241; 2,020; 1,793; 1,652) and every tenant's events were processed (nothing pending at the end, section 6.10). Latency
percentiles were not recorded per tenant, so per-tenant fairness in latency is not separately measured.

**Database connection use** was not instrumented. The run log contains no connection-acquisition or pool timeout error.

### 6.10 Integrity checks after a 10-tenant run (all measured, all zero)

Run after the 20-minute, 10-tenant run, over the whole database:

| Check | Result |
|---|---:|
| Events whose latest status is still RECEIVED or RETRYING (lost or stuck) | 0 |
| Events stored with no processing record | 0 |
| Outbox rows not DONE | 0 |
| Outbox rows that needed more than one attempt | 0 |
| Duplicate events (same tenant, source and dedup key) | 0 |
| Duplicate findings (two first episodes for the same root, rule and type) | 0 |
| Facts whose subject entity is not in the fact's own tenant | 0 |
| Event-to-fact links whose fact is in another tenant than the event | 0 |
| Processed-event records without an outbox row of the same tenant | 0 |
| Ordering violations (a row finished before an earlier row of the same tenant and partition) | 0 |

These queries ran as the database owner (RLS does not apply), and they are in the benchmark harness (`integrityReport`). Ordering and
tenant context under parallelism are also asserted by `OutboxParallelIT` (4 tenants, 20 events each, interleaved).

### 6.11 Dry-run at volume (P3-AC-04): what ran, what passed, and what was stopped

This section supersedes 6.6, which predates the bulk loader and the sliced dry-run. **Its P3-AC-04 conclusion (PARTIAL) is superseded by section 6.12**, which measures the optimised read path and completes the 9,000,000-event run; this section is retained unchanged as the historical record of the unoptimised attempt, the 180-of-360 stop and the failed 1M oracle.

**Tooling (commit `e70ebc7` and later).** `ReplayService.dryRunSliced` runs a dry-run as one audited start command, one audited command per six-hour slice on a thread pool,
and one audited finish command; the bounded API dry-run (100,000 triggers, one transaction) is unchanged. The bulk loader
(`SyntheticOrganisation.loadChangeHistory`) writes facts, entities, relationships and supersessions with `COPY` in exactly the shapes the
normalisation handler writes (no raw events, because rule evaluation reads memory only), from the mix measured in section 6.4, with a fixed seed, an independent
oracle and a generator-side expected-match set. PostgreSQL is tuned for the load only (`max_wal_size` 16 GB, `checkpoint_timeout` 30 min, `synchronous_commit` off,
`full_page_writes` off, `wal_compression` on), then reset, followed by `CHECKPOINT` and `ANALYZE`, so the evaluation runs on the benchmark configuration.
Test: `ReplayIT.aSlicedParallelDryRunGivesTheSameReportAsOnePassAndChangesNothingLive` (3-hour by 4 and 5-hour by 2 slicings equal the single pass; nothing live changes).

| History (one tenant, 90 days, 360 six-hour slices) | 200,000 events | 1,000,000 events | **9,000,000 events** |
|---|---:|---:|---:|
| Facts loaded (per event) | 323,074 (1.615) | 1,592,285 (1.592) | 14,073,562 (1.564) |
| Supersessions / terminations | 115,364 / 10,412 | 579,550 / 52,042 | 5,273,846 / 468,365 |
| Load time (PostgreSQL tuned for load) | 26.1 s | 142.8 s | **6,893.4 s (1.9 h)**, about 2,041 facts a second |
| Database size | 0.22 GB | 1.06 GB | 9.15 GB |
| Threads (parallel slices) | 8 | 8 | 24 (pool 28) |
| Slices completed | 360 of 360 | 360 of 360 | **180 of 360, stopped** |
| Evaluations | 120,893 | 604,484 | 2,132,441 so far |
| Dry-run time / rate | 171.1 s / 706.7 a second | 1,129.1 s / 535.4 a second | 26,567 s so far / 80 a second average, **322 falling to 44** |
| Would-create findings | 5,354 | 26,175 | not produced |
| Generator expectation | 5,354 | 26,175 | not produced |
| Expected-but-unmatched / matched-but-unexpected / unexplained | 0 / 0 / 0 | 0 / 0 / 0 | not produced |
| Independent oracle (400 sampled terminations) | 400 of 400 | **399 of 400, assertion failed** (harness defect, below) | not produced |
| Report hash equal across slicings and the single-transaction run | true | did not execute (the oracle assertion came first) | not produced |
| Live state before and after (facts, derived conclusions, findings, finding versions, outbox) | unchanged | unchanged | unchanged at the stop (below) |
| Audit records added | 362 (360 slices, start, finish) | 362 | 181 slice commands and 1 start, all SUCCESS; no finish (stopped) |

**The 1,000,000-event oracle failure.** The generator placed some terminations before the window start (143 at 1M, 31 at 200k); the sample of 400 included one, which a dry-run
over the window never evaluates. The set-based comparison (all 26,175 expected against all 26,175 matched, in both directions) had 0 unexplained
discrepancies, and the generator expectation counts in-window terminations only. The oracle sample was then restricted to in-window terminations (the earlier gap of 5,354 against 5,366 had
the same cause: 12 pre-window terminations). The corrected oracle was **not** rerun at 1,000,000 events, so that run is recorded as it happened: it did not pass its own test.
The 200,000-event run, which passed every assertion, is the passing evidence for the oracle and for determinism.

**Parallelism comparison (first five days of the 1,000,000-event history only: 22,970 evaluations, a partial window, not an acceptance run).** Six threads 531 evaluations a second,
12 threads 770, 16 threads 829, 20 threads 994 (`docs/benchmarks/r7-dryrun-parallelism-comparison.txt`). These early-window figures flattered the full-window rate, as the next paragraphs show.

**The 9,000,000-event run, stopped by decision at 180 of 360 slices.** It started at 00:59 IST on 13 November, after the load, and was stopped at about 08:28 after 7 hours 22 minutes. Rates between
the application's progress lines (20 slices each): 322, 213, 139, 101, 92, 78, 60, 51 and 44 evaluations a second; the time for 20 slices grew from 13 to 112 minutes
(`docs/benchmarks/r8-fullvolume-9m-progress.txt`, `r8-fullvolume-9m-stopped.txt`). At the last rate the remaining 180 slices would take about 21 hours or more
(**ARITHMETIC, NOT MEASURED**; the rate was still falling). No report hash, oracle comparison or determinism check was produced for this history and none is claimed.

**Why it slowed (read-only diagnosis on the running database; nothing was changed during the run).**

| Observation | Value |
|---|---|
| PostgreSQL container CPU, dry-run phase (30-second samples, 685) | mean 871 percent of one core, p95 1,253, max 2,845 (about 9 of 12 threads); memory mean 2.0 GiB of the 3.5 GiB VM |
| Application process CPU, dry-run phase | about 19 percent of one core |
| Active statements | about 20 of 24 sessions at each of several samples ran the same statement, `FactRepository.pointInTimeSql`, each for 10 to 20 seconds |
| What that statement reads | every fact whose object is the entity valid at the time, with no predicate filter, plus two correlated sub-selects on `fact_supersession` per returned row; the rule discards the other predicates in the application (`RuleEvaluator.entriesOf`) |
| Hub size (0.2 percent page sample of `memory.fact`; approximate) | the most-referenced asset entities had about 25 sampled facts each, all `grants_access_to`, that is about 12,500 incoming facts per asset, so about 12,500 heap fetches and about 25,000 supersession index probes for one asset read |
| Reuse | `MemorySnapshot` caches only within one evaluation, so every evaluation that reaches a hub repeats the read, and the fan-in grows as the window advances |
| Indexes and statistics | `fact_by_object` and `supersession_by_superseded` exist; autoanalyze had run after the load; not a missing index or a stale plan |

**State at the stop** (read-only queries, `docs/benchmarks/r8-fullvolume-9m-db-evidence.txt`): facts 14,073,562 (equal to the number loaded), live findings 0, run results 0, outbox rows 0,
audit records 181 `intelligence.run.dry_run_slice` (all SUCCESS), 1 `dry_run_start`, 1 `install_builtin`, 1 `create_version`. **Preserved:** the application log (`r8-fullvolume-9m-run.txt`), the progress series,
the 30-second resource samples (`r8-fullvolume-9m-resources.txt`) and the database evidence. **Not preserved:** the Testcontainers database itself, which was removed when the JVM was terminated; a rerun would reload the history (1.9 hours).

**Mishaps recorded for honesty.** A first full-volume attempt executed the wrong test class (43 minutes, discarded). A second attempt spent 3.5 hours loading with the default write-ahead-log settings and was lost when the machine rebooted;
the load-only tuning followed. The 9,000,000-event load then took 1.9 hours, not the 25 minutes projected from smaller histories.

**Scoped follow-up, not started:** [PHASE3_FUTURE_PERFORMANCE_TASK.md](PHASE3_FUTURE_PERFORMANCE_TASK.md). The evaluation read path was not modified in this closure.


### 6.12 Completion pass: the evaluation read path, the corrected 1M run, and the 9M run (P3-AC-04)

**What section 6.11 found.** At 9,000,000 events the dry-run slowed from 322 to 44 evaluations a second because each rule step read every fact about an entity and
filtered afterwards, and a shared asset has about 12,500 incoming grants. This pass validated that diagnosis against the real SQL and plans, changed the read path, proved the
change equivalent, and reran the benchmarks.

**Validation of the diagnosis (statement profile, `pg_stat_statements`, 1,000,000-event history, window = 3 days from day 80, 12 threads, same data and seed).**
The two statements that read facts took 77 percent of database time. The largest asset in that history has 951 incoming grants; reading it incoming at one point in time visited 726
rows with two supersession probes each (1,452 probes, 14.2 ms, 4,525 buffer hits and 787 reads for one entity). Rows returned per evaluation were about 85, of which the rule needed a handful. The hub cost
scales with history (about 13 times larger at 9M).

**Change (commit `3fc540d`).**

1. The read takes an optional predicate (`FactRepository.pointInTime`, `MemoryQueryService.queryWithinCommand`, `Snapshot.entries(entity, incoming, predicate)`), used by `RuleEvaluator` and
   `EvaluationService.roots`. Resolution groups facts by predicate, so the entries of that predicate are exactly those the unrestricted read gives after filtering.
2. Migration V019: an index on `(tenant_id, object_entity_id, predicate)` replaces `fact_by_object`, so an incoming read by predicate visits only the matching entries.
3. **Defect found while building the equivalence test, fixed:** an incoming read of a many-valued relationship keyed every fact by (predicate, object), and the object is the same for all of them, so
   different subjects collapsed into one entry and a rule step following incoming links saw only the last-recorded subject (an asset protected by two controls reported one control). Incoming reads are now keyed by subject.
   The synthetic benchmark never exercises this (it has no controls), so none of the earlier benchmark results is affected; the stored-rule result hashes are unchanged (below).
4. Not changed: the entity-existence check per read, the per-row supersession sub-selects (they now run on a handful of rows), the bounded API dry-run, and outgoing reads.

**Equivalence (`PredicateReadEquivalenceIT`, real PostgreSQL).** Against the unrestricted read as the independent reference: a hub of 41 and then 401 incoming grants; supersessions; a control that ended; a control recorded late;
every combination of 8 entities, both directions, 4 valid times, 4 known times and every predicate present (more than 1,000 comparisons, entries, superseded and learned-later lists identical); a second tenant with the same shape that
does not leak into the first; the stored rule `R-ACCESS-001` evaluated through the optimised snapshot and through the reference at two times (a MATCH and a NO_MATCH) with identical outcome, result hash, cited facts and trace; and the plan: the
restricted read of a 400-grant hub uses `fact_by_object_predicate` and examines 3 index entries, none of the 400 grants. At the benchmark level the outcome counts before and after are identical (200,000 events: 120,893 evaluations and 5,354
matches; 1,000,000 events: 604,484 evaluations and 26,175 matches).

**Before and after on the same data, back to back (1,000,000 events, 3 days from day 80, 12 threads, 29,527 evaluations).**

| Measure | Before (`b604c37`) | After (`3fc540d`) |
|---|---:|---:|
| Fact-read statements: calls | 67,416 | 82,561 |
| Rows returned | 2,522,152 | **112,181 (-95.6 percent)** |
| Database time | 151.5 s | **56.4 s (-63 percent)** |
| Shared buffer hits and reads | 18.4 M and 2.47 M | **1.12 M and 0.08 M** |
| Entity-existence look-ups: calls, database time | 96,943, 10.3 s | 112,088, 15.1 s |
| Wall throughput | 492.8 evaluations a second | 519.4 evaluations a second |

The wall-clock gain at this size is small (+5 percent) and I am not claiming more: at 1M the run is bound by round trips to the database container (about 6.6 fact and entity statements an evaluation, each paying the measured 1.28 ms median round trip of a `select 1` through the Docker port mapping, section 6.3), not by hub reads,
and the predicate-specific reads add calls (+22 percent) because one cached read of an entity no longer serves two predicates. The saving is in the work per call, which is what grows with history. A refinement is recorded in the future task (restrict only incoming reads, which are the unbounded ones).
Files: `docs/benchmarks/r9-profile-before-optimisation.txt`, `r9-profile-after-optimisation.txt`.

**Benchmark progression on the optimised code (all three through `FullVolumeDryRunIT`, one tenant, 90 days, 360 six-hour slices, the independent oracle, the set-based discrepancy classification, determinism, zero live mutation).**

| | 200,000 events | 1,000,000 events (**corrected**) | 9,000,000 events |
|---|---:|---:|---:|
| Result | **PASS** (every assertion) | **PASS** (every assertion) | **PASS** (every assertion; run R12-C) |
| Facts loaded (per event) | 323,074 (1.615) | 1,592,285 (1.592) | 14,073,562 (1.564), loaded by run R12-A and reused (below) |
| Load time | 27.7 s | 418.1 s (the machine was also busy) | 9,491.3 s (2 h 38 min), in R12-A |
| Threads | 8 | 8 | 24 (pool 28) |
| Slices | 360 of 360 | 360 of 360 | **360 of 360** |
| Evaluations | 120,893 | 604,484 | 5,448,336 (5,672,620 trigger facts) |
| Dry-run time and rate | 195.2 s, 619.2 a second | 1,390.8 s, 434.6 a second | 8,291.3 s (2.30 h), 657.1 a second (1.52 ms each, wall) |
| Matches = would-create findings | 5,354 | 26,175 | 235,306 would-create findings (235,309 MATCH outcomes) |
| Generator expectation | 5,354 | 26,175 | 235,304 |
| Expected but unmatched / matched but unexpected / unexplained | 0 / 0 / 0 | 0 / 0 / 0 | 0 / 2 / **0** (both of the 2 are flips within seconds of the window edge, explained) |
| Independent oracle (400 terminations) | 400 of 400 | **400 of 400** (the earlier 399 of 400 was the harness defect, corrected) | **400 of 400** |
| Determinism: 6-hour slices, 4-hour slices and the single transaction | equal | equal | equal (checked over the first day, 35,466 evaluations) |
| Live facts, derived conclusions, findings, finding versions, outbox | unchanged | unchanged | unchanged (facts 14,073,562 to 14,073,562; derived conclusions 0 to 0; findings 0 to 0; finding versions 0 to 0; outbox 0 to 0) |
| Audit records added | 362 | 362 | 362 (357 to 719; start, 360 slices, finish) |

The 1M run supersedes the failed one in section 6.11, which is retained. **Throughput across the three rows and against section 6.11 is not comparable**: the 1M run and its 418-second load overlapped with other work on the machine, and
the earlier 1M run (535.4 a second) was on an idle machine; the back-to-back table above is the fair before and after.

**How the 9M result was obtained (read this before relying on it).** The result is from the third attempt at the dry-run. Each attempt is a separate, preserved run:

| Run | What it was | Classification | Evidence |
|---|---|---|---|
| **R12-A** | History load (2 h 38 min, valid) and the first dry-run, 80 of 360 slices | **INTERRUPTED, infrastructure failure** (no product conclusion) | [r12a-interrupted-9m-dry-run.md](benchmarks/r12a-interrupted-9m-dry-run.md) |
| **R12-B** | Dry-run only, on the R12-A history, 240 of 360 slices | **INTERRUPTED, infrastructure failure** (same failure at 16:36:49) | [r12b-interrupted-9m-dry-run/](benchmarks/r12b-interrupted-9m-dry-run/) |
| **R12-C** | Dry-run only, on the R12-A history, **all 360 slices and every assertion** | **PASS** | [r12c-9m-dry-run-complete/](benchmarks/r12c-9m-dry-run-complete/) |

*The infrastructure failure, stated.* Twice (13:40:55 in R12-A and 16:36:49 in R12-B) every connection from the benchmark to PostgreSQL broke at the same instant and the Docker Desktop engine API stopped answering, while PostgreSQL itself kept running (R12-A: the container's log
shows an idle server and the container ended only when I restarted WSL; R12-B: the server had run uninterrupted since 14:23 and all 14,073,562 facts were intact when queried afterwards). The failing component is the Windows-side localhost port forwarding of Docker Desktop, under about 2 to 3 hours of
sustained load from 24 threads. The cause of that failure is **not established**. For R12-C the benchmark connected to the same container by the Docker VM's own address (`172.27.179.159:50908`, no port forwarding on the path) and no Docker command was run during the run (the sampler read the VM through `wsl`); it ran 2 h 28 min without a connection error. Neither failure is a CONTINUUM defect, and neither run says anything about P3-AC-04.

*Reuse of the loaded history.* The 9M history took 2 h 38 min to load and was **not** loaded again. The original database survived on its Docker volume. Before it was started it was copied (read-only mount) to a backup volume; PostgreSQL then completed crash recovery in under a second, an `amcheck` structural check of all 92 B-tree indexes reported nothing, and the benchmark
(`FullVolumeDryRunIT`, commit `47055c5`, test-support change only, every assertion unchanged) re-ran the generator from the same seed **with its writes discarded** and asserted, before evaluating anything, that the stored facts, entities and supersessions equal what the generator produces:
14,073,562 facts, 1,326,275 entities and 5,273,846 supersessions, all equal. Its oracle, expected matches and counts are therefore the generator's own. The product code under test is unchanged from `3fc540d`.

*What the database held besides the history.* It also held the partial dry-run records of R12-A and R12-B (one run row, 17,346 evaluation rows and 99 audit records when it was recovered, plus R12-B's), each under its own run id. The assertions compare "before" and "after" figures taken at the start of R12-C (357 audit records before, 719 after) and every evaluation query filters on the run id, so they do not affect the result.

**Dry-run progress in R12-C** (20 slices at a time): 5.0, 3.4, 3.9, 4.7, 5.2, 2.1, 5.6, 6.5, 7.3, 8.0, 9.2, 5.8, 9.2, 11.6, 10.9, 13.0, 16.0 and 10.0 minutes. The time per slice grows with the history behind the window, as the hub fan-in grows, but at a rate that the run absorbs:
the earlier unoptimised run fell from 322 to 44 evaluations a second and was projected at more than 20 hours for the second half; this run held a mean of 657 and finished in 2.30 hours.

**Resources in R12-C** (sampled every 30 s, 247 samples, `r12c-9m-dry-run-complete/resources-summary.txt`; the database server and the benchmark JVM are separate processes):

| | Mean | p95 | Max |
|---|---:|---:|---:|
| Docker VM, essentially PostgreSQL, percent of one core (12 logical CPUs) | 895 | 1,015 | 1,064 |
| Docker VM memory used (of 3,411 MB) | 492 MB | 578 MB | 606 MB |
| Benchmark JVM, percent of one core | 126 | 247 | 267 |
| Benchmark JVM working set | 298 MB | 416 MB | 445 MB |

The JVM heap in use at the end was 367 MB of 1,886 MB. The database was 9.27 GB before the run and 9.50 GB after (stored dry-run evaluations; no live table changed). Unknowns reported by the dry-run: 64,421 each of no asset, no control, no obligation and no risk linked (the rule reports a missing link as an unknown, not as a finding); `truncated` false.

**Checked against the completion conditions.** All 360 slices ran and every one of the 362 audited commands (start, 360 slices, finish) is accounted for (audit records 357 to 719); `truncated` is false; no slice failed or was retried (0 errors in the run log); the oracle agrees on all 400 terminations; the expectation matches the dry-run (235,304 expected,
235,306 would-create, the 2 extra explained and none unexplained); the report is identical across 6-hour, 4-hour and single-transaction runs over the first day; and facts, derived conclusions, findings, finding versions and the outbox are exactly as before.

**What this does not show, and caveats.**
* The harness has no assertion that the 360 slice windows are contiguous and non-overlapping at 9M; that is shown by the sliced-equals-single-pass tests (`ReplayIT`) and by the 360 audited commands covering a window the service divides by construction. The run report (with its hash) is stored in the database's `intelligence.run_result`, which is preserved on the Docker volume; the benchmark output does not print the hash.
* Wall throughput across the four 9M-class runs is not comparable (different cache state, other containers on the machine, different network path); the 657 a second is the figure of this run on this machine.
* One tenant, one machine, one application instance; synthetic data; a 3.4 GiB database VM with the defaults of the test image (`fsync` off).
* The statement that the history is "the" 9M history rests on the equality assertions above, not on having watched it load twice.

**Conclusion for P3-AC-04.** The criterion as decided (a dry-run of a new rule version against 90 days at 100,000 events a day for one tenant, 9,000,000 events, producing a report and zero live findings) is met by R12-C with every assertion passing. The earlier PARTIAL status was a performance limit of the read path (section 6.11), fixed in the completion pass, plus the harness defect in the 1M oracle, corrected. The interruptions are infrastructure and are recorded as such.

## 7. Static analysis

| Check | Result |
|---|---|
| SpotBugs (main code), effort and threshold as in Phase 2, no suppressions added | **0 bug instances** |
| Spotless (formatting check inside `verify`) | Passed |
| ArchUnit | **24 rules, all passing** (12 from Phase 2, 12 new, two of them added in the completion pass: only the integration repository and its payload store touch raw payloads, and nothing outside `integration` uses the payload store or its package; the earlier ten: no cycles; `intelligence` may use only the provenance service of `integration`; pure domain packages; payload crypto private to `integration`; secret implementations not used directly; outbound HTTP confined to one class) |
| Source scan `NoRawPayloadAccessInIntelligenceTest` | 3 tests passing: no raw-store, cipher or integration-SQL mention in intelligence sources |
| Hardcoded-secret scan, mutation-SQL scan (Phase 2) | Passing |

Three SpotBugs findings raised during development (a constructor that can throw, an unsynchronised field, a caught `NullPointerException`) were fixed in code, not suppressed.

## 8. Defects the tests and measurements found

| # | Found by | Defect | Fix |
|---|---|---|---|
| 1 | `lateAndOutOfOrderEventsLandAtTheirOwnValidTime` (designed after reasoning about supersession) | An older, open-ended state recorded late would overwrite a newer one | Normalisation bounds a late state at the next known change |
| 2 | `SignatureScenarioIT` deduplication tests | Reassessment wrote a transient "stale" version for every superseded input | Reassess first; write the stale marker only when no active rule can reassess |
| 3 | `ConnectorIT` (source down) | `HEALTH` was not an allowed evaluation trigger kind; the degraded-source test had masked it through the read-back path | Migration V018 |
| 4 | `RuleParserTest` | Function names such as `entity_resolution_review_required` exceeded the name pattern | Pattern widened |
| 5 | `EventIngestionIT` (raw payload access) | The actor admin service did not know the new `integration_admin` role | Role added |
| 6 | `OpenApiContractIT` | The document described JSON objects as strings and rule documents with generated properties | Free-form object schemas |
| 7 | SpotBugs | An unsynchronised field in the synthetic source; a caught `NullPointerException` in the destination policy | Both fixed, not suppressed |
| 8 | `TenantIsolationApiIT` | A signature stamped with the system clock looked stale because the test advances the application clock by eight hours: freshness working as designed | Test uses the application clock |
| 9 | Test code | A policy-rollout cleanup missed one template rule and changed a later test's rule count | Cleanup corrected |
| 10 | Benchmark process | Two benchmark sequences ran at the same time after an incomplete stop, invalidating both | All runs discarded; one sequence at a time, from a frozen copy; processes checked before each start |
| 11 | Benchmark harness | Some figures included the priming batch | Measured window; the affected lines are noted in section 6 |
| 12 | Measurement | Throughput is bound by per-event cost (about 21 outbox rows a second), not by the poll interval | Drain loop kept; memo, rule cache and early exit added; the remaining limit is reported, not hidden |
| 13 | Benchmark harness, 1M run (completion pass 1) | The oracle sample included a termination the generator had placed before the window start, which a dry-run over the window never sees (399 of 400) | Oracle limited to in-window terminations; 1M rerun passed (400 of 400) |
| 14 | `PredicateReadEquivalenceIT` (built for the optimisation) | An incoming read of a many-valued relationship keyed every fact by (predicate, object), the same for all, so different subjects collapsed into one entry (an asset protected by two controls reported one) | `FactResolver.resolve(facts, knownAt, incoming)` keys incoming reads by subject |
| 15 | `FactEventsOutboxIT`, `EventIngestionIT` (audit gap) | The envelope's `correlationid` was stored with the event but the outbox rows carried only the HTTP request's id, so a trace from the source stopped at ingestion | `EventIngestionService` carries it into the outbox; `theEnvelopeCorrelationIdIsCarriedToTheStoredEventAndToTheOutbox` |
| 16 | `RawPayloadIsolationIT` (audit of P3-AC-08) | Raw payloads were readable by the application role (a package convention only) | Migration V020, the payload role and pool, the startup verifier |
| 17 | Infrastructure, 9M benchmark | Two 9M dry-runs were interrupted by Docker Desktop's localhost port forwarding failing under sustained load (all connections broken at one instant; the database kept running) | **Not a product defect.** Preserved as INTERRUPTED — INFRASTRUCTURE FAILURE; the third run reached the database by the Docker VM's address and passed. A durable-checkpoint task is recorded for the product limit that an interrupted dry-run restarts |

**Phase 2 tests changed, and why.** `MigrationAndPrivilegeIT` lists the migrations (now 001 to 021) and `ProvisioningIT` counts the template
rules (now 81); both enumerate what exists and were updated for the added migrations and rules. `ProductionAudienceJarIT` now supplies the
payload key that the production profile requires. `TenantIsolationApiIT` and `OpenApiContractIT` gained cases and exercises for every new
endpoint; no assertion was removed or weakened.

## 9. What these tests do not cover

- **No real identity provider, HRIS, secrets manager or KMS.** Authentication is exercised with locally signed tokens and a local stand-in.
- **No independent penetration test and no fuzzing** of the envelope or rule parsers.
- **No five-year history benchmark.** That remains a pilot-readiness item and is not satisfied by anything here.
- **No 24-hour soak, no multi-instance worker test, no failover or backup test.**
- **The 9-million-event dry-run completed once (run R12-C, section 6.12)**, on one tenant, one machine and one instance; it did not checkpoint, and the harness does not assert contiguity of the 360 slice windows at that volume.
- **The payload database role and the application role share one JVM** (P3-AC-08 residual).
- **No usability session for P3-AC-09** (waived by the product owner, 2026-11-14; see PHASE3_P3_AC_09_DISPOSITION.md).
- Concurrency testing is targeted: 80 events on 8 threads, 8 identical deliveries, 24 people with shuffled events, and the benchmark's 8 client threads.
