# CONTINUUM — Phase 2 Test Report

| Field | Value |
|---|---|
| Document | PHASE2_TEST_REPORT.md |
| Status | Records commands that were executed and their actual results |
| Related | [PHASE2_ACCEPTANCE_REPORT.md](PHASE2_ACCEPTANCE_REPORT.md), [PHASE2_SECURITY_REVIEW.md](PHASE2_SECURITY_REVIEW.md) |

Every number in this document was produced by a command run on the machine described below and copied from its
output. Nothing is estimated. Where something was not tested, it says so.

---

## 1. Environment

| Item | Value |
|---|---|
| Machine | Windows 11 Home, 12 logical CPUs, 7.4 GB RAM |
| JDK | Oracle JDK 21.0.11 (`JAVA_HOME`); the JDK on `PATH` is 25 and is not used by the build |
| Maven | 3.9.16 |
| Docker | Docker Desktop 29.5.3; the Linux VM has 3.5 GiB RAM |
| Database for all persistence, RLS and benchmark tests | PostgreSQL 16.4 (`postgres:16.4-alpine`), started by Testcontainers 2.0.5. **No H2, HSQLDB, Derby or mocked database is used anywhere**; the build bans them |
| Application | Spring Boot 4.1.2, Flyway 12.4.0, HikariCP 7.0.2, PostgreSQL JDBC 42.7.14 |
| Database role used by tests | `continuum_app`: not owner, not superuser, no BYPASSRLS (asserted by `MigrationAndPrivilegeIT` and re-checked on every application start) |

## 2. Commands and results

| # | Command | Result |
|---|---|---|
| 1 | `mvn -B clean verify` | **BUILD SUCCESS**. Enforcer rules passed (Java 21; Maven 3.9; no Hibernate, JPA or in-memory databases). Compilation with `-Xlint:all` produced no warnings. Spotless format check passed. SpotBugs reported `BugInstance size is 0`. **279 tests executed (116 unit and architecture, 163 integration on real PostgreSQL), 0 failed.** This is the run after the final audit corrections (section 10); the run before them executed 270 (110 and 160). Log: `scan-output/verify-audit.log`. |
| 2 | `mvn -B dependency:list -DincludeScope=runtime` then `python tools/osv_scan.py` | 93 distinct runtime dependency coordinates checked against osv.dev: **no advisories reported** |
| 3 | `mvn -B dependency:list -DincludeScope=test` then `python tools/osv_scan.py` | 174 coordinates (runtime plus test): initially **one advisory** (GHSA-xxph-c9ww-hj94, Guava 32.1.3, a test-scope transitive of the contract-test library). Pinned to 33.8.0-jre; rescan: **no advisories reported**; contract tests rerun and pass |
| 4 | `mvn verify -Pbenchmark ... -Dbench.tenants=10 -Dbench.fullTenants=10 -Dbench.persons=10000 -Dbench.accounts=50000` | **BUILD SUCCESS**. See section 6: highest p95 41.9 ms at 10 tenants, 11.1 million facts |

Limits of the scans: the advisory check is coordinate-based against one public database. It does not analyse
reachability and reports only what OSV currently knows. SpotBugs runs on main code only.

## 3. Unit and architecture tests (no Docker)

| Class | Tests | Failures | Errors | Skipped | Time (s) |
|---|---:|---:|---:|---:|---:|
| ArchitectureTest | 12 | 0 | 0 | 0 | 3.0 |
| NoHardcodedSecretsTest | 5 | 0 | 0 | 0 | 0.1 |
| NoMutationSqlTest | 2 | 0 | 0 | 0 | 0.1 |
| memory.app.ValueCodecTest | 3 | 0 | 0 | 0 | 0.5 |
| memory.domain.FactContentHashTest | 3 | 0 | 0 | 0 | 0.0 |
| memory.domain.FactResolverTest | 11 | 0 | 0 | 0 | 0.1 |
| memory.domain.PrecedenceRuleTest | 37 | 0 | 0 | 0 | 0.2 |
| memory.domain.ValidPeriodTest | 6 | 0 | 0 | 0 | 0.0 |
| platform.audit.internal.AuditHasherTest | 5 | 0 | 0 | 0 | 0.0 |
| platform.audit.internal.CanonicalJsonTest | 7 | 0 | 0 | 0 | 0.0 |
| platform.authz.internal.PolicyEvaluatorTest | 11 | 0 | 0 | 0 | 0.0 |
| platform.config.ContinuumPropertiesTest | 5 | 0 | 0 | 0 | 0.7 |
| platform.security.LogSanitiserTest | 3 | 0 | 0 | 0 | 0.0 |
| platform.security.ProductionJwtDecoderTest | 6 | 0 | 0 | 0 | 3.3 |
| **Total** | **116** | **0** | **0** | **0** | **8.1** |

The 12 architecture rules fail the build on: `platform` depending on `memory`; use of another module's `internal`
packages; an `internal` package being used outside its own package tree; the domain package depending on persistence,
web or application code; persistence depending on application or API code; controllers touching persistence, JDBC or
`javax.sql`; any use of JPA, Hibernate or Spring Data; any in-memory database.

## 4. Integration tests on real PostgreSQL

| Class | Tests | Failures | Errors | Skipped | Time (s) |
|---|---:|---:|---:|---:|---:|
| memory.BitemporalQueryIT | 12 | 0 | 0 | 0 | 19.5 |
| memory.BitemporalReferenceModelIT | 2 | 0 | 0 | 0 | 214.3 |
| memory.ErasureIT | 13 | 0 | 0 | 0 | 5.7 |
| memory.FactWriteIT | 29 | 0 | 0 | 0 | 7.7 |
| memory.ImmutabilityIT | 9 | 0 | 0 | 0 | 2.5 |
| memory.StalenessIT | 7 | 0 | 0 | 0 | 33.3 |
| platform.ApiIT | 15 | 0 | 0 | 0 | 3.8 |
| platform.AuditIT | 18 | 0 | 0 | 0 | 14.6 |
| platform.DatabaseSecurityIT | 6 | 0 | 0 | 0 | 2.7 |
| platform.MigrationAndPrivilegeIT | 3 | 0 | 0 | 0 | 0.1 |
| platform.OpenApiContractIT | 4 | 0 | 0 | 0 | 3.7 |
| platform.OutboxIT | 16 | 0 | 0 | 0 | 2.6 |
| platform.ProductionAudienceJarIT | 3 | 0 | 0 | 0 | 21.4 |
| platform.ProductionJarIT | 1 | 0 | 0 | 0 | 7.8 |
| platform.ProvisioningIT | 7 | 0 | 0 | 0 | 0.6 |
| platform.TenantIsolationApiIT | 2 | 0 | 0 | 0 | 2.1 |
| platform.TenantIsolationIT | 16 | 0 | 0 | 0 | 3.3 |
| **Total** | **163** | **0** | **0** | **0** | **345.7** |

## 5. Evidence printed by the tests

These lines are produced by the tests themselves when they pass, and are copied from the build output.

```
P2-AC-02 evidence: seed=7 writes=1500 supersessions=3768 probes=400
P2-AC-02 evidence: seed=20260301 writes=4000 supersessions=10197 probes=600
Erasure evidence: marker copies in heap before=5, after erase before vacuum=5
P2-AC-04 evidence: 1000 dependents flagged 855 ms after the supersession command
P2-AC-07 evidence: generated 100000 records in 35178 ms
P2-AC-07 evidence: verified 100000 records in 2877 ms
P2-AC-09 evidence: 14 of 14 operations covered by contract tests
P2-AC-06 evidence: 14 of 14 mapped endpoints have a cross-tenant case
```

Note on P2-AC-04: an earlier run on an otherwise idle machine measured **303 ms**; the figure above was measured while a large benchmark was loading data into another database at the same time. Both are far inside the 5 second limit; neither is a claim about production performance.

## 6. P2-AC-05 benchmark

**Command** (run from a frozen copy of the project, so concurrent work could not alter the classes under test):

```
mvn verify -Pbenchmark -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=MemoryBenchmarkIT \
    -Dbench.tenants=10 -Dbench.fullTenants=10 -Dbench.persons=10000 -Dbench.accounts=50000 -Dbench.runs=2000
```

Result: **BUILD SUCCESS**, 1 test. Raw outputs, including the full query plans, are committed:
[benchmarks/p2-ac-05-report.txt](benchmarks/p2-ac-05-report.txt) and [benchmarks/p2-ac-05-latency.json](benchmarks/p2-ac-05-latency.json).

### 6.1 What was measured, and on what

| Item | Value |
|---|---|
| Data | Deterministic synthetic organisation (seed 20260301). No real data. |
| Tenants | **10**, each at the NFR-06 entity scale: **10,000 persons and 50,000 identity accounts** |
| Entities | 609,000 (60,900 per tenant: persons, accounts, assets, org units, controls, risks, policies, obligations) |
| Facts | **11,105,261** (about 1.11 million per tenant) |
| Supersessions | **6,066,556** |
| Recorded conflicts | 6,760 (human claims contradicting observations; two sources disagreeing) |
| History | **Five years** (2021-11-02 to 2026-11-01); accounts toggled up to four times, 12 last-login observations each, access grants and holders |
| Database size | `fact` 4,344 MB, `fact_supersession` 2,170 MB, `entity` 169 MB (including indexes): about 6.7 GB in a Docker VM with 3.5 GiB of RAM, so the data does **not** fit in memory and queries read from disk (see the plan: `read=691` buffers) |
| Load | 2,149 s for all ten tenants by bulk `COPY` |
| Where the queries ran | Through the **real service**: authorisation, a read-only repeatable-read transaction, row-level security as `continuum_app`, explicit SQL, resolution. 300 warm-up and 2,000 measured queries per workload, single-threaded, random entity and random time each |

### 6.2 Is the loaded data correct?

The bulk loader writes rows with the shapes the real write path produces, so it was checked rather than trusted: **600
random (account, valid time) probes of the bulk-loaded data, read through the real service, matched the generator's own
expected state.** Zero discrepancies.

### 6.3 Latency

| Workload (entity-centric point-in-time) | n | p50 | p95 | p99 | max |
|---|---:|---:|---:|---:|---:|
| CURRENT (account) | 2,000 | 23.7 ms | **41.9 ms** | 71.4 ms | 157.3 ms |
| CURRENT (person) | 2,000 | 17.2 ms | **24.2 ms** | 36.5 ms | 258.0 ms |
| WORLD_AT(T) (account) | 2,000 | 14.1 ms | **20.4 ms** | 23.9 ms | 56.9 ms |
| KNEW_AT(T) (account) | 2,000 | 12.1 ms | **17.1 ms** | 19.3 ms | 22.3 ms |
| AS_OF(T, T+3 days) (person) | 2,000 | 13.4 ms | **18.7 ms** | 22.2 ms | 84.1 ms |
| *Supplementary:* incoming WORLD_AT(T) for an asset (reads about 500 granting accounts) | 500 | 26.5 ms | 42.5 ms | 62.1 ms | 129.9 ms |
| *Write path:* an observed fact that supersedes the previous one (authorisation, validation, insert, supersession, outbox event, audit) | 1,000 | 23.3 ms | 32.5 ms | 37.5 ms | 108.3 ms |

The criterion is a p95 below 2,000 ms. **The highest p95 measured was 41.9 ms.**

Query plans (`EXPLAIN (ANALYZE, BUFFERS)` of the production SQL): a typical account executes in 3.1 ms using
`fact_by_subject` and `supersession_by_superseded`; an asset with 502 incoming grants executes in 35.3 ms using
`fact_by_object`. Both plans use indexes; no sequential scan of a large table occurs. No migration V011 was needed.

### 6.4 What this does and does not show (read before relying on it)

- **Met:** p95 far below 2 s at the NFR-06 entity scale (10 tenants, 10,000 persons and 50,000 accounts each) over a
  five-year history of 11.1 million facts, measured end to end through the real service on a memory-constrained machine.
- **Not generated: the NFR-06 event rate.** NFR-06 also lists 100,000 events a day per tenant. Taken as five years of
  history that would be about 180 million facts per tenant (about 1.8 billion in total), which cannot be generated or stored
  on this machine and is not representative of a pilot. The history actually tested is about 770 facts a day per tenant.
  Query latency here depends on the history of the entity queried, which is bounded, and on index depth, which grows slowly
  with table size; but that is reasoning, **not a measurement**, so P2-AC-05 is marked PARTIAL in the acceptance report
  pending the product owner's ruling on whether the NFR-06 event rate describes history size or ingest rate. (The roadmap's P3-AC-02 already treats 100,000 events/day as an ingest load, which suggests the second reading.) Ingest rate is
  untested in Phase 2 (there are no connectors); the write path measured above is single-threaded.
- **Two different things, not one.** NFR-06 lists both a data volume (entities and five years of history) and an event rate (100,000 events a day per tenant). This benchmark measures the first and says nothing about the second. One event is not assumed to be one fact: an event may yield zero, one or several facts. The acceptance report, section 6.1, states what the benchmark proves, what it does not, and what closes the gap.
- **Single-threaded and sequential.** No concurrent-load test of reads was run.
- **One machine, synthetic data.** Latencies depend on this hardware and on a loader that writes consistent, but
  generated, histories. A real organisation's access patterns will differ.

## 7. Static analysis and dependency scan

| Tool | Configuration | Result |
|---|---|---|
| Java compiler | `release 21`, `-Xlint:all,-processing,-serial` | No warnings |
| Maven Enforcer | Java `[21,22)`, Maven `[3.9,)`, banned: `org.hibernate*`, `jakarta.persistence`, `spring-data-jpa`, `spring-boot-starter-data-jpa`, `h2`, `hsqldb`, `derby` | Passed |
| Spotless | google-java-format 1.28.0 | Passed (check runs in `verify`) |
| SpotBugs 4.10.5.0 | effort Max, threshold Medium, fail on finding | 0 bug instances. 87 `EI_EXPOSE_REP*` and 1 `HRS_REQUEST_PARAMETER_TO_HTTP_HEADER` are excluded with written justification in `spotbugs-exclude.xml`; 8 other findings were fixed |
| OSV scan | `tools/osv_scan.py` | Section 2, commands 2 and 3 |

## 8. Defects the tests found (and that were fixed)

| # | Found by | Defect | Fix |
|---|---|---|---|
| 1 | `TenantIsolationIT` | Advisory-lock statements read a `void` result as a number, which would have failed every command | Statement result no longer read |
| 2 | `ArchitectureTest` | Controllers returned persistence row types | Read models moved to the domain package |
| 3 | `OpenApiContractIT` | The OpenAPI document declared success responses as `*/*` rather than JSON | Controllers declare JSON |
| 4 | `OpenApiContractIT` | The 201 versus 200 (duplicate) response of `recordFact` was undocumented | Both documented |
| 5 | `OpenApiContractIT` | Optional fields were serialised as `null`, which the schemas did not allow | Absent optional values are omitted |
| 6 | `OpenApiContractIT` | Snapshot comparison was sensitive to the operating system's line separator | Normalised |
| 7 | `DatabaseSecurityIT` | Startup refusal threw an unwrapped exception, not the wrapped one the test assumed | Test corrected; behaviour was already right |
| 8 | Benchmark run | A concurrent build recompiled classes under a running benchmark and invalidated that run | The benchmark now runs from a frozen copy of the project and writes partial results as it goes |
| 9 | SpotBugs | Redundant null check, throwing constructor, non-serialisable field, nullness warnings | Fixed |
| 10 | Dependency scan | Vulnerable test-scope Guava | Pinned to a fixed version |
| 11 | `ProductionJwtDecoderTest` (written for the final audit) | In the production profile a **blank** `CONTINUUM_OIDC_AUDIENCE` silently disabled audience validation, and a **missing** one did not stop startup. Before the fix, 2 of the 6 tests failed for exactly this reason | Added `ProductionAuthenticationGuard`, which refuses to start the production profile without an issuer and a non-blank audience; the tests now pass (section 10) |

## 9. What these tests do not cover

- **No real identity provider** and no real HRIS or other source system. Authentication is exercised only with tokens
  signed by a key the tests generate. The production issuer and audience rules are exercised against a local stand-in
  that serves a discovery document and keys (section 10); a real provider's claims, key rotation and outages are not.
- **No independent penetration test.** The security review is the implementer's own.
- **No backup, restore or disaster-recovery test**, no multi-node worker test, no failover test.
- **No dedicated-tenant tier** (post-build milestone 1).
- **Production TLS, rate limiting and network exposure** are not tested; there is no deployment environment.
- **NFR-06 event volume** (100,000 events a day) is not generated, and ingestion throughput is not measured; see section 6.4 and the acceptance report, section 6.1.
- **No usability or accessibility testing** (no UI exists).
- **Concurrency testing is targeted, not exhaustive:** 60 concurrent audit appends on 8 threads, 160 concurrent tenant reads on 8 threads and
  two seeds of a randomised reference-model comparison. No long-duration soak test was run.
- **Mutation and fuzz testing** were not performed.

## 10. Final audit corrections: tests added

The product owner's final audit asked for targeted tests of the production JWT configuration. The production decoder is
not custom code: it is Spring Boot's property-driven resource-server decoder, configured by `application-prod.yml`
(`issuer-uri` and `audiences`, both required from the environment). The tests therefore load that real file.

| Class | Level | What it proves | Result |
|---|---|---|---|
| `ProductionJwtDecoderTest` | Unit, no Docker. Real `application-prod.yml`, Spring Boot resource-server auto-configuration, a local stand-in identity provider serving discovery and keys | A token with the right issuer and audience is accepted. A token for another audience is rejected. A token with no audience is rejected. A token from another issuer is rejected even with the right audience. Production startup fails when the audience is not configured, and when it is blank | 6 of 6 passed |
| `ProductionAudienceJarIT` | Integration. The packaged jar as a separate process with `--spring.profiles.active=prod` | The process exits non-zero, naming `CONTINUUM_OIDC_AUDIENCE`, when the audience is absent, and when it is blank. With an audience set, the running application returns 200 for a correct token and 401 for a wrong audience, no audience, and a wrong issuer | 3 of 3 passed |

Commands run, with actual results:

```
mvn -B -o test -Dtest=ProductionJwtDecoderTest        -> first run, before the fix: Tests run: 6, Failures: 5, Errors: 1
mvn -B -o test -Dtest=ProductionJwtDecoderTest        -> after the guard and a stand-in provider: Tests run: 6, Failures: 0
mvn -B -o verify -Dit.test=ProductionAudienceJarIT -Dtest=ProductionJwtDecoderTest -Dsurefire.failIfNoSpecifiedTests=false
                                                      -> tests passed (6 and 3); SpotBugs then reported one finding (a throwing constructor)
mvn -B -o clean verify                                -> BUILD SUCCESS; 279 tests, 0 failed; SpotBugs BugInstance size is 0
```

Honest notes on these tests:
- The first run failed because the tests assumed the decoder would use a public key. With `issuer-uri` set, Spring Boot
  discovers keys from the provider instead, so the tests were changed to serve discovery and keys locally. That is the
  production path, which is the point.
- The same first run showed the real defect in item 11 of section 8, now fixed by `ProductionAuthenticationGuard`.
  The existing authentication requirements were not weakened: the local profile, the key-based test decoder and every
  earlier test are unchanged.
- A local stand-in is not an identity provider. Nothing here shows behaviour against a real one.

Documentation check run after the corrections: every relative Markdown link and heading anchor in 17 files was resolved by script; problems found: 0.
