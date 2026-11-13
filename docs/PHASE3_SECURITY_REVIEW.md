# CONTINUUM — Phase 3 Security Review

| Field | Value |
|---|---|
| Document | PHASE3_SECURITY_REVIEW.md |
| Status | Self-review by the implementer, with executed evidence. **Not** an independent assessment or a penetration test |
| Scope | The Phase 3 code, schema and configuration: event ingestion, raw payload storage, entity resolution, rules, findings, replay, connectors and outbound webhooks |
| Continues | [PHASE2_SECURITY_REVIEW.md](PHASE2_SECURITY_REVIEW.md) (findings SR-01 to SR-13). New findings continue the numbering from SR-14 |
| Related | [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md), [PHASE3_TEST_REPORT.md](PHASE3_TEST_REPORT.md), [PHASE3_DATABASE_DESIGN.md](PHASE3_DATABASE_DESIGN.md) |

Evidence status: **VERIFIED** (an executed test demonstrates it), **BY REVIEW** (inspected, not exercised), **NOT
APPLICABLE** (no code exists). Severity as in the Phase 2 review.

## 1. What was reviewed against the threat model

| Threat | Phase 3 surface | Result |
|---|---|---|
| T1 Cross-tenant exposure | New endpoints, new tables, signed webhook lookup, webhook delivery | Every new table has forced RLS; every new endpoint has a cross-tenant case in the discovered-endpoint test (24 new operations); the one cross-tenant function is narrow. VERIFIED |
| T2 Forged or replayed events | Ingestion by API and by signed webhook | Signature, issuer, audience, expiry, scope, registered actor, HMAC, bounded timestamp, uniform refusal. VERIFIED |
| T3 Tampering with history | Findings, evaluations, runs, rule versions | Insert-only tables with triggers; hashes over evaluations; replay detects a changed result. VERIFIED |
| T5 Sensitive content in storage and logs | Raw payloads, audit, logs, webhooks | Encrypted payloads; identifiers only in audit and outbox; logs scanned for keys, tokens, payloads and names. VERIFIED |
| T6 Over-privilege | New roles and actions | New actions are in the policy template; `integration_admin` added; auditor access preserved; default deny. VERIFIED |
| T7 Rule engine abuse | Rule documents | Closed vocabulary, size limits, named functions only. VERIFIED by parser tests; not fuzzed |
| T8 Outbound abuse (new) | Webhooks | Allowlist, HTTPS, resolved-address checks, no redirects, signed requests. VERIFIED; DNS rebinding is a residual risk |

## 2. Findings

| ID | Severity | Finding | Status |
|---|---|---|---|
| SR-14 | Medium | **Tenant must never come from an event.** A payload or envelope could name another tenant | **Mitigated, VERIFIED.** The tenant comes from the validated token claim or, for a signed webhook, from the signature verified against that source's secret. An envelope that names a tenant is accepted only if it matches, and a mismatch is recorded and refused. Nothing is stored for the tenant named in a payload |
| SR-15 | Medium | **Connector authentication.** A bearer token alone does not satisfy SEC-23 for webhooks, and tokens could be used by the wrong caller | **Mitigated, VERIFIED.** API ingestion requires the ingest scope **and** the scope of the specific source **and** that the caller is the source's registered actor; humans cannot ingest. Webhooks use HMAC-SHA256 over timestamp and body, a five-minute tolerance, per-source rate limiting before verification, a uniform 401, and nothing is persisted until the signature verifies. Limits: mutual TLS is not implemented; client-credentials issuance and JWKS rotation are the identity provider's, and were exercised only against a local stand-in; the `continuum.source:<key>` scope convention is CONTINUUM's own |
| SR-16 | Medium | **Raw payload encryption.** Payloads could be stored in the clear | **Mitigated, VERIFIED.** AES-256-GCM, a fresh random 96-bit nonce per payload, authenticated additional data binding tenant, source and event, key reference and version stored, key never stored or logged, a retired key makes old payloads unreadable by design. Production refuses to start without a 256-bit key. **Limits:** keys come from a configuration-backed provider, not a real secrets manager or KMS; one key reference serves all tenants; rotation is by adding a version, and re-encryption of old events is not implemented |
| SR-17 | Medium | **Raw payloads and erasure.** Raw events are append-only ciphertext that may hold personal data. The Phase 2 erasure function does not reach them | **Documented limitation.** A per-tenant or per-subject key (crypto-shredding), or a retention rule, is needed before any claim of erasure that covers raw events. The universal-erasure disclaimer of Phase 2 applies, with raw events added to the list of things not reached |
| SR-18 | Low | **Identity key hashes.** `identity_key` holds SHA-256 of identifiers. For low-entropy identifiers (short employee numbers) a hash can be guessed, so it is not anonymisation | **Documented limitation.** It protects against casual disclosure, not a determined attacker with database access |
| SR-19 | Low | **Policy rollout audit.** A rollout is recorded in an insert-only table but not in the hash-chained audit log | **Documented limitation.** The operator path is a database function run by the provisioning role, which cannot write the application's hash chain. Follow-up: chain it |
| SR-20 | Medium | **Server-side request forgery in webhooks.** A tenant could point a webhook at an internal address or cloud metadata | **Mitigated, VERIFIED.** Exact-host allowlist, HTTPS only, no credentials in the URL, port limits, every resolved address checked (loopback, any-local, link-local including metadata, private, unique-local, multicast, carrier-grade NAT), redirects never followed, the response body never read, destination validated again before each delivery. **Residual:** DNS rebinding between check and connect is not stopped in code; the deployment must restrict egress. Production refuses to start with the insecure-host list set |
| SR-21 | Low | **Webhook replay and flooding.** A captured signed request could be resent; an attacker could flood the endpoint | **Mitigated, VERIFIED.** A request outside the timestamp window is refused. A replay inside the window carries the same body and dedup key and is recognised as a duplicate with no effect. Rate limiting is an in-memory token bucket per source, so it is per instance |
| SR-22 | Low | **Large bodies.** The endpoint reads the body before the size limit applies | **Documented limitation.** Enforce a request size limit at the gateway or server |
| SR-23 | Medium | **Raw payload isolation from rules (SEC-24, P3-AC-08).** Rule evaluation must have no code path to a raw payload | **Mitigated, VERIFIED, with a stated limit.** The only integration service intelligence may use returns event identity and type; an architecture rule forbids any other dependency; a source scan forbids the raw store, the cipher and integration SQL anywhere in the package; the snapshot interface has no payload method. Because one database role serves all modules, the database cannot enforce this: isolation is by package boundary and tests |
| SR-24 | Medium | **A wrong link from a trusted identifier.** An exact match on an identifier a source supplies (for example `employeeId`) creates the account-to-person link without a human. A misconfigured or compromised source could assert another person's identifier | **Documented limitation.** The link is an observed fact attributed to that source, so it is visible and attributable, but it is not prevented. Only exact, source-issued identifiers link automatically; email and name matches are proposals that need a person |
| SR-25 | Low | **Rule cost.** A rule on a hot predicate runs often; a traversal could be large | **Bounded.** At most 30 conditions and 12 consequence steps, 500 results per traversal with an explicit "truncated" unknown, no loops. There is no per-tenant evaluation rate limit |
| SR-26 | Low | **Dry-run and replay cost.** A large window runs inside one transaction | **Bounded.** The trigger count is capped (100,000) and the caller supplies the window; there is no statement timeout. A larger history needs repeated windows |
| SR-27 | Info | **Single outbox worker.** Per-partition ordering and throughput depend on one instance | Carried from Phase 2. The benchmark measures the throughput effect |
| SR-28 | Low | **Secret provider.** Secrets for webhooks and payloads are read from configuration | **Documented limitation.** The interface is the integration point for a secrets manager or KMS; none was integrated. Values are never logged (VERIFIED) and never stored in the database |
| SR-29 | Info | **No real connectors.** SEC-20 to SEC-22 and SEC-25 (credential storage, scopes, rotation, egress allowlists for connector code) concern real connector credentials | **NOT APPLICABLE.** Only synthetic connectors exist, and they hold no credentials |

**No Critical or High finding is open.** This is a statement about what this review found, within the limits above.

## 3. SEC requirements touched by Phase 3

| Requirement | Status |
|---|---|
| SEC-23 inbound webhooks authenticated, rate-limited, unauthenticated payloads rejected before persistence | Met for HMAC (VERIFIED). Mutual TLS not implemented |
| SEC-24 raw payloads encrypted, accessible only to `integration_admin` and `auditor_readonly`, rules never receive them | Met (VERIFIED), with SR-16 and SR-23 limits. Reads are audited, including denied attempts |
| SEC-25 egress allowlists | Met for outbound webhooks at application level; network-level enforcement is a deployment matter |
| SEC-30 to SEC-32 (erasure) | Unchanged from Phase 2, with SR-17 added |
| SEC-72 data subject erasure | See SR-17 |

## 4. What the evidence does not cover

- No real identity provider, no real HRIS, no real secrets manager or KMS.
- No independent penetration test, no fuzzing of the envelope parser or the rule parser.
- No load test of the signed-webhook endpoint against abusive traffic.
- Authentication was exercised with locally signed tokens and a local stand-in provider.
- TLS, network exposure and egress controls are deployment matters not present here.

## 5. Recommended before a pilot

1. Integrate a secrets manager or KMS behind the secret provider; use per-tenant payload keys.
2. Design raw-payload retention and crypto-shredding so erasure can honestly cover raw events.
3. Enforce request size limits and egress restrictions at the platform edge.
4. Move policy rollout into the hash-chained audit log.
5. Add a confirmation step for source-issued identifier links on privileged accounts.
6. Fuzz both parsers.

## 6. Closure sprint: disposition of the known limitations

None of the following was changed by the closure sprint, and none is claimed to be solved. **Update: SR-23 and SR-19 were closed in the completion pass; see section 7, which classifies every limitation.** Each row states whether it blocks
acceptance of Phase 3 on synthetic data and whether it blocks a pilot with real data.

| Limitation (finding) | Severity | Operational or exploit impact | Blocks synthetic acceptance | Blocks pilot | Required remediation |
|---|---|---|---|---|---|
| Raw payloads sit outside Phase 2 erasure (SR-17) | Medium | A data-subject erasure request cannot reach ciphertext in `integration.raw_event`; personal data stays recoverable by anyone holding the key | No (synthetic data only) | **Yes** | Crypto-shredding with a per-tenant (or per-subject) key, or a retention and deletion function for raw events, with tests |
| One payload key reference for all tenants (SR-16) | Medium | A leak of one key exposes every tenant's raw payloads; tenant-level key revocation is impossible | No | **Yes** | A key reference per tenant, rotation procedure exercised, key access audited |
| No real secrets manager or KMS (SR-28) | Medium | Keys and webhook secrets come from configuration or environment, so their protection is only as strong as the deployment's handling of them | No | **Yes** | A `SecretProvider` implementation backed by a KMS or secrets manager, with access policy and audit |
| No mutual TLS for inbound webhooks (SR-15) | Low | HMAC with a timestamp window and replay protection authenticates the sender; there is no transport-level client identity | No | Decision for the product owner (SEC-23 allows HMAC or mTLS) | mTLS at the gateway if a connector vendor cannot sign requests |
| DNS rebinding between the destination check and the connection (SR-20) | Medium | A destination host on the allowlist that an attacker controls could resolve to an internal address between the check and the connect | No | **Yes** if tenants can influence the allowlist; otherwise low | Connect to the validated address (pinned resolution) or enforce egress at the network layer; the code check is not a substitute |
| Webhook rate limiting is per instance (SR-21) | Low | With several instances the effective limit is the limit times the instance count | No | Only with several instances | A shared limiter (database or gateway) |
| Policy rollouts are not in the hash-chained audit log (SR-19) | Low | A rollout is recorded in an insert-only table that the application role cannot write; tampering by a database owner would not break the audit chain | No | Auditor decision | Write the rollout through the audit chain, or extend the chain verification to cover the table |
| Rule evaluation is isolated from raw payloads by package boundary and tests, not by the database (SR-23) | Medium | A future code change that breaks the boundary would be caught by ArchUnit and the source scan, not by PostgreSQL | No | Decision for the product owner | A separate database role for integration and intelligence, with grants that exclude `raw_event` |

Changes in this sprint that affect the review:

- **Parallel outbox worker.** Events of one tenant run one after another on one thread in claim order; different tenants run in parallel. The claim already allows at most one pending event per partition key in a batch, and tenants share no transaction. Verified by `OutboxParallelIT` (order and tenant context) and the post-run integrity checks in the benchmark (test report, section 6). This does **not** make the worker multi-instance safe: SR-27 stands for several application instances.
- **Sliced dry-run.** A window too large for one transaction is cut into separate audited commands (SR-26). The bounded API is unchanged (100,000 triggers); the sliced method is a service method used by the benchmark and is not exposed as an endpoint. It writes only sandbox evaluations and run records, and the run result still refuses a run that changed a live finding. The benchmark checks that facts, derived conclusions, findings, finding versions and outbox rows are unchanged.
- **Connection pools.** The application pool is 20 and the worker pool 8, with two idle connections kept; they are sized for the six parallel worker threads and the HTTP load, and are not a security change.

## 7. Completion pass: classification, what was closed, and review of the security-relevant areas

Each limitation is placed in exactly one category, and the reason is given. The categories are: **(1)** a Phase 3 acceptance blocker; **(2)** a security
requirement that must be closed before Phase 3 acceptance; **(3)** a production or pilot-readiness blocker deferred to Post-build Milestone 1 (Pilot Readiness and
Hardening). A limitation is in category 3 only when no Phase 3 acceptance criterion, accepted decision (P3-1 to P3-9) or security requirement that Phase 3 claims to
meet depends on it, and when closing it needs something Phase 3 does not have (a KMS, a gateway, a second instance, real data). Where that is not true it is in category 2.

| # | Limitation | Category | Status | Reason |
|---|---|---|---|---|
| SR-23 | Rule evaluation isolated from raw payloads by package boundary, not by the database | **2** | **CLOSED in the database** (V020), with a stated residual | P3-4 says "rule evaluation never reads raw payloads" and P3-AC-08 says payloads are inaccessible to evaluation code paths. A convention is not an access control |
| SR-19 | Policy rollouts not in the hash-chained audit log | **2** | **CLOSED** (V021) | P3-8 says "an audited, versioned policy rollout". An insert-only table is a record, but it is outside the tamper-evident chain |
| SR-20 | DNS rebinding between the destination check and the connection | 3 | OPEN, deployment prerequisite | The destination must already be on an operator-maintained allowlist (empty by default; plain-HTTP and loopback hosts are refused in production), so exploiting it needs an allowlisted host whose DNS the attacker controls. Closing it needs connection pinning or egress control (a proxy or network policy) that this deployment does not have. P3-7 and SEC-25 are met by the allowlist and the per-delivery resolution check, **but SSRF protection is not complete** and is not claimed to be |
| SR-17 | Raw payloads sit outside Phase 2 erasure | 3 | OPEN | All Phase 3 data is synthetic; no Phase 3 criterion covers raw-payload erasure; P3-9 and SEC-72 make real-data erasure a pilot-readiness item. Closing it needs per-tenant or per-subject keys and a KMS |
| SR-16 | One payload key reference for every tenant | 3 | OPEN | As SR-17: needs per-tenant keys from a KMS. Key versions and rotation are implemented and tested |
| SR-28 | No real secrets manager or KMS | 3 | OPEN, deployment prerequisite | The `SecretProvider` interface, secret references, versions and rotation exist and are tested with a test double; the shipped provider reads configuration or the environment. A KMS-backed provider needs a real service. **Nothing here claims a KMS is integrated** |
| SR-15 | No mutual TLS for inbound webhooks | 3 | OPEN, product-owner decision | SEC-23 requires signature verification **or** mTLS; HMAC with a timestamp window, replay bound and rate limit is implemented. mTLS is a gateway concern |
| SR-21 | Webhook rate limiting is per instance | 3 | OPEN | One application instance; needs a shared limiter only with several |
| SEC-31 | No external anchoring of the audit chain head | 3 | OPEN (Phase 2 accepted limit) | Needs customer-controlled storage |

### 7.1 SR-23 closed: how, and what remains

**Change (migration V020, `RawPayloadStore`, `DatabaseSecurityVerifier`).** The encrypted payload moved from `integration.raw_event` to `integration.raw_payload`.
The application role (`continuum_app`), which every outbox handler and rule evaluation runs as, may INSERT a payload (ingestion, same transaction as the event) and has no
SELECT privilege on it; PostgreSQL answers any read with `permission denied`. A new role, `continuum_payload`, can SELECT it one tenant at a time under the same tenant setting and
row-level security, and has no other privilege on any table. It connects through its own pool, and `RawPayloadStore` is its only user, used by one repository. The payload
columns no longer exist on the event table. Existing events were moved by the migration.

**Proof (adversarial tests, raw SQL on real connections, `RawPayloadIsolationIT`).** The application role is refused SELECT, COUNT, UPDATE and DELETE on `raw_payload`; code running in an
application transaction (the connection rule evaluation uses) is refused; the payload role sees only its tenant's rows, cannot read `memory.fact`, the outbox, the audit log, the
event table or findings, and cannot write; the worker and provisioner roles are refused; the startup verifier refuses an application role that has been granted read access and a payload
role that has gained any other privilege. Architecture rules and a source scan forbid any class outside `integration` from using `RawPayloadStore` or naming the payload pool.

**Residual limitation, stated.** This is one JVM and one deployment. The database now refuses the application connection, but a hostile or careless change inside the
`integration` module could still read payloads through the payload pool, and a change to the configuration could hand the payload credentials to other code. ArchUnit and the source
scan catch the code case at build time; they are not a runtime control. A stronger separation (the payload reader as a separate process) is a Pilot Readiness decision.

### 7.2 SR-19 closed: how, and what remains

**Change (migration V021, `PolicyRolloutAuditHandler`).** `platform.roll_out_policy_template` now publishes `platform.policy.rolled_out` to the outbox in the same transaction as the new policy
version; a handler records it as an audited command (`platform.policy.rollout.record`) by the tenant's system actor: rollout id, from and to versions, rules added, the operator and a hash of the
reason (never the free text). A template rule gives the system actor the permission; a tenant created before it obtains it in the same new version the rollout creates.
**Proof:** `PolicyRolloutAuditIT` (one record in the chain, by the system actor, the chain verifies, no duplicate on redelivery or on an idempotent repeat, and the pre-V021 tenant path).
**Residual:** the audit record is written when the worker handles the event, not at the instant of the rollout (the insert-only table remains the immediate record), and a dead-lettered event would leave the
chain without it; the dead-letter view shows it.

### 7.3 Review of the security-relevant areas

| Area | Finding | Evidence |
|---|---|---|
| Inbound webhook signature and replay | HMAC-SHA256 over `"<unix seconds>." + body`, constant-time comparison over every configured secret version, a 5-minute timestamp window that bounds replay, comparable work for unknown targets, every failure the same 401, rate limit 429. **No defect found** | `WebhookIngestionIT` (8) |
| Tenant binding and authentication | The tenant comes from the token (API) or the registered route (webhook), never from the body; `tenantid` in the envelope is an assertion refused with `TENANT_MISMATCH` if different. **No defect found** | `EventIngestionIT`, `TenantIsolationApiIT` |
| Connector scopes | Ingest scope **and** the source scope are both required; the token subject must be the registered actor of the source. **No defect found** | `EventIngestionIT` |
| Destination allowlist and SSRF | Allowlist, HTTPS only, redirects not followed, loopback, private and link-local ranges refused at delivery by resolution. **Gap:** no connection pinning (SR-20) | `WebhookDeliveryIT` (8) |
| Secret storage | No secret in source or in the database; references resolved by a `SecretProvider`; the production profile refuses start with insecure settings; the roles script uses placeholders. **Gap:** no KMS (SR-28) | `NoHardcodedSecretsTest`, `ProductionGuardsTest`, `ProductionJarIT` |
| Encryption and key references | AES-256-GCM, a unique 96-bit nonce, additional data binds tenant, source and event, key reference and version stored. **Gap:** one key reference for all tenants (SR-16) | `PayloadCipherTest`, `EventIngestionIT` |
| Audit integrity | Per-tenant hash chain, verifier detects edit, delete and reorder; now includes the policy rollout. **Gap:** no external anchor (SEC-31); truncation after the last record is not detectable and not claimed | `AuditIT` (18), `PolicyRolloutAuditIT` |
| Policy versioning and rollout | Versioned, insert-only, never touches an earlier version, idempotent, one tenant at a time; **now audited in the chain** | `PolicyRolloutIT`, `PolicyRolloutAuditIT` |
| Erasure boundaries | Fact content is tombstoned with structure retained and the erasure audited. **Gap:** raw payload ciphertext is outside erasure (SR-17) | `ErasureIT` |
| Privilege model at startup | Application role: not superuser, no BYPASSRLS, owns nothing, RLS forced on every tenant table **including the integration and intelligence schemas (extended in this pass)**, no UPDATE, DELETE or TRUNCATE anywhere in those schemas, no read of payloads | `DatabaseSecurityIT`, `RawPayloadIsolationIT` |
