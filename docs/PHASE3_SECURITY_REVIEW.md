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
