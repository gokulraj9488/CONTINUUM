# CONTINUUM data model and end-to-end flows

Audience: engineers new to the codebase, and a technical reviewer. This document lists the
database schemas and main tables, says which database role can do what, and then traces six
flows from the HTTP entry point to the rows they write.

Status: locally verified product. No CI run has been observed, it is not hosted, and there has
been no independent security review. Everything below was read from the migrations in
[`src/main/resources/db/migration`](../src/main/resources/db/migration) (V001 to V041), the role
script [`ops/db/00-roles.sql`](../ops/db/00-roles.sql) and the Java sources. Table lists are the
main tables, not an exhaustive column reference.

Related: [FINAL_SYSTEM_ARCHITECTURE.md](FINAL_SYSTEM_ARCHITECTURE.md) (structure),
[DOMAIN_MODEL_EXPLAINED.md](DOMAIN_MODEL_EXPLAINED.md) (meaning of the concepts),
[PHASE2_DATABASE_DESIGN.md](PHASE2_DATABASE_DESIGN.md) and
[PHASE3_DATABASE_DESIGN.md](PHASE3_DATABASE_DESIGN.md) (earlier design notes).

## 1. Conventions that hold across the schema

- Every tenant table has `tenant_id`, and row level security (RLS) with a policy
  `tenant_id = platform.current_tenant_id()`. The function reads the transaction-local setting
  `app.tenant_id` and is fail-closed: with no setting it returns nothing, so no rows match.
  `TenantTransactions` sets it with `set_config('app.tenant_id', ..., true)` at the start of
  every command.
- History is append-only. Tables that hold records have no UPDATE or DELETE grant for the
  application role, and most also carry a `platform.reject_mutation()` trigger, so even a role
  that did hold the grant could not change a row. Current state is derived from a latest-version
  or state-history row, not from an updated column.
- The main exceptions are the outbox (status columns are updated by the worker role) and the
  erasure columns of `memory.fact` and `memory.evidence` (updated only by the eraser role).
- Foreign keys and checks encode invariants (for example the basis rank check on
  `memory.fact`), so a bug in Java cannot silently violate them.
- Time columns are `timestamptz`. Fact validity is a `tstzrange`.

## 2. Migration history

| Migration | Adds |
|---|---|
| V001 | Foundation: schemas and the `reject_mutation` and `current_tenant_id` helper functions |
| V002 | Tenant registry (`platform.tenant`, mappings, `resolve_tenant`) |
| V003 | Actors, roles, grants, policy versions and rules |
| V004 | Hash-chained `platform.audit_record` |
| V005 | `platform.outbox`, `processed_event` |
| V006 | `memory.entity_type`, `predicate_def`, `entity` |
| V007 | `memory.evidence` (reference-only metadata; V038 adds retained content) |
| V008 | `memory.fact`, supersession, conflict, fact-evidence links |
| V009 | Conclusion dependencies and stale flags |
| V010 | Erasure requests and results, `memory.erase_subject` |
| V011, V012 | Integration: source systems, raw events, event processing |
| V013 | Entity resolution (identity keys, matches, decisions) |
| V014 | Intelligence: rules, runs, evaluations, findings, webhooks |
| V015 | `integration.resolve_webhook_source` |
| V016 to V019 | Findings in memory, history-scan index, evaluation trigger and connector health, fact-by-object index |
| V020 | `integration.raw_payload` isolated behind its own role |
| V021 | Policy template roll-out and its audit event |
| V022 | Investigation schema |
| V023 | AI enrichment schema, AI actor and role, AI deny rules |
| V024 | Enrichment feedback guard and erasure of feedback corrections |
| V025 | `identity` schema (accounts, sessions, organisations, memberships) |
| V026 | Product roles |
| V027 | Trust: signing keys, signatures, decision records |
| V028 | AI credentials, usage and policy versions |
| V029 | Assurance schema (evidence, runs, reviews, retention, holds) |
| V030 to V032 | Assurance personal-data erasure, control family, access recertification |
| V033 | Change intelligence (staleness and reassessment) |
| V034 | Snapshot source configuration and fetch log (Entra) |
| V035 | `ASSURANCE_RUN` explanation subject kind |
| V036 | Approver signature verification |
| V037 | `investigation.template` (versioned investigation templates) |
| V038 | `memory.evidence_content` (retained memory evidence bytes) and its erasure function |
| V039 | Tenant policy administration: `platform.policy.manage`, custom roles, guards against AI and system-role misuse |
| V040 | `DRAFT_ACTIONS` enrichment capability |
| V041 | `intelligence.webhook_subscription.event_kinds` (FINDING, INVESTIGATION) |

## 3. Schemas and main tables

### 3.1 `platform`

| Table | Purpose |
|---|---|
| `tenant`, `tenant_identity_mapping` | Tenant registry and mapping of external identities to tenants |
| `actor`, `actor_role`, `actor_grant`, `actor_role_event`, `actor_status_event` | Who can act; revocations are event rows, not updates |
| `policy_version`, `policy_rule` | Immutable per-tenant policy versions and their ALLOW/DENY rules. Since V039 a tenant administrator publishes new versions through `TenantPolicyService` (grant, revoke, custom roles) |
| `policy_template_rule` | Global template copied into a tenant by `provision_tenant` |
| `policy_rollout` | Audited roll-out of new template rules to existing tenants |
| `audit_record` | Hash-chained command audit trail (one per command outcome) |
| `outbox`, `processed_event` | Transactional outbox and the per-consumer idempotency record |
| `ai_policy_version`, `ai_usage_entry`, `ai_credential_event` | AI limits, usage and credential changes |

### 3.2 `memory`

| Table | Purpose |
|---|---|
| `entity_type`, `entity` | Typed things per tenant |
| `predicate_def` | Global predicate catalogue (no `tenant_id`) |
| `evidence` | Evidence metadata. Two kinds (CHECK `evidence_storage_kind`, V038): `REFERENCE_ONLY` (declared hash, `hash_verified` false) or `RETAINED` (hash computed by CONTINUUM from the bytes, `hash_verified` true, `content_type` and `size_bytes` set) |
| `evidence_content` | V038. The sealed bytes of `RETAINED` evidence (AES-256-GCM, key reference `assuranceevidence`, AAD binds tenant, evidence id and hash). The app role may only INSERT; the payload role reads; only the eraser role deletes, through `memory.erase_evidence_content` during a data-subject erasure. Append-only otherwise |
| `fact` | Immutable bitemporal facts (`valid_period`, `recorded_at`, basis rank) |
| `fact_supersession`, `fact_conflict` | Why a fact was superseded or disputed |
| `fact_evidence` | Links facts to evidence |
| `conclusion_dependency`, `conclusion_stale_flag` | Which facts a conclusion rests on; staleness flags |
| `erasure_request`, `erasure_result` | Subject erasure bookkeeping |
| `identity_key`, `entity_match`, `entity_match_decision` | Entity resolution |

### 3.3 `integration`

| Table | Purpose |
|---|---|
| `source_system`, `source_system_state` | Connectors and their state |
| `raw_event` | The envelope of a received event |
| `raw_payload` | The encrypted payload, in a table only the payload role can read |
| `event_processing` | Per-event state machine (RECEIVED onward) |
| `event_rejection`, `event_fact_link` | Rejections; which facts an event produced |
| `connector_health` | Health observations |

### 3.4 `intelligence`

| Table | Purpose |
|---|---|
| `rule_version`, `rule_activation` | Versioned rules and per-tenant activation |
| `run`, `evaluation`, `run_result` | Evaluation runs and their results |
| `finding`, `finding_version`, `finding_trigger` | Findings and their append-only versions |
| `webhook_subscription`, `webhook_subscription_state`, `webhook_delivery` | Outbound webhooks; `event_kinds` (V041) says whether a subscription receives finding changes, investigation changes or both |

### 3.5 `investigation`

| Table | Purpose |
|---|---|
| `investigation`, `investigation_version`, `investigation_finding` | The case, its versions and linked findings |
| `investigation_state`, `investigation_event` | State history and timeline |
| `action`, `action_state` | Remediation actions and their states |
| `claim` | Assertions that an action is done (never facts) |
| `approval_request`, `approval` | Approvals with package hash |
| `verification_requirement`, `verification_result` | How and whether a claim was checked |
| `outcome` | Closure record |
| `notification` | In-product notifications |
| `template` | Versioned templates (V037) |

### 3.6 `enrichment`

`request`, `request_state`, `context_package`, `invocation`, `invocation_result`, `enrichment`,
`feedback`. A request produces a context package, one or more model invocations and results,
and a signed enrichment that a person may accept or reject (`feedback`).

### 3.7 `trust`

| Table | Purpose |
|---|---|
| `signing_key`, `signing_key_event` | ES256 keys; global, no `tenant_id` |
| `signature` | One signature per signed record |
| `decision_record` | Replayable record for approval decisions, investigation outcomes and AI recommendation reviews only |

### 3.8 `assurance`

| Group | Tables |
|---|---|
| Retention and evidence | `retention_policy`, `evidence_item`, `evidence_content`, `legal_hold_event`, `evidence_integrity_event`, `evidence_deletion` |
| Populations | `snapshot`, `hr_record`, `identity_record`, `review_decision_record`, `ingestion_issue`, `snapshot_source_config`, `snapshot_source_fetch` |
| Assessments | `assessment`, `assessment_version`, `assessment_evidence_ref`, `claim`, `assessed_account` |
| Runs | `assurance_run`, `test_result`, `claim_result`, `finding`, `reconciliation_entry`, `run_replay`, `run_evidence_status` |
| Decisions | `review` |
| Change handling | `run_reassessment`, `finding_investigation_link` |
| Erasure | `subject_vault`, `erasure_event`, `erasure_affected_run` |

Note that `assurance.finding` and `assurance.claim` are different tables from
`intelligence.finding` and `investigation.claim`; the schema qualifies them.

### 3.9 `identity`

Created by V025 and used only by the `continuum_identity` role. It has no RLS because it is not
tenant-scoped data: `user_account`, `password_credential`, `totp_factor`, `recovery_code`,
`session`, `login_attempt`, `external_identity`, `oidc_login_state`, `organisation`,
`membership`, `invitation`, `email_token`, and an append-only `event` table. Authentication is
described in [AUTHENTICATION_AND_IDENTITY.md](AUTHENTICATION_AND_IDENTITY.md).

## 4. Database roles and what each can do

Defined in [`ops/db/00-roles.sql`](../ops/db/00-roles.sql) and in the migrations' GRANT
statements. `DatabaseSecurityVerifier` checks the important ones at startup and on the readiness
probe, and the application refuses to run if they are wrong.

| Role | Used by | Can | Cannot |
|---|---|---|---|
| `continuum_owner` | Flyway migrations | Owns the objects, runs DDL | Used only at migration time |
| `continuum_app` | The API and all command handlers | SELECT and INSERT on tenant tables, RLS applied | UPDATE, DELETE, TRUNCATE; read `raw_payload` or `evidence_content`; see other tenants |
| `continuum_worker` | `OutboxWorker` claim step | SELECT and UPDATE on `platform.outbox` limited to `status`, `attempts`, `available_at`, `locked_until`, `last_error`, `processed_at` | Delete outbox rows; touch other tables |
| `continuum_provisioner` | Tenant provisioning and policy roll-out | Execute `platform.provision_tenant` and `roll_out_policy_template` | General table access |
| `continuum_payload` | `PayloadCipher` reads and evidence content reads | SELECT on `integration.raw_payload`, `assurance.evidence_content` and `memory.evidence_content` | Write; read anything else |
| `continuum_identity` | The identity service | Read and write the `identity` schema | Any tenant schema |
| `continuum_eraser` | Owner of SECURITY DEFINER erasure functions (NOLOGIN) | Column-level UPDATE on erasable columns; DELETE on `evidence_content` through the purge guard | It cannot log in; it only runs through the functions |

Pools: `DataSourceConfig` builds the app, worker and payload pools; the identity pool is not a
Spring bean. The AI actor `system:continuum-ai` shares the `continuum_app` login. That is a
documented residual risk: AI mutations are blocked by policy and by `guard_ai_system_role`, not
by a separate DB credential (see [AP_4_RESIDUAL_RISK_ACCEPTANCE.md](AP_4_RESIDUAL_RISK_ACCEPTANCE.md)).

### 4.1 Per-table specifics worth knowing

| Object | Rule |
|---|---|
| `platform.audit_record` | Append-only; truncate blocked by trigger; chained by `AuditHasher` (v1, SHA-256) under a per-tenant advisory lock |
| `platform.outbox` | Worker may update status columns only; a trigger refuses DELETE |
| `memory.fact` | App INSERT only; `fact_update_guard` allows the eraser to change only `value`, `source_record_ref`, `content_hash`, `erased_at`, `erasure_request_id` |
| `memory.evidence` | Same pattern; eraser may change title, description, source reference, hash fields, erasure markers (`evidence_update_guard`) |
| `integration.raw_payload` | App INSERT only; payload role SELECT only |
| `assurance.evidence_content` | App INSERT only; payload role SELECT; deletion only by `assurance.purge_evidence` through `purge_guard`, which refuses legal-hold items |
| `assurance.review` | `review_guard` trigger: submitter cannot review; supersession chain enforced |
| `enrichment.feedback` | Guard from V024 limits what can change and by whom |
| Signable tables (12 types) | A trigger calls `trust.request_signature`, which writes an outbox event `trust.signature.requested` |
| `trust.signing_key` | Global (no `tenant_id`), so not under tenant RLS |

### 4.2 SECURITY DEFINER functions

| Function | Owner | Purpose |
|---|---|---|
| `platform.resolve_tenant` | owner | Maps an identity issuer and claim value to a tenant id before a tenant context exists |
| `integration.resolve_webhook_source` | owner | Same, for webhook delivery to `/webhooks/{tenantSlug}/{sourceKey}` |
| `platform.provision_tenant` | owner, granted to provisioner | Creates tenant, actor roles and copies the policy template |
| `platform.roll_out_policy_template` | owner, granted to provisioner | Adds new template rules to existing tenants; writes `policy_rollout` and an outbox event |
| `memory.erase_subject` | `continuum_eraser` | Clears personal content in facts and evidence |
| `enrichment.erase_feedback_corrections` | `continuum_eraser` | Clears personal content in feedback corrections |
| `assurance.purge_evidence` | `continuum_eraser` | Deletes sealed evidence content after retention, blocked by legal hold |
| `memory.erase_evidence_content` | `continuum_eraser`, executable by the app role | V038. During a data-subject erasure, deletes the sealed bytes of the memory evidence that the erasure covers |
| `assurance.erase_subjects` | `continuum_eraser` | Subject erasure across assurance data via the subject vault |

## 5. How a command reaches the database

Every flow below passes through this path, so it is stated once.

1. A controller builds a `CommandContext` (tenant, actor, roles) and calls a service.
2. The service calls `CommandRunner.execute(ctx, commandName, scope -> ...)`.
3. `TenantTransactions` opens a transaction on the app pool and sets `app.tenant_id`.
4. The body calls `AuthorisationService.require(ctx, Action.X)`, which evaluates the tenant's
   policy rules (DENY wins, else lowest-numbered ALLOW, else deny).
5. The body writes rows and publishes outbox events in the same transaction.
6. On success `AuditService.append` writes the hash-chained audit record in that transaction.
7. On denial, validation failure or error the transaction rolls back and a DENIED, REJECTED or
   FAILED audit record is written in a fresh transaction.

Asynchronous steps are outbox events. `OutboxWorker` claims due rows as `continuum_worker`
(`FOR UPDATE SKIP LOCKED`), then runs the handler on the app connection as `system:continuum`
(or `system:continuum-ai` for AI work), so a handler is a command with its own audit record.
Failures retry with exponential backoff and the event becomes DEAD after 5 attempts.
`processed_event` makes handlers idempotent per consumer.

## 6. Flow (a): event to finding

An external system reports a change; CONTINUUM turns it into facts and, if a rule matches, a
finding.

1. **Receive.** `POST /api/v1/integration/events` (authenticated source) or
   `POST /webhooks/{tenantSlug}/{sourceKey}` (resolved with `integration.resolve_webhook_source`)
   reaches `EventIngestController`.
2. **Store.** `EventIngestionService.ingest` encrypts the payload with `PayloadCipher`, inserts
   `integration.raw_event` and `integration.raw_payload`, inserts `event_processing` in state
   `RECEIVED`, and publishes `integration.event.received`. Duplicates are recognised by the
   event's idempotency key.
3. **Normalise.** `NormalisationHandler` (consumer `integration.normalise`) reads the payload
   through the payload connection, maps it to facts, and writes them as the source's own actor
   through `FactCommandService.recordWithinCommand`. Basis is `OBSERVED` for connector data.
   It records `event_fact_link` rows and publishes `memory.fact.recorded`, plus
   `memory.fact.superseded` when a fact replaced an earlier one. Unmappable events go to
   `event_rejection`.
4. **Supersede and flag.** The fact insert runs `PrecedenceRule` and `FactResolver`. Superseded
   or conflicting facts get `fact_supersession` or `fact_conflict` rows. `StalenessHandler`
   finds conclusions that depended on a superseded fact, writes `conclusion_stale_flag` and
   publishes `memory.conclusion.flagged`.
5. **Evaluate.** `IntelligenceHandlers.FactRecorded` calls `EvaluationService.onFactRecorded`,
   which selects the active rules for the changed entity and calls `evaluate`. `RuleEvaluator`
   computes the result from current facts and records `run`, `evaluation` and `run_result`.
6. **Record the finding.** `FindingService.apply` writes `finding` (first time) and a new
   `finding_version`, with `finding_trigger` recording what triggered it (kind, reference, event). It publishes
   `intelligence.finding.recorded` (consumed by the enrichment `FindingRecordedHandler`) and
   `intelligence.finding.changed` (consumed by webhook delivery, an EXTERNAL-lane handler).
7. **Stale findings.** The `ConclusionFlagged` handler calls `FindingService.markStale`, adding
   a version with assessment `STALE_PENDING_REASSESSMENT`. A later evaluation can add
   `OPEN_ASSESSED` or `CONDITION_NOT_CURRENTLY_OBSERVED`.

Tests that cover this chain are the integration tests under `src/test/java/com/continuum`; they
were not re-run for this document.

## 7. Flow (b): finding to verified closure and periodic re-verification

1. **Create.** `POST /api/v1/investigations` (`InvestigationController.create`) calls
   `InvestigationService.create`. It is idempotent per finding: a second call returns 200 with
   the existing investigation. Rows: `investigation`, `investigation_version`,
   `investigation_finding`, `investigation_state` (`PROPOSED` then `OPEN`).
2. **Start.** `POST /{id}/start` moves the state to `INVESTIGATING`.
3. **Request actions.** `POST /{id}/actions` calls `ActionService.request`, which writes
   `action` and `action_state`. If the impact is HIGH or CRITICAL it also calls
   `createActionApprovalRequest`, creating an `approval_request` whose package hash covers the
   action, and the investigation moves to `AWAITING_APPROVAL`. Applying a template goes through
   the same validation and routing (flow (e)).
4. **Approve.** `POST /approval-requests/{id}/decision` calls `ApprovalService.decide`. It
   refuses the requester (SEC-51), a changed package (`PACKAGE_CHANGED`), and a risk acceptance
   by the owner (SEC-52). On success it writes `approval`, the state moves to `AWAITING_ACTION`
   and the approval is signed (and a `decision_record` is written).
5. **Define verification.** `POST /{id}/verification-requirements` calls
   `VerificationService.define`, validating method, independence rule and timing. Examples of
   refusals: `TWO_PERSON` is rejected for a read-back (`INDEPENDENCE_RULE_INCOMPATIBLE`), an
   attestation where read-back is possible needs an
   approved exception (`POST /{id}/verification-exceptions`), and periodic timing must be
   read-back with `intervalSeconds` 60 to 366 days and 1 to 24 occurrences.
6. **Do the work and claim it.** `POST /actions/{id}/start`, then
   `POST /actions/{id}/claims` calls `ActionService.claim`. Only the assignee may claim, and a
   covering requirement must exist. It writes `claim` (ASSERTED, no fact), moves the action to
   claimed, the investigation to `ACTION_CLAIMED` then `AWAITING_VERIFICATION`, and publishes
   `investigation.verification_due`.
7. **Verify independently.** Either the due event triggers `VerificationService.attempt` or a
   person calls `POST /verification-requirements/{id}/runs` (`runNow`).
   For read-back, `ConnectorService.readBackWithinCommand` queries the source and records an
   `OBSERVED` fact as the source's actor. For attestation, `POST .../attestations` calls
   `attest`, which refuses the claimant (SEC-50). A `verification_result` is written as
   `VERIFIED`, `FAILED` or `INCONCLUSIVE`. When every required requirement is verified, the
   state becomes `VERIFIED`.
8. **Close.** `POST /{id}/outcomes` calls `OutcomeService.close`.
   `InvestigationStateMachine.closureViolation` refuses closure unless the rule for the outcome
   kind is met (for `RESOLVED_VERIFIED`: state `VERIFIED`, no open actions, every required
   requirement verified since the last reopen). The outcome is written and signed with a
   `decision_record`.
9. **Schedule re-checks.** On `RESOLVED_VERIFIED`, `OutcomeService` calls
   `VerificationService.schedulePeriodic`, which publishes `investigation.reverification_due`
   with `available_at` set to now plus the interval for each periodic requirement.
10. **Re-verify.** The handler calls `VerificationService.reverify`. It does nothing if the
    investigation is no longer closed or a later outcome exists. Otherwise it does a read-back:
    `VERIFIED` schedules the next occurrence (or records `REVERIFICATION_COMPLETED`), `FAILED`
    moves the investigation to `OPEN` with event `REOPENED_BY_RULE` and a notification to the
    owner, and `INCONCLUSIVE` retries then escalates.

Risk acceptance is the alternative closure: `POST /{id}/risk-acceptance-proposals`
(`OutcomeService.proposeRiskAcceptance`) creates an approval request that a different person
decides, and the outcome requires an expiry and justification. `handleRiskExpiry` handles the
expiry event.

## 8. Flow (c): assessment to signed decision and replay

1. **Get evidence in.** `POST /api/v1/assurance/evidence` calls
   `AssuranceEvidenceService.ingest`: the bytes are sealed with `SecretBox` (AES-256-GCM),
   `evidence_item` holds metadata and the sha256 of the original, `evidence_content` holds the
   sealed bytes, and a retention policy for the sensitivity class applies.
2. **Get populations in.** `POST /snapshots` calls `PopulationService.importSnapshot` for HR,
   identity or review-decision snapshots; bad rows become `ingestion_issue`. Alternatively
   `PUT /sources/entra-id` and `POST /sources/entra-id/sync` fetch an identity snapshot from
   Entra and record `snapshot_source_fetch`.
3. **Submit the assessment.** `POST /assessments` calls `AssessmentService.submit`. It creates
   `assessment` and an immutable `assessment_version` with ASSERTED `claim` rows,
   `assessment_evidence_ref` links and `assessed_account` rows. The version is deduplicated by
   content hash. The version is signed (signable type `assessment_version`).
4. **Run.** `POST /runs` calls `RunService.start(ctx, versionId, snapshotIds)`. The service
   gathers the version, snapshots and evidence, calls `AssuranceEngine.execute` (a pure
   decision table), and persists `assurance_run`, `test_result`, `claim_result`, `finding`,
   `reconciliation_entry`, the result hash and `run_evidence_status`. The verdict is one of
   `UNSUPPORTED`, `INCONCLUSIVE`, `QUALIFIED`, `SUPPORTED`. The run is signed.
5. **Explain (optional).** AI explanation of a run goes through `RunExplanationSource`, a
   read-only port; the enrichment module cannot write to assurance.
6. **Decide.** `POST /runs/{id}/reviews` calls `ReviewService.record` with `ACCEPT`, `REJECT`
   or `QUALIFY`. The `review_guard` trigger refuses the submitter of the assessment and
   maintains the supersession chain. The insert fires the signature trigger: outbox event
   `trust.signature.requested`, then `SignatureHandler` signs the review asynchronously, so
   the review is briefly unsigned.
7. **Replay.** `POST /runs/{id}/replay` calls `RunService.replay`, which reopens the stored
   inputs (re-verifying evidence hashes), re-executes the engine, compares result hashes and
   writes `run_replay` as `EQUIVALENT`, `DIFFERENT` or `UNAVAILABLE`.
8. **Verify the signature.** `POST /api/v1/trust/verify` checks a stored signature against the
   signing key.
9. **Currency and reassessment.** `GET /runs/{id}/staleness` computes `RunCurrency` at read time
   (`CURRENT` or `STALE`, with reasons). If the run is reassessable,
   `POST /runs/{id}/reassess` calls `ReassessmentService`, which creates a new run linked by
   `run_reassessment`. `POST /runs/{id}/findings/{findingNo}/investigation` links a finding to
   an investigation through `finding_investigation_link`.

## 9. Flow (d): GRC file import

Entry point: `ImportController`, `POST /api/v1/memory/imports`, calling
`GrcImportService.importFile`.

1. **Validate.** The body is CSV or JSON, with `dryRun` optional. Limits are 500 records and
   512K characters. Record types are `OBLIGATION`, `POLICY`, `CONTROL`, `RISK`; relationship
   predicates are `satisfies`, `implements`, `mitigates`. Unknown types, over-limit files and
   personal-data predicates are rejected.
2. **Dry run.** With `dryRun=true` the service uses `CommandRunner.executeReadOnly`. It
   reports what would be created and writes nothing.
3. **Real run.** One audited command named `memory.import.grc`. Entity ids are computed with
   `UUID.nameUUIDFromBytes` from the record type and key, so they are stable across imports.
4. **Register the file.** `EvidenceService.registerWithContentWithinCommand` writes a
   `memory.evidence` row of kind DOCUMENT with source `file-import`, the file name, content type
   `text/csv` or `application/json`, and the SHA-256 that it computes from the bytes
   (`RETAINED`, `hash_verified` true). The bytes are sealed into `memory.evidence_content`
   (V038) in the same transaction.
5. **Write facts.** Each attribute and relationship is a fact with basis `ASSERTED`, asserted by
   the importing actor (source relationship `manual:<actorId>`), with an idempotency key derived
   from the content and linked to the evidence row.
6. **Re-import.** The same file yields the same ids and idempotency keys, so nothing changes. A
   changed value supersedes the earlier one by the normal rules. A row removed from the file is
   not retracted.

Test: `GrcImportIT` (asserts the file is `RETAINED` and reads back byte for byte).

## 10. Flow (e): investigation template apply

Template management is under `/api/v1/investigation-templates` (`InvestigationTemplateController`):
`POST` creates, `POST /{templateId}/versions` revises (a new row; versions are insert-only),
`GET` lists (optionally by rule key, retired included on request) and `GET /{templateId}`
reads one version.

Applying is `POST /api/v1/investigations/{id}/template-applications`, calling
`TemplateService.apply`:

1. Load the template version and compare with the request's `expectedVersion`; a mismatch is
   refused (optimistic check).
2. Require the investigation to be in `INVESTIGATING` or `AWAITING_ACTION`.
3. Validate the template body: at most 20 actions and 20 requirements, at most one high-impact
   action, and no `entityId` or `sourceRef` inside the template.
4. For each action, call the same request path as a manual action (`ActionService` validation
   and approval routing), so a high-impact action still creates an approval request.
5. For each requirement, call `VerificationService` definition with the same validation as a
   manual one, including independence and timing rules.
6. All of this is one command, `investigation.template.apply`, one audit record. A refusal on
   any item rolls back the whole application.

Test: `InvestigationTemplateIT` (not re-run for this document).

## 11. Flow (f): evidence content read through the console

Reading sealed evidence is itself a command, because it exposes content.

1. **Browser.** The console page requests
   `GET /api/backend/api/v1/assurance/evidence/{id}/content`. The cookie `ct_session` carries
   an opaque token, not a credential.
2. **Console proxy.** `console/src/app/api/backend/[...path]/route.ts` resolves the session on
   the server (`resolveSession`) and checks the path and method against the allow-list in
   [`console/src/lib/proxy-policy.ts`](../console/src/lib/proxy-policy.ts). It adds the tenant
   and identity headers and, if configured, the gateway key (`gatewayHeaders()` with
   `CONSOLE_API_GATEWAY_KEY`). The proxy handles text, so binary results come back as JSON with
   base64.
3. **Gateway filter.** If `continuum.security.gateway-key-ref` is set,
   `ApiGatewayKeyFilter` requires the `X-Continuum-Gateway-Key` header (constant-time compare)
   and answers a bare 404 otherwise. Health probes stay open.
4. **Controller.** `AssuranceController` (`GET /evidence/{id}/content`, around line 165) calls
   `AssuranceEvidenceService.content`.
5. **Command.** `content` runs `assurance.evidence.content.read` through `CommandRunner`.
   It requires `Action.ASSURANCE_EVIDENCE_CONTENT_READ`, loads the `evidence_item` row, and
   calls `open`, which reads `evidence_content` over the payload connection (the app role
   cannot select it), unseals it and recomputes the SHA-256 against the recorded digest.
6. **Integrity result.** The status is `VERIFIED`, `TAMPERED`, `UNREADABLE` or `PURGED`. Any
   status other than `VERIFIED` on unpurged evidence writes an `evidence_integrity_event`. The
   command's audit record includes the evidence id and status, so the read is audited whether
   or not it succeeded.
7. **Response.** The command has committed by now. On `VERIFIED` the controller returns a
   `ContentResponse` with `contentBase64`. Otherwise it throws a 409 with `EVIDENCE_PURGED`,
   `EVIDENCE_TAMPERED` or `EVIDENCE_UNREADABLE`; corrupt bytes are never returned.
8. **Back in the browser.** The proxy passes the JSON through and the page decodes it for
   display or download.

**Memory evidence** follows the same pattern: `GET /api/v1/memory/evidence/{id}/content`
(`EvidenceController`) runs `memory.evidence.content.read`, requires
`Action.EVIDENCE_CONTENT_READ` (denied to the AI actor), reads `memory.evidence_content` over the
payload connection, unseals it (the AAD binds tenant, evidence id and hash) and recomputes the
SHA-256. The status (`VERIFIED`, `TAMPERED`, `UNREADABLE`, `ERASED`, `NOT_RETAINED`) is in the
command's audit details; anything but `VERIFIED` is a 409 (`EVIDENCE_TAMPERED`,
`EVIDENCE_UNREADABLE`, `EVIDENCE_ERASED`, `EVIDENCE_NOT_RETAINED`). Unlike assurance evidence
there is no separate integrity-event table and no retention purge; the bytes are deleted only by
a data-subject erasure. Uploads go through `POST /api/v1/memory/evidence/files` (base64 JSON,
PDF, PNG, JPEG, text, CSV or JSON, up to 4 MiB, type checked against the bytes).
`MemoryEvidenceContentIT` covers reading, tampering, refusal and erasure.

The investigation PDF export uses the same proxy convention (base64 JSON with a sha256); it is
a read of `GET /api/v1/investigations/{id}/export/pdf`.

## 12. Limits of this document

- Column-level detail is deliberately omitted; read the migration for a table before relying on
  a column name.
- Flow descriptions name entry points and the main rows; error branches are mostly omitted.
- Test names are given as pointers. None were re-run while writing this, and no CI run has been
  observed.
- The AI actor shares the application database login; the separation is by policy and trigger.
- Not independently reviewed. See [PRODUCTION_READINESS.md](PRODUCTION_READINESS.md) and
  [PRODUCT_LIMITATIONS.md](PRODUCT_LIMITATIONS.md).
