# CONTINUUM — Phase 2 Database Design

| Field | Value |
|---|---|
| Document | PHASE2_DATABASE_DESIGN.md |
| Status | Describes what is implemented and tested in Phase 2 |
| Source of truth | `src/main/resources/db/migration/V001` to `V010`, `ops/db/00-roles.sql` |
| Related | [DOMAIN_MODEL.md](DOMAIN_MODEL.md), [PHASE2_SECURITY_REVIEW.md](PHASE2_SECURITY_REVIEW.md), [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md) |

This document explains the schema and the reasons for it. If it disagrees with a migration, the migration is right and
this document is a defect.

---

## 1. Roles and privilege model

Created once by `ops/db/00-roles.sql`, run by a superuser **outside Flyway** because it handles credentials.

| Role | Login | Purpose | Privileges |
|---|---|---|---|
| `continuum_owner` | yes | Owns schemas and tables. Runs Flyway migrations only. | Owner. Not superuser, not BYPASSRLS. Never used by the running application. |
| `continuum_app` | yes | The application runtime. | `SELECT` and `INSERT` on tenant tables. **No `UPDATE`, `DELETE` or `TRUNCATE` on any table.** Not owner, not superuser, not BYPASSRLS. |
| `continuum_worker` | yes | Outbox worker. | `SELECT` on the outbox and `UPDATE` on its delivery-state columns only. Sees every tenant's outbox rows, nothing else. |
| `continuum_provisioner` | yes | Operational tenant provisioning. | `EXECUTE` on `platform.provision_tenant` only. |
| `continuum_eraser` | no | Owns the erasure function. | Column-level `UPDATE` on personal-content columns of `memory.fact` and `memory.evidence` only. |

Two properties are verified continuously, not just documented: the integration tests connect as `continuum_app`, and
`DatabaseSecurityVerifier` re-checks the role model at startup and on every readiness probe (superuser, BYPASSRLS,
table ownership, forced RLS on every tenant table, absence of any mutating privilege). The application refuses to start
if any check fails.

## 2. Schemas

| Schema | Contents |
|---|---|
| `platform` | Tenant registry, actors, roles and grants, policy-as-data, audit log, outbox, processed-event ledger, Flyway history. |
| `memory` | Entity types, predicate catalogue, entities, facts, supersession, conflicts, evidence metadata, conclusions and staleness flags, erasure records. |

Schemas are separated because the modules are separated (ADR-001). The `memory` module never touches `platform` tables
directly; it uses the platform's published Java API.

## 3. Tenant isolation

Every table that carries `tenant_id` (and `platform.tenant` itself) has row-level security **enabled and forced**
(`FORCE ROW LEVEL SECURITY`), so the table owner is also subject to it.

```
platform.current_tenant_id() = NULLIF(current_setting('app.tenant_id', true), '')::uuid
policy:  tenant_id = (SELECT platform.current_tenant_id())        -- SELECT, and WITH CHECK for INSERT
```

| Situation | Result |
|---|---|
| Tenant context unset or empty | The function yields NULL, no row matches (fail closed). |
| Tenant context malformed | The uuid cast raises an error (fail loudly, never an empty success). |
| Tenant A context, row of tenant B | Invisible. Insert of a B row is rejected by `WITH CHECK`. |

The application sets the context with `set_config('app.tenant_id', ..., is_local => true)` as the first statement of
every transaction (`TenantTransactions`), so the setting disappears at commit or rollback and cannot leak across pooled
connections. Nested tenant transactions are refused. Every SQL statement also carries an explicit `tenant_id = :tenant`
predicate, so isolation does not depend on RLS alone.

Cross-tenant operations are narrow and explicit:

| Operation | Mechanism |
|---|---|
| Resolve a token to a tenant before any context exists | `platform.resolve_tenant(issuer, claim)`, a `SECURITY DEFINER` function. The mapping table itself is not readable by the application role. |
| Create a tenant | `platform.provision_tenant(...)`, executable only by `continuum_provisioner`. Creates the tenant, its token mapping, the first administrator, an internal system actor and policy version 1 from the template. |
| Claim outbox rows across tenants | Policies for `continuum_worker` on `platform.outbox` only. |

## 4. Tables

### 4.1 Platform

| Table | Role | Notes |
|---|---|---|
| `tenant` | Registry | `status` ACTIVE or SUSPENDED. Application sees only its own row. |
| `tenant_identity_mapping` | Token claim to tenant | Primary key `(issuer, claim_value)`. Not readable by the application role. |
| `actor` | Humans and named system processes | Unique `(tenant_id, subject)`. Insert-only. |
| `actor_role` | Roles per actor | Roles: `tenant_admin`, `analyst`, `auditor_readonly`, `privacy_admin`, `source_system`, `derivation_engine`, `inference_engine`, `platform_system`. Insert-only. |
| `actor_grant` | `SOURCE_SYSTEM` grants | Authorises a SYSTEM actor to write OBSERVED facts for one named source. Insert-only. |
| `policy_version`, `policy_rule` | Authorisation policy as data | Highest version is active. Rules immutable. Conditions use a closed vocabulary (`basis`, `actorType`, `requireSourceGrant`). |
| `policy_template_rule` | Global template | Copied into each tenant at provisioning. 38 rules. DENY overrides ALLOW. |
| `audit_record` | Hash-chained audit log | See section 6. |
| `outbox` | Transactional outbox | Status `PENDING`, `PROCESSING`, `DONE`, `DEAD`. `seq` identity gives ordering. |
| `processed_event` | Consumer idempotency | Primary key `(tenant_id, consumer, event_id)`. |

### 4.2 Memory

| Table | Role |
|---|---|
| `entity_type` | The 13 entity types of the approved domain model. |
| `predicate_def` | Predicate catalogue (global): which predicate is legal for which entity types, its value type, cardinality, whether it is personal data, and whether erasure cascades through it. |
| `entity` | Identity only: id, type, creation provenance. Insert-only. Everything descriptive is a fact. |
| `fact` | Immutable bitemporal facts (section 5). |
| `fact_supersession` | Insert-only record of one fact displacing another over an overlap of valid time. |
| `fact_conflict` | Insert-only record that two facts were both preserved because neither may supersede the other. |
| `fact_evidence` | Links a fact to evidence metadata. |
| `evidence` | Evidence **metadata** (section 8). |
| `conclusion_dependency`, `conclusion_stale_flag` | Conclusions and their staleness (section 7). |
| `erasure_request`, `erasure_result` | Controlled erasure records (section 9). |

Organisation: a **tenant is the organisation**; internal structure is modelled by `ORGANISATIONAL_UNIT` entities.
Obligations, policies, controls, risks, incidents, people, accounts, assets and vendors are entity types with their
attributes and relationships in the predicate catalogue. No GRC register workflow is implemented (decision D-4).

## 5. Facts: bitemporal, immutable, with provenance

```
memory.fact(
  tenant_id, fact_id, kind ATTRIBUTE|RELATIONSHIP,
  subject_entity_id, subject_type, predicate, object_entity_id, object_type, value jsonb,
  valid_period tstzrange          -- valid time, half-open [from, to), finite start
  recorded_at timestamptz         -- transaction time, from the application clock
  basis OBSERVED|DERIVED|ASSERTED|INFERRED, basis_rank 4|3|2|1, confidence, time_precision,
  source_system_key, source_relationship, source_record_ref, idempotency_key,
  actor_id, actor_type, authorisation_ref, command_id, content_hash,
  erased_at, erasure_request_id)
```

**Immutability.** The application role has no `UPDATE` or `DELETE`. Triggers reject mutation from every other role, with
one controlled exception (section 9). `supersession never edits a fact`: an integration test (ImmutabilityIT) of the stored row's hash before and
after supersession proves it.

**Integrity constraints** enforced by the database itself: the valid period is non-empty, half-open and has a finite
start; the rank matches the basis; attribute facts carry a value and no object, relationship facts an object and no
value; foreign keys tie the subject and object to real entities of the stated types and tie the predicate to the
catalogue with the right kind.

**Provenance on every fact:** source system, source record reference, actor and actor type, the policy rule that
authorised the write (`authorisation_ref`, for example `v1:r26`), the command id that links to the audit record,
supporting evidence links, valid time and recorded time.

### 5.1 Supersession (insert-only, overlap-aware)

```
memory.fact_supersession(superseded_fact_id, superseding_fact_id, overlap tstzrange, reason, recorded_at, actor_id, authorisation_ref, command_id)
```

A fact is **effective** at (validAt, knownAt) when `validAt` is in its `valid_period`, it was recorded at or before
`knownAt`, and no supersession recorded at or before `knownAt` has an overlap that contains `validAt`.
Because the overlap is recorded, a new fact displaces **only the valid time it overlaps**. A fact valid for March that is
contradicted for 10 to 20 March is still effective for the rest of March.

### 5.2 Precedence (approved rule)

`observed (4) > derived (3) > asserted (2) > inferred (1)`. A new fact N and an existing fact O of the same key whose
effective valid time overlaps:

| Relationship | Outcome |
|---|---|
| rank(N) greater than rank(O) | N supersedes the overlap. |
| equal rank and **same source relationship** | N supersedes the overlap (a newer report from the same source, or a later assertion by the same person). |
| equal rank, different source | **No supersession.** Both preserved; conflict recorded (`EQUAL_RANK_DIFFERENT_SOURCE`). |
| rank(N) less than rank(O) | **No supersession.** Both preserved; conflict recorded if values differ (`NEW_LOWER_RANK`). |

"Source relationship" is the source system key for observed, derived and inferred facts, and the asserting **person**
for assertions, so two analysts who disagree are preserved as a dispute instead of one overwriting the other.
The supersession key is `(subject, predicate)` for attributes and single-valued relationships, and
`(subject, predicate, object)` for many-valued relationships.

Reads never discard facts. For each key the highest-ranked effective facts decide: if they agree the entry is RESOLVED
and lower-ranked disagreeing facts are reported as `contested`; if they disagree the entry is DISPUTED and every
competing fact is returned. Conflicts are therefore visible in every result.

### 5.3 Temporal queries

`valid time` answers "what was true"; `known time` answers "what had we recorded and not yet superseded". Modes:
`CURRENT`, `WORLD_AT(T)` (the world at T using everything known now), `KNEW_AT(T)` (as believed at T about T) and
`AS_OF(valid, known)`. Each result also lists facts already superseded at the known time and facts learned later.
The SQL is explicit in `FactRepository` and is exercised against a reference model (`BitemporalReferenceModelIT`).

**Recorded-time semantics (a known limitation).** `recorded_at` is assigned from the **application clock** at the moment the command runs, after the writer has taken the per-(subject, predicate) lock, and truncated to microseconds. It is **not** the database commit timestamp, and the model does not claim it is. Consequences for point-in-time reconstruction: (1) writers of the same subject and predicate are serialised, so on one node with a steady clock their `recorded_at` values follow commit order; (2) writers of different subjects or predicates are not ordered against each other, and a transaction that took its timestamp first may commit later; (3) a `knownAt` query for an instant within the transaction duration (tens of milliseconds were measured on the write path) plus any clock skew between application nodes may later return a different answer once that transaction commits, so such answers are not stable; (4) a clock that steps backwards, or skew between nodes, can give a later fact an earlier `recorded_at`; ties and reversals are resolved deterministically by `recorded_at` then fact id, but not corrected; (5) reconstruction therefore answers 'what the system had recorded as of its own timestamps', not 'what a reader could have seen at that instant'. The window is small and bounded, and it is acceptable for Phase 2 investigation and audit use. **Future decision:** if evidence or regulation requires exact transaction-time semantics, the product owner must choose between database-assigned time (`clock_timestamp()` or commit timestamps, which need `track_commit_timestamp`), a gap-free transaction-time ordinal assigned under lock, or an external time source. That choice changes the write path and the point-in-time SQL, so it is not made here. The storage model is unchanged.

## 6. Audit log

```
platform.audit_record(tenant_id, sequence, id, occurred_at, actor_id, actor_type, command_type, outcome,
                      correlation_id, details, hash_version, previous_hash, record_hash)
```

One record per command, written in the **same transaction** as the command (success) or in a fresh transaction when the
command was denied, rejected or failed (those commands leave no effects but are still audited). `details` is canonical
JSON (sorted keys, ASCII only, fixed-width instants) containing identifiers, counts, hashes and codes, **never personal
content**. `record_hash` is SHA-256 over a domain tag and length-prefixed fields including the previous hash.
Appends take a per-tenant advisory lock, so sequence numbers are gap-free under concurrency.

**What the chain proves:** modification, deletion or reordering of records inside the chain is detectable.
**What it does not prove:** it cannot detect truncation of the tail, nor a complete rewrite by someone who can write to
the database and knows the algorithm. Both are demonstrated by tests (`knownLimitation_*`). External anchoring of the
head hash is a post-build milestone 1 requirement; until then the chain is evidence of internal consistency, not a
tamper-proof store.

## 7. Conclusions and staleness

A conclusion is an ordinary fact with basis `DERIVED` or `INFERRED`. `conclusion_dependency` lists its input facts; a
database trigger refuses dependencies for any other basis. When a fact is superseded, `FactCommandService` publishes
`memory.fact.superseded` through the outbox in the same transaction; the worker's `StalenessHandler` inserts one
`conclusion_stale_flag` per dependent conclusion (set-based, unique per conclusion and causing fact). Nothing is
recomputed, deleted or silently trusted; re-evaluation belongs to later phases.

## 8. Evidence metadata

`memory.evidence` records that an actor **refers to** an artefact. There is no blob store. The schema makes it
impossible to misrepresent: `hash_verified` is constrained to `false`, `storage_status` to `REFERENCE_ONLY`, and a
content hash is stored as **declared**. Registering metadata does not mean the artefact was retained, fetched or verified.

## 9. Controlled erasure

The application role cannot update or delete. Erasure is a separate, narrow path:

1. A privacy administrator's command inserts an `erasure_request` (who, why, legal-basis reference).
2. `memory.erase_subject(request_id)` runs as `continuum_eraser` with column-level `UPDATE` only. It clears the value of
   personal-data predicates and the source references and content hashes of the subject's facts, and the metadata of
   evidence about the subject, for the person and the entities reached through erasure-cascade relationships
   (`holds`, `resolves_to`).
3. Guard triggers allow only that change: columns may be cleared, never altered, never un-erased; every other column
   is frozen. An `erasure_result` records the counts.
4. The audit record holds identifiers and counts only.

Fact structure, valid and recorded time, basis and actor remain, so history stays queryable without the personal content.

**Documented limits** (not hidden; the heap behaviour is exercised by `ErasureIT`): Erasure clears personal content in the live tables only. It does **not** automatically cover backups, WAL archives, replicas, application logs, external systems, platform actor records (`display_name`, `subject`) or dead tuples before vacuum. Vacuuming after an erasure and managing backup retention are operational requirements that the product does not perform. CONTINUUM does not claim universal or regulatory-complete erasure. The integration test finds the cleared text still physically present in dead tuples immediately after erasure and absent after `VACUUM FULL`.

## 10. Outbox

Producers insert an outbox row in the business transaction. The worker (`continuum_worker`) claims rows with
`FOR UPDATE SKIP LOCKED`, runs each handler in a tenant transaction as the tenant's internal system actor after recording
`(consumer, event)` in `processed_event` in the **same** transaction (so redelivery has no second effect), retries with
exponential backoff, and parks an event as `DEAD` after the configured attempts, visible through the API, a metric and
the log. Only the exception class and SQLSTATE are stored, never the message, which can embed row values.
Ordering per partition key holds for a single worker instance; a `DEAD` event does not block its partition.

## 11. Migration sequence

| Version | Responsibility | Depends on |
|---|---|---|
| V001 foundation | Schema privileges, `current_tenant_id()`, append-only guard function | roles script |
| V002 tenant_registry | `tenant`, token mapping, `resolve_tenant` | V001 |
| V003 actors_and_policy | Actors, roles, grants, policy tables and template, `provision_tenant` | V002 |
| V004 audit | Audit log, immutability triggers | V003 |
| V005 outbox | Outbox, processed-event ledger, worker policies | V003 |
| V006 entities_and_predicates | Entity types, predicate catalogue, entity registry | V001 |
| V007 evidence_metadata | Evidence metadata and its honesty constraints | V006 |
| V008 facts | Facts, supersession, conflicts, fact-evidence, guards | V006, V007 |
| V009 conclusions | Dependencies, stale flags, basis trigger | V008 |
| V010 erasure | Erasure tables and function | V007, V008 |

Migrations are forward-only. The roles script runs first and is idempotent. A migration needing correction after it has
been applied gets a new forward migration; none has been edited after application. Recovery: restore from backup
(`flyway clean` is disabled in configuration).

## 12. Indexing

| Index | Serves |
|---|---|
| `fact_by_subject (tenant_id, subject_entity_id, predicate)` | Entity-centric point-in-time reads and the write-path candidate lookup |
| `fact_by_object (tenant_id, object_entity_id)` | Incoming relationship reads |
| `fact_idempotency` (unique, partial) | Repeated source events |
| `supersession_by_superseded`, `supersession_by_superseding` | Effective-time computation and provenance |
| `outbox_claimable`, `outbox_partition`, `outbox_dead` (partial) | Worker claim, ordering, failure listing |

Measured query plans and latencies are in [PHASE2_TEST_REPORT.md](PHASE2_TEST_REPORT.md). No migration V011 was needed (confirmed by the 11.1 million-fact benchmark):
the benchmark did not require further indexes.
