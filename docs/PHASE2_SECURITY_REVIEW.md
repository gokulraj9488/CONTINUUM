# CONTINUUM — Phase 2 Security Review

| Field | Value |
|---|---|
| Document | PHASE2_SECURITY_REVIEW.md |
| Status | Self-review by the implementer, with executed evidence. **Not** an independent assessment or a penetration test. |
| Scope | The Phase 2 code, schema and configuration in this repository |
| Related | [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md), [PHASE2_DATABASE_DESIGN.md](PHASE2_DATABASE_DESIGN.md), [PHASE2_TEST_REPORT.md](PHASE2_TEST_REPORT.md) |

Severity: **Critical** (exploitable cross-tenant disclosure or integrity loss, no mitigation), **High** (serious weakness
with a plausible exploit path), **Medium** (weakness with a documented mitigation or a precondition), **Low**,
**Info**. Evidence status: **VERIFIED** (an executed test demonstrates it), **BY REVIEW** (inspected, not exercised),
**NOT VERIFIED**.

---

## 1. Method and its limits

1. Design review against [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md) and the approved decisions.
2. Adversarial automated tests (raw SQL as the application role, cross-tenant HTTP calls, tamper simulation as a superuser).
3. Static analysis: SpotBugs at maximum effort, threshold Medium, and `-Xlint:all` compilation.
4. Dependency advisory check against the public OSV database.
5. Manual review of every SQL statement, the authentication path and the logging path.

What this is not: an external penetration test, a code audit by a second person, a review of the deployment
environment (none exists yet), or an assessment of real identity-provider behaviour (none is integrated).

## 2. Controls and their verification

| Requirement | Control | Evidence | Status |
|---|---|---|---|
| SEC-10, SEC-12 Tenant isolation | Pooled tenancy; RLS enabled **and forced** on every tenant table; tenant set per transaction with `is_local`; fail closed (unset) and loud (malformed); repositories refuse to run without a tenant | `TenantIsolationIT` (16 tests): every tenant table invisible without context; tenant A never sees tenant B in any table; cross-tenant insert rejected by `WITH CHECK`; no leakage across 30 pooled-connection reuses; concurrent tenants never see each other; nested tenant transactions refused | VERIFIED |
| SEC-13 Isolation tests | Endpoint coverage computed from Spring MVC, not hand-listed | `TenantIsolationApiIT`: 14 of 14 mapped endpoints have a cross-tenant case; the suite fails if an endpoint lacks one; every case has a positive control | VERIFIED |
| SEC-10 Tests do not mask isolation | Tests connect as `continuum_app`: non-owner, non-superuser, no BYPASSRLS | `MigrationAndPrivilegeIT`, `DatabaseSecurityIT` | VERIFIED |
| Startup role check | The application refuses to start with a superuser, the owner, or a role that can mutate append-only tables; readiness reports DOWN | `DatabaseSecurityIT` (verifier detects superuser, owner, worker role; application refuses to start as owner and as superuser) | VERIFIED |
| SEC-01 Authentication | Signed JWT; tenant from validated issuer plus tenant claim; subject must be a registered actor; identical generic 401 for every failure | `ApiIT`: missing, malformed, expired, forged-signature, no-tenant-claim, unknown tenant, unknown subject, wrong issuer | VERIFIED (against locally signed tokens only) |
| SEC-01 Audience | `audiences` is required in the production profile | Configuration review. No test exercises the production decoder because no identity provider exists | BY REVIEW |
| Tenant never from the request | Tenant and actor come only from the token | `ApiIT.theTenantComesOnlyFromTheTokenNeverFromTheRequest` | VERIFIED |
| SEC-05 Actors | Humans and named system processes; system actors never impersonate humans | `FactWriteIT`, policy rules | VERIFIED |
| D-3 Authorisation | One central boundary; policy-as-data; deterministic; default deny; DENY overrides | `PolicyEvaluatorTest` (11); `FactWriteIT`; denials audited | VERIFIED |
| ADR-014 Observed facts | Only a SYSTEM actor with a grant for the named source may write OBSERVED; a human assertion never becomes observed | `FactWriteIT` (human denied for observed, derived, inferred; grant for another source denied; system cannot assert); `ApiIT` | VERIFIED |
| SEC-30 Append-only | No UPDATE, DELETE or TRUNCATE privilege for the application role on any table; triggers reject mutation from other roles | `ImmutabilityIT` (9); `NoMutationSqlTest`; verifier | VERIFIED |
| SEC-30, 32, 33, 35 Audit chain | Per-tenant hash chain, deterministic canonical details, no personal content, one record per command | `AuditIT` (18) | VERIFIED, **with stated limits** (section 4) |
| SEC-72 Erasure | Narrow definer function; column-level privileges; guard triggers; authorised role only; audited; clears live content | `ErasureIT` (13) | VERIFIED, **with stated limits** (section 4) |
| SEC-70 Minimisation | Predicate catalogue; audit details carry no content; outbox payload carries identifiers only | `AuditIT.auditRecordsNeverContainPersonalContent`; `OutboxIT` | VERIFIED |
| SQL injection | Every statement parameter-bound; dynamic SQL limited to constants chosen by a boolean | Review of all repositories; `FactWriteIT.aMaliciousPredicateIsTreatedAsDataNotSql`, `sqlMetacharactersInStoredTextRoundTripUnchanged`, `TenantIsolationIT` (malformed context containing SQL) | VERIFIED |
| Input validation | Bean validation plus domain validation; values never echoed in errors | `ApiIT`, `ValueCodecTest`, `FactWriteIT` | VERIFIED |
| Safe logging | No tokens, no personal values in logs; correlation ids validated | `ApiIT.tokensAndPersonalValuesNeverAppearInApplicationLogs` (captures real log output); `ApiIT` correlation-id tests | VERIFIED |
| Secret handling | No credential in code or configuration; production profile has no defaults; `.env` ignored; test credentials generated per run; connection `toString` masks the password | `NoHardcodedSecretsTest`, `ContinuumPropertiesTest` | VERIFIED |
| Error handling | RFC 9457 problems; no stack traces, SQL or internal messages | `ApiIT.errorResponsesCarryTheCorrelationIdAndNeverLeakInternals`; contract tests | VERIFIED |
| Provisioning | Operator-only function; cannot take over an existing mapping; no leftover context | `ProvisioningIT` | VERIFIED |
| Outbox privilege | Worker role sees outbox rows across tenants and nothing else | `OutboxIT.theWorkerRoleCanSeeAndAdvanceOutboxRowsButNothingElse` | VERIFIED |
| Evidence honesty | Metadata only; hash never "verified"; storage status fixed | Schema constraints; `ApiIT.evidenceMetadataRoundTripsAndNeverClaimsVerification` | VERIFIED |
| Dependency vulnerabilities | OSV check of runtime and test dependency coordinates | Section 5 | see section 5 |

## 3. Findings register

| ID | Severity | Finding | Status |
|---|---|---|---|
| SR-01 | Medium | **Tenant isolation rests on the application setting the tenant context correctly.** The application role can set `app.tenant_id` to any value, so RLS protects against missing or wrong code paths, not against a fully compromised application process (remote code execution, or SQL injection that executes `set_config`). | **Accepted, documented** (ADR-012). Mitigations in place: parameter-bound SQL only, explicit tenant predicate on every statement, startup role self-check. A dedicated-database tier for high-assurance tenants is post-build milestone 1. |
| SR-02 | Medium | **Erasure does not remove everything.** Erasure clears personal content in the live tables only. It does **not** automatically cover backups, WAL archives, replicas, application logs, external systems, platform actor records (`display_name`, `subject`) or dead tuples before vacuum. Vacuuming after an erasure and managing backup retention are operational requirements that the product does not perform. CONTINUUM does not claim universal or regulatory-complete erasure. `ErasureIT` found the cleared text still physically present in dead tuples (5 copies) immediately after erasure and absent after `VACUUM FULL`. | **Documented limitation.** Operational requirements: vacuum after erasure; a backup-retention and replica-handling procedure (post-build milestone 1). |
| SR-03 | Medium | **A hash chain alone is not tamper-proof.** It cannot detect truncation of the tail or a consistent full rewrite by someone with database write access who knows the algorithm. | **Documented and demonstrated** (`AuditIT.knownLimitation_*`). External anchoring (SEC-31) is post-build milestone 1. |
| SR-04 | Medium | JWT **audience** is not validated by default, so a token minted for another API by the same issuer could be accepted. The final audit found a second path: Spring Boot also skips the check when the audience is configured but **blank**, and a missing variable did not stop startup. | **Fixed and verified.** `application-prod.yml` requires issuer and audience, and `ProductionAuthenticationGuard` refuses to start without both. `ProductionJwtDecoderTest` (6) and `ProductionAudienceJarIT` (3, the packaged jar) prove: correct issuer and audience accepted; wrong audience, missing audience and wrong issuer rejected; missing or blank audience prevents startup. Checked against a local stand-in provider, not a real one. |
| SR-05 | Low | No rate limiting or request-size policy beyond container defaults, so an authenticated caller can generate load. | Deferred to the gateway (post-build milestone 1). |
| SR-06 | Low | Actor `display_name` and `subject` are personal data of platform users and are append-only, outside the Phase 2 erasure scope. | Deferred; documented. |
| SR-07 | Low | Free-text provenance fields (`source_record_ref`, `idempotency_key`) can carry personal data. Erasure clears them only for facts attached to the erased person's scope. | Documented. Source systems should send opaque references. |
| SR-08 | Low | The tenant provisioning function runs as the schema owner. Credential compromise of the provisioner role allows creating tenants and administrators for **new** mappings only; it cannot read any tenant data (`ProvisioningIT`) or take over an existing mapping. | Accepted. The credential must be operator-held. |
| SR-09 | Low | TLS termination, HSTS and network exposure are deployment concerns not yet addressed. The local compose file binds to 127.0.0.1 only. | Deferred to post-build milestone 1. |
| SR-10 | Low | Policy rules are data, but there is no API to publish a new policy version; the default template is copied at provisioning. | Deferred; safe by default (no change path exists to abuse). |
| SR-11 | Info | Advisory-lock keys are 64-bit hashes. A collision only adds unnecessary serialisation, never incorrectness. | Accepted. |
| SR-12 | Info | `recorded_at` is assigned by the application clock, not the database commit instant. Commit order can differ slightly from timestamp order across subjects, and `knownAt` answers for the last few tens of milliseconds are not yet stable. | Documented in the database design, section 5.3, with the future decision on stronger transaction-time semantics. The storage model is unchanged. |
| SR-13 | Info | Tests use a superuser connection to simulate a privileged attacker and inspect storage. The application never does. | By design. |

**No Critical or High finding is open.** This is a statement about what this review found, within its limits above.

## 4. What the guarantees do and do not cover

**Tenant isolation** is enforced by the database and by the application, and is tested adversarially. It does not
defend against a compromised application process (SR-01).

**Audit integrity** detects modification, deletion and reordering within the chain. It does not detect tail truncation
or a consistent rewrite (SR-03).

Erasure clears personal content in the live tables only. It does **not** automatically cover backups, WAL archives, replicas, application logs, external systems, platform actor records (`display_name`, `subject`) or dead tuples before vacuum. Vacuuming after an erasure and managing backup retention are operational requirements that the product does not perform. CONTINUUM does not claim universal or regulatory-complete erasure. (SR-02, SR-06, SR-07).

**Authentication** is verified against locally signed tokens. No real identity provider has been integrated or tested.

## 5. Static analysis and dependency scan

See [PHASE2_TEST_REPORT.md](PHASE2_TEST_REPORT.md), section 7, for the executed commands and results.

SpotBugs findings of the `EI_EXPOSE_REP` and `EI_EXPOSE_REP2` kinds (87 reported) are excluded in
`spotbugs-exclude.xml` with a written justification: they are raised for every Java record holding a list or byte array
and for every Spring constructor-injected collaborator, and no code in this repository mutates those records after
construction. One `HRS_REQUEST_PARAMETER_TO_HTTP_HEADER` finding on the correlation-id filter is excluded because the
value is validated against `^[A-Za-z0-9._-]{1,64}$` before it is echoed (tested with a hostile value). The remaining
findings (a redundant null check, a constructor that throws, a non-serialisable field, and nullness warnings) were fixed.

## 6. Recommendations before any real data

1. Commission an independent penetration test (post-build milestone 1).
2. Integrate and test a real identity provider, including audience and key rotation.
3. Implement external anchoring of the audit head hash.
4. Define the erasure operating procedure: vacuum schedule, backup retention, replica handling.
5. Add rate limiting and TLS at the gateway; define the deployment network model.
6. Complete the privacy impact assessment for the signature use case (SEC-74) before any real HR data.
