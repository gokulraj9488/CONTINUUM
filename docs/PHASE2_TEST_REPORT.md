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
| 1 | `mvn -B clean verify` | **BUILD SUCCESS**. Enforcer rules passed (Java 21; Maven 3.9; no Hibernate, JPA or in-memory databases). Compilation with `-Xlint:all` produced no warnings. Spotless format check passed. SpotBugs reported `BugInstance size is 0`. **270 tests executed (110 unit and architecture, 160 integration on real PostgreSQL), 0 failed.** |
| 2 | `mvn -B dependency:list -DincludeScope=runtime` then `python tools/osv_scan.py` | 93 distinct runtime dependency coordinates checked against osv.dev: **no advisories reported** |
| 3 | `mvn -B dependency:list -DincludeScope=test` then `python tools/osv_scan.py` | 174 coordinates (runtime plus test): initially **one advisory** (GHSA-xxph-c9ww-hj94, Guava 32.1.3, a test-scope transitive of the contract-test library). Pinned to 33.8.0-jre; rescan: **no advisories reported**; contract tests rerun and pass |
| 4 | `mvn -B verify -Pbenchmark -Dit.test=MemoryBenchmarkIT -Dbench.tenants=10 -Dbench.fullTenants=10 -Dbench.persons=10000 -Dbench.accounts=50000` | See section 6 |

Limits of the scans: the advisory check is coordinate-based against one public database. It does not analyse
reachability and reports only what OSV currently knows. SpotBugs runs on main code only.

## 3. Unit and architecture tests (no Docker)

| Class | Tests | Failures | Errors | Skipped | Time (s) |
|---|---:|---:|---:|---:|---:|
| ArchitectureTest | 12 | 0 | 0 | 0 | 11.1 |
| NoHardcodedSecretsTest | 5 | 0 | 0 | 0 | 0.3 |
| NoMutationSqlTest | 2 | 0 | 0 | 0 | 0.2 |
| memory.app.ValueCodecTest | 3 | 0 | 0 | 0 | 0.8 |
| memory.domain.FactContentHashTest | 3 | 0 | 0 | 0 | 0.1 |
| memory.domain.FactResolverTest | 11 | 0 | 0 | 0 | 0.2 |
| memory.domain.PrecedenceRuleTest | 37 | 0 | 0 | 0 | 0.3 |
| memory.domain.ValidPeriodTest | 6 | 0 | 0 | 0 | 0.0 |
| platform.audit.internal.AuditHasherTest | 5 | 0 | 0 | 0 | 0.0 |
| platform.audit.internal.CanonicalJsonTest | 7 | 0 | 0 | 0 | 0.1 |
| platform.authz.internal.PolicyEvaluatorTest | 11 | 0 | 0 | 0 | 0.0 |
| platform.config.ContinuumPropertiesTest | 5 | 0 | 0 | 0 | 8.1 |
| platform.security.LogSanitiserTest | 3 | 0 | 0 | 0 | 0.0 |
| **Total** | **110** | **0** | **0** | **0** | **21.4** |

The 12 architecture rules fail the build on: `platform` depending on `memory`; use of another module's `internal`
packages; an `internal` package being used outside its own package tree; the domain package depending on persistence,
web or application code; persistence depending on application or API code; controllers touching persistence, JDBC or
`javax.sql`; any use of JPA, Hibernate or Spring Data; any in-memory database.

## 4. Integration tests on real PostgreSQL

| Class | Tests | Failures | Errors | Skipped | Time (s) |
|---|---:|---:|---:|---:|---:|
| memory.BitemporalQueryIT | 12 | 0 | 0 | 0 | 74.8 |
| memory.BitemporalReferenceModelIT | 2 | 0 | 0 | 0 | 376.3 |
| memory.ErasureIT | 13 | 0 | 0 | 0 | 13.4 |
| memory.FactWriteIT | 29 | 0 | 0 | 0 | 32.2 |
| memory.ImmutabilityIT | 9 | 0 | 0 | 0 | 9.4 |
| memory.StalenessIT | 7 | 0 | 0 | 0 | 71.6 |
| platform.ApiIT | 15 | 0 | 0 | 0 | 8.6 |
| platform.AuditIT | 18 | 0 | 0 | 0 | 56.6 |
| platform.DatabaseSecurityIT | 6 | 0 | 0 | 0 | 19.8 |
| platform.MigrationAndPrivilegeIT | 3 | 0 | 0 | 0 | 0.2 |
| platform.OpenApiContractIT | 4 | 0 | 0 | 0 | 22.2 |
| platform.OutboxIT | 16 | 0 | 0 | 0 | 6.8 |
| platform.ProductionJarIT | 1 | 0 | 0 | 0 | 25.5 |
| platform.ProvisioningIT | 7 | 0 | 0 | 0 | 1.1 |
| platform.TenantIsolationApiIT | 2 | 0 | 0 | 0 | 8.8 |
| platform.TenantIsolationIT | 16 | 0 | 0 | 0 | 12.7 |
| **Total** | **160** | **0** | **0** | **0** | **739.9** |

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

@@BENCHMARK@@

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

## 9. What these tests do not cover

- **No real identity provider** and no real HRIS or other source system. Authentication is exercised only with tokens
  signed by a key the tests generate.
- **No independent penetration test.** The security review is the implementer's own.
- **No backup, restore or disaster-recovery test**, no multi-node worker test, no failover test.
- **No dedicated-tenant tier** (post-build milestone 1).
- **Production TLS, rate limiting and network exposure** are not tested; there is no deployment environment.
- **NFR-06 event volume** (100,000 events a day for five years) is not generated; see section 6.
- **No usability or accessibility testing** (no UI exists).
- **Concurrency testing is targeted, not exhaustive:** 60 concurrent audit appends on 8 threads, 160 concurrent tenant reads on 8 threads and
  two seeds of a randomised reference-model comparison. No long-duration soak test was run.
- **Mutation and fuzz testing** were not performed.
