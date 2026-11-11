# CONTINUUM — Phase 2 Acceptance Report

| Field | Value |
|---|---|
| Document | PHASE2_ACCEPTANCE_REPORT.md |
| Phase | 2: Persistent Memory Core and Platform |
| Status | **Submitted for product-owner acceptance.** Not accepted until the product owner says so. |
| Specification baseline | v0.3.0 (see [MASTER_PRODUCT_SPEC.md](MASTER_PRODUCT_SPEC.md) section 15) |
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
| **P2-AC-05** Point-in-time entity-centric query p95 < 2 s over a five-year synthetic history at NFR-06 scale. | **PARTIAL** | Measured through the real service on a five-year synthetic history at the NFR-06 **entity** scale: **10 tenants, each with 10,000 persons and 50,000 identity accounts; 11,105,261 facts; 6,066,556 supersessions; a 6.7 GB database on a machine with 3.5 GiB of database memory.** The **highest p95 was 41.9 ms** (CURRENT, account) against a 2,000 ms limit; all five entity-centric workloads were between 17 and 42 ms at p95, and the supplementary 'who has access to this asset' query was 42.5 ms. 600 probes confirmed the bulk-loaded data reads back correctly. **Why PARTIAL:** NFR-06 also lists 100,000 events a day per tenant (about 1.8 billion facts over five years), which was **not** generated and cannot be on this machine. The history tested is about 770 facts a day per tenant. The product owner should rule whether that figure describes history size or ingest rate; ingest rate is untested because no connectors exist. Single-threaded; no concurrent read load test. Raw outputs: [benchmarks/](benchmarks/p2-ac-05-report.txt). | `MemoryBenchmarkIT` (`-Pbenchmark`) |
| **P2-AC-06** Every endpoint rejects cross-tenant access; 100% endpoint coverage. | **COMPLETE** | Endpoints are discovered from Spring MVC at run time: **14 of 14** have a cross-tenant case, and the suite fails if an endpoint lacks one. Each case has a positive control proving the victim's data is reachable by its own tenant. Underneath, tenant isolation is tested adversarially as the real application role. | `TenantIsolationApiIT` (2), `TenantIsolationIT` (16), `ApiIT` (15) |
| **P2-AC-07** Audit verifier detects a single-byte modification anywhere in a 100,000-record chain. | **COMPLETE** | A 100,000-record chain verified in about 0.8 to 2.9 s. A one-character change to the details at the start (sequence 1), middle (73,421) and end (100,000), and a one-byte flip of a stored hash (at 50,000), were each detected at the exact sequence, and each restoration verified clean. Edits to every field, previous-hash links, deletion, reordering and forged records are also detected. **Limits are stated and demonstrated:** tail truncation and a consistent full rewrite are **not** detected without external anchoring (`knownLimitation_*` tests). | `AuditIT` (18) |
| **P2-AC-08** Tombstoning removes personal content, leaves structure queryable, creates an audit record. | **COMPLETE, with documented limits** | Personal content is physically cleared in the live tables (verified by searching raw table text); cascades through `holds` to the person's accounts and their evidence metadata; structure, times, basis, actor and non-personal values remain queryable; erased content cannot be recovered through normal queries; the erasure is audited with identifiers and counts only; only `privacy_admin` may run it. **Limits, demonstrated not hidden:** the cleared text was still physically present in dead tuples (5 copies) until `VACUUM FULL`; backups, WAL, replicas, logs and external systems are not reached. | `ErasureIT` (13) |
| **P2-AC-09** OpenAPI valid; every endpoint covered by contract tests. | **COMPLETE** | The generated document is validated, is byte-for-byte stable across runs and after serving traffic, and matches the committed snapshot. **14 of 14** operations are exercised with real requests and their real responses, including error responses, validated against the document. Operation coverage is computed from the document. | `OpenApiContractIT` (4) |
| **P2-AC-10** Threat model reviewed and updated; no open critical findings. | **COMPLETE (self-review)** | Threats T1 to T9 reviewed against the implemented system; 13 findings recorded with severity and status; **no Critical or High finding is open**. This is the implementer's review, not an independent assessment or penetration test, and the review document says so. | [PHASE2_SECURITY_REVIEW.md](PHASE2_SECURITY_REVIEW.md) |

## 2. Exit gate checklist

| # | Exit condition | Status | Evidence |
|---|---|---|---|
| 1 | All P2-AC-01 to P2-AC-10 mapped to implementation evidence | MET (one criterion PARTIAL) | Section 1 |
| 2 | All required migrations apply | MET | V001 to V010 applied in order on PostgreSQL 16.4 (`MigrationAndPrivilegeIT`); the packaged jar also applied them itself (`ProductionJarIT`) |
| 3 | Application builds with Java 21 | MET | Enforcer rule `[21,22)`; `release 21`; built on JDK 21.0.11 |
| 4 | PostgreSQL integration tests pass | MET | 160 of 160 |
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
- Erasure does not reach backups, WAL, replicas, logs, external systems, platform-user records, or dead tuples until vacuum (SR-02, SR-06, SR-07).
- The audit chain alone does not detect tail truncation or a consistent rewrite; anchoring is deferred (SR-03).
- Authentication is tested only against locally signed tokens; JWT audience configuration is not exercised by a test (SR-04).
- Ordering of outbox events per partition holds for a single worker instance.
- `recorded_at` comes from the application clock, so commit order can differ slightly from timestamp order.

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

## 6. Recommendation

**READY FOR PHASE 2 ACCEPTANCE, with one item that needs your ruling.**

Nine of ten criteria are COMPLETE with executed evidence. **P2-AC-05 is PARTIAL**: latency at the NFR-06 entity scale is
excellent (highest p95 41.9 ms against a 2 s limit), but the 100,000-events-a-day figure in NFR-06 was not reproduced, and
I do not claim otherwise. Please either accept the entity-scale measurement as satisfying the criterion, or tell me to
treat the event-rate figure as ingest throughput and move that measurement to Phase 3, when connectors exist.

The 15 exit-gate conditions are met as stated in section 2, with the limits in section 4. Those limits are real and are
the first thing to read: tenant isolation does not defend against a compromised application process; erasure does not
reach backups or dead tuples before vacuum; the audit chain alone does not detect truncation or a consistent rewrite;
nothing has been tested against a real identity provider or any real system.

Phase 3 has **not** been started, as instructed. D-7 remains open.
