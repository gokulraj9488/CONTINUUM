# CONTINUUM — Phase 3 Implementation Notes

| Field | Value |
|---|---|
| Document | PHASE3_IMPLEMENTATION.md |
| Status | Describes what was built in Phase 3 and how to operate it |
| Baseline | Specification v0.3.0 and the product-owner decisions recorded in [PHASE3_STAGE1_PLAN.md](PHASE3_STAGE1_PLAN.md), section I |
| Related | [PHASE3_DATABASE_DESIGN.md](PHASE3_DATABASE_DESIGN.md), [PHASE3_SECURITY_REVIEW.md](PHASE3_SECURITY_REVIEW.md), [PHASE3_TEST_REPORT.md](PHASE3_TEST_REPORT.md), [PHASE3_ACCEPTANCE_REPORT.md](PHASE3_ACCEPTANCE_REPORT.md), [RULE_AUTHORING_GUIDE.md](RULE_AUTHORING_GUIDE.md) |

Nothing here is claimed unless a test or a measurement in the test report exercises it. Limits are stated where they apply.

## 1. What was built

Phase 3 turns the persistent memory of Phase 2 into a deterministic change-intelligence capability, entirely without an AI
model:

1. **Events in.** Canonical, CloudEvents-compatible events enter through an authenticated API or a signed webhook, are
   validated strictly, stored durably as **encrypted** raw events, and acknowledged only after they are committed.
2. **Facts out.** A versioned mapping turns each accepted event into observed facts, written as the source system's own
   actor, with full provenance and an exact link from event to facts.
3. **Identities resolved, never merged.** Source references are matched to entities by deterministic rules. Only an exact,
   source-issued identifier links without a person; everything else is a proposal.
4. **Rules evaluated.** Declarative, versioned, non-Turing-complete rules are evaluated by a pure function at explicit times.
5. **Consequences traced.** A bounded traversal reports what is *linked* to the change (controls, risks, policies,
   obligations) and what is unknown, as linkage and not as causation.
6. **Findings recorded.** Each finding is a stable identity with immutable versions, evidence, freshness statements and
   unknowns, registered in memory as a derived conclusion so Phase 2 staleness propagation applies.
7. **Reproducible.** Dry-run and replay re-evaluate over immutable, bitemporal memory and compare result hashes.
8. **Told onward.** Signed, allowlisted outbound webhooks announce finding changes.

## 2. Structure

```
com.continuum
  platform                     (Phase 2) plus: secret (SecretProvider), authz.PolicyRolloutQueryService,
                               outbox: handlers may receive the command context; the worker drains a backlog
  memory                       (Phase 2) plus: resolution (matching, review), query additions for use inside a command
  integration                  NEW
    api        EventIngestController, IntegrationAdminController
    app        EventIngestionService, NormalisationHandler, SourceSystemService, IntegrationQueryService,
               ConnectorService, EventProvenanceService (the only service intelligence may use)
    domain     CanonicalEvent, EnvelopeParser, EventCatalog, MappingCatalog   (pure)
    persistence IntegrationRepository
    security   PayloadCipher (AES-256-GCM), WebhookAuthenticator (HMAC)
    connector  Connector (contract v1, read-only), synthetic.{SyntheticSource, SyntheticHris, SyntheticIdp}
    config     IntegrationProperties, IntegrationConfig, ProductionIntegrationGuard
  intelligence                 NEW
    api        IntelligenceController, WebhookController
    app        RuleService, RuleCatalog, EvaluationService, FindingService, FindingQueryService, ReplayService,
               WebhookService, WebhookHandlers, WebhookDestinationPolicy, IntelligenceHandlers, MemorySnapshot
    domain     Rule, RuleParser, RuleEvaluator, EvaluationResult, Snapshot, RuleFunction   (pure)
    persistence IntelligenceRepository
```

Boundaries are enforced by 24 ArchUnit rules (12 from Phase 2 and 12 new) and a source scan: `integration` and `intelligence` depend only on public services of `memory` and `platform`; neither is known to
`memory` or `platform`; `integration` and `intelligence` do not call each other except through the outbox and one
provenance service; the domain packages are pure; only one class makes outbound HTTP calls.

## 3. The flow of one event

```
POST /api/v1/integration/events     (bearer token: ingest scope + source scope + the source's registered actor)
POST /api/v1/integration/webhooks/{tenantSlug}/{sourceKey}   (HMAC signature + bounded timestamp; no bearer token)
   1. validate the envelope; compare any tenant it names with the authenticated tenant
   2. one transaction: encrypt and store the raw event, write RECEIVED, queue integration.event.received, audit
   3. respond 202 (or 200 for a duplicate)                        <- only after the commit
outbox -> NormalisationHandler (as the internal system actor; facts are attributed to the source's actor)
   4. decrypt, re-validate, map to facts, resolve identities, record facts with idempotency keys, link event to facts
   5. every recorded fact queues memory.fact.recorded (and memory.fact.superseded when it supersedes)
outbox -> FactRecorded -> EvaluationService
   6. for each active rule listening to the fact's predicate: find the roots, evaluate at one explicit instant,
      store the evaluation (idempotent per trigger), apply the result to the finding
   7. a finding version registers a derived conclusion fact that depends on the cited facts, and queues
      intelligence.finding.changed
outbox -> webhook fan-out -> signed delivery attempts (retry with backoff)
```

A superseded input fact flags the conclusion through the Phase 2 handler, which now announces
`memory.conclusion.flagged`; the finding is reassessed against the current state. A delayed outbox event evaluates a time
condition later (a grace period, a contract end date) without a scheduler.

## 4. Decisions taken while building

| # | Decision | Reason |
|---|---|---|
| I-1 | `recordWithinCommand`, `createWithinCommand`, `queryWithinCommand` added to memory services | Outbox handlers already run inside a tenant transaction and nested transactions are forbidden. These reuse the exact code paths, so authorisation, validation and provenance are unchanged |
| I-2 | `OutboxHandler` may receive the command context | Handlers that read memory or write derived facts must act as the internal system actor |
| I-3 | A finding is a `FINDING` entity with a `DERIVED` `finding_state` fact | One value at a time per finding, and the Phase 2 staleness machinery works unchanged. A `MANY` attribute on the subject would have let findings supersede each other |
| I-4 | Evaluation reads memory at `valid = known = now` for live work and at the stored triple for replay | Both are explicit inputs; replay is exact because memory is immutable |
| I-5 | Late events are bounded at the next known change | An open-ended older state recorded late would otherwise overwrite a newer one. Found by a test; the fix is in normalisation, not in the memory model |
| I-6 | Reassessment re-evaluates first and writes a "stale" version only if no active rule can reassess | Avoids a transient version on every superseded input |
| I-7 | An evidence refresh (the same fact re-observed) can add one version with identical assessment | Dependencies must point at the new facts so a later change is detected |
| I-8 | The Phase 2 outbox worker now keeps claiming batches while a full batch is returned | The 1 s poll interval is how often an idle worker looks, not a throughput limit. See the test report |
| I-9 | The connector contract has no write method | Decision D-5: connectors are read-only |
| I-10 | `integration.event.normalised` is not published | `memory.fact.recorded` already drives evaluation; one fewer outbox hop |
| I-11 | Entitlement revocation is a permanent mapping failure | The Phase 2 memory model cannot end a relationship's validity |
| I-12 | Rules are JSON documents | Canonical, hash-stable and validated by a parser; YAML would add ambiguity |
| I-13 | A claimed outbox batch is processed with tenant affinity: each tenant's events one after another in claim order on one thread, different tenants in parallel (`continuum.outbox.parallelism`) | The statement profile showed the worker waiting on round trips (about 35 to 50 ms a row against about 8 ms of database time), not the database CPU. The claim already allows one pending event per partition key per batch, and tenants share no transaction, so order, idempotency and audit are unchanged. Measured: P3-AC-02 (test report 6.9). Not changed: queries per row, and the single worker instance (SR-27) |
| I-14 | `ReplayService.dryRunSliced`: a dry-run as one audited start command, one audited command per time slice on a thread pool, and one finish command; the API dry-run is unchanged and still bounded (100,000 triggers, one transaction) | A 90-day, 9,000,000-event dry-run cannot be one transaction. The report hash is independent of slice order (the earliest match per root is kept; the sample is the 25 smallest root ids); `finishRun` verifies finding versions are unchanged. Service-level only: not exposed beyond the existing endpoint. Test: `ReplayIT.aSlicedParallelDryRunGivesTheSameReportAsOnePassAndChangesNothingLive`. **Its read path does not scale to the 9M history** (test report 6.11, [PHASE3_FUTURE_PERFORMANCE_TASK.md](PHASE3_FUTURE_PERFORMANCE_TASK.md)) |
| I-15 | Hikari `minimumIdle` is `min(2, max)` with a 60 s idle timeout | Larger pools multiplied by many cached Spring test contexts exhausted the database's connection slots during the full build |
| I-17 | Evaluation reads ask for one predicate: `Snapshot.entries(entity, incoming, predicate)`, `MemoryQueryService.queryWithinCommand(..., predicate)`, `FactRepository.pointInTime(..., predicate)` | A hub asset has about 12,500 incoming grants at 9M events and every rule step read all of them. Entries are identical to reading everything and filtering (resolution groups by predicate); `PredicateReadEquivalenceIT` proves it against the unrestricted read. The bounded API dry-run and the entity query endpoints are unchanged |
| I-18 | Migration V019 replaces `fact_by_object` with `(tenant_id, object_entity_id, predicate)` | The two-column index had to visit every incoming fact to find a predicate. The new one serves every query the old one did (same leading columns) and the predicate read |
| I-19 | An incoming read of a many-valued relationship is resolved per **subject** (`FactResolver.resolve(facts, knownAt, incoming)`) | Defect fix: every incoming fact shared the key (predicate, object), so different subjects collapsed into one entry and a rule step following incoming links saw only the last-recorded subject |
| I-20 | Raw payloads are in `integration.raw_payload`, readable only by the database role `continuum_payload` through its own pool; the application role can insert and cannot select (migration V020; `RawPayloadStore`) | SEC-24, P3-4, P3-AC-08: "rule evaluation never reads raw payloads" is now enforced by the database for code on the application connection, not only by package rules. `DatabaseSecurityVerifier` checks both roles at startup. Residual: one JVM (security review 7.1) |
| I-21 | A policy rollout publishes `platform.policy.rolled_out` in its own transaction and `PolicyRolloutAuditHandler` writes it to the hash-chained audit log (migration V021, template rule 81) | P3-8 "audited": the rollout is now in the tamper-evident chain, not only in an insert-only table (security review 7.2) |
| I-16 | A hosted environment for the P3-AC-09 usability session (`UsabilitySessionEnvironmentIT`, Maven profile `usability`, tag `usability`, excluded from the normal build) | Gives a real participant a running application with a synthetic tenant, a three-hour token, a request collection without bodies and facilitator notes. It simulates no participant and records no result; the session procedure is [PHASE3_USABILITY_SESSION.md](PHASE3_USABILITY_SESSION.md) |

## 5. Configuration

| Setting | Meaning | Default |
|---|---|---|
| `continuum.integration.timestamp-tolerance` | Signed webhook window and future-event tolerance | 5 minutes |
| `continuum.integration.max-payload-bytes` | Largest accepted envelope | 262144 |
| `continuum.integration.webhook-rate-per-minute` | Per-source token bucket | 600 |
| `continuum.integration.ingest-scope`, `source-scope-prefix` | Scopes a connector token must carry | `continuum.events.ingest`, `continuum.source:` |
| `continuum.integration.payload-key-ref` | Secret reference of the payload key | `payload-default` |
| `continuum.secrets.refs.<ref>[n].version/value` | Secret versions (base64), from the environment or a mounted secret. Never defaults | none |
| `continuum.webhooks.allowed-hosts` | The only hosts a webhook may call, over HTTPS | empty (no webhooks) |
| `continuum.webhooks.insecure-hosts` | Plain HTTP and loopback allowed for these hosts. Production refuses to start if set | empty |
| `continuum.webhooks.timeout`, `max-attempts`, `retry-base` | Delivery behaviour | 5 s, 5, 5 s |
| `continuum.outbox.parallelism` | Tenant-affine worker threads per claimed batch (1 means sequential). The Java default is 1; `application.yml` sets 6 | 6 |
| `continuum.database.app.maximum-pool-size`, `continuum.database.worker.maximum-pool-size`, `continuum.database.payload.maximum-pool-size` | Connection pools of the application, the outbox worker and the payload reader | 20, 8, 6 |
| `continuum.database.payload.url`, `.username`, `.password` | The payload role's connection (`continuum_payload`). Environment: `CONTINUUM_DB_PAYLOAD_USER` (production) and `CONTINUUM_DB_PAYLOAD_PASSWORD`. Never defaults; the roles script (`ops/db/00-roles.sql`, placeholder `__PAYLOAD_PASSWORD__`) creates the role and **must be rerun on an existing database before upgrading to V020** | none |

Secret references used: `payload-default` (AES-256 key, 32 bytes), `inbound-<sourceId>` (HMAC key of a signed source),
and the `secretRef` named by each webhook subscription (HMAC key for outbound signatures).

### 5.1 Key and secret rotation

Add a new version to the reference (higher `version`). New payloads are sealed with the newest version; stored events record
the version that sealed them and stay readable while that version is configured. **Do not remove a payload key version while
events sealed with it must remain readable.** Webhook and signing secrets accept every configured version, so a sender can
move over without downtime; remove the old version when the sender has. Removing a version is the access-control action
that makes data sealed under it unreadable.

### 5.2 Access controls

Raw payloads: only `integration_admin` and `auditor_readonly` may read them, through an audited endpoint; every attempt,
allowed or denied, is audited. Rule authoring is `analyst` and `tenant_admin`; activation, webhook management and source
registration are `tenant_admin` (and `integration_admin` for sources). The internal system actor holds only the permissions
the handlers need.

### 5.3 Rolling out new permissions to an existing tenant

Existing tenants are **not** changed silently. An operator with the provisioning role runs
`select platform.roll_out_policy_template('<tenant id>', '<reason>', '<operator>')`, which creates the next policy version
(every earlier rule plus any template rule the tenant lacks), records a rollout row, and returns the version; it is
idempotent. Tenant administrators can read the record at `GET /api/v1/platform/policy-rollouts`. New tenants receive the full
template at provisioning.

## 6. Operating the synthetic scenario

```
1. Register a system actor (role source_system, grant "hris"), register the source, and repeat for "idp".
2. POST /api/v1/intelligence/rules/builtin
3. Send events (or run SyntheticHris / SyntheticIdp through ConnectorService.pollNow).
4. GET /api/v1/intelligence/findings
```

The synthetic connectors are reference implementations of the contract, driven by a script. They are not real integrations
and nothing in this repository talks to a real system.

### 6.1 Benchmarks and the usability environment (not part of the normal build)

```
mvn verify -Pbenchmark  ...   ingestion and amplification benchmark; FullVolumeDryRunIT (bulk loader + sliced dry-run), see test report 6
mvn verify -Pusability  ...   UsabilitySessionEnvironmentIT: hosts the application for a P3-AC-09 session until a STOP file appears
```

Both profiles run tagged tests that the default build excludes (`excluded.test.groups` is `benchmark,usability`). The full-volume dry-run is configured with `bench.events`, `bench.days`, `bench.basePersons`, `bench.parallelism`, `bench.sliceHours`, and needs several hours and a multi-gigabyte database; at 9,000,000 events it did not complete (test report 6.11).

## 7. Requirement coverage

| Requirement | Status | Note |
|---|---|---|
| FR-C-01 canonical envelope, raw payload persisted before processing | DONE | Encrypted; acknowledged after commit |
| FR-C-02 normalisation with mapping version | DONE | Version recorded on every event-to-fact link |
| FR-C-03 deterministic rules, dry-run, logged evaluations | DONE | Evaluations stored with inputs, times, hash and trace |
| FR-C-04 findings with rule, triggering facts, entities, GRC links, severity, evidence, freshness | DONE | |
| FR-C-05, FR-C-06 AI consequence analysis | OUT OF SCOPE | Phase 5 |
| FR-C-07 deduplicate against open findings | DONE | Against open findings; investigations are Phase 4 |
| FR-C-08 scheduled read-back | DONE (synthetic) | Records no evidence artefact (limit) |
| FR-C-09 health and freshness | DONE | Health appears as an unknown on findings |
| FR-C-10 declarative rules for the common pattern | DONE | Authoring documented; usability not verified |
| FR-C-11 replay in a sandbox | DONE | Re-evaluation, not re-ingestion |
| FR-M-07 entity resolution | DONE | Deterministic; review API |
| FR-X-01 connector contract | DONE | Frozen candidate at v1 |
| FR-X-02 synthetic HR and identity connectors | DONE | |
| FR-X-05 outbound webhooks | DONE | Minimal, signed, allowlisted |
| NFR-04, NFR-06 | MEASURED | See the test report; the five-year history is not tested |
| NFR-12 determinism | DONE | Result hashes; replay |

## 8. Not built (by decision) or deferred

Investigations, actions, claims, approvals and verification (Phase 4); AI enrichment (Phase 5); real connectors and write-back;
a user interface; a message broker; mutual TLS for inbound webhooks; a secrets-manager client; per-tenant payload keys;
raw-payload retention and crypto-shredding; entitlement revocation; evidence artefacts from read-back; multi-instance rate
limiting; a per-tenant evaluation budget; a dry-run read path that scales to a 9,000,000-event history ([PHASE3_FUTURE_PERFORMANCE_TASK.md](PHASE3_FUTURE_PERFORMANCE_TASK.md)).
