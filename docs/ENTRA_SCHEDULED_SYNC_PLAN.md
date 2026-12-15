# Scheduled Entra ID synchronisation (AP3-R5c)

Status on 2026-12-15 (later the same day): **IMPLEMENTED AND VERIFIED AGAINST THE STUB; NOT RUN AGAINST A REAL DIRECTORY.**
Owner approval of the plan was given on 2026-12-15 with the instruction to iterate tenants and read each tenant's schedule in its
own transaction, keep row-level security strict, avoid a cross-tenant scheduling table unless shown necessary, prevent duplicate
runs, handle retries, keep execution history and contain one tenant's failure.

## What was built

| Piece | Where |
|---|---|
| Schedule per tenant (off by default; 1, 6, 12, 24 hours), insert-only, row-level security | V042 `assurance.snapshot_source_schedule`; `PUT /api/v1/assurance/sources/entra-id/schedule` (administrator); console "Automatic sync" |
| Deployment switch, off by default | `continuum.assurance.entra.scheduled-sync.enabled` (and `.tick`, default one minute); the source itself must be enabled |
| Finding tenants | **No cross-tenant table.** `platform.tenant` is under forced row-level security, so the application role cannot list it: a direct read was tried by design and is impossible. V042 adds `platform.list_active_tenants()`, a narrow SECURITY DEFINER function returning ids only (the pattern of `platform.resolve_tenant`), used by `TenantDirectory`. Each tenant's schedule, configuration and history are then read inside that tenant's own transaction |
| Who runs it | The tenant's system actor, with three template permissions added by V042 (`assurance.source.sync`, `assurance.snapshot.import`, `assurance.evidence.write`), the same ones a person needs. Existing tenants receive them through the policy rollout |
| Decision of when | `SyncSchedule` (pure): never fetched is due; success waits the interval; failure retries after 15, 30, 60 minutes and so on, never later than the interval; five failures in a row pause the schedule until it is saved again or someone syncs by hand |
| No duplicate runs | in-process guard (existing) plus a session-level advisory lock on a dedicated connection per tenant (`AdvisoryLocks`), so a second API instance skips a tenant that is running |
| One tenant never stops another | each tenant is processed in its own try block; errors are counted (`continuum.assurance.sync`) and logged by class only |
| History | every fetch row now records `trigger_kind` MANUAL or SCHEDULED; the console fetch log shows who started it; status shows schedule, state and next run |
| Failure rule of ADR-032 | unchanged: a failed or incomplete run records a failure and produces no snapshot |

## Verified

`SyncScheduleTest` (5, pure rules), `ScheduledEntraSyncIT` (5: off by default; permissions and validation; due, waiting and next interval; failure without a snapshot, back-off and retry; pause and resume), `EntraSourceIT` (5, unchanged behaviour), `MigrationAndPrivilegeIT` (3),
`ArchitectureTest` (52). The advisory-lock contention between two instances was not exercised by a test (one instance only).

## Still open

- A real directory check (AP3-R5b), including one scheduled run: needs external access.
- Existing organisations: the policy rollout must be run once so the system actor holds the three permissions (a scheduled run without them records a failed fetch and no snapshot; nothing unsafe happens).
- The scheduler is off in every environment until the operator sets the switch.

## Original plan (kept for the record)

## 1. What the approved decision says (ADR-032)

[ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md) ADR-032, accepted 2026-12-07:

- A snapshot source delivers a complete population through the existing import path (evidence hashing, provenance,
  validation, tokenisation, retention, audit).
- **A failed, throttled-out or incomplete synchronisation records a failure and produces no snapshot**; it is never read
  as an empty or clean population; **health and lag are visible**.
- "One additional connector class and a scheduler; no new infrastructure."
- Real HR data stays out of bounds (D7).

The connector class and the manual sync exist (AP3-R5a, verified against a stub). The scheduler is the missing part.
A check against a real directory (AP3-R5b) needs external access and stays pending whatever is built here.

## 2. What already exists

| Piece | Where | Relevance |
|---|---|---|
| Source and fetch | `assurance/source/EntraIdSnapshotSource` | Pagination, throttling, retry/backoff, no partial population |
| Orchestration | `assurance/app/SnapshotSourceService.sync(ctx)` | Reads config, resolves the secret, fails closed, imports, records one fetch row. Guards against overlap with an in-memory `running` set |
| Status | `SnapshotSourceService.status(ctx)` | Health, lag and consecutive failures already computed |
| API | `SnapshotSourceController` | `PUT /entra-id`, `GET`, `POST /entra-id/sync`, `GET /entra-id/fetches` |
| Tables | V034 `snapshot_source_config`, `snapshot_source_fetch` | Insert-only, forced row-level security, `requested_by uuid NOT NULL` |
| Console | Assurance sources page | Shows status and a manual "Sync now" |
| A scheduler pattern | `integration/app/ConnectorPollScheduler` | `SmartLifecycle`, `continuum.connectors.scheduled-polling`, non-overlapping cycles, metrics. It enumerates tenants from an in-memory connector registry, so it cannot be reused as is |

## 3. Design

1. **Setting.** A per-tenant, per-source schedule, chosen by an organisation administrator:
   `OFF` (default), or an interval of 1, 6, 12 or 24 hours. Stored in a new insert-only table
   `assurance.snapshot_source_schedule` (tenant, source_key, interval, set_by, set_at; latest row wins), same row-level
   security pattern as V034. Migration **V042**. A deployment switch `continuum.assurance.entra.scheduled-sync.enabled`
   (default false) keeps the scheduler off unless the operator turns it on, like `scheduled-polling`.
2. **Finding the tenants (the one real design question).** Row-level security means no query can list schedules across
   tenants. Options: (a) a small non-tenant table `platform.scheduled_source (tenant_id, source_key, interval, next_due_at)`
   that the scheduler can read, written when a schedule is set (no content, only identifiers and timing); (b) enumerate
   `platform.tenant` and read each tenant's schedule inside its own tenant transaction. (b) adds no table that crosses
   tenants and keeps the isolation rule intact, at the cost of one short read per tenant per cycle. **Recommendation: (b)**,
   unless the number of tenants makes it slow. Needs the owner's nod because it touches the isolation model.
3. **Who it runs as.** A system actor (`ActorMembershipService.systemContext(tenantId, correlationId)`), recorded as the
   requester of each scheduled fetch, so the audit trail reads "scheduled" and not a person. Requires a new
   system-held permission use of `assurance.source.sync` for the platform system actor in the policy template
   (a template change, therefore a new migration of policy data; V042 or V043) and a fetch-row field `trigger`
   (`MANUAL` or `SCHEDULED`). Note: V034's fetch table is insert-only, so `trigger` is a new column with default `MANUAL`.
4. **Scheduler class.** `SnapshotSourceScheduler` (`SmartLifecycle`) beside `SnapshotSourceService`, one thread, tick every
   minute: for each tenant, if a schedule is on and `now >= last_fetch_completed + interval` (or never fetched), call the
   same `sync(ctx)` path. No second code path for fetching, so every guarantee of the manual sync applies unchanged.
5. **Overlap and multiple API instances.** The in-memory `running` set only protects one process. Today one API instance
   runs. For safety against two instances, take a PostgreSQL advisory lock per `(tenant, source)` for the duration of a
   scheduled sync (`pg_try_advisory_xact_lock`), skip if held.
6. **Failure and back-off.** A failed fetch is recorded (already). After N consecutive failures (setting, default 5) the
   schedule backs off to the longest interval and the status shows "paused after repeated failures"; an administrator's
   manual sync or re-saving the schedule resumes it. Never retries in a tight loop; never produces a snapshot on failure.
7. **Visibility.** Status gets `schedule`, `nextDueAt`, `lastScheduledRunAt`; the console source card shows the schedule
   selector (administrator only), next run and "scheduled" versus "manual" in the fetch list. Metrics:
   `continuum.assurance.sync{result,trigger}` and the existing health gauge. An alert-worthy state is "lag exceeds twice the interval".
8. **Safety.** Off by default; reads only (Entra application permissions stay `User.Read.All` and
   `RoleManagement.Read.Directory`); the secret is resolved per run through the secret provider and never logged; the
   population of a scheduled snapshot goes through the same retention, tokenisation and audit as a manual one; the AI
   boundary is unchanged (a snapshot never involves AI).

## 4. Work remaining (nothing below is done)

| # | Task | Size |
|---|---|---|
| 1 | Decide tenant discovery (section 3, point 2) and the intervals offered | Owner decision |
| 2 | V042: schedule table (+ `trigger` column on fetch, policy-data row for the system actor) with row-level-security tests | 0.5 day |
| 3 | `SnapshotSourceScheduler`, `ScheduleService` (set/read schedule, back-off), property switch | 1 day |
| 4 | Advisory-lock guard; tests for overlap, restart and clock | 0.5 day |
| 5 | Controller: `PUT/GET /entra-id/schedule`, status fields; OpenAPI regeneration and contract test | 0.5 day |
| 6 | Console: selector, next run, trigger column; unit and browser tests | 1 day |
| 7 | Tests: `SnapshotSourceSchedulerTest` (unit, fake clock), `ScheduledSyncIT` against the existing Entra stub: runs on time, skips when off, failure records no snapshot and backs off, no overlap, audit shows the system actor, isolation between tenants | 1 day |
| 8 | Docs: ADR-032 note, AP_3 requirements, traceability (AP3-R5c becomes IMPLEMENTED AND VERIFIED only when 7 passes), limitations, user guide | 0.5 day |
| 9 | Real directory check (AP3-R5b) including one scheduled run | **Blocked on external access** |

Estimate: about 5 working days of build and local verification, then the external check when a directory is available.

## 5. What would make it complete, and what would not

Complete (locally verifiable): items 1 to 8 done and their tests passing, with the stub. This would move AP3-R5c from
`NOT IMPLEMENTED` to `IMPLEMENTED AND VERIFIED (stub)`, with AP3-R5b still `PENDING EXTERNAL ACCESS`.
Not complete: any claim that a scheduled sync works against a real tenant of Microsoft Entra ID.
