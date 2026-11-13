# CONTINUUM — Phase 3 Decision Register

| Field | Value |
|---|---|
| Document | PHASE3_DECISION_REGISTER.md |
| Purpose | One place that shows, for every decision Phase 3 depends on: what the product owner has already approved, what is still open, the evidence, a recommendation, and the approval status |
| Rule | **No approval is recorded here that the product owner has not given.** Every "recommended decision" is a recommendation. "Approval status" changes only when the product owner says so, and the source is then cited |
| Sources | [MASTER_PRODUCT_SPEC.md](MASTER_PRODUCT_SPEC.md) (decision tables D-1 to D-7 and P3-1 to P3-9), [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md), [PHASE2_STAGE1_REVIEW.md](PHASE2_STAGE1_REVIEW.md) section 3 (D-7 matrix), [PHASE3_ACCEPTANCE_REPORT.md](PHASE3_ACCEPTANCE_REPORT.md) |

## 1. Decisions the product owner has approved (no further action)

| ID | Decision | Approved position | Evidence it was implemented |
|---|---|---|---|
| D-1 | Beachhead segment | Mid-sized regulated organisations | Specification |
| D-2 | Language and runtime (ADR-010) | Java 21, Spring Boot, PostgreSQL, REST with OpenAPI, modular monolith, transactional outbox | The code base and `mvn -B clean verify` |
| D-3 | Authorisation (ADR-011) | Policy as data behind a central Java boundary | Phase 2 and Phase 3 tests; policy rollout (P3-8) |
| D-4 | GRC register | No replacement system of record | Scope |
| D-5 | Write-back | Read-only integrations; no autonomous remediation | The connector contract has no write method (`ConnectorIT`) |
| D-6 | Pilot UI | Minimal operator console in Phase 4 | Not built in Phase 3, by design |
| P3-1 | ADR-009, the CloudEvents-compatible envelope | Approved | `EnvelopeParser`, `EventCatalog`, `EventIngestionIT`, [CONNECTOR_CONTRACT_V1.md](CONNECTOR_CONTRACT_V1.md) |
| P3-2 | ADR-015, the declarative rule language | Approved | `RuleParser`, `RuleEvaluator`, five rules, [RULE_AUTHORING_GUIDE.md](RULE_AUTHORING_GUIDE.md) |
| P3-3 | Connector authentication | OAuth2 client-credentials JWT with scopes for API ingestion; HMAC with replay protection for inbound webhooks | `EventIngestionIT`, `WebhookIngestionIT`; ADR-018 |
| P3-4 | Raw payload encryption | AES-256-GCM, keys from a secret provider, rule evaluation never reads raw payloads | `PayloadCipherTest`, `EventIngestionIT`, **`RawPayloadIsolationIT` (database-level boundary since V020)**; ADR-017 |
| P3-5 | Dry-run volume | P3-AC-04 means 90 days at 100,000 events a day (9,000,000 events for one tenant); never silently weakened | [PHASE3_TEST_REPORT.md](PHASE3_TEST_REPORT.md) section 6.11 |
| P3-6 | Rule authoring usability | P3-AC-09 stays NOT VERIFIED until a real non-engineer completes it. **Waived by the product owner on 2026-11-14 (WAIVED — PRODUCT OWNER DECISION)** | [PHASE3_USABILITY_SESSION.md](PHASE3_USABILITY_SESSION.md) |
| P3-7 | Outbound finding webhooks | HMAC signing, destination allowlists, SSRF protection, replay protection, retry, idempotency, audit | `WebhookDeliveryIT`; ADR-018 |
| P3-8 | Platform | `fact.recorded` beside `fact.superseded`; an audited, versioned policy rollout for existing tenants | `PolicyRolloutIT`, `PolicyRolloutAuditIT` (the rollout is in the hash-chained audit log since V021, section 4) |
| P3-9 | NFR-06 | 100,000 events a day is an ingestion rate; the five-year history is a pilot-readiness item | Test report sections 6.9 to 6.10 |
| ADR-017 | Raw payload encryption and the secret provider | Accepted (product-owner decision at Phase 3 authorisation) | As P3-4 |
| ADR-018 | Connector authentication and outbound webhook security | Accepted (product-owner decision at Phase 3 authorisation) | As P3-3 and P3-7 |

## 2. Decisions that were open (D-7, ADR-019, CC-1, CC-2 decided by the product owner on 2026-11-13; SR-19 closure and Phase 3 acceptance still open)

| ID | Decision | Existing approved position | Remaining question | Evidence | Recommended decision | Approval status |
|---|---|---|---|---|---|---|
| **D-7** | Acceptance of the remaining ADRs as a set: 001 to 009, 012, 014 to 016 (ADR-010 excluded) | The Phase 2 directive approved the technology direction and specific revisions, which cover 001, 002, 003, 004, 005, 006, 011, 012, 014 and 016 **as implemented**. ADR-009 and ADR-015 were approved separately at Phase 3 authorisation. It did **not** approve D-7 as a set | Whether the product owner accepts the whole set, or names exceptions. ADR-007 and ADR-008 are still not implemented (Phase 5) | Per-ADR matrix in section 3 | Accept the set, with 002, 006 and 014 as the revised or clarified versions already implemented, and 007 and 008 accepted as direction only (implemented in Phase 5) | **ACCEPTED by the product owner, 2026-11-13:** "Accept the ADR set. ADR-007 and ADR-008 are accepted as direction only, with implementation deferred to Phase 5." |
| ADR-019 | Findings, replay and the assessment vocabulary | Implemented in Phase 3 | Acceptance of the assessment vocabulary and the replay and dry-run semantics | `SignatureScenarioIT`, `ReplayIT`, `RuleEvaluatorTest`; P3-AC-01, 03, 05, 06 | Accept | **ACCEPTED by the product owner, 2026-11-13:** "ADR-019: Accept." |
| CC-1 | Freeze connector contract v1 | Implemented and described in [CONNECTOR_CONTRACT_V1.md](CONNECTOR_CONTRACT_V1.md); read-only (D-5) | Whether v1 is frozen as written, in particular: HMAC acceptable in place of mutual TLS (SEC-23 allows either), closed envelope and payload schemas, and the permanent-failure treatment of entitlement revocation | `ConnectorIT`, `EventIngestionIT`, `WebhookIngestionIT`, `ConcurrentIngestionIT`, `OpenApiContractIT` | Freeze v1; record entitlement revocation and mutual TLS as known limits | **APPROVED by the product owner, 2026-11-13:** "Freeze v1 as written, with the stated limitations recorded." Freeze record: [CONNECTOR_CONTRACT_V1.md](CONNECTOR_CONTRACT_V1.md) section 11 (tag on the merge commit pending the merge) |
| CC-2 | A causation identifier in the envelope | The envelope has `correlationid` but no causation attribute; ADR-009 lists none. Causation inside CONTINUUM is represented by links (event to facts, finding to trigger), and findings state linkage, not causation | Whether connectors should be able to say "this event was caused by event X" before the contract is frozen | [PHASE3_AUDIT_MATRIX.md](PHASE3_AUDIT_MATRIX.md) item 5b | Add an optional `causationid` attribute: additive, compatible with contract v1, stored in the sealed envelope and a queryable column. Or defer until a real connector needs it | **DECIDED by the product owner, 2026-11-13: "Defer causationid."** Not added; the contract stays without it and may gain it later as an additive optional attribute |
| SR-19 | Policy rollout "audited" (P3-8) | Was: recorded in an insert-only table, not in the hash chain | Closed in the completion pass (V021): the rollout is also a record in the hash-chained audit log by the system actor | `PolicyRolloutAuditIT`; [PHASE3_SECURITY_REVIEW.md](PHASE3_SECURITY_REVIEW.md) 7.2 | Accept as closed. Residual: the audit record is written when the worker handles the event | **CLOSED by engineering; product-owner acceptance of the closure pending** |
| P3-ACC | Phase 3 acceptance | Roadmap exit gate: "all P3-AC pass; connector contract frozen at v1; approval" | Acceptance itself | [PHASE3_ACCEPTANCE_REPORT.md](PHASE3_ACCEPTANCE_REPORT.md) | P3-AC-04 closed (R12-C); CC-1, CC-2, ADR-019 and D-7 decided 2026-11-13. P3-AC-09 waived by the product owner. **Closed and approved by the product owner's decision of 2026-11-14** | **ACCEPTED WITH DOCUMENTED PRODUCT-OWNER WAIVER OF P3-AC-09** |

## 3. D-7 per-ADR matrix

"As built" is what the implementation records say. "Approved" means approved by the product owner, with the source.

| ADR | Decision | As built | Evidence | Recommended | Approved |
|---|---|---|---|---|---|
| 001 | Modular monolith, event-driven internals | Yes (`platform`, `memory`, `integration`, `intelligence`; ArchUnit rules) | `ArchitectureTest` | Accept | Direction approved by the Phase 2 directive (as implemented); Accepted with the D-7 set (2026-11-13) |
| 002 | Relational bitemporal fact store, revised to insert-only supersession | Yes | Phase 2 and 3 memory tests | Accept (revised) | Revision approved in Phase 2; Accepted with the D-7 set (2026-11-13) |
| 003 | No graph database | Yes (joins and bounded recursion). The 9M dry-run made hub reads expensive; the answer is an index and a predicate filter (V019), not a graph store | `PredicateReadEquivalenceIT` | Accept | As above |
| 004 | No vector store | Not needed yet | | Accept | As above |
| 005 | Transactional outbox | Yes; tenant-affine parallel worker added | `OutboxIT`, `OutboxParallelIT` | Accept | As above |
| 006 | Hash-chained audit, external anchoring | Chain yes; **anchoring not implemented** (SEC-31) | `AuditIT` | Accept (clarified) | As above |
| 007 | Model-provider abstraction | Not implemented (Phase 5) | | Accept as direction | **Accepted as direction only** (D-7, 2026-11-13); implementation deferred to Phase 5 |
| 008 | No agent framework | Not implemented (Phase 5) | | Accept as direction | **Accepted as direction only** (D-7, 2026-11-13); implementation deferred to Phase 5 |
| 009 | CloudEvents-compatible envelope | Yes | `EventIngestionIT` | Accept | **Approved** at Phase 3 authorisation (P3-1) |
| 012 | Pooled tenancy with RLS | Yes; **a payload role was added** (V020) | `TenantIsolationIT`, `DatabaseSecurityIT`, `RawPayloadIsolationIT` | Accept | Accepted with the D-7 set (2026-11-13) |
| 014 | Claims are not observations | Yes; precedence per basis pair | Phase 2 tests | Accept (clarified) | Accepted with the D-7 set (2026-11-13) |
| 015 | Declarative rule language | Yes | `RuleParserTest`, `RuleEvaluatorTest` | Accept | **Approved** at Phase 3 authorisation (P3-2) |
| 016 | REST with OpenAPI plus outbound webhooks | Yes | `OpenApiContractIT`, `WebhookDeliveryIT` | Accept | Accepted with the D-7 set (2026-11-13) |

## 4. Policy rollout: what is audited (SR-19, closed)

A rollout (`platform.roll_out_policy_template`, run by the provisioning role) creates the next policy version, writes one insert-only row to `platform.policy_rollout`
(operator, reason, versions, time) and, since migration V021, publishes an outbox event in the same transaction. `PolicyRolloutAuditHandler` writes that event to the
hash-chained audit log as `platform.policy.rollout.record` by the tenant's system actor (rollout id, versions, rules added, operator, a hash of the reason). The residual is
timing: the audit-chain record exists once the outbox worker has handled the event, and a dead-lettered event would leave it missing (visible in the dead-letter list).

## 5. Items that are not decisions but gate acceptance

| Item | Needs | Owner |
|---|---|---|
| P3-AC-09 | A real non-engineer to complete the session in [PHASE3_USABILITY_SESSION.md](PHASE3_USABILITY_SESSION.md) | Waived by the product owner on 2026-11-14 ([PHASE3_P3_AC_09_DISPOSITION.md](PHASE3_P3_AC_09_DISPOSITION.md)) |
| P3-AC-04 | The result of the 9,000,000-event run in the test report | Engineering (see the test report) |
