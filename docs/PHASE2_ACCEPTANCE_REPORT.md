# CONTINUUM — Phase 2 Acceptance Report

| Field | Value |
|---|---|
| Document | PHASE2_ACCEPTANCE_REPORT.md |
| Phase | 2: Persistent Memory Core and Platform |
| Status | **Submitted for product-owner acceptance.** Not accepted until the product owner says so. |
| Specification baseline | Started from v0.2.1 (commit `2f9e8bc`); Phase 2 delivers v0.3.0 (see [MASTER_PRODUCT_SPEC.md](MASTER_PRODUCT_SPEC.md) section 15 and section 6.5 below) |
| Evidence | [PHASE2_TEST_REPORT.md](PHASE2_TEST_REPORT.md), [PHASE2_SECURITY_REVIEW.md](PHASE2_SECURITY_REVIEW.md) |
| Reproduce | `mvn -B clean verify` (Docker required). Benchmark: see the test report, section 6. |

Statuses use only COMPLETE, PARTIAL, BLOCKED and NOT VERIFIED, as required. COMPLETE means the criterion as written
is met and an executed test shows it.

---

## 1. Acceptance matrix (P2-AC-01 to P2-AC-10)

| Criterion | Status | Evidence | Test |
|---|---|---|---|
| **P2-AC-01** Facts append-only; UPDATE and DELETE through the application role fail. | **COMPLETE** | The application role holds no UPDATE, DELETE or TRUNCATE privilege on any of the 17 append-only tables; each attempt fails with "permission denied". Triggers independently reject mutation even from a superuser (the supersession of a fact leaves its stored row byte-for-byte unchanged, proved by hashing the row before and after). The one exception, clearing personal content during erasure, is itself guarded and tested. No application SQL mutates an append-only table (static check). | `ImmutabilityIT` (9), `NoMutationSqlTest` (2), `TenantIsolationIT.theApplicationRoleCannotUpdateDeleteOrTruncateAnyTenantTable`, `DatabaseSecurityIT` |
| **P2-AC-02** `current()`, `worldAt(T)`, `knewAt(T)` correct over a history of at least 10,000 supersessions, verified against a reference model. | **COMPLETE** | A seeded generator issued 4,000 overlapping writes (mixed basis, six writers, two sources) through the real write path: **10,197 supersessions**. An independent in-memory model, written from the approved rule with plain interval arithmetic, applied the same writes. The two produced the **same number of supersession pieces**, and 600 random (valid time, known time) probes returned **identical sets** of effective, superseded and learned-later facts. A second seed (3,768 supersessions, 400 probes) also matched. 0 discrepancies. Seeds are fixed, so any failure is reproducible. | `BitemporalReferenceModelIT` (2), `BitemporalQueryIT` (12) |
| **P2-AC-03** Supersession precedence by basis is enforced. | **COMPLETE** | All 32 combinations of new basis, existing basis and source relationship are tested against expected outcomes written out from the approved rule, then exercised end to end through the write path: observed over asserted supersedes; asserted never supersedes observed (preserved, conflict recorded); equal rank from different sources preserved and disputed; same-source newer supersedes; inferred supersedes only inferred; two analysts who disagree are both preserved. | `PrecedenceRuleTest` (37), `FactWriteIT` (29) |
| **P2-AC-04** Superseding an input fact flags all dependent conclusions within 5 s (1,000 dependents). | **COMPLETE** | 1,000 conclusions depending on one fact were flagged **303 ms** after the superseding command on an idle machine, and **855 ms** when measured while a benchmark loaded data on the same machine. Flagging is exactly-once under redelivery, through the outbox, and nothing is recomputed or deleted. | `StalenessIT` (7) |
| **P2-AC-05** Point-in-time entity-centric query p95 < 2 s over a five-year synthetic history at NFR-06 scale. | **PARTIAL** | Measured through the real service on a five-year synthetic history at the NFR-06 **entity** scale: **10 tenants, each with 10,000 persons and 50,000 identity accounts; 11,105,261 facts; 6,066,556 supersessions; a 6.7 GB database on a machine with 3.5 GiB of database memory.** The **highest p95 was 41.9 ms** (CURRENT, account) against a 2,000 ms limit; all five entity-centric workloads were between 17 and 42 ms at p95, and the supplementary 'who has access to this asset' query was 42.5 ms. 600 probes confirmed the bulk-loaded data reads back correctly. **Why PARTIAL:** NFR-06 also lists 100,000 events a day per tenant (about 1.8 billion facts over five years), which was **not** generated and cannot be on this machine. The history tested is about 770 facts a day per tenant. The product owner should rule whether that figure describes history size or ingest rate; ingest rate is untested because no connectors exist. Single-threaded; no concurrent read load test. Raw outputs: [benchmarks/](benchmarks/p2-ac-05-report.txt). **Section 6.1 states precisely what this does and does not prove.** | `MemoryBenchmarkIT` (`-Pbenchmark`) |
| **P2-AC-06** Every endpoint rejects cross-tenant access; 100% endpoint coverage. | **COMPLETE** | Endpoints are discovered from Spring MVC at run time: **14 of 14** have a cross-tenant case, and the suite fails if an endpoint lacks one. Each case has a positive control proving the victim's data is reachable by its own tenant. Underneath, tenant isolation is tested adversarially as the real application role. | `TenantIsolationApiIT` (2), `TenantIsolationIT` (16), `ApiIT` (15) |
| **P2-AC-07** Audit verifier detects a single-byte modification anywhere in a 100,000-record chain. | **COMPLETE** | A 100,000-record chain verified in about 0.8 to 2.9 s. A one-character change to the details at the start (sequence 1), middle (73,421) and end (100,000), and a one-byte flip of a stored hash (at 50,000), were each detected at the exact sequence, and each restoration verified clean. Edits to every field, previous-hash links, deletion, reordering and forged records are also detected. **Limits are stated and demonstrated:** tail truncation and a consistent full rewrite are **not** detected without external anchoring (`knownLimitation_*` tests). | `AuditIT` (18) |
| **P2-AC-08** Tombstoning removes personal content, leaves structure queryable, creates an audit record. | **COMPLETE, with documented limits** | Personal content is physically cleared in the live tables (verified by searching raw table text); cascades through `holds` to the person's accounts and their evidence metadata; structure, times, basis, actor and non-personal values remain queryable; erased content cannot be recovered through normal queries; the erasure is audited with identifiers and counts only; only `privacy_admin` may run it. **Limits, demonstrated not hidden:** the cleared text was still physically present in dead tuples (5 copies) until `VACUUM FULL`; erasure does not automatically cover backups, WAL archives, replicas, application logs, external systems, platform actor records or dead tuples before vacuum, and no universal or regulatory-complete erasure is claimed. | `ErasureIT` (13) |
| **P2-AC-09** OpenAPI valid; every endpoint covered by contract tests. | **COMPLETE** | The generated document is validated, is byte-for-byte stable across runs and after serving traffic, and matches the committed snapshot. **14 of 14** operations are exercised with real requests and their real responses, including error responses, validated against the document. Operation coverage is computed from the document. | `OpenApiContractIT` (4) |
| **P2-AC-10** Threat model reviewed and updated; no open critical findings. | **COMPLETE (self-review)** | Threats T1 to T9 reviewed against the implemented system; 13 findings recorded with severity and status; **no Critical or High finding is open**. This is the implementer's review, not an independent assessment or penetration test, and the review document says so. | [PHASE2_SECURITY_REVIEW.md](PHASE2_SECURITY_REVIEW.md) |

## 2. Exit gate checklist

| # | Exit condition | Status | Evidence |
|---|---|---|---|
| 1 | All P2-AC-01 to P2-AC-10 mapped to implementation evidence | MET (one criterion PARTIAL) | Section 1 |
| 2 | All required migrations apply | MET | V001 to V010 applied in order on PostgreSQL 16.4 (`MigrationAndPrivilegeIT`); the packaged jar also applied them itself (`ProductionJarIT`) |
| 3 | Application builds with Java 21 | MET | Enforcer rule `[21,22)`; `release 21`; built on JDK 21.0.11 |
| 4 | PostgreSQL integration tests pass | MET | 163 of 163 (and 116 of 116 unit and architecture tests) after the final audit corrections |
| 5 | Tenant isolation tests pass as a non-owner, non-superuser role | MET | `TenantIsolationIT`, `TenantIsolationApiIT`, `DatabaseSecurityIT`, startup self-check |
| 6 | Bitemporal and supersession tests pass | MET | `BitemporalQueryIT`, `BitemporalReferenceModelIT`, `FactWriteIT`, `PrecedenceRuleTest` |
| 7 | Provenance tests pass | MET | `FactWriteIT` (actor, source, authorisation, times on every fact), `BitemporalQueryIT`, `ErasureIT` (structure and provenance survive) |
| 8 | Audit integrity tests pass | MET | `AuditIT` |
| 9 | Erasure tests pass | MET | `ErasureIT` |
| 10 | Outbox tests pass | MET | `OutboxIT` (16): rollback atomicity, retry and backoff, dead events, duplicate delivery, crash recovery, ordering, privileges |
| 11 | Architecture boundary tests pass | MET | `ArchitectureTest` (12 rules) |
| 12 | Documentation reflects the implementation accurately | MET | Updated ADRs, domain model, architecture, master spec, roadmap, changelog; new implementation, database, security, test and acceptance documents; links audited |
| 13 | No unresolved critical or high-severity implementation security findings | MET (within the limits of a self-review) | Security review section 3 |
| 14 | Known limitations and deferred requirements documented | MET | Section 4 below; implementation notes section 9 |
| 15 | Acceptance report contains reproducible evidence | MET | Commands and outputs in the test report |

## 3. Other directive requirements

| Requirement | Status |
|---|---|
| Git repository with baseline commit | Done: baseline `2f9e8bc`; implementation committed |
| Java 21, Spring Boot, Maven, Enforcer, formatting, static analysis | Done; Spotless and SpotBugs run in `verify` |
| Health and readiness endpoints, structured logging, consistent errors, API conventions, OpenAPI | Done and tested (`ApiIT`, `ProductionJarIT`) |
| Environment configuration and validation | Done (`ContinuumPropertiesTest`, `NoHardcodedSecretsTest`) |
| Roles and privileges, HikariCP, Flyway, transaction management, connection health | Done and tested |
| Migrations V001 to V010 as planned | Done; none edited after application; no V011 was needed |
| WP12 synthetic generator and benchmark harness | Done; 11.1 million-fact benchmark executed and its output committed |
| Documentation deliverables | Done (section 5) |
| Phase 3 functionality, AI, LLM, frontend, GRC register | **Not started**, as required |

## 4. Known limitations and deferred requirements

**Limits of what was built (see the security review for detail)**
- Tenant isolation does not defend against a fully compromised application process (SR-01).
- Erasure clears personal content in the live tables only. It does **not** automatically cover backups, WAL archives, replicas, application logs, external systems, platform actor records (`display_name`, `subject`) or dead tuples before vacuum. Vacuuming after an erasure and managing backup retention are operational requirements that the product does not perform. CONTINUUM does not claim universal or regulatory-complete erasure. (SR-02, SR-06, SR-07)
- The audit chain alone does not detect tail truncation or a consistent rewrite; anchoring is deferred (SR-03).
- Authentication is tested only against locally signed tokens and a local stand-in identity provider, never a real one. The production issuer and audience rules are now tested, including startup refusal (SR-04, section 6.3).
- Ordering of outbox events per partition holds for a single worker instance.
- `recorded_at` comes from the application clock, not the commit instant, so commit order can differ slightly from timestamp order and very recent `knownAt` answers are not yet stable (SR-12, section 6.2).

**Requirements not met in Phase 2**
- FR-M-07 entity resolution: data model only, no matching algorithm (PARTIAL; Phase 3).
- FR-M-12 import from a GRC system (DEFERRED).
- A multi-hop neighbourhood query and an API to publish policy versions (deferred).
- NFR-06 event volume, NFR-09 encryption at rest and per-tenant keys, NFR-10 distributed tracing (deployment and post-build milestone 1).
- External audit anchoring, dedicated-tenant tier, backup and DR drills, rate limiting, TLS, penetration test (post-build milestone 1).

**Decision status**
- D-1, D-3, D-4, D-5, D-6 approved and followed. D-7 (formal acceptance of ADRs 001 to 009, 012, 014 to 016 as a set) remains open; Phase 2 implemented ADRs 007, 008, 009 and 015 not at all.

**What this is not.** A successful synthetic demonstration is not enterprise readiness. No real system, real data, customer, auditor or regulator has been involved.

## 5. Documents delivered or updated

New: [PHASE2_IMPLEMENTATION.md](PHASE2_IMPLEMENTATION.md), [PHASE2_DATABASE_DESIGN.md](PHASE2_DATABASE_DESIGN.md), [PHASE2_SECURITY_REVIEW.md](PHASE2_SECURITY_REVIEW.md), [PHASE2_TEST_REPORT.md](PHASE2_TEST_REPORT.md), this report, [api/openapi.json](api/openapi.json), `README.md`, `CHANGELOG.md`.
Updated: [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md), [SYSTEM_ARCHITECTURE.md](SYSTEM_ARCHITECTURE.md), [DOMAIN_MODEL.md](DOMAIN_MODEL.md), [MASTER_PRODUCT_SPEC.md](MASTER_PRODUCT_SPEC.md), [PHASE_ROADMAP.md](PHASE_ROADMAP.md), [PRODUCT_REQUIREMENTS.md](PRODUCT_REQUIREMENTS.md) (NFR-01 wording), [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md) (threat-model review note).

## 6. Final audit corrections

The product owner's final audit asked for targeted corrections only. Nothing was restarted or redesigned, the approved
architecture is unchanged, and no AI integration or Phase 3 work was added. One small code change was needed (a startup
guard, section 6.3); everything else is documentation and tests.

### 6.1 P2-AC-05 and NFR-06 (remains PARTIAL)

NFR-06 lists two different things for a pilot tenant: **data volume** (10,000 persons, 50,000 identity accounts, five
years of history) and an **event rate** (100,000 events a day). They are measured in different ways and the criterion
P2-AC-05 is about the first: "point-in-time entity-centric query p95 < 2 s over synthetic 5-year history at NFR-06
scale". One event is **not** assumed to be one fact. An event can produce zero, one or several facts, and the ratio is not
known until Phase 3 connectors and canonical event types exist.

**What the 11.1-million-fact benchmark proves**
- Latency of point-in-time reads (current, world-at, knew-at and as-of) for one account or person, through the real
  service, with authorisation, row-level security as the application role, and explicit SQL.
- At the entity scale of the criterion: 10 tenants, each with 10,000 persons and 50,000 accounts, over a five-year history
  of 11,105,261 facts and 6,066,556 supersessions, on a database larger than memory (6.7 GB against 3.5 GiB), so reads
  came from disk. The highest p95 was 41.9 ms against the 2,000 ms limit, and the plans use indexes.
- That the bulk-loaded data reads back correctly (600 probes, no discrepancies).

**What it does not prove**
- **Event ingestion throughput.** No ingestion path exists in Phase 2. The only write measurement is 1,000 sequential
  writes (p95 32.5 ms), not a sustained rate.
- **Latency at the history volume that 100,000 events a day would create.** Over five years that is 182.5 million events
  per tenant. At one fact per event that is 182.5 million facts per tenant, and the benchmark holds about 1.1 million per
  tenant, roughly 0.6 percent of it. The real ratio is unknown, so the true volume is unknown.
- Concurrent read load, maintenance (vacuum) effects at larger scale, entities with unusually long histories, and real
  access patterns.

**How Phase 3 will measure event ingestion throughput.** Extending P3-AC-02 (which already requires a load test at
100,000 events a day), the Phase 3 load test will report, from the synthetic connectors and the real ingestion path:
sustained events accepted per second at the average rate (about 1.2 a second) and at a stated multiple of it; the time from
an event arriving to its facts being queryable; the **measured** facts-per-event ratio for each canonical event type;
and the effect of running point-in-time reads at the same time. The ratio is reported, never assumed.

**What additional historical dataset closes the five-year query criterion.** This needs the product owner's ruling.
- *If the entity scale is what the criterion means,* the existing evidence may be accepted and the criterion becomes
  COMPLETE on that ruling, with no further data.
- *If history at the full event rate is meant,* one tenant must be loaded with five years of history at the measured
  facts-per-event ratio, alongside other tenants, and the same benchmark harness (`-Pbenchmark`) rerun, including entities
  with long histories. Until the ratio is measured in Phase 3, a bracketing run at one fact per event (182.5 million facts
  for one tenant) is the cautious choice. At the measured density of about 600 bytes per fact including supersessions and
  indexes (6.7 GB over 11.1 million facts), that is roughly 110 GB. **This is an estimate from arithmetic, not a
  measurement**, and it needs a machine with correspondingly more disk and memory than this one.
- Recommendation: keep PARTIAL now, take the measured ratio in Phase 3, and make the large-history rerun a condition of
  post-build milestone 1 (pilot readiness).

### 6.2 Recorded-time semantics

`recorded_at` is assigned from the application clock and is not the database commit timestamp. The implications for
point-in-time reconstruction, and the future decision needed if stronger transaction-time semantics become necessary,
are in [PHASE2_DATABASE_DESIGN.md section 5.3](PHASE2_DATABASE_DESIGN.md#53-temporal-queries), summarised in SR-12 of the
security review and in the domain model. In short: same-key writers are serialised, so their timestamps follow commit
order on a steady clock; different keys are not ordered against each other; answers for the last few tens of milliseconds
can change; and reconstruction means "as the system had recorded it", not "as a reader could see it". The storage model
is unchanged.

### 6.3 JWT issuer and audience

Inspection showed that the production decoder is Spring Boot's property-driven decoder, with no custom code. The
production profile sets the issuer and audience from required environment variables. Two things were found:
- Existing tests replaced the decoder with a test one, so the audience rule had never been exercised.
- **A real gap:** Spring Boot skips audience validation when the configured list is empty, so a blank audience would have
  accepted tokens minted for any other API of the same issuer, and a missing variable did not stop startup.

Fix: `ProductionAuthenticationGuard` refuses to start the production profile without an issuer and a non-blank audience.
Authentication requirements were not weakened.

Tests, all passing: `ProductionJwtDecoderTest` (6, using the real production configuration file) and
`ProductionAudienceJarIT` (3, the packaged jar as a separate process).
- Correct issuer and audience: accepted.
- Wrong audience, no audience, wrong issuer: rejected.
- Missing audience, and blank audience: the application exits with an error naming `CONTINUUM_OIDC_AUDIENCE`.
- Running with an audience: 200 for a good token, 401 for the three bad ones.

Limit: the identity provider in these tests is a local stand-in that serves discovery and keys. No real provider was used.

### 6.4 Erasure limitations

The same statement now appears in the database design, implementation notes, security review (SR-02 and section 4), this report, and the master specification (P2-3):

> Erasure clears personal content in the live tables only. It does **not** automatically cover backups, WAL archives, replicas, application logs, external systems, platform actor records (`display_name`, `subject`) or dead tuples before vacuum. Vacuuming after an erasure and managing backup retention are operational requirements that the product does not perform. CONTINUUM does not claim universal or regulatory-complete erasure.

The operational requirements to vacuum after erasure and to manage backup retention are preserved.

### 6.5 Specification version baseline

Findings before the correction: the master specification header and the other eight specification documents said 0.2.0
although the master change log already listed 0.3.0; the implementation notes said v0.2.1; this report said v0.3.0; the
changelog had no 0.3.0 section. Evidence used: the baseline commit message (`2f9e8bc`, "docs: Phase 1 documentation baseline
(v0.2.1) and Phase 2 Stage 1 review"), the master specification's own change log (0.1.0, 0.2.0, 0.2.1, 0.3.0, all dated 2026-11-12), and the
changelog headings.

Resolution, with no version invented: **Phase 2 started from specification v0.2.1 and delivers v0.3.0.** The headers of
all nine specification documents now read 0.3.0, the changelog section is 0.3.0, the implementation notes say they
started from v0.2.1, and the Phase 2 reports state both. The software build version in `pom.xml` (0.1.0-SNAPSHOT) is
separate from the specification version and is unchanged. The Stage 1 review is a dated record and still says it was
written against documentation 0.2.0, which was the header at the time.

### 6.6 Commands run and results

| Command | Result |
|---|---|
| `mvn -B -o test -Dtest=ProductionJwtDecoderTest` (first run, before the guard) | 6 run, 5 failed, 1 error: the tests assumed a key-based decoder, and two exposed the missing-audience gap |
| `mvn -B -o test -Dtest=ProductionJwtDecoderTest` (after the guard and a local identity provider) | 6 run, 0 failed |
| `mvn -B -o verify -Dit.test=ProductionAudienceJarIT -Dtest=ProductionJwtDecoderTest -Dsurefire.failIfNoSpecifiedTests=false` | 6 and 3 passed; SpotBugs then reported 1 finding (a throwing constructor), fixed by making the guard class final |
| `mvn -B -o clean verify` | **BUILD SUCCESS.** 279 tests (116 unit and architecture, 163 integration), 0 failed. Enforcer, Spotless and SpotBugs (0 bug instances) passed. Log: `scan-output/verify-audit.log` |
| Documentation link and anchor audit across all Markdown files | See the test report, section 10 |

The benchmark was **not** rerun, because the corrections do not touch the read or write path it measures.

## 7. Recommendation

**READY FOR PHASE 2 ACCEPTANCE, conditional on one ruling.** The final audit corrections (section 6) are complete.

Nine of ten criteria are COMPLETE with executed evidence. **P2-AC-05 is PARTIAL**: latency at the NFR-06 entity scale is
excellent (highest p95 41.9 ms against a 2 s limit), but the 100,000-events-a-day figure in NFR-06 was not reproduced, and
I do not claim otherwise. Please either accept the entity-scale measurement as satisfying the criterion, or tell me to
treat the event-rate figure as ingest throughput and move that measurement to Phase 3, when connectors exist.

The 15 exit-gate conditions are met as stated in section 2, with the limits in section 4. Those limits are real and are
the first thing to read: tenant isolation does not defend against a compromised application process; erasure does not
reach backups or dead tuples before vacuum; the audit chain alone does not detect truncation or a consistent rewrite;
nothing has been tested against a real identity provider or any real system (the audience rule is tested against a local stand-in); `recorded_at` is the application clock, not the commit instant.

Phase 3 has **not** been started, as instructed. D-7 remains open.
