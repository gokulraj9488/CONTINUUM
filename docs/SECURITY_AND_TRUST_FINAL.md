# Security and trust: final state (product freeze, 2026-12-13)

Written for a technical security reviewer on the client side and for the product owner. It summarises the security
model as built, records the security review of the changes made at the freeze, and lists what is still unreviewed.
The full design is in [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md),
[CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md](CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md) and
[AUTHENTICATION_AND_IDENTITY.md](AUTHENTICATION_AND_IDENTITY.md). **All review here is the engineering team's own. No
independent security review or penetration test has been done.**

## 1. The model in one page

| Control | How it is enforced | Main evidence (automated tests) |
|---|---|---|
| Tenant isolation | Every tenant table has forced row-level security. The application connects as a non-owner role that cannot bypass it; `DatabaseSecurityVerifier` refuses to start, and readiness fails, if any role has a right it must not have. Another tenant's identifier answers 404 | `TenantIsolationApiIT` (one cross-tenant case per mapped endpoint), `MigrationAndPrivilegeIT`, `TenantIsolationIT` |
| Authorisation | Policy-as-data: every command checks one `Action` for the actor's roles (DENY overrides ALLOW). The AI actor has an explicit DENY on every action that changes state. A tenant administrator may grant and revoke people's permissions and custom roles (each change audited, reason required, a new insert-only policy version). The administrator's own administration permissions are locked. System and AI roles cannot be configured, and the database refuses any rule that names the AI actor | `PolicyEvaluatorTest`, `AiActorPolicyIT`, `ProvisioningIT`, `TenantPolicyAdministrationIT` |
| Separation of duties | A high-impact action needs an approver who is not the requester. Verification must be independent of the claimant; under the two-person rule two different non-claimants must attest. The submitter of an assessment cannot review it | `InvestigationControlsIT`, `VerificationIndependenceIT`, assurance ITs |
| Integrity | One audited command = one transaction + one hash-chained audit record. Facts, evidence, decisions and templates are append-only (database triggers reject UPDATE and DELETE). Evidence is stored with its SHA-256 and re-verified when read. Records and decisions carry ECDSA signatures | `AuditIT`, `ImmutabilityIT`, `NoMutationSqlTest`, `AssuranceIT`, trust ITs |
| Confidentiality | Raw integration payloads, assurance evidence, memory evidence content, the subject vault and AI credentials are encrypted (AES-GCM, versioned key references) under a per-tenant key derived from the master key (HKDF-SHA256), so one tenant's key cannot open another's data. Personal data is pseudonymised before any AI call. Logs carry no personal content | `PayloadCipherTest`, `TenantKeysTest`, `PipelineSecurityIT`, enrichment ITs |
| Console | A server-side proxy holds the bearer token (it never reaches the browser), forwards only an allow-list of method + path patterns, and requires a custom header and same origin for every state change. Security headers include CSP, HSTS, frame-deny and nosniff | `console/tests/proxy-policy.test.ts`, Playwright specs |
| AI | Advisory only. Outputs must cite facts from the context package and are schema- and citation-validated. They are stored as enrichments, never as facts or evidence, and cannot change a finding, verdict or state | `ArchitectureTest.enrichmentHasNoPathToAssurance`, `AssuranceAiBoundaryIT`, `CitationRejectionCompletenessIT` |

### What is encrypted by the application, and under which key (NFR-09)

| Data | Protection | Key |
|---|---|---|
| Raw integration payloads | AES-256-GCM | `payloadkey`, derived per tenant (HKDF-SHA256) |
| Assurance evidence, memory evidence files, the subject vault (pseudonymised identities) | AES-256-GCM, bound to the tenant and record | `assuranceevidence`, derived per tenant |
| An organisation's own AI provider keys | AES-256-GCM, write-only | AI credential key, derived per tenant |
| Authenticator (TOTP) seeds | AES-256-GCM, bound to the user | MFA key (master; a user account belongs to no single organisation) |
| Record and decision signatures | ECDSA P-256 signatures (integrity, not secrecy) | trust signing key (local, or an AWS KMS signer that was tested only against a fake) |
| Everything else in the database (facts, findings, investigations, audit) | Row-level security and least-privilege roles; **not** encrypted by the application | none; disk encryption at rest depends on the host and is not configured locally |
| Backups (`ops/backup/`) | AES-256-CBC with HMAC-SHA256 (not AEAD, not independently reviewed) | a separate backup master key |
| Traffic | TLS from the browser to the proxy (local certificate authority locally; Render's on Render). On the local stacks, proxy to console and console to API (`http://api:8080`) travel inside the private container network without TLS; on Render the console calls the API's public HTTPS address with the gateway key | publicly trusted TLS needs a host |

All master keys come from an environment file or the platform's secret settings. There is one master value per key
reference (versioned, so values sealed under an earlier version still open); there is no key-management service,
hardware protection or automatic rotation. Per-tenant derivation means one tenant's derived key cannot open another's
data (`TenantKeysTest`), but anyone holding a master key can derive every tenant's key.

## 2. Review of the read-only evidence-content path (showcase F4)

The console proxy forwards `GET /api/v1/assurance/evidence/{uuid}/content`, `GET /api/v1/memory/evidence/{uuid}/content` and `POST /api/v1/memory/evidence/files` and nothing else for evidence content. The
path was reviewed end to end:

| Step | Finding |
|---|---|
| Console allow-list (`console/src/lib/proxy-policy.ts`) Two read rules (method GET, paths anchored `^…/assurance/evidence/{UUID}/content$` and `^…/memory/evidence/{UUID}/content$`) and one upload rule (POST `^…/memory/evidence/files$`). No PUT or DELETE rule matches evidence content. Covered by `proxy-policy.test.ts` |
| Proxy route (`console/src/app/api/backend/[...path]/route.ts`) | Checks the allow-list before anything else. Requires a valid session; the bearer token is added on the server. Answers with `Cache-Control: no-store`. Returns the backend's status and body unchanged and contains no business logic |
| Backend (`AssuranceEvidenceService.content`) | One audited command (`assurance.evidence.content.read`) authorised by `ASSURANCE_EVIDENCE_CONTENT_READ` (analyst and auditor; the AI actor is explicitly denied). The stored SHA-256 is re-computed before the bytes leave. Purged, tampered or unreadable content answers 409 and records an integrity event; it is never served |
| Viewer (`console/src/components/evidence-viewer.tsx`) | Decodes the base64 to text and renders it as escaped React text inside a `<pre>`. No HTML rendering, no `dangerouslySetInnerHTML`, no iframe, no object URL. Shows at most 200,000 characters. Has no edit, replace or delete control |

**Result: no defect found.** The path is read-only, authorised per role and tenant, integrity-checked and audited on every read.

## 3. Review of the changes made at the freeze

| Change | Security properties checked | Tests |
|---|---|---|
| Investigation templates (V037, 5 endpoints) | Table append-only, forced RLS, `continuum_app` has SELECT and INSERT only. Read and manage are separate actions; the AI actor is denied both (rules 386, 387). A template cannot hold an account or an identifier in a predicate, cannot use "no independence" except for low impact, and allows at most one high or critical action. Applying runs the ordinary request and verification rules in one audited command; a high-impact action still needs an approver | `InvestigationTemplateIT` (5), `AiActorPolicyIT`, `TenantIsolationApiIT` (5 cases), `OpenApiContractIT` |
| Periodic re-verification | Read-back methods only. A drift reopens the case by rule as the system actor and keeps the original closure; a manual reopening cancels the scheduled check | `PeriodicReverificationIT` (4) |
| PDF export | Same authorisation as the JSON export (`investigation.export`: auditor; analyst and approver refused). Rendering uses PDFBox's standard fonts, and text is mapped to Latin-1, so record content cannot inject PDF structure. The response is JSON with base64 and a SHA-256 of the file | `InvestigationPdfExportIT` |
| GRC file import | Needs entity-create, evidence-register and fact-write rights (auditor and source systems refused). Size limited (512 KB, 500 records) before parsing; file name and refs validated with strict patterns. Personal-data attributes are refused. Every row is validated before anything is written, and one bad row refuses the file. Dry run uses a read-only transaction. Facts are ASSERTED, never OBSERVED. Entity identifiers include the tenant | `GrcImportIT` (4), `TenantIsolationApiIT`, `OpenApiContractIT` |
| Dashboard tiles | Read-only, through existing endpoints, with the viewer's own rights; a refused read shows "n/a" | `e2e/26-final-features.spec.ts` |
| `ApiGatewayKeyFilter` (opt-in) | Off unless configured. When on, every request without the exact key gets 404, except GET on the three health probes. The configured value is Base64 (as every secret is); the console sends that value itself, and the filter decodes the header and compares the bytes in constant time. A configured key shorter than 24 bytes (a Base64 value under 32 characters) stops the application starting. It adds a check and relaxes none. Until 2026-12-13 the filter compared the raw header with the decoded secret, so a correctly configured console was refused with 404; found in the 512 MB rehearsal and fixed | `ApiGatewayKeyFilterTest` (5) |
| Demonstration access code | Where `CONSOLE_DEMO_ACCESS_CODE` is set, the sandbox start requires it (constant-time comparison of digests), checked before the rate limit counts the attempt | checked on the local Render-equivalent run (see `RENDER_FREE_DEPLOYMENT_GUIDE.md`) |

**Observation, not changed:** exports (JSON and PDF) are read-only reads without an audit record. This is unchanged
since Phase 4. Reading evidence content *is* audited. If exports of the record should be audited too, that is a small
follow-up decision for the owner.

## 4. What is not established

These are carried over from [AP_4_RESIDUAL_RISK_ACCEPTANCE.md](AP_4_RESIDUAL_RISK_ACCEPTANCE.md); the owner's decisions
there are still blank.

- No independent security review, penetration test or DAST (R-06).
- CSP allows `'unsafe-inline'` scripts, a Next.js limitation (R-05).
- Eight npm development-tooling audit findings, none in an image (R-04).
- Backups: same host, AES-CBC with HMAC, not reviewed (R-01, R-02).
- Secrets, including the master key from which tenant keys are derived, come from env files or the platform's secret settings, not a key store; no KMS (NFR-09). Rotating the master key is a new key version; derived keys follow it.
- No live identity provider, SSO, SMTP or AI provider exercised (R-08, R-11).
- No alert reaches anyone (R-03). No hosted deployment (R-10).

## 5. Render Free showcase specifics

On Render Free the API must be a public web service, because free services cannot receive private-network traffic.
The prepared configuration therefore:

- turns on the gateway key, so the API answers only the console;
- requires the demo access code;
- keeps the database closed to external connections (empty allow-list, opened only while the roles script runs);
- uses least-privileged database roles exactly as locally, with no superuser;
- keeps every secret out of the repository.

TLS is terminated by Render. It is a showcase with synthetic data, not production hosting. See
[FREE_DEPLOYMENT_ASSESSMENT.md](FREE_DEPLOYMENT_ASSESSMENT.md).
