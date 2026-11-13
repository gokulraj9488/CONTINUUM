# CONTINUUM — Phase 3 Completion Audit Matrix

| Field | Value |
|---|---|
| Document | PHASE3_AUDIT_MATRIX.md |
| Purpose | The completion-pass audit of the Phase 3 implementation against the roadmap and the accepted ADRs: each item, what was found, and the evidence |
| Verdicts | **Verified** (evidence executed); **Verified, gap closed** (the audit found a gap and this pass closed it, with a test); **Verified, limit stated** (works, with a limitation that is documented); **Open** (not met, with the reason) |
| Method | Each item was traced to the code, then to a test that fails if the behaviour is removed. Where no such test existed one was added (marked **new**) |

| # | Item | Verdict | Evidence and notes |
|---|---|---|---|
| 1 | Canonical CloudEvents-compatible envelope | Verified | `EnvelopeParser` (closed attribute set), `EventCatalog`; `EventIngestionIT`; [CONNECTOR_CONTRACT_V1.md](CONNECTOR_CONTRACT_V1.md) |
| 2 | Tenant identity cannot be supplied or overridden by an untrusted payload | Verified | The tenant comes from the token or the registered route; an envelope `tenantid` is only an assertion and a mismatch is `TENANT_MISMATCH`. `EventIngestionIT` (tenant from the token only), `WebhookIngestionIT` (another tenant's secret fails) |
| 3 | Source identity registration | Verified | A source key is bound to a registered system actor; unknown and suspended sources are refused. `EventIngestionIT` |
| 4 | Event schema versioning | Verified | `schemaversion` major.minor, any minor of a supported major, unknown major refused. `EventIngestionIT` |
| 5 | Correlation identifiers | Verified, **defect found and fixed** | The envelope's `correlationid` was stored with the event but the outbox rows carried only the HTTP request's id, so a trace from the source system stopped at ingestion. Fixed in `EventIngestionService`. **New:** `EventIngestionIT.theEnvelopeCorrelationIdIsCarriedToTheStoredEventAndToTheOutbox` (earlier tests covered only the HTTP header) |
| 5b | Causation identifiers | **Open, decision needed** | The envelope has **no causation attribute** (ADR-009's extension attributes list none). Causation inside CONTINUUM is represented by links, not an identifier: `event_fact_link` (event to facts, with the mapping version) and `finding_trigger` (finding to the triggering event). Adding an optional `causationid` is additive and compatible with contract v1; recorded as CC-2 in [PHASE3_DECISION_REGISTER.md](PHASE3_DECISION_REGISTER.md) for the product owner to decide before the freeze |
| 6 | Deduplication and idempotency | Verified | Same key and content: 200 duplicate; same key, different content: 409 `EVENT_KEY_REUSED`; eight concurrent identical deliveries give one event; the worker records each event as processed in the handler's transaction. `EventIngestionIT`, `ConcurrentIngestionIT`, `OutboxIT` |
| 7 | Raw event persistence and normalisation | Verified, gap closed | Encrypted at rest and normalised with full provenance (`EventIngestionIT`). **Gap closed:** the ciphertext is now unreadable by the application role (V020, `RawPayloadIsolationIT`) |
| 8 | Versioned mappings | Verified, gap closed | The mapping version is recorded on every event-to-fact link (column is NOT NULL) and in the processing log. **New:** an assertion in `EventIngestionIT.acceptedEventIsEncryptedAtRestAndNormalisedWithFullProvenance` |
| 9 | `fact.recorded` and `fact.superseded` publication | Verified, gap closed | **New:** `FactEventsOutboxIT` (both events are in the outbox, keyed by the fact; a failed write leaves neither the fact nor an event) |
| 10 | Transactional outbox behaviour | Verified | Atomic with the business write, per-partition order, retry with backoff, dead letters, tenant-affine parallel worker. `OutboxIT` (16), `OutboxDrainIT`, `OutboxParallelIT`, `FactEventsOutboxIT` |
| 11 | Connector health and read-back | Verified | `ConnectorIT` (6): degraded or down source becomes an unknown within one cycle and clears on recovery; read-back catches a silent change |
| 11b | A read-back is not represented as an evidence artefact or independent verification | Verified, gap closed | A read-back records an observed fact only. **New:** `ConnectorIT` asserts that a read-back cycle creates no row in `memory.evidence`. The contract and the test report say the same |
| 12 | At least five documented and tested deterministic rules | Verified, gap closed | Five built-in rules, each tested (`BuiltInRulesIT`, `SignatureScenarioIT`). **Gap closed:** the four rules other than `R-ACCESS-001` were not documented anywhere; [PHASE3_BUILT_IN_RULES.md](PHASE3_BUILT_IN_RULES.md) is generated from the rule files themselves |
| 13 | Rule version immutability | Verified | A new version is a new row; the application role has no UPDATE or DELETE on `intelligence.rule_version`, `rule_activation`, `evaluation`, `finding` or `finding_version` (`RawPayloadIsolationIT.ruleVersionsAndFindingsCannotBeChangedByTheApplicationRole`, and the startup verifier); `BuiltInRulesIT.rulesAreVersionedAndActivationIsAnAuditedActWithAnEffectiveDate` |
| 14 | Dry-run and replay semantics; neither can mutate live state | Verified | `ReplayIT`; the sliced dry-run asserts zero change in facts, derived conclusions, findings, finding versions and outbox at 200k, 1M and **9M events** (run R12-C, section 6.12 of the test report). Replay reproduces every stored evaluation and finding exactly |
| 15 | Finding evidence, freshness, severity and unknowns | Verified | `SignatureScenarioIT`, `RuleEvaluatorTest` |
| 16 | Finding deduplication | Verified | `SignatureScenarioIT.duplicateEventsAndRepeatedTerminationsNeverCreateASecondFinding`; the integrity check of the 10-tenant run (no duplicate finding) |
| 17 | Outbound finding webhook authentication and signing | Verified | HMAC with an idempotency key and a bounded timestamp; rotated secrets used. `WebhookDeliveryIT` (8) |
| 18 | Delivery retry and idempotency | Verified | Retry with backoff, every attempt recorded, give-up after the maximum. `WebhookDeliveryIT` |
| 19 | Destination restrictions and SSRF protection | Verified, limit stated | Allowlist, HTTPS only, no redirects, loopback and private ranges refused at delivery. **Limit:** no connection pinning, so DNS rebinding between the check and the connection is not closed (SR-20, category 3, deployment prerequisite) |
| 20 | Policy rollout for existing tenants | Verified | Versioned, idempotent, insert-only, one tenant at a time. `PolicyRolloutIT` |
| 21 | Audit events for policy changes | Verified, gap closed | The rollout was recorded only in an insert-only table. **Gap closed:** it is now also a record in the hash-chained audit log (V021, `PolicyRolloutAuditIT`) |
| 22 | Tenant isolation across every relevant endpoint and worker | Verified | `TenantIsolationApiIT` enumerates every mapped endpoint and fails if one lacks a cross-tenant test; `TenantIsolationIT` (16); `OutboxParallelIT` asserts tenant context in handlers; the integrity run found no cross-tenant fact or handling |
| 23 | Rule evaluation cannot read raw payloads | Verified, gap closed | P3-AC-08. The boundary is now a database privilege (V020) as well as package and source rules. Limit: one JVM (security review 7.1) |
| 24 | No AI and no investigation lifecycle features | Verified | None exist in the code base; Phase 4 and 5 have not started |
| 25 | Correctness defect found by the audit | **Fixed** | An incoming read of a many-valued relationship collapsed different subjects into one entry (an asset protected by two controls reported one control). Fixed in `FactResolver`; `PredicateReadEquivalenceIT`. No earlier benchmark is affected (the synthetic data has no controls) |

## What this audit did not do

It did not run a penetration test, fuzz the parsers, test with a real identity provider or real connectors, exercise more than one application instance, or run a 24-hour soak. Those remain pilot-readiness items.
