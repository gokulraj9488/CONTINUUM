# CONTINUUM — Phase 3 Database Design

| Field | Value |
|---|---|
| Document | PHASE3_DATABASE_DESIGN.md |
| Status | Describes what is implemented and tested in Phase 3 |
| Source of truth | `src/main/resources/db/migration/V011` to `V018`. Where this document and a migration disagree, the migration is right and this document is a defect |
| Builds on | [PHASE2_DATABASE_DESIGN.md](PHASE2_DATABASE_DESIGN.md). Nothing in Phase 2 was changed in place: eight forward-only migrations were added, none edited |
| Related | [PHASE3_SECURITY_REVIEW.md](PHASE3_SECURITY_REVIEW.md), [PHASE3_IMPLEMENTATION.md](PHASE3_IMPLEMENTATION.md) |

## 1. Rules that apply to every new table

- `tenant_id` is the first column of every key and every foreign key. The keys are composite, so a row cannot reference a
  row of another tenant.
- Row-level security is **enabled and forced**. The policy compares `tenant_id` with `platform.current_tenant_id()`, which
  is fail-closed: an unset context returns no rows and a malformed one raises an error.
- `continuum_app` holds `SELECT` and `INSERT` only. Nothing grants `UPDATE`, `DELETE` or `TRUNCATE`.
- A `BEFORE UPDATE OR DELETE` trigger (`platform.reject_mutation`) rejects change from any other role, so tables are
  append-only for everyone. State that changes over time is a history table whose current value is its latest row.
- Explicit SQL through `JdbcClient`; no ORM. The existing test that enumerates tables and privileges, and the endpoint
  discovery test for cross-tenant coverage, were extended rather than relaxed.

## 2. Migrations

| Migration | Contents |
|---|---|
| V011 | Schemas `integration` and `intelligence`. Role `integration_admin`. 41 new rules in the policy template. `platform.policy_rollout` and the function `platform.roll_out_policy_template` |
| V012 | `integration.source_system`, `source_system_state`, `raw_event`, `event_processing`, `event_rejection`, `event_fact_link`, `connector_health` |
| V013 | Entity resolution: `memory.identity_key`, `entity_match`, `entity_match_decision`. New predicates (`email`, `control_owner`, and the reserved `open_finding`) |
| V014 | `intelligence.rule_version`, `rule_activation`, `run`, `evaluation`, `finding`, `finding_version`, `finding_trigger`, `run_result`, `webhook_subscription`, `webhook_subscription_state`, `webhook_delivery` |
| V015 | `integration.resolve_webhook_source` (narrow security-definer lookup for signed webhooks) and the owner read policies it needs |
| V016 | Entity type `FINDING` and predicate `finding_state`; policy rule 80; the live-evaluation idempotency index narrowed to the logical key |
| V017 | Index `fact_by_predicate_time` for dry-run and replay scans |
| V018 | Adds `HEALTH` to the evaluation trigger kinds (found by a test) |

`open_finding` (V013) is unused. The finding conclusion is carried by the `FINDING` entity (V016) because a `MANY`
attribute on the subject would let one finding's conclusion supersede another's. The rows remain because migrations are not
edited; they are reserved and ignored.

## 3. The integration schema

### 3.1 Sources

`source_system(tenant_id, source_id, source_key, display_name, kind, actor_id, connector_version, ...)` binds a source to
exactly one **system actor**. Registration checks that the actor is a SYSTEM actor holding a `SOURCE_SYSTEM` grant for the
same key, so permission to write observed facts for a source and permission to send its events cannot drift apart.
`source_system_state` is the insert-only history (`ACTIVE`, `SUSPENDED`).

### 3.2 Raw events

`raw_event` stores the envelope's non-sensitive metadata in columns and the **entire original envelope as AES-256-GCM
ciphertext** (`payload_ciphertext`, `payload_nonce`), with the key **reference** and **version** (`key_ref`,
`key_version`). The key is never stored. The authenticated additional data is `tenant | source | event`, so a ciphertext
copied to another row or tenant fails authentication.

- `UNIQUE (tenant_id, source_id, dedup_key)` is the idempotency constraint. Insertion uses `ON CONFLICT DO NOTHING`, so two
  concurrent identical requests cannot both succeed and neither aborts a transaction.
- `envelope_hash` is the SHA-256 of the received bytes. An existing key with a different hash is a conflict (409).
- `ingress` records whether the event arrived by authenticated API or signed webhook.

### 3.3 Processing state

`event_processing` is an insert-only log: `RECEIVED`, then `NORMALISED`, `NO_FACTS`, `REVIEW_REQUIRED`, `RETRYING`,
`FAILED_PERMANENT` or `DEAD`, with a failure class (`VALIDATION`, `MAPPING`, `IDENTITY`, `TRANSIENT`, `EXHAUSTED`) and the
mapping version. The status shown by the API combines the latest row with the event's outbox row, so retries and dead
letters are visible. `event_rejection` records refused events as metadata only (reason code, source, hash, time): **never a
payload**.

### 3.4 Event to fact

`event_fact_link(tenant_id, event_id, ordinal, fact_id, mapping_version, duplicate)` records exactly which facts an event
produced and under which mapping version. It is the basis of the facts-per-event measurement. Mappings are versioned,
built in and read from `integration/mappings.json`.

### 3.5 Health

`connector_health` is an insert-only probe history. The status as of any instant is the latest probe at or before it, so an
evaluation replayed at an earlier known time sees the health that was true then.

### 3.6 The one cross-tenant function

`integration.resolve_webhook_source(slug, key)` runs as the owner, sets the tenant context to the resolved tenant for the
duration of the call, and returns the source, its actor and its actor subject **only** for an active source. It returns
nothing for an unknown tenant, unknown source or suspended source, so the endpoint is not an oracle. It exists because a
signed webhook carries no token; the caller then verifies the signature against that source's own secret before anything is
stored. It restores the previous tenant context before returning.

## 4. Entity resolution (memory)

- `identity_key(tenant_id, key_kind, key_hash, source_key, entity_id, entity_type)`: SHA-256 of a normalised identifier
  (`SOURCE_REF`, `EMPLOYEE_ID`, `EMAIL`, `NAME`). Several entities may share a key; that is how ambiguity is found.
- `entity_match` holds one row per candidate considered, with rule key and version, score (0 to 100), classification
  (`EXACT`, `STRONG`, `AMBIGUOUS`, `WEAK`, `NONE`) and the attribute **names** compared. A check enforces that a candidate
  is present unless the classification is `NONE`.
- `entity_match_decision` holds the human decision, once per match (`UNIQUE (tenant_id, match_id)`). A confirmation carries
  the id of the asserted relationship fact it created, and a check ties the decision type to that field.
- There is **no merge operation anywhere**. Resolution links; it never combines entities.

## 5. The intelligence schema

- `rule_version` is immutable and stores the validated document and its hash. `rule_activation` is the insert-only
  activation history with an effective date. The active version of a rule is the one in its latest activation row.
- `evaluation` records every live, dry-run and replay evaluation's rule version, root, trigger, **explicit valid, known and
  evaluation times**, result, result hash, reasoning trace and the ids of the facts it cited. A check ties `mode = 'LIVE'`
  to `run_id IS NULL`. The unique index `(tenant_id, rule_key, rule_version, root_entity_id, trigger_kind, trigger_ref)
  WHERE mode = 'LIVE'` makes a live evaluation idempotent per trigger.
- `finding` is the stable identity: a `finding_key` (SHA-256 of tenant, rule, finding type and root), an `episode` and a
  `predecessor_id`. `UNIQUE (tenant_id, finding_key, episode)`. A recurrence after the condition cleared is a **new episode**
  linked to the old one.
- `finding_version` is the insert-only history: assessment (`OPEN_ASSESSED`, `STALE_PENDING_REASSESSMENT`,
  `CONDITION_NOT_CURRENTLY_OBSERVED`), severity, confidence class and score, the evaluation id, the affected entity ids,
  the supporting fact ids, evidence ids, structured detail (paths, unknowns, freshness statements, reasoning) and the id of
  the derived conclusion fact. The assessment values deliberately contain no "resolved" or "verified".
- `finding_trigger` links every event, fact, due time, reassessment or health change that touched a finding.
- `run` and `run_result` hold dry-run and replay runs. `run_result` carries a **check constraint that the number of live
  finding versions before and after is equal**, so a run that changed live state cannot be recorded.
- `webhook_subscription` stores a destination URL and a secret **reference**. `webhook_delivery` is the insert-only attempt
  log; `delivery_key` (`subscription : finding : version`) is the idempotency key.

### 5.1 How a finding is represented in memory

Each finding has a `FINDING` entity (the finding id is the entity id). Every finding version writes one `DERIVED`
`finding_state` fact on it whose **dependencies are the facts the evaluation cited**. A later version supersedes the earlier
conclusion (one value at a time, same source relationship). When any cited input fact is superseded, the existing Phase 2
staleness handler flags the conclusion, and a `memory.conclusion.flagged` event drives reassessment. Staleness
propagation is therefore the Phase 2 mechanism, unchanged.

## 6. Indexes

| Index | Purpose |
|---|---|
| `raw_event` `(tenant, source, dedup_key)` unique | idempotent ingestion |
| `raw_event` by received time and by type | listing; type-level measurement |
| `event_processing` `(tenant, event, seq DESC)` | latest status per event |
| `event_fact_link` by event and by fact | event to facts; fact to event |
| `identity_key` by entity | cleanup and inspection |
| `entity_match` partial index on review classes | the review queue |
| `evaluation` partial unique (live) and by run and by root | idempotency; run reports; per-entity history |
| `finding` unique `(key, episode)` and by root | deduplication; per-entity listing |
| `fact_by_predicate_time` | dry-run and replay window scans |

Plans were not examined with `EXPLAIN` for the Phase 3 queries beyond the index design; the benchmark in the test report
measures their effect. This is stated as a limit, not a finding.

## 7. Idempotency and failure semantics

| Where | Mechanism |
|---|---|
| Ingestion | unique `(source, dedup_key)`; same content returns the original receipt, different content is a conflict |
| Normalisation | each fact has idempotency key `eventId:ordinal`; a finished event is skipped; the outbox `processed_event` record |
| Evaluation | unique per live trigger |
| Finding creation | unique `(finding_key, episode)`; an open finding absorbs equivalent results |
| Webhook delivery | a delivered key is never resent; retries carry the same key |
| Read-back | idempotency key `readback:ref:observedAt` |

## 8. Known data-model limits

1. **Relationship end of life.** The Phase 2 memory model cannot end the validity of a relationship, so an entitlement
   revocation event is recorded as a permanent mapping failure rather than applied.
2. **Raw payloads and erasure.** Raw events are append-only ciphertext. The Phase 2 erasure function does not reach them, and
   `identity_key` holds hashes that are not an anonymisation guarantee for low-entropy identifiers. See SR-17 and SR-18.
3. **One payload key reference.** All tenants share the `payload-default` reference in Phase 3, so a per-tenant or
   per-subject key (crypto-shredding) is not available.
4. **Audit of policy rollouts.** A rollout is recorded in an insert-only table, not in the hash chain (SR-19).
5. **Connector cursors** are held in memory, so a restart replays from the beginning. Ingestion is idempotent, so replayed
   events are recognised.
