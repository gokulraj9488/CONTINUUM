# CONTINUUM — Phase 3 Test Report

| Field | Value |
|---|---|
| Document | PHASE3_TEST_REPORT.md |
| Status | Records commands that were executed and their actual results |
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
| Outbox worker | One instance. Batch size 100, poll interval 1 s in production configuration. The worker now keeps claiming batches while a full batch comes back |
| Identity provider | None. Tokens are signed locally; one test class serves a discovery document and keys from a local stand-in |
| Data | Synthetic only |

## 2. Commands and results

| # | Command | Result |
|---|---|---|
| 1 | `mvn -B clean verify` (JDK 21, Docker running; full build: compile, unit tests, Spotless check, SpotBugs, packaging, integration tests) | **BUILD SUCCESS**, 8 min 47 s, finished 2026-11-12 08:38 (+05:30). Unit and architecture tests: **175 run, 0 failures, 0 errors, 0 skipped**. Integration tests: **229 run, 0 failures, 0 errors, 0 skipped**. **Total 404 tests.** SpotBugs: **BugInstance size is 0**. Spotless check passed |
| 2 | `mvn -B -o -q spotless:apply` (before the build) | Applied; no remaining formatting differences |
| 3 | `mvn -B verify -Pbenchmark -Dbench.phases=... -Dbench.tenants=... -Dbench.worker=drain` (four runs plus the round-trip probe, from a frozen copy of the project, one at a time) | Outputs in section 6 and under `docs/benchmarks/`; the benchmark is tagged and excluded from the normal build |
| 4 | `python tools/test_summary.py` | Produced the tables in sections 3 and 4 from the surefire and failsafe reports |

Output of the final build is kept in `scan-output/verify-final.log` (not committed). The `ERROR` lines in that log are expected: they come from tests that
deliberately make handlers fail (dead-letter tests) and from production-profile start-up guard tests that must refuse to start.

Limits of the scans: dependency advisories were not rescanned in this phase (no dependency was added; the Guava pin from Phase 2
stands). SpotBugs runs on main code only.

## 3. Unit and architecture tests (no Docker)

| Class | Tests | Failures | Errors | Skipped | Time (s) |
|---|---:|---:|---:|---:|---:|
| ArchitectureTest | 22 | 0 | 0 | 0 | 3.5 |
| NoHardcodedSecretsTest | 5 | 0 | 0 | 0 | 0.2 |
| NoMutationSqlTest | 2 | 0 | 0 | 0 | 0.1 |
| NoRawPayloadAccessInIntelligenceTest | 2 | 0 | 0 | 0 | 0.0 |
| integration.PayloadCipherTest | 6 | 0 | 0 | 0 | 0.4 |
| intelligence.RuleEvaluatorTest | 14 | 0 | 0 | 0 | 0.6 |
| intelligence.RuleParserTest | 14 | 0 | 0 | 0 | 0.1 |
| memory.MatchClassifierTest | 7 | 0 | 0 | 0 | 0.0 |
| memory.app.ValueCodecTest | 3 | 0 | 0 | 0 | 0.0 |
| memory.domain.FactContentHashTest | 3 | 0 | 0 | 0 | 0.0 |
| memory.domain.FactResolverTest | 11 | 0 | 0 | 0 | 0.0 |
| memory.domain.PrecedenceRuleTest | 37 | 0 | 0 | 0 | 0.1 |
| memory.domain.ValidPeriodTest | 6 | 0 | 0 | 0 | 0.0 |
| platform.ProductionGuardsTest | 6 | 0 | 0 | 0 | 0.7 |
| platform.audit.internal.AuditHasherTest | 5 | 0 | 0 | 0 | 0.0 |
| platform.audit.internal.CanonicalJsonTest | 7 | 0 | 0 | 0 | 0.0 |
| platform.authz.internal.PolicyEvaluatorTest | 11 | 0 | 0 | 0 | 0.0 |
| platform.config.ContinuumPropertiesTest | 5 | 0 | 0 | 0 | 0.6 |
| platform.security.LogSanitiserTest | 3 | 0 | 0 | 0 | 0.0 |
| platform.security.ProductionJwtDecoderTest | 6 | 0 | 0 | 0 | 2.7 |
| **Total** | **175** | **0** | **0** | **0** | **9.2** |

## 4. Integration tests on real PostgreSQL

| Class | Tests | Failures | Errors | Skipped | Time (s) |
|---|---:|---:|---:|---:|---:|
| integration.ConcurrentIngestionIT | 2 | 0 | 0 | 0 | 43.3 |
| integration.ConnectorIT | 6 | 0 | 0 | 0 | 7.7 |
| integration.EventIngestionIT | 17 | 0 | 0 | 0 | 7.5 |
| integration.PipelineSecurityIT | 3 | 0 | 0 | 0 | 2.4 |
| integration.WebhookIngestionIT | 8 | 0 | 0 | 0 | 7.6 |
| intelligence.BuiltInRulesIT | 5 | 0 | 0 | 0 | 4.2 |
| intelligence.ReplayIT | 4 | 0 | 0 | 0 | 4.4 |
| intelligence.SignatureScenarioIT | 6 | 0 | 0 | 0 | 9.0 |
| intelligence.WebhookDeliveryIT | 8 | 0 | 0 | 0 | 9.2 |
| memory.BitemporalQueryIT | 12 | 0 | 0 | 0 | 2.8 |
| memory.BitemporalReferenceModelIT | 2 | 0 | 0 | 0 | 241.6 |
| memory.ErasureIT | 13 | 0 | 0 | 0 | 6.1 |
| memory.FactWriteIT | 29 | 0 | 0 | 0 | 7.9 |
| memory.ImmutabilityIT | 9 | 0 | 0 | 0 | 2.6 |
| memory.StalenessIT | 7 | 0 | 0 | 0 | 33.7 |
| platform.ApiIT | 15 | 0 | 0 | 0 | 3.0 |
| platform.AuditIT | 18 | 0 | 0 | 0 | 15.9 |
| platform.DatabaseSecurityIT | 6 | 0 | 0 | 0 | 3.2 |
| platform.MigrationAndPrivilegeIT | 3 | 0 | 0 | 0 | 0.1 |
| platform.OpenApiContractIT | 4 | 0 | 0 | 0 | 9.6 |
| platform.OutboxDrainIT | 1 | 0 | 0 | 0 | 2.7 |
| platform.OutboxIT | 16 | 0 | 0 | 0 | 3.1 |
| platform.PolicyRolloutIT | 6 | 0 | 0 | 0 | 1.2 |
| platform.ProductionAudienceJarIT | 3 | 0 | 0 | 0 | 22.7 |
| platform.ProductionJarIT | 1 | 0 | 0 | 0 | 8.3 |
| platform.ProvisioningIT | 7 | 0 | 0 | 0 | 0.6 |
| platform.TenantIsolationApiIT | 2 | 0 | 0 | 0 | 7.5 |
| platform.TenantIsolationIT | 16 | 0 | 0 | 0 | 3.9 |
| **Total** | **229** | **0** | **0** | **0** | **471.5** |

All reports: 404 tests, 0 failed or errored.

### 4.1 What the new test classes prove

| Class (tests) | Proves |
|---|---|
| `EventIngestionIT` (17) | Encrypted at rest with a 96-bit nonce and key reference; provenance (source, actor, record reference); duplicates and conflicting keys; tenant taken from the token only; connector scopes and the registered-actor rule; forged, expired and missing tokens stored nothing; suspended sources; ten refusal codes recorded without payload; exact, strong and ambiguous identity matches; late events; entitlement revocation as a permanent failure; transient failure, retry, recovery and dead letters; raw payload access by role with every attempt audited; concurrent identical delivery yields one event |
| `WebhookIngestionIT` (8) | HMAC acceptance; bad signature, tampered body, stale and future timestamps, unknown tenant and source, and suspended source are indistinguishable 401s with nothing stored; a bearer token is no substitute; another tenant's secret fails; in-window replay is a duplicate and out-of-window is refused; rotation without downtime; no sending for another source; rate limiting |
| `SignatureScenarioIT` (6) | The signature scenario end to end through HTTP and the outbox: finding with event, facts, paths, rule version, unknowns and freshness; duplicate and repeated terminations create one finding; stale observation adds a freshness statement; clearing is never "resolved"; recurrence is a new linked episode; missing governance links become explicit unknowns |
| `BuiltInRulesIT` (5) | The other four rules; delayed time-based evaluation without any event; rule versioning and activation |
| `ReplayIT` (4) | Replay reproduces every evaluation and finding; a tampered result is detected and explained; a dry-run reports and changes nothing live; refusals |
| `ConnectorIT` (6) | Read-only contract; polled scenario is idempotent; read-back catches a change no event announced; a degraded or down source shows up as an unknown and clears on recovery |
| `WebhookDeliveryIT` (8) | Signed delivery with idempotency key; retry with backoff; give-up; redirects not followed; disabled subscription; blocked at delivery when the host resolves to loopback; forbidden destinations refused; rotated secret used |
| `ConcurrentIngestionIT` (2) | 80 distinct events from 8 threads each accepted and normalised once; events for the same person in any arrival order give the same history |
| `PipelineSecurityIT` (3) | Audit chain valid across the pipeline; no personal content in audit or logs; no key, secret, token or payload in the logs; no readable name in the outbox, audit, processing log or rejections |
| `PolicyRolloutIT` (6) | Versioned, idempotent, recorded rollout; earlier versions untouched; other tenants unaffected; the application role cannot run it; a rolled-out permission takes effect on the next request |
| `OutboxDrainIT` (1) | A backlog is cleared without waiting a poll interval per batch |
| `TenantIsolationApiIT`, `OpenApiContractIT`, `MigrationAndPrivilegeIT`, `ProvisioningIT` | Extended, not relaxed (section 8) |

New unit tests: `EnvelopeParser` and `PayloadCipherTest` (6), `MatchClassifierTest` (7), `RuleParserTest` (14, including that every
complete rule in the authoring guide parses), `RuleEvaluatorTest` (14), `ProductionGuardsTest` (6),
`NoRawPayloadAccessInIntelligenceTest` (2), and ten new `ArchitectureTest` rules.

## 5. Evidence printed by the tests

- **P3-AC-08 (static):** the source scan reports zero mentions of the raw event store, cipher or integration SQL in the
  intelligence package, and the only `integration` import in it is the provenance service.
- **OpenAPI:** `P2-AC-09 evidence: 42 of 42 operations covered by contract tests`. 24 new paths; the 13 Phase 2 paths and all Phase 2
  schemas are unchanged.
- **Cross-tenant coverage:** the discovered-endpoint test found every mapped endpoint and every one has a case (a new endpoint
  without one fails the build).

## 6. Performance and amplification (NFR-06, WP9)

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

## 7. Static analysis

| Check | Result |
|---|---|
| SpotBugs (main code), effort and threshold as in Phase 2, no suppressions added | **0 bug instances** |
| Spotless (formatting check inside `verify`) | Passed |
| ArchUnit | **22 rules, all passing** (12 from Phase 2, 10 new: no cycles; `intelligence` may use only the provenance service of `integration`; pure domain packages; payload crypto private to `integration`; secret implementations not used directly; outbound HTTP confined to one class) |
| Source scan `NoRawPayloadAccessInIntelligenceTest` | 2 tests passing: no raw-store, cipher or integration-SQL mention in intelligence sources |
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

**Phase 2 tests changed, and why.** `MigrationAndPrivilegeIT` lists the migrations (now 001 to 018) and `ProvisioningIT` counts the template
rules (now 80); both enumerate what exists and were updated for the added migrations and rules. `ProductionAudienceJarIT` now supplies the
payload key that the production profile requires. `TenantIsolationApiIT` and `OpenApiContractIT` gained cases and exercises for every new
endpoint; no assertion was removed or weakened.

## 9. What these tests do not cover

- **No real identity provider, HRIS, secrets manager or KMS.** Authentication is exercised with locally signed tokens and a local stand-in.
- **No independent penetration test and no fuzzing** of the envelope or rule parsers.
- **No five-year history benchmark.** That remains a pilot-readiness item and is not satisfied by anything here.
- **No 24-hour soak, no multi-instance worker test, no failover or backup test.**
- **The 90-day, 9-million-event dry-run was not run at full volume** (section 6).
- **No usability session for P3-AC-09.**
- Concurrency testing is targeted: 80 events on 8 threads, 8 identical deliveries, 24 people with shuffled events, and the benchmark's 8 client threads.
