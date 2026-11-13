# CONTINUUM — Connector Contract v1 (frozen, by product-owner decision)

| Field | Value |
|---|---|
| Document | CONNECTOR_CONTRACT_V1.md |
| Contract version | `1` (`Connector.CONTRACT_VERSION`) |
| Freeze status | **FROZEN at v1 by product-owner decision (CC-1, 2026-11-13), as written, with the limitations in section 11 recorded.** Recorded in [PHASE3_DECISION_REGISTER.md](PHASE3_DECISION_REGISTER.md). The git tag `connector-contract-v1` is on the Phase 3 release commit (the fast-forward merge of `phase3-completion` into `main`, also tagged `phase3-complete`) |
| Specification | ADR-009 (CloudEvents-compatible envelope, approved), ADR-018 (connector and webhook authentication, accepted), SYSTEM_ARCHITECTURE section 6 |
| Source of truth | `integration/connector/Connector.java`, `integration/domain/EnvelopeParser.java`, `integration/domain/EventCatalog.java`, `integration/security/WebhookAuthenticator.java`, `integration/api/EventIngestController.java`. Every statement below was read from those files |

What "frozen" would mean: within contract version 1 a connector written today keeps working. Additive, backward-compatible changes (a new optional
envelope attribute, a new optional payload field, a new minor schema version, a new event type) do not change the version. A removed or renamed
attribute, a changed meaning, a new required field, a new major schema version or a new authentication rule is a contract version 2.

## 1. What a connector is

A connector is a read-only reader of one external system. It is not given any method that can change that system (decision D-5), and the
Java contract has no write method. It does four things, declared as capabilities:

| Capability | Meaning |
|---|---|
| `EVENTS` | Produce canonical event envelopes: pulled with a cursor (`poll(cursor, max)` returning envelopes and the next cursor), or pushed to the ingestion endpoints |
| `READBACK` | `readBack(entityType, externalRef)`: the current state of one source record and when it was observed. A read-back is **an observation, not an evidence artefact and not independent verification** (it is recorded as an observed fact with its observation time; no evidence artefact is created) |
| `HEALTH` | `probe()`: `HEALTHY`, `DEGRADED` or `DOWN`, the last success and the lag in seconds. Feeds freshness statements and the `SOURCE_DEGRADED` unknown on open findings within one polling cycle (P3-AC-07) |
| `MAPPING` | Declarative and versioned, held by the integration module, not by the connector |

The two synthetic connectors in the repository (`SyntheticHris`, `SyntheticIdp`) are reference implementations driven by a script. **No real system
is integrated.**

## 2. The canonical envelope

CloudEvents 1.0, structured-mode JSON. Content types `application/json` and `application/cloudevents+json`. At most 262,144 bytes
(`continuum.integration.max-payload-bytes`). The envelope is closed: an attribute not listed here is refused with `UNKNOWN_ATTRIBUTE`.

| Attribute | Required | Rule |
|---|---|---|
| `specversion` | yes | exactly `1.0` (`UNSUPPORTED_SPECVERSION`) |
| `id` | yes | text, 1 to 256 characters |
| `source` | yes | text, 1 to 256 characters |
| `type` | yes | one of the canonical types in section 3 (`UNKNOWN_EVENT_TYPE`) |
| `time` | yes | RFC 3339 instant; not in the future beyond tolerance (`TIMESTAMP_INVALID`, `EVENT_TIME_IN_FUTURE`) |
| `sourcesystem` | yes | the registered source key, `^[a-z0-9][a-z0-9._-]{0,62}$` (`SOURCE_KEY_INVALID`) |
| `connectorversion` | yes | text, 1 to 256 characters |
| `data` | yes | a JSON object that matches the closed schema of the type (`DATA_REQUIRED`, `PAYLOAD_FIELD_*`) |
| `dedupkey` | no | text; defaults to `id` |
| `schemaversion` | no | `major.minor`, default `1.0`; any minor of a supported major is accepted; an unsupported major is `UNSUPPORTED_SCHEMA_VERSION` |
| `correlationid` | no | text, carried into the audit record |
| `subjectrefs` | no | a short array of references |
| `datacontenttype` | no | must start with `application/json` (`CONTENT_TYPE_UNSUPPORTED`) |
| `tenantid` | no | an **assertion only**. It is never used to choose a tenant; if present and different from the authenticated tenant the event is refused with `TENANT_MISMATCH` |

## 3. Event types (schema major 1)

All payload schemas are closed: a field not listed is refused with `PAYLOAD_FIELD_UNKNOWN`; a required field that is missing is
`PAYLOAD_FIELD_REQUIRED`; text values are 1 to 256 characters.

| Type | Required fields | Optional fields |
|---|---|---|
| `person.employment.started` | `personRef`, `effectiveAt` | `displayName`, `email`, `employmentType` |
| `person.employment.changed` | `personRef`, `effectiveAt` | `employmentType` |
| `person.employment.terminated` | `personRef`, `effectiveAt` | `reason` |
| `identity.account.created` | `accountRef`, `accountIdentifier`, `effectiveAt`, `enabled` | `privileged`, `employeeId`, `email`, `displayName` |
| `identity.account.state_changed` | `accountRef`, `enabled`, `effectiveAt` | |
| `identity.account.entitlement_changed` | `accountRef`, `assetRef`, `granted`, `effectiveAt` | |
| `identity.account.deleted` | `accountRef`, `effectiveAt` | |

Known limitation inside the contract: an entitlement revocation (`granted = false`) is accepted and recorded as a **permanent mapping failure**, because the
Phase 2 memory model cannot end a relationship's validity. It is not silently applied.

## 4. Authentication and tenant binding

| Ingress | Endpoint | Authentication | Tenant |
|---|---|---|---|
| API | `POST /api/v1/integration/events` | OAuth2 bearer JWT (signature, issuer, audience, expiry). Scopes: `continuum.events.ingest` **and** `continuum.source:<sourceKey>` for the source named in the envelope. The token's subject must be the registered actor of that source | From the token (issuer and tenant claim), never from the body |
| Signed webhook | `POST /api/v1/integration/webhooks/{tenantSlug}/{sourceKey}` | HMAC-SHA256 over `"<unix seconds>." + body` with a secret per source, headers `X-Continuum-Timestamp` (unix seconds) and `X-Continuum-Signature: v1=<hex>`. The timestamp must be within 5 minutes (`continuum.integration.timestamp-tolerance`), which bounds replay | From the route, resolved to a registered source; the body cannot override it |

* Secret versions: every configured version of `inbound-<sourceId>` is accepted, so a sender can rotate without downtime.
* A bad signature, a stale or future timestamp, an unknown tenant, an unknown source and a suspended source are all the same **401**, with comparable work done for an unknown target, so the response does not reveal which sources exist.
* Rate limit: 600 requests per minute per tenant and source (`continuum.integration.webhook-rate-per-minute`), **per application instance** (SR-21); over the limit is **429**.
* An unauthenticated or unauthorised payload is refused **before persistence**; only a refusal code and metadata are recorded, never the payload.
* A source must be registered (a key bound to a registered system actor) and active; otherwise `SOURCE_UNKNOWN` or `SOURCE_SUSPENDED`.

## 5. Deduplication and idempotency

* Identity of an event is `(tenant, source, dedupkey)`. Delivering the same event again returns **200** with `duplicate: true` and creates nothing.
* The same dedup key with different content is refused with **409** `EVENT_KEY_REUSED` (the envelope hash differs).
* An accepted event is durable **before** the acknowledgement (**202**, `status: RECEIVED`) and is processed exactly once by the outbox worker: the worker records `(consumer, event)` as processed in the same transaction as the handling.
* Eight concurrent deliveries of the same event produce one event.

## 6. Error handling and retry semantics

| Outcome | Status | Connector action |
|---|---|---|
| Accepted | 202 | Done. Advance the cursor |
| Duplicate | 200 | Done. Advance the cursor |
| Refused, permanent (any `4xx` code in sections 2 to 5, for example `UNKNOWN_ATTRIBUTE`, `PAYLOAD_FIELD_INVALID`, `EVENT_KEY_REUSED`, `TENANT_MISMATCH`, `SOURCE_SUSPENDED`) | 400, 403, 409 | Do not retry the same bytes. Fix or drop the event |
| Not authenticated | 401 | Check credentials, clock and secret version; retry with a fresh timestamp |
| Rate limited | 429 | Retry later with the **same** dedup key |
| Server or network failure | 5xx or timeout | Retry with the **same** dedup key (safe: idempotent) |

Inside CONTINUUM, processing is separate from acceptance. A transient failure (for example a database error) is retried with exponential backoff
(`continuum.outbox.retry-backoff-base` 2 s, `max-attempts` 5), a permanent mapping failure is recorded with a failure class and no retry, and an event that exhausts its
attempts becomes a **dead letter**. The status endpoint reports `RECEIVED`, `NORMALISED`, `RETRYING`, `FAILED_PERMANENT` or `DEAD` with the processing history.

## 7. Security constraints on connectors

1. **Read-only.** No write method exists in the contract.
2. **Tenant binding** comes from authentication, never from the payload.
3. **Raw payloads are encrypted at rest** (AES-256-GCM, a unique nonce, additional data binding tenant, source and event, key reference and version stored) and are readable only by `integration_admin` and `auditor_readonly` through an audited endpoint. Since migration V020 the ciphertext is in a table that **the application database role cannot read**; only the integration module's separate payload role can. Rule evaluation has no path to a raw payload (P3-AC-08).
4. **Connector credentials** are references resolved by a `SecretProvider`; no plaintext secret is stored in the database or in source control. The shipped provider reads configuration or the environment; **a KMS or secrets-manager provider is a deployment prerequisite, not integrated** (SR-28).
5. **No outbound calls by connectors** exist in this repository. Outbound finding webhooks are a separate, signed, allowlisted mechanism (ADR-018), not part of this contract.
6. **No personal content in logs, audit records or refusals**: refusals record a code and metadata only.

## 8. Versioning and compatibility

* The envelope has `specversion` (CloudEvents 1.0) and a per-event `schemaversion`. A consumer accepts any minor version of a supported major version and refuses an unknown major.
* `Connector.CONTRACT_VERSION` is `1`. A `connectorversion` is recorded with every event, so a change of mapping can be traced to the connector build that produced the event.
* Mappings are declarative and versioned; the mapping version used is recorded with each processing step.

## 9. Contract test evidence

The classes below are in the committed test suite and were part of the final `mvn -B clean verify` recorded in [PHASE3_TEST_REPORT.md](PHASE3_TEST_REPORT.md) (426 tests, 2026-11-13 19:29). Their assertions are what this document states.

| Class | What it establishes |
|---|---|
| `ConnectorIT` | The contract has no write method; a polled scenario is idempotent; read-back catches a change no event announced; a degraded or down source becomes an unknown within one cycle and clears on recovery |
| `EventIngestionIT` | Encryption at rest; provenance; duplicate and conflicting keys; tenant from the token only; scopes and the registered-actor rule; forged, expired and missing tokens store nothing; suspended sources; refusal codes recorded without payload; identity matches; late events; entitlement revocation as a permanent failure; retry, recovery and dead letters; raw access by role with every attempt audited |
| `WebhookIngestionIT` | HMAC acceptance; every failure is an indistinguishable 401 with nothing stored; replay inside the window is a duplicate and outside is refused; rotation without downtime; rate limiting |
| `ConcurrentIngestionIT` | Eighty distinct events from eight threads are accepted and normalised once; any arrival order gives the same history |
| `PipelineSecurityIT` | Audit chain valid across the pipeline; no key, secret, token or payload in logs; no readable name in the outbox, audit, processing log or refusals |
| `RawPayloadIsolationIT` | The database refuses the application role any read of a payload; the payload role reads one tenant at a time and has no other privilege; the worker and provisioner roles cannot read payloads; the startup verifier refuses a drifted privilege model |
| `OpenApiContractIT` | The published OpenAPI document matches the code |

## 10. What this contract does not cover

Real connectors; a causation identifier (the envelope carries `correlationid` only; decision CC-2, recommended to defer, and addable later without a new version); the write-back path (decision D-5); mutual TLS for inbound webhooks (SR-15; SEC-23 permits HMAC); a shared rate limiter across instances (SR-21);
a secrets-manager or KMS provider (SR-28); per-tenant payload keys and crypto-shredding (SR-16, SR-17). See [PHASE3_SECURITY_REVIEW.md](PHASE3_SECURITY_REVIEW.md) section 6.

## 11. Freeze record

The product owner decided on 2026-11-13 (CC-1): "Freeze v1 as written, with the stated limitations recorded." and (CC-2): "Defer causationid." This document was not changed to make the decision true: sections 1 to 10 are what was proposed, read from the source files.

| Item | Entry |
|---|---|
| Contract version frozen | `1` (`Connector.CONTRACT_VERSION`; envelope attributes section 2, event types and closed schemas section 3, authentication section 4, idempotency section 5, retry semantics section 6) |
| CC-1 decision | **Freeze v1 as written, with the stated limitations recorded.** Product owner, 2026-11-13, message in the Phase 3 closure conversation (quoted in [PHASE3_ACCEPTANCE_RECORD.md](PHASE3_ACCEPTANCE_RECORD.md) section 4) |
| CC-2 decision | **Defer `causationid`.** Product owner, 2026-11-13. Not in v1. It may be added later as an optional attribute without changing the version (see the compatibility rule below); until then an envelope carrying it is refused as `UNKNOWN_ATTRIBUTE` |
| Limitations recorded with the freeze | (1) Entitlement revocation (`granted = false`) is recorded as a permanent mapping failure, not applied (section 3). (2) Mutual TLS for inbound webhooks is not implemented; HMAC with replay protection is accepted in its place (SEC-23, SR-15). (3) Closed envelope and payload schemas: an unknown attribute or field is refused. (4) No causation identifier (CC-2 deferred). (5) Webhook rate limit is per application instance (SR-21). (6) No secrets-manager or KMS provider (SR-28); no per-tenant payload keys or crypto-shredding (SR-16, SR-17). (7) No real connectors (the two synthetic ones are reference implementations). (8) Read-only: no write-back (D-5) |
| Source files frozen against | `integration/connector/Connector.java`, `integration/domain/EnvelopeParser.java`, `integration/domain/EventCatalog.java`, `integration/security/WebhookAuthenticator.java`, `integration/api/EventIngestController.java`. Unchanged since the tested commit `352c54b` (`git diff 352c54b <head> -- src` is empty) |
| Frozen at commit | The merge commit of `phase3-completion` into `main` (the Phase 3 release commit, also tagged `phase3-complete`). Tag `connector-contract-v1` is placed there. Between the decision and the tag, no change to the five files or to sections 2 to 6 of this document is made |
| Compatibility rule from the freeze | Section "What frozen would mean" at the top of this document: additive changes keep version 1; removal, rename, re-meaning, a new required field, a new major schema version or a new authentication rule is version 2 |
| Phase 3 acceptance | Accepted by the product owner on 2026-11-14 with a documented waiver of P3-AC-09 ([PHASE3_ACCEPTANCE_RECORD.md](PHASE3_ACCEPTANCE_RECORD.md)) |
