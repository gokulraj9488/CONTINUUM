# AP-4 local performance measurements (2026-12-08; benchmarks rerun 2026-12-14)

**These are measurements of one development machine under test conditions. They are not capacity, scalability, availability or production-performance claims.** They do not establish NFR-04 to NFR-08. On 2026-12-08 no load, soak, spike or failure-under-load test was run, by design: the host is small and was unstable under memory pressure earlier in AP-4. On 2026-12-14 the ingestion and point-in-time benchmarks were rerun (a 10-minute steady load and one burst; last section); there is still no soak test.

Reproduce: `python ops/perf/bench.py --base https://localhost:8444 --project continuum-hd --out FILE.json --n 100 --levels 1,4,8 --pg-password <password>` against the hardened demo stack (`ops/hardened/`). Raw results: `docs/evidence/ap4-bench-2026-12-08.json` (the database password is not in the file).

## Test environment

| Item | Value |
|---|---|
| Host | AMD Ryzen 5 4600H, 6 cores / 12 logical, 7.4 GB RAM (about 1.1 GB free during the run), Windows 11 Home, Docker Desktop (WSL 2) |
| Docker VM | 12 CPUs visible, 3.58 GB memory |
| Stack | hardened overlay, images `ap4-hard3`, project `continuum-hd`, HTTPS through Caddy (local CA) to the console, which proxies to the API |
| Container limits | api 1.25 GiB / 1.5 CPU / 400 pids; console 768 MiB / 1.0 CPU / 200 pids; postgres 768 MiB / 1.0 CPU / 200 pids; proxy 128 MiB / 0.25 CPU / 100 pids |
| Dataset (demo database) | 72 tenants, 29,888 audit records, 1,755 signatures, 280 findings, 93 MB database. All synthetic. Each request ran inside one freshly created demonstration sandbox (a small organisation), so the dataset size that a request actually touches is the sandbox's, not 93 MB |
| Client | Python standard library on the same machine, one new HTTPS connection per request (no keep-alive), TLS verification off (local CA, loopback) |
| Load | 100 requests per endpoint per level; concurrency 1, 4 and 8; one warm-up request per endpoint, not counted; total 900 requests |
| Other load on the machine | an IDE, browsers and other applications were running; nothing was isolated |

## Results (HTTP GET, all status 200, error rate 0 in every row)

| Endpoint (through the console proxy) | Concurrency | Throughput (req/s) | p50 (ms) | p95 (ms) | p99 (ms) |
|---|---|---|---|---|---|
| `/api/health` | 1 | 75.8 | 8.9 | 30.9 | 33.1 |
| `/api/health` | 4 | 126.2 | 19.4 | 71.7 | 86.2 |
| `/api/health` | 8 | 114.6 | 75.2 | 98.0 | 99.0 |
| `/api/backend/api/v1/investigations` (authenticated, sandbox list) | 1 | 35.6 | 23.0 | 46.5 | 73.1 |
| same | 4 | 93.8 | 36.2 | 64.5 | 104.2 |
| same | 8 | 76.0 | 96.2 | 188.1 | 227.5 |
| `/api/backend/api/v1/assurance/runs` (authenticated, list) | 1 | 41.0 | 20.2 | 40.4 | 43.6 |
| same | 4 | 88.0 | 37.4 | 81.1 | 93.9 |
| same | 8 | 104.7 | 67.3 | 116.8 | 133.4 |

With 100 samples a p99 is effectively the second-largest value; treat percentiles as indicative.

Database behaviour: PostgreSQL connections for the application database went from 10 before to 15 after (the pool, within the 100-connection limit; no exhaustion). Postgres used up to 44% of its CPU allowance at the start of the run (sandbox creation) and about 1% at the end; its memory rose from 102 MiB to 135 MiB of 768 MiB. The API held about 300 MiB of 1.25 GiB and the console 82 to 100 MiB of 768 MiB. No container restarted and no OOM kill occurred. Sandbox creation took 42 ms for this run (13.8 s in the discarded first run, below).

## What these numbers do and do not say

- They show that on this machine, with these small read requests, the stack answers within roughly 10 to 230 ms with no errors at up to 8 concurrent clients, and that throughput stopped improving between 4 and 8 clients (plausibly the CPU allowances and the single-process console; not investigated).
- They do **not** cover writes, ingestion, rule evaluation, AI enrichment, large datasets, long durations, many tenants active at once, or any hosted network. The 9,000,000-event dry run and the pilot-scale latency figures in the Phase 2 and 3 acceptance reports were not repeated and are not re-established here.
- They are not a capacity statement and are not evidence of availability (NFR-07).

## A discarded first run, and a measurement artefact worth knowing

The first run used the host name `localhost`. Every request, including `/api/health`, then took about 2.06 s regardless of concurrency. The cause is name resolution on this Windows host: `localhost` resolves to `::1` first and each new connection loses about 2 s before falling back to IPv4 (curl: 2.06 s, versus 0.03 s with `--resolve localhost:8444:127.0.0.1`). The benchmark now connects to `127.0.0.1` and presents the certificate name; the first run's figures are discarded and not reported above (it also used an endpoint that returned 404).

Consequences recorded elsewhere: the monitor's HTTPS check still uses `localhost`, which is why its first-request latency read about 2.1 s and why `HttpsSlow` was set to 5000 ms and showed 2165 ms at its lowered threshold. That latency is a local resolver artefact, not application latency. Browser-based suites on this host are also slower than the application itself. The earlier API stalls of 10 to 70 s seen while memory was exhausted are a different, host-level effect and are not part of these measurements.

## Final acceptance benchmarks (2026-12-14)

The two benchmark harnesses of the `-Pbenchmark` profile were rerun on the final source, one after the other, with no other stack running. **Same caveat as above: one development machine, synthetic data, short runs. Not a capacity, scalability or production-performance claim; NFR-04, NFR-06 and NFR-08 stay PARTIAL.**

| Item | Value |
|---|---|
| Host | AMD Ryzen 5 4600H, 6 cores / 12 threads, 7.4 GB RAM, Windows 11, Docker Desktop (WSL 2). Free host memory during the ingestion run: 160 to 851 MB (mean 293 MB); an IDE and other applications were running |
| Application | the Spring Boot application in the Maven JVM (Java 21.0.11, max heap 1,886 MB, 12 threads visible), connected as `continuum_app` (non-owner, row-level security in force); one outbox worker instance, batch 100 |
| Database | PostgreSQL 16.4 in a Testcontainers container (shared_buffers 128 MB, synchronous_commit on); database round trip (`select 1`, n=3,000): p50 0.82 ms, p95 1.29 ms, max 2.15 ms |
| Source | the working tree of 2026-12-14 (same backend source as images `final4`/`final5`) |

### Ingestion (`IngestionBenchmarkIT`, `-Dbench.phases=steady,burst -Dbench.tenants=10 -Dbench.steadySeconds=600 -Dbench.burstEvents=20000`)

Synthetic events through the real HTTP ingestion endpoint (8 client threads, bearer token with the connector scopes) and the real outbox worker; event mix and unequal tenant shares as described in `PHASE3_TEST_REPORT.md` section 6. 2 tests, 0 failures; run time 2,554 s. Full report: `docs/benchmarks/r13-final-ingest-2026-12-14.txt`; resource samples: `r13-final-ingest-resources-2026-12-14.csv`.

| Measurement | Steady: 10 tenants at the NFR-06 mean rate, 10 min | Burst: 4 tenants, 20,000 events as fast as accepted |
|---|---:|---:|
| Requests (accepted, duplicate, invalid, errors) | 6,944 (6,689, 180, 75, 0) | 20,000 (19,316, 506, 178, 0) |
| Accepted rate | 11.15 events/s | 168.00 events/s (send phase 115.0 s) |
| Drain after the last request | 0.5 s | 1,070.8 s |
| Sustained end to end (accept to processed) | 11.14 events/s | **16.29 events/s** (about 1.41 million a day) |
| HTTP accept latency p50 / p95 / p99 | 29.1 / 39.9 / 48.3 ms | 43.7 / 61.6 / 77.8 ms |
| Outbox lag p50 / p95 / max | 0.11 / 0.48 / 0.92 s | 476 / 541 / 544 s (backlog) |
| Queue depth p95 / max | 12 / 25 (flat in every one of 58 windows) | 34,423 / 35,348 |
| **Event to finding (terminations) p50 / p95 / p99 / max** | **0.21 / 0.46 / 0.57 / 0.62 s** (n=216) | 636 / 921 / 987 / 1,019 s (n=488; queued behind the burst) |
| Event to normalised p95 | 0.19 s | 497 s |
| Facts per accepted event | 1.537 | 1.470 |
| Database growth per event (listed tables, incl. indexes) | 9,599 bytes (915 MB per 100,000) | 9,648 bytes (920 MB per 100,000) |
| Retries, dead events | 0, 0 | 0, 0 |
| Findings created | 298 | 878 |

Integrity checks after the run, each 0: events still RECEIVED or RETRYING, events with no processing record, outbox rows not done, rows needing a retry, duplicate events, duplicate findings, facts or event links in another tenant, cross-tenant processed-event records, per-partition ordering violations.

Resources (30-second samples, n=75): the PostgreSQL container used 61.5 % of one core on average (p95 81.9 %, max 98.5 %) and 218 MiB of memory on average (max 322 MiB). The application JVM was not sampled separately.

What this says, compared with Phase 3 (`PHASE3_TEST_REPORT.md` 6.1 and the parallel-worker table):

- **At the NFR-06 mean rate for 10 tenants the system kept up**: the queue stayed flat (depth at most 25), the backlog drained in 0.5 s, and event-to-finding p95 was 0.46 s against the five-minute NFR-04 limit. This matches the Phase 3 parallel-worker results (p95 0.47 s over one hour, 0.38 s over 20 minutes). It is a 10-minute run, not a soak.
- **Measured processing capacity of one worker on this machine was about 16.3 events a second** under a 20,000-event backlog, about 1.4 times the 10-tenant mean load. Phase 3 measured 26.6 events a second on a 4,000-event burst with the same parallel worker; the two runs differ in burst size and in host memory pressure (160 to 851 MB free here), and the difference was not investigated. Neither figure is a capacity statement for another machine.
- **A burst far above the mean rate is accepted at once and processed late**: 20,000 events in 115 s produced a backlog that took about 18 minutes to clear, during which findings arrived up to about 17 minutes after their event (p95 921 s), above the five-minute NFR-04 limit. NFR-04 is stated for pilot scale, not for bursts of this size; this is recorded as observed behaviour, not as a pass or a failure. Accepted events are durable, and none was lost, retried or duplicated.

### Point-in-time memory reads (`MemoryBenchmarkIT`, `-Dbench.tenants=10 -Dbench.fullTenants=1 -Dbench.persons=10000 -Dbench.accounts=50000 -Dbench.smallFactor=0.1`)

Five years of synthetic bitemporal history (2021-11-02 to 2026-11-01), bulk-loaded, then read through the real service (authorisation, read-only repeatable-read transaction, row-level security, SQL, resolution). 1 test, 0 failures; run time 1,232 s. Full report with the query plans: `docs/benchmarks/r14-final-memory-2026-12-14.txt`; resource samples: `r14-final-memory-resources-2026-12-14.csv`.

**Dataset: smaller than the Phase 2 run.** One tenant at the full NFR-06 entity scale (10,000 persons, 50,000 accounts, 1,109,998 facts) and nine at one tenth of it: 2,108,956 facts and 1,151,534 supersessions in all, about 1.4 GB (fact 983 MB, supersession 412 MB, entity 33 MB, incl. indexes), loaded in 774 s. Phase 2 (`PHASE2_ACCEPTANCE_REPORT.md` 6.1, `docs/benchmarks/p2-ac-05-report.txt`) loaded all ten tenants at full scale (11.1 million facts, 6.7 GB, larger than memory). The full-scale load was not repeated because of the disk space and time it needs on this machine.

Consistency: 600 random probes of the loaded data matched the generator's expected state when read through the service.

| Query (n) | p50 | p95 | p99 | max | Phase 2 p95 (10 full tenants) |
|---|---:|---:|---:|---:|---:|
| CURRENT, account (2,000) | 17.96 ms | **116.80 ms** | 349.81 ms | 2,101.55 ms | 41.89 ms |
| CURRENT, person (2,000) | 15.99 ms | 87.27 ms | 279.64 ms | 1,257.73 ms | 24.19 ms |
| WORLD_AT(T), account (2,000) | 13.23 ms | 30.67 ms | 62.61 ms | 505.44 ms | 20.37 ms |
| KNEW_AT(T), account (2,000) | 12.75 ms | 17.63 ms | 22.70 ms | 167.13 ms | 17.09 ms |
| AS_OF(T, T+3d), person (2,000) | 13.47 ms | 29.12 ms | 65.50 ms | 729.02 ms | 18.71 ms |
| Supplementary: incoming WORLD_AT(T), asset (500) | 39.24 ms | **137.66 ms** | 290.87 ms | 677.03 ms | 42.53 ms |
| Write: observed fact superseding the previous (1,000) | 31.99 ms | 131.79 ms | 411.38 ms | 2,179.76 ms | 32.51 ms |

What this says:

- **Every point-in-time query type had a p95 far below the 2-second NFR-08 limit** (highest 137.66 ms), and the plans use the indexes.
- **The tails were much heavier than in Phase 2**, and the medians and the KNEW_AT p95 were not. Two single requests exceeded 2 seconds (one CURRENT account read at 2,101.55 ms and one write at 2,179.76 ms). During the run free host memory was 26 to 537 MB (mean 140 MB over the 30-second samples) and the PostgreSQL container held up to 1,124 MiB, so the host was under heavy memory pressure (paging was not measured). The likeliest cause of the tail is that memory pressure, not the data volume (the dataset is a fifth of Phase 2's), but it was not investigated further. The limit is stated as a p95 and that is met; the maxima are reported because they exceed it.
- This does not change NFR-06 or NFR-08: both stay PARTIAL (one machine, smaller dataset than Phase 2, history at the full event rate never loaded).

### Not run

`FullVolumeDryRunIT` (the 9-million-event dry run) was not run: it needs about 12 GB of free disk and several hours, and this machine had 17 GB free with other evidence to preserve. Its last result is in `docs/benchmarks/r8-*` and `r12a-interrupted-9m-dry-run.md`. No soak (24 hours or more), no concurrent read-while-ingest measurement and no hosted measurement was made.
