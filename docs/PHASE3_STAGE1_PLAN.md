# CONTINUUM — Phase 3 Stage 1: Baseline and Implementation Plan

| Field | Value |
|---|---|
| Document | PHASE3_STAGE1_PLAN.md |
| Status | WP0 planning document. **Product-owner decisions recorded in section I; WP1 to WP10 authorised as one coordinated execution.** |
| Baseline | Git commit `499cdcd`, specification v0.3.0 |
| Evidence rule | Every statement about the repository below was read from the repository or produced by a command run for this review. Proposals are labelled as proposals. |

---

## A. Repository baseline

| Item | Finding |
|---|---|
| Commit | `499cdcd3a6eda114746826aed5bb345194806ca3` "fix(phase2): production audience guard and tests; final audit documentation corrections". Four earlier commits: Phase 1 docs baseline `2f9e8bc`, foundation `01abb12`, Phase 2 build `6409881`, acceptance docs `a1f3719`. |
| Working tree | Clean (build output directories are git-ignored). |
| Java | Maven builds with **JDK 21.0.11** (`JAVA_HOME`). The default `java` on this machine's PATH is Java 25; the Enforcer rule `[21,22)` is why the build must use 21. |
| Spring Boot | 4.1.2 (parent POM). Spring Security 7.1.2, Spring Framework 7.0.10, Flyway 12.4.0, HikariCP 7.0.2. |
| Database | PostgreSQL 16.4 (Testcontainers). Migrations **V001 to V010** applied forward-only. |
| Schemas | `platform` (tenant, actor, policy, audit, outbox) and `memory` (entity, predicate, fact, supersession, conflict, evidence, conclusion dependency and stale flag, erasure). No `integration` or `intelligence` schema exists. |
| Source | 96 main Java classes in packages `platform.*` and `memory.*` only. 14 REST operations under `/api/v1`. OpenAPI snapshot committed. |
| Boundaries | One Maven module; ArchUnit enforces 12 rules on every build. |
| Test baseline | See section A.1 (rerun for this review). |

### A.1 Build and tests rerun for this review

`mvn -B -o clean verify` was rerun from the clean tree: **BUILD SUCCESS**. Enforcer, Spotless and SpotBugs passed (`BugInstance size is 0`). **279 tests: 116 unit and architecture, 163 integration, 0 failures, 0 errors, 0 skipped.** This matches the Phase 2 final report. Log: `scan-output/verify-wp0.log` (git-ignored).

### A.2 Existing extension points (verified in code)

| Extension point | What exists | What Phase 3 can reuse |
|---|---|---|
| Write path | `FactCommandService.record` under `CommandRunner`: authorisation by basis and source grant, validation, idempotency key per source relationship, per-(subject, predicate) advisory lock, supersession, outbox event, one audit record | The only way ingestion writes facts. Source-system actors with a `SOURCE_SYSTEM` grant already write OBSERVED facts. |
| Outbox | Transactional, `SKIP LOCKED`, per-partition ordering for **one** worker, retry with backoff, DEAD state, `available_at` (delayed delivery), `processed_event` idempotency. Handlers implement `OutboxHandler`. | Event pipeline stages, retries, dead letters, and **delayed re-evaluation** (for grace-period rules). |
| Staleness | Conclusions are DERIVED or INFERRED facts; `conclusion_dependency` rows; on supersession the outbox handler `StalenessHandler` inserts a stale flag. Nothing is recomputed ("re-evaluation belongs to later phases"). | Findings register a conclusion fact with dependencies; the stale flag triggers reassessment. |
| Point-in-time reads | `MemoryQueryService`, four modes, explicit SQL | Rule evaluation reads memory at an explicit (valid, known) pair. |
| Predicates | Catalogue already holds `employment_status`, `enabled`, `privileged`, `holds`, `grants_access_to`, `protects`, `implements`, `satisfies`, `mitigates`, `resolves_to`, `source_identifier`, `account_identifier`, and the `SOURCE_RECORD` entity type | Enough for the signature scenario. Missing predicates (for example a control owner) are added by forward migration. |
| Platform | Tenant from token claim, forced RLS, `TenantTransactions`, audit chain, policy-as-data, `DatabaseSecurityVerifier`, `ProductionAuthenticationGuard` | Unchanged and reused. |
| Test support | `TestDatabase` (non-owner roles), `TenantFixture`, `TestApi`, `TestTokens`, `FakeIdentityProvider`, `MutableClock`, OpenAPI contract test, production-jar process tests, COPY-based generator and benchmark harness | Reused and extended. |

### A.3 Gaps between documents and code that the plan must handle

1. **No "fact recorded" event.** Only `memory.fact.superseded` is published. Change detection needs an event for new facts as well. This is an additive change to `FactCommandService` (a Memory change that touches the hot write path).
2. **No `integration_admin` role.** SEC-24 grants raw-payload access to `integration_admin` and `auditor_readonly`. The role check constraint (V003) lists only `tenant_admin, analyst, auditor_readonly, privacy_admin, source_system, derivation_engine, inference_engine, platform_system`.
3. **No way to change policy for existing tenants.** Policy versions are copied from a template at provisioning, and the publishing API is deferred. New actions (`integration.*`, `rule.*`, `finding.*`) need a mechanism, see risk R10.
4. **SEC-23 versus the actual authentication model.** SEC-23 asks for signature verification or mutual TLS on inbound webhooks. Phase 2 authenticates every caller by a bearer JWT. See question Q1.
5. **SEC-24 versus NFR-09.** SEC-24 wants raw payloads encrypted; encryption at rest is deferred to deployment. See question Q2.
6. **Roadmap items that the directive's work packages do not name:** dry-run (P3-AC-04), freshness policy with read-back (P3-AC-06), connector health (P3-AC-07), raw-payload isolation (P3-AC-08), outbound finding webhooks (roadmap scope, ADR-016), at least five rules, a rule-authoring usability session (P3-AC-09), and "connector contract frozen at v1" (exit gate). They are mapped into work packages below so none is silently dropped.
7. **ADR-009 and ADR-015 are "Accepted" but not formally approved.** They govern Phase 3 and sit inside the open D-7 set. See question Q3.

---

## B. Phase 3 requirements map

### B.1 Official acceptance criteria (verbatim from PHASE_ROADMAP.md; not altered)

| ID | Criterion | Measure |
|---|---|---|
| P3-AC-01 | A scripted termination scenario produces a Finding for `R-ACCESS-001` with all AC-02 fields (PRODUCT_REQUIREMENTS §7). | E2E test. |
| P3-AC-02 | Event-to-finding p95 latency < 5 min (NFR-04) at 100,000 events/day synthetic load. | Load test report. |
| P3-AC-03 | Replaying the same raw events against the same rule version yields identical findings (NFR-12). | Determinism test. |
| P3-AC-04 | Dry-run of a new rule version against 90 days of synthetic history produces a report and zero live findings. | Test. |
| P3-AC-05 | Duplicate events and repeated terminations create no duplicate findings (AC-11). | Test. |
| P3-AC-06 | Findings carry an explicit freshness statement when any input observed fact is older than the rule's freshness policy. | Test. |
| P3-AC-07 | Connector health degradation is reflected in finding unknowns within one polling interval. | Test. |
| P3-AC-08 | Raw payloads are inaccessible to rule evaluation code paths (SEC-24). | Static check + test. |
| P3-AC-09 | Rule authoring by a non-engineer: a rule-author persona creates and activates a simple rule from documentation alone in under one hour. | Usability session (internal). |

Exit gate: all P3-AC pass; connector contract frozen at v1; approval to proceed.

AC-02 (the Finding fields): rule `R-ACCESS-001`, Person E, Identity Account A, the linked Control, at least one Obligation and one Risk, and an explicit freshness statement about A's state. The relationships needed already exist in the predicate catalogue: person `holds` account, account `grants_access_to` asset, control `protects` asset, control `mitigates` risk, control `implements` policy, policy `satisfies` obligation.

### B.2 Mapping of the directive's 15 proposed outcomes to official criteria

| # | Directive outcome | Official criterion it supports | Work package |
|---|---|---|---|
| 1 | Canonical event schema validation | AC-01 (via P3-AC-01), FR-C-01 | WP1 |
| 2 | Tenant-safe ingestion | SEC-23, tenant isolation; supports P3-AC-01 | WP2, WP9 |
| 3 | Idempotent event processing | P3-AC-05 | WP2 |
| 4 | Source provenance preservation | FR-M-02, P3-AC-01 | WP1, WP2 |
| 5 | Entity resolution with uncertainty | FR-M-07, supports P3-AC-01 | WP3 |
| 6 | Deterministic rule evaluation | P3-AC-03, NFR-12 | WP4 |
| 7 | Evidence-linked findings | P3-AC-01, P3-AC-06 | WP6 |
| 8 | Cross-entity consequence analysis | P3-AC-01 (control, obligation, risk) | WP5 |
| 9 | Finding deduplication | P3-AC-05, FR-C-07 | WP6 |
| 10 | Conclusion staleness propagation | FR-M-06, reassessment | WP5, WP6 |
| 11 | Deterministic event replay | P3-AC-03, P3-AC-04, FR-C-11 | WP7 |
| 12 | Synthetic termination scenario | P3-AC-01 | WP8 |
| 13 | Concurrent ingestion and failure recovery | P3-AC-02 | WP9 |
| 14 | Security and tenant-isolation tests | P3-AC-08, SEC-23, SEC-24 | WP9 |
| 15 | Performance against NFR-06 | P3-AC-02 | WP9 |

### B.3 Dependencies

- Memory: write path, point-in-time reads, conclusion dependencies and staleness (Phase 2, accepted conditionally).
- Platform: tenancy, authorisation, audit, outbox (Phase 2).
- Governing ADRs: 009 (envelope), 015 (rule language), 005 (outbox, broker deferred), 016 (REST and webhooks), 011 (policy-as-data), 014 (basis precedence). 009 and 015 need formal acceptance (Q3).
- Requirements: FR-C-01 to FR-C-11 (FR-C-05 and FR-C-06 are AI and belong to Phase 5), FR-X-01, FR-X-02, FR-X-05, FR-M-07, NFR-04, NFR-06, NFR-12, SEC-23, SEC-24.

### B.4 Out of scope for Phase 3 (stated so nothing creeps in)

Investigations, actions, claims, approvals and verification (Phase 4); AI enrichment and FR-C-05/06 (Phase 5); real connectors; write-back; UI; a message broker; a graph or vector store; Rego or Cedar for rules; multi-hop neighbourhood API for general use; GRC import (FR-M-12); audit anchoring; real-world precision or recall claims.

---

## C. Architecture plan

### C.1 Module structure (proposal)

Two new packages inside the existing single Maven module, plus a small extension of `memory`:

- `com.continuum.integration` (api, app, domain, persistence): source registry, envelope, validation, raw-event store, processing log, normalisation, connector contract, health.
- `com.continuum.intelligence` (api, app, domain, persistence): rules, evaluation, consequence analysis, findings, replay and dry-run, webhooks.
- `com.continuum.memory.resolution`: entity matching (FR-M-07), because the directive places resolution in Memory.

ArchUnit rules to add (existing 12 stay unchanged):
1. `integration` and `intelligence` may depend on `platform` and on the public Memory services, never on Memory persistence classes.
2. `memory` and `platform` must not depend on `integration` or `intelligence`.
3. `intelligence` must not depend on `integration`'s raw-event classes (P3-AC-08, static part), and no SQL string in `intelligence` may name the raw-event table (a text scan like the existing `NoMutationSqlTest`).
4. No package cycles; controllers do not return persistence types (existing rule applies).

Modules communicate through the outbox, not direct calls, where the stages are asynchronous.

### C.2 Pipeline

```
connector / synthetic source
   |  POST /api/v1/integration/events   (bearer JWT, SYSTEM actor with SOURCE_SYSTEM grant)
   v
[1 Receive]  validate envelope  -> reject (recorded, metadata only)  |  persist raw event + RECEIVED row + outbox event, ONE transaction
   v   outbox: integration.event.received
[2 Normalise] versioned mapping -> entity resolution -> facts recorded as the source actor (OBSERVED), link rows event->facts
   v   outbox: integration.event.normalised  (carries fact ids)
[3 Evaluate] active rules whose scope matches -> pure evaluation over memory at explicit (valid, known) times
   v
[4 Findings] create or link finding (dedup), finding version, evidence, path, unknowns, conclusion fact + dependencies
   v   outbox: finding.created / finding.updated  -> webhooks (if approved, Q5)
Stale flag (existing) -> reassessment event -> re-evaluate affected finding
Delayed outbox events (available_at) -> time-based rules (grace periods)
```

Each stage commits its own transaction, writes one audit record per command (existing convention), and is idempotent through `processed_event`.

### C.3 Event ingestion design (WP1, WP2)

- **Envelope.** CloudEvents 1.0 structured JSON: required `specversion`, `id`, `source`, `type`, `time`. CONTINUUM extension attributes per ADR-009 and SYSTEM_ARCHITECTURE §6.2: `sourcesystemid`, `connectorversion`, `dedupkey`, `occurredat`, `receivedat` (set by the server, never accepted from the client), `subjectrefs[]`, `canonicaltype`, `correlationid`, `schemaversion`; payload in `data`. (CloudEvents extension names must be lowercase alphanumeric, so the names above are the CloudEvents form of the architecture's snake_case names.)
- **Tenant.** Derived only from the validated token. An envelope that carries a tenant attribute is rejected unless it matches the token, and the mismatch is recorded. Nothing inside a payload is used for tenant selection.
- **Source authorisation.** The caller must be a SYSTEM actor with the `source_system` role and an active `SOURCE_SYSTEM` grant naming the source system in the envelope. A suspended source is refused.
- **Validation.** Strict: unknown specversion, unknown canonical type, unsupported schema version, missing required fields, oversized payload, and timestamps outside configured skew are rejected with an RFC 9457 problem. Schema versions follow a compatibility rule: a consumer accepts any minor version of a supported major; unknown major is rejected.
- **Idempotency.** Unique `(tenant, source_system, dedup_key)`. A repeat with identical content returns the original receipt (200). A repeat with different content under the same key is a 409 conflict, recorded.
- **Durability.** Raw event, `RECEIVED` processing row, outbox row and audit record commit atomically. After the response, the event cannot be lost; failures after that point are visible as processing rows, never as silence.
- **Failure classes** (recorded in an insert-only processing log): `REJECTED` (invalid, never accepted; metadata recorded, no payload), `REVIEW_REQUIRED` (identity ambiguous), `RETRYING` (transient), `FAILED_PERMANENT` and `DEAD` (outbox exhausted attempts). An operator can list DEAD events; replay of a dead event is an audited command.
- **Ordering.** No ordering across sources or events is assumed. Facts take `valid_from` from `occurred_at`, so late arrivals land at the right point in valid time while `recorded_at` shows when they were learned. The outbox partition key is the primary subject reference, which keeps per-subject order for a single worker (existing, documented limit).
- **Authentication of sources.** See Q1.

### C.4 Normalisation (WP2)

Declarative mapping per (canonical type, schema version): a JSON document naming which payload fields become which predicates, with their basis (OBSERVED for source state), value types and validity. Mappings are versioned and hash-identified; every event-to-fact link records the mapping version (FR-C-02). Mapping documents are built in and registered by migration; tenants do not author mappings in Phase 3. Normalisation calls `FactCommandService` as the source actor, with idempotency key `(event dedup key, fact ordinal)`, so a retry never duplicates facts.

Initial canonical types (SYSTEM_ARCHITECTURE §6.2, restricted to what the scenario and rules need): `person.employment.started|changed|terminated`, `identity.account.created|state_changed|entitlement_changed|deleted`. `grc.*` and `ticket.*` types are not built in Phase 3 beyond what a rule needs; GRC objects for the scenario are created through the existing memory API.

### C.5 Entity resolution design (WP3)

- **No merge operation exists.** Resolution links a source record to an entity; it never combines two entities.
- **Candidate generation** (deterministic, indexed): by exact source identifier, by exact account identifier within a source, by normalised email or login, by name plus organisational unit plus employment dates (weak).
- **Classification:** `EXACT` (a unique match on a source-issued identifier), `STRONG` (several corroborating attributes, one candidate), `AMBIGUOUS` (two or more candidates at the top score), `WEAK`, `NONE`. The rule table and scores are data in the mapping, versioned, and the classification is a pure function.
- **Effect.** EXACT creates the `resolves_to` link as an OBSERVED fact (source-issued key). STRONG is recorded as a proposal and, by default, does not create a confirmed link. AMBIGUOUS, WEAK and NONE create a review item. A human decision (analyst or tenant admin) confirms or rejects a proposal; confirmation is recorded as an ASSERTED link with the decider as actor, so basis precedence already prevents it from posing as an observation.
- **Rules downstream.** A rule that depends on an identity that is not confirmed produces an "identity unresolved" unknown on the finding, or no conclusion. A low-confidence match never feeds a high-confidence conclusion.
- **Provenance.** Each proposal and decision is an insert-only row naming the rule, score, attributes compared and actor. Reproducible: the same inputs and mapping version give the same classification.
- **Measurement.** Because there is no real data, precision and recall are measured only against a synthetic labelled set, and reported as synthetic.

### C.6 Rule engine design (WP4)

- **Form.** A rule is an immutable JSON document: `ruleKey` (stable, for example `R-ACCESS-001`), `version`, `description`, `scope` (trigger canonical types or predicates, subject entity type), `inputs` (named bindings), `conditions` (a conjunction of clauses), `freshness` (maximum age per input predicate), `severity` (static value or lookup keyed on an attribute such as asset criticality), `output` (finding type, summary template without free text from payloads), `evidenceRequirements`, `effectiveFrom`, `effectiveTo`.
- **Closed vocabulary (not a language).** Clause kinds: fact comparison (`eq`, `neq`, `in`, `exists`, `absent`), relationship traversal (named predicates only, direction, at most three hops, bounded fan-out), time comparison against an explicit evaluation time (`elapsedSince`, `olderThan`), and a call to a **named rule function** registered in code, versioned and tested, for logic the vocabulary cannot express. No loops, variables beyond bindings, user expressions or code. ADR-015's option of Rego or Cedar is **not** taken in Phase 3.
- **Versioning and activation.** Versions are immutable rows. Activation and deactivation are insert-only rows with effective dates and the acting user. Editing means a new version. Changing configuration is audited (FR-A-03).
- **Evaluation.** A pure function: `evaluate(ruleVersion, trigger, memorySnapshot, evaluationTime)` returns `MATCH`, `NO_MATCH` or `INDETERMINATE`, with the bindings, the cited fact ids and relationship path, the unknowns and a trace of each clause. It does no I/O, like the existing `PolicyEvaluator`. A thin service reads the snapshot and persists the result.
- **Snapshot discipline.** Every evaluation reads memory at an explicit pair (valid time, known time) taken from the trigger, never from "now" inside the evaluator. Both times are stored with the evaluation, which is what makes it reproducible.
- **Raw payloads.** Evaluation receives normalised facts only (SEC-24, P3-AC-08).
- **Initial rules (roadmap asks for `R-ACCESS-001` plus at least four).** `R-ACCESS-001` terminated person with an enabled account; privileged account with no owner; control owner left (needs a control-owner predicate, added by migration); vendor contract ended while an asset from that vendor is still in use; identity-resolution review required. Each ships with a documented purpose, inputs and tests.

### C.7 Consequence analysis (WP5)

- **Trigger.** A new or superseded fact whose predicate is in some active rule's scope, an ingested event type, a delayed (time-based) evaluation, or a stale flag.
- **Method.** Deterministic bounded traversal over the existing relationship facts, as of the evaluation's (valid, known) times: for `R-ACCESS-001`, person to accounts (`holds`), account to assets (`grants_access_to`), assets to controls (`protects`), controls to risks (`mitigates`) and to obligations (`implements` then `satisfies`). Fan-out and depth are capped; the cap is recorded when reached.
- **Wording discipline.** Paths are reported as **linkage**: "this control protects an asset this account can reach", never as causation. The finding states what it observed and what it did not.
- **Explanation.** Every conclusion records: the triggering event or fact, the source facts with their ids, each relationship path, the rule key and version, and the unknowns.
- **Unknowns.** Missing links (no control found for an asset), stale inputs (older than the freshness policy), unconfirmed identities, and degraded connector health each produce an explicit unknown statement.
- **Reassessment.** When the existing staleness handler flags a finding's conclusion fact, a reassessment event re-evaluates the rule at the new snapshot, and records a new finding version (still no Phase 4 workflow).
- **Time-based rules.** A grace period ("still enabled N hours after termination") is a delayed outbox event at `occurred_at + grace`, evaluated with an explicit clock. No new scheduler infrastructure.

### C.8 Finding model (WP6)

A finding is **an assessed condition with evidence**, not an investigation and not proof that anything outside CONTINUUM happened.

- **Identity and deduplication.** A stable `finding_key`: hash of tenant, rule key, finding type and the normalised ids of the subject entities. One finding per condition episode. A second termination event, a duplicate delivery or a re-evaluation attaches a link to the existing open finding and creates nothing new (P3-AC-05, FR-C-07). If the condition clears and later recurs, a **new** finding is created with a link to its predecessor. This is a design choice to confirm in review, see R8.
- **Immutable history.** `finding` is the stable identity; every change is an insert-only `finding_version` (severity, confidence, assessment status, evaluation id, recorded time). Current state is the latest version.
- **Assessment status (deliberately not "resolved" or "verified").** `OPEN_ASSESSED`, `STALE_PENDING_REASSESSMENT`, `CONDITION_NOT_CURRENTLY_OBSERVED`. The last means only that a later evaluation did not observe the condition. It is never a verification result and never closes anything. Verification and closure are Phase 4.
- **Content.** Tenant; type; severity (rule-derived, deterministic); confidence (a documented deterministic function of the fact confidence classes, the entity-match class and freshness, not a probability); triggering event; affected entities; rule key and version; supporting facts; evidence references; relationship paths; unknowns and freshness statements; created and updated times; provenance (actor, command, correlation id).
- **Conclusion registration.** Each finding writes a DERIVED conclusion fact and its dependencies, so the existing stale-flag machinery applies. The conclusion is expressed in the memory model as a derived fact on the affected subject (a new predicate, added by migration), with dependency rows to the input facts.
- **API.** Read: list and get findings, versions, evidence, paths and the evaluation trace; trace from finding to event to facts to rule. Write: none for end users in Phase 3 except rule management and entity-match decisions.
- **Webhooks.** See Q5.

### C.9 Replay, dry-run and reproducibility (WP7)

- **What is replayed.** Rule **evaluation**, not ingestion. Memory is immutable and bitemporal, so re-evaluating at the stored (valid, known) times reproduces the original inputs exactly. Re-running ingestion would write facts, so it is not done in replay.
- **Run record.** An insert-only run (kind `REPLAY` or `DRY_RUN`, scope, rule versions, evaluation-time policy, requester) and per-trigger results written to sandbox tables. Sandbox results **never** create or alter findings or facts.
- **Reproducibility contract.** Each evaluation stores a result hash over its business content (rule key and version, trigger, cited fact ids, path, severity, unknowns, in a canonical sorted form); generated identifiers and timestamps of storage are excluded. Replay compares the new hash to the stored one and reports `IDENTICAL` or a structured difference, with the reason when it can be derived (different rule version, changed inputs, changed mapping).
- **Dry-run of a new rule version (P3-AC-04).** Evaluate the candidate version against historical triggers in the chosen window, using point-in-time reads, and produce a report of would-be findings and differences from live findings. Zero live findings are created. Raw events are retained so replays can name them.
- **Mapping change dry-run.** A new mapping version can be applied in a sandbox to stored raw events to show which facts would differ, without writing them.
- **Guards.** Duplicate events are ignored by key; every replay is an audited command with its own run id.

### C.10 Connector contract and synthetic source (WP8)

- **Contract v1** (SYSTEM_ARCHITECTURE §6.1): `events` (push into the receiver, or pull with a cursor), `readback`, `health`, `mapping`; `writeback` exists in the contract as **unimplemented and disabled** (D-5). Frozen at v1 only at the Phase 3 exit gate, as the roadmap says.
- **Synthetic HRIS and IdP** are reference implementations living in the test source tree and a small runtime scenario player, deterministic and scriptable from a seed. They emit canonical events through the real HTTP ingestion path, answer read-back queries and report health. They are labelled synthetic everywhere and are not presented as integrations.
- **Read-back and freshness (FR-C-08, P3-AC-06).** A scheduled read-back (the delayed-outbox mechanism) asks the synthetic IdP for an account's state, records the snapshot as Evidence and a new OBSERVED fact. Findings carry a freshness statement when an input is older than the rule's freshness policy.
- **Health (FR-C-09, P3-AC-07).** Each probe is an insert-only row. A degraded or stale source turns into an unknown on any finding that depends on it within one polling interval.
- **Signature scenario.** The synthetic HRIS terminates E; the IdP account stays enabled; the finding appears with evidence and reasoning; no external action is taken.

### C.11 Tenant and security boundaries

- Every new tenant table has forced RLS and the `platform.current_tenant_id()` policy, as in Phase 2. The application role gets `SELECT` and `INSERT` only. Immutability triggers reject changes from every other role.
- New policy actions: `integration.event.ingest`, `integration.source.manage`, `integration.rawevent.read`, `integration.event.read`, `memory.match.read|decide`, `rule.read|author|activate`, `finding.read`, `replay.run`, `webhook.manage`. New role `integration_admin`. A mechanism for existing tenants is needed (R10).
- Cross-tenant tests for every new endpoint; the endpoint discovery in the existing isolation test covers new operations automatically and fails the build if one lacks a case.
- Raw payload handling: see Q2 and R3.
- Audit: one audit record per command, identifiers and counts only, no payloads, no personal data.
- Outbound calls (webhooks) go only to allowlisted HTTPS destinations (SEC-25).

---

## D. Database and migration plan

All migrations are new, forward-only files. No applied migration is edited. Every tenant table: `tenant_id` first, composite keys, forced RLS, `SELECT, INSERT` for `continuum_app`, immutability trigger, and an entry in the existing no-mutation and privilege tests. Numbers are indicative.

| Migration | Contents |
|---|---|
| V011 | Schemas `integration` and `intelligence`; role and policy additions (`integration_admin`; new policy template rules; the mechanism for existing tenants); privileges |
| V012 | `integration.source_system` (+ insert-only `source_system_state`), `integration.canonical_event_type`, `integration.mapping_version` (global catalogue, like `predicate_def`) |
| V013 | `integration.raw_event` (envelope without payload, payload ciphertext and key id, payload hash, `UNIQUE (tenant_id, source_system_id, dedup_key)`), `integration.event_processing` (insert-only log), `integration.event_rejection` (metadata only), `integration.event_fact_link` (event to fact, mapping version, ordinal) |
| V014 | Memory: new predicates (control owner, conclusion predicate for findings), `memory.entity_match` and `memory.entity_match_decision` (insert-only), outbox event for newly recorded facts is code, not schema |
| V015 | `intelligence.rule_version`, `intelligence.rule_activation` (insert-only) |
| V016 | `intelligence.evaluation`, `intelligence.evaluation_input` |
| V017 | `intelligence.finding`, `finding_version`, `finding_evidence`, `finding_path`, `finding_unknown`, `finding_trigger`; `UNIQUE (tenant_id, finding_key)` for open episodes |
| V018 | `intelligence.run`, `run_result` (replay and dry-run sandbox) |
| V019 | `integration.connector_health` (insert-only probes); `intelligence.webhook_subscription`, `webhook_delivery` (only if Q5 approves) |

**Indexes (to be confirmed by EXPLAIN in WP9, as in Phase 2):** raw events by `(tenant, source_system, received_at)` and by `(tenant, event_id)`; processing log by `(tenant, event_id, seq)`; event-fact links by event and by fact; evaluations by `(tenant, rule_key, version, trigger)`; findings by `(tenant, finding_key)` and by affected entity; entity matches by source record.

**Idempotency constraints:** raw-event dedup key unique per tenant and source; fact idempotency key (existing) per source relationship; evaluation unique per `(tenant, rule_version, trigger, known_at, mode)` outside sandbox runs; finding key unique among open episodes.

**Append-only and audit:** all new tables are insert-only; the processing log, finding versions, rule activations, matches and health probes are state histories by design. Raw payload ciphertext is the one large column and is never selected by evaluation code. Retention and erasure of raw payloads must be designed: erasure of personal data inside raw payloads is an open concern (R14).

**RLS tests:** the existing pattern (`TenantIsolationIT` and API isolation) is extended to every new table and endpoint, run as a non-owner, non-superuser role.

---

## E. Work-package plan

Each package ends with: explanation of changes, affected files, migrations, relevant tests, architecture tests, Spotless and SpotBugs, recorded actual results, a coherent commit, unresolved risks, and a stop for review if the next package depends on an unresolved decision. Packages run one at a time.

| WP | Scope | Depends on | Main packages | DB | Tests | Evidence | Key risks |
|---|---|---|---|---|---|---|---|
| WP0 | This document | none | docs only | none | rerun of the full build | build log | none |
| WP1 | Envelope types, strict validation and compatibility, canonical type catalogue, mapping document format, source registry (no ingestion yet) | Q3 | `integration.domain`, `integration.app` | V011, V012 | unit tests of validation matrices, contract examples, ArchUnit | validation test report | envelope extension naming; schema-version rules |
| WP2 | Receive endpoint, raw store, processing log, dedup, failure classes, retries and dead letters, normalisation to facts, `memory.fact.recorded` event, simple exact-key resolver port | WP1, Q1, Q2 | `integration.*`, small change in `memory.app` | V013 | idempotency, duplicate and conflicting dedup keys, crash recovery, tenant mismatch, unauthorised source, malformed payloads, outbox atomicity, audit | integration test report | hot-path change in write service (R17); encryption (R3); ordering (R2) |
| WP3 | Entity resolution: candidates, classification, proposals, decisions, review items, API | WP2 | `memory.resolution` | V014 | determinism, ambiguity, no auto-merge, provenance, tenant isolation, labelled synthetic set | resolution test report | false merges (R6) |
| WP4 | Rule document model, validator, versioning, activation, pure evaluator, named functions, initial rules defined | WP1, Q3 | `intelligence.domain`, `intelligence.app` | V015, V016 | evaluator unit tests (exhaustive clause matrix), determinism, validator rejects anything outside the vocabulary, no-raw-payload static check | rule test report | scope creep (R5) |
| WP5 | Trigger handling, snapshot reads, consequence traversal, unknowns, reassessment on stale flag, delayed evaluation | WP2, WP3, WP4 | `intelligence.app` | none or small | path tests, caps, cycles, stale propagation end to end, grace-period timing with a controllable clock | consequence test report | bounded traversal correctness; time semantics (R1, R18) |
| WP6 | Findings: identity and dedup, versions, evidence, paths, unknowns, conclusion registration, read API, OpenAPI update, minimal webhooks if approved | WP5, Q5 | `intelligence.*`, `api` | V017, V019 | dedup (duplicates, repeated terminations, recurrence), history, freshness statement, contract tests, tenant isolation | finding test report, updated OpenAPI snapshot | dedup semantics (R8); SSRF if webhooks (R11) |
| WP7 | Replay and dry-run runs, result hashing, comparison, sandbox isolation, audited commands | WP6 | `intelligence.app` | V018 | identical replay, changed-rule difference report, zero live findings, duplicate events, 90-day dry-run | replay test report | determinism leaks (R9); volume of Q4 |
| WP8 | Connector contract v1 (interfaces), synthetic HRIS and IdP, scenario player, read-back, health, signature scenario end to end | WP2 for early test scaffolding, WP6 for full scenario | `integration.connector`, test sources | V019 (health) | the 12-step demonstration as one E2E test, freshness and health tests | demonstration transcript from a real run | synthetic realism (R13) |
| WP9 | Security and failure tests, concurrency, ingestion benchmark and amplification measurement, outbox lag, benchmark report, SpotBugs and dependency scan | all | tests, benchmark profile | none | see section F | benchmark report with hardware | benchmark isolation, runtime |
| WP10 | Reports, ADR updates, spec, roadmap status, changelog, acceptance matrix with evidence | all | docs | none | link audit, full `mvn -B clean verify` | acceptance report | documentation drift (R15) |

A synthetic event generator for tests is needed from WP2 onward, so a minimal scenario player is built in WP2's test support and grows into WP8, rather than the other way round. This does not change the stated order of delivery.

---

## F. Performance plan

NFR-06 per tenant: 10,000 persons, 50,000 identity accounts, **100,000 events a day** (an ingestion rate), five years of history. The product owner has ruled that the event figure is an ingestion rate and that facts per event must be **measured**, not assumed. This plan therefore measures ingestion in Phase 3 and leaves the five-year history test to pilot readiness.

**What 100,000 events a day means as load.** An average of 1.16 events a second per tenant. The plan tests that rate, a multiple of it, and the maximum sustainable rate, since averages hide bursts.

| Measurement | Method |
|---|---|
| Events per second and per day | Synthetic connectors post through the real HTTP path. Runs: (1) calibration, one tenant, as fast as the system accepts; (2) steady state at the average rate for 10 tenants for a stated duration; (3) bursts at stated multiples; (4) mixed with concurrent point-in-time reads. Reported as measured events per second and the equivalent events per day (rate times 86,400), with the headroom over 1.16 per second. |
| Facts per event (amplification) | From the event-to-fact link table: facts created per event, per canonical type and overall, including duplicates and no-op events (events that produce zero facts). Mix of event types is stated and is a **synthetic assumption**; the ratio is reported with that caveat. |
| Database growth | `pg_total_relation_size` per table before and after, per event and per fact, including raw events, outbox, audit and supersession rows. |
| Latency | Receipt to normalised, and receipt to finding for terminating events inside background load, as p50, p95, p99, max. P3-AC-02 requires the finding latency p95 under 5 minutes. |
| Outbox lag | Sampled age of the oldest pending outbox row per stage, and queue depth, every second during runs. |
| Failures and retries | Counts of rejected, retried, dead events and the retry rate, with failure injection (database restart or handler failure) in a separate run. |
| Tenant distribution | Tenants with unequal volumes (a skewed distribution), reported per tenant, to show no tenant starves another. |
| Query latency | Point-in-time read latency measured **during** ingestion, with the Phase 2 harness. |
| Environment | Hardware, Docker memory, PostgreSQL version and settings, pool sizes, worker count, batch size, and poll interval, all recorded in the report. |

**Distinction from the five-year benchmark.** The Phase 3 runs cover days of volume, enough to measure the rates and the ratio. They do **not** satisfy the five-year history criterion. The measured facts-per-event ratio will then size the pilot-readiness dataset (events a day times 365 times five times the ratio, per tenant), with concurrent reads and documented hardware, carried into post-build milestone 1. No Phase 3 document will claim otherwise.

**Method safeguards learned in Phase 2.** Benchmarks run from a frozen copy of the project so a concurrent build cannot invalidate them, and write partial results as they go.

**Open measurement limit.** The outbox worker is single-instance and polls every second. Whether this sustains the target is unknown until measured. If it does not, the options (parallel workers with partition leasing) need an ADR; a broker is not allowed without one.

---

## G. Risk register

| ID | Category | Risk | Mitigation |
|---|---|---|---|
| R1 | Data integrity | Late or out-of-order events interact with supersession, so a rule could see different state depending on arrival order | Facts use occurrence time as valid time; evaluations read at explicit (valid, known) times; tests with permuted arrival orders |
| R2 | Performance | Single-instance outbox worker may cap throughput or add stage latency; per-partition ordering holds only for one worker | Measure in WP9; ADR for partition leasing before any broker |
| R3 | Security | Raw payload encryption needs key management, which the product does not yet have | Q2; encryption interface behind a small abstraction; key from configuration reference, never logged |
| R4 | Security | P3-AC-08 can be enforced by package boundaries and tests, not by the database, because one application role serves all modules | ArchUnit rule, SQL text scan, a runtime test; documented as a limit |
| R5 | Scope | The rule vocabulary grows into a programming language | Closed vocabulary; new capabilities require a named rule function in code with tests; ADR-015 |
| R6 | Data integrity | Wrong identity matches produce wrong findings | No merge operation; proposals; confirmation by a human; unconfirmed identity yields an unknown, not a conclusion |
| R7 | Performance and cost | Facts per event may be higher than expected, inflating storage and the five-year dataset | Measure; the pilot-readiness sizing uses the measured ratio |
| R8 | Domain | Definition of an "equivalent" finding, and whether recurrence reopens or creates a new finding | Key design in C.8; recurrence creates a new linked finding; reviewed at the WP6 checkpoint |
| R9 | Correctness | Replay differs because of hidden nondeterminism (ordering, clock, randomness, map iteration) | Pure evaluator, sorted inputs, explicit times, result hash over business content, tests that shuffle input order |
| R10 | Security and operations | New permissions cannot reach existing tenants because policy publishing is deferred | Smallest change: an audited, insert-only function that applies the template additions as a new policy version for existing tenants, written as a migration step; confirm in WP1 review |
| R11 | Security | Outbound webhooks introduce server-side request forgery and secret handling risks | HTTPS only, destination allowlist (SEC-25), HMAC signature, no redirects, short timeouts, delivery log; or defer (Q5) |
| R12 | Delivery | The build already takes about 6.5 minutes; more integration and benchmark tests lengthen it | Keep unit tests dominant; run benchmarks only under the benchmark profile; shared containers |
| R13 | Validity | Synthetic data can make results look better than reality | Everything labelled synthetic; no precision or recall claims about real organisations |
| R14 | Privacy | Raw payloads contain personal data, and erasure currently does not reach them | Include raw-payload erasure in the design, or record it as a documented limit; decide in WP2 |
| R15 | Governance | Documentation drift, and ADR-009 and ADR-015 being implemented before formal acceptance | Q3; ADR implementation records; link audit; WP10 |
| R16 | Compatibility | New events and tables could disturb the accepted Phase 2 contract | Additive changes only; OpenAPI snapshot diff reviewed; all 279 existing tests stay |
| R17 | Performance | Publishing an outbox event for every recorded fact roughly doubles outbox writes on the hot path | Measure the cost; publish only the compact event needed; consider batching per command |
| R18 | Correctness | Time-based rules (grace periods) depend on clock behaviour | Delayed outbox events with explicit clock; tests with a controllable clock |
| R19 | Validity | P3-AC-09 needs a human rule author, which an engineer cannot perform on their own behalf | Q4 below; prepare the documentation and the session script; status stays NOT VERIFIED until it is run |

---

## H. Questions for the product owner

Only items that the accepted specifications do not settle.

- **Q1. How do connectors authenticate to the receiving endpoint?** SEC-23 says signature verification or mutual TLS. Phase 2 authenticates every caller with a bearer JWT. **Proposal:** in Phase 3, synthetic connectors authenticate as SYSTEM actors with OAuth2 client-credentials JWTs from the same identity provider (same issuer, audience and tenant-claim rules, per-source rate limits). HMAC-signed requests or mutual TLS are added when a real connector needs them. This deviates from the literal wording of SEC-23 and needs your confirmation.
- **Q2. How are raw payloads protected, given SEC-24 and the deferral of encryption at rest?** **Proposal:** application-level authenticated encryption (AES-GCM) of the payload column, with a key reference supplied through configuration, restricted read access for `integration_admin` and `auditor_readonly`, and a key-management service deferred to deployment. Alternatively, accept storage without application-level encryption in Phase 3 and record it as a known limit.
- **Q3. Do you formally accept ADR-009 (envelope) and ADR-015 (rule language) now?** They govern WP1 to WP7. The Phase 2 Stage 1 review recommended "Accept" for both. This is part of D-7, which stays open for the other ADRs.
- **Q4. Two criteria need a ruling or a person.** (a) P3-AC-04 says "90 days of synthetic history" without an event rate. **Proposal:** run it at a documented rate that fits this hardware, and state the rate, rather than at 100,000 a day for 90 days (9 million events per tenant). (b) P3-AC-09 needs a non-engineer to author a rule in under an hour; I can prepare the documentation and a session script but cannot play the participant. Confirm who runs it and that the status is NOT VERIFIED until then.
- **Q5. Include minimal outbound finding webhooks in Phase 3?** The roadmap scope and ADR-016 name them; the directive's work packages do not. **Proposal:** include a minimal, HMAC-signed, allowlisted, outbox-driven delivery in WP6, or defer it explicitly to Phase 4 with a note in the roadmap.

If you approve the proposals, WP1 can start with no further input.

---

## I. Product-owner decisions (recorded at execution authorisation)

These answer Q1 to Q5 and supersede the proposals above where they differ.

- **Q3.** ADR-009 and ADR-015 are **approved**. D-7 stays open for every other ADR; the set is not marked approved.
- **Q1.** Connector API calls use OAuth2 client-credentials JWTs. Enforced: signature, issuer, audience, expiry, connector-specific scopes, tenant binding, credential rotation, TLS. A bearer JWT alone does **not** satisfy SEC-23 for inbound webhooks: those use HMAC signature verification (or mutual TLS) with replay protection and rate limiting, and unauthenticated events are rejected before persistence.
- **Q2.** Application-level AES-256-GCM for raw payloads. Keys from a secrets manager or KMS and never hardcoded; key reference and version stored, never the key; unique nonces; authenticated additional data binding tenant, source and event identifiers; rotation and access controls documented; rule evaluation never reads raw payloads. A new `integration_admin` role is added and the `auditor_readonly` access is preserved.
- **Q4.** P3-AC-04 uses 90 days at the defined profile of 100,000 events a day per tenant (9 million events per tenant). If the machine cannot complete it, the exact tested volume and the limitation are reported and the criterion is not silently weakened. P3-AC-09 stays NOT VERIFIED until a real non-engineer completes the session; documentation and a session procedure are prepared.
- **Q5.** Minimal outbound finding webhooks are included: HMAC signing, configured destination allowlists, SSRF protection, restricted outbound networking, timestamp and replay protection, retry with backoff, delivery status, idempotency, audit records, secrets-manager-backed credentials.
- **Also required:** `fact.recorded` published transactionally alongside `fact.superseded`; an audited, versioned policy rollout for existing tenants; `integration` and `intelligence` as bounded packages enforced by ArchUnit; every Phase 2 guarantee preserved.

---

## J. Outcome of the execution (added after delivery)

WP1 to WP10 were executed in four stages and committed as checkpoints. Where the build departed from this plan:

- `integration.event.normalised` is not published; `memory.fact.recorded` drives evaluation (one fewer outbox hop).
- The finding conclusion is carried by a `FINDING` entity (migration V016), not by a conclusion attribute on the root entity.
- A per-transaction authorisation memo, parsed-rule caching and an early exit for facts no rule listens to were added after the first throughput measurement showed the cost was per-event overhead.
- The worker's one-batch-per-interval ceiling was lifted, but the measurement showed it was not the dominant limit.
- Risk R13 (synthetic data can flatter results) and R19 (P3-AC-09 needs a human) materialised as stated: P3-AC-09 is **NOT VERIFIED** and P3-AC-04 is **PARTIAL**.

The evidence is in [PHASE3_ACCEPTANCE_REPORT.md](PHASE3_ACCEPTANCE_REPORT.md) and [PHASE3_TEST_REPORT.md](PHASE3_TEST_REPORT.md).
