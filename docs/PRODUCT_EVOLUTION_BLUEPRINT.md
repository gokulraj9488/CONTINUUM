# CONTINUUM: product evolution blueprint (Prompt 1 of 2)

> **Implementation status (Prompt 2, 2026-11-18).** Owner decisions: hosting of the authenticated product deferred
> (Q1: not hosted); the reviewer demo deploys automatically from `main`. Implemented as designed: D1 (fast-forward of
> `main`), D2, D3, D4, D5, D6, D7, D8, D10, D11 (workflows and host scripts; deployment pending external AWS setup),
> D12, D14. Changed during implementation: the AI model catalogue stays operator configuration (not a database table);
> AI credentials are append-only events (V028) instead of a mutable table; signing is requested by database triggers;
> connector credentials (V029) and the three new AI capabilities of D9 were **not** implemented. Actual behaviour is
> described in AUTHENTICATION_AND_IDENTITY.md, CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md, AI_PROVIDER_ARCHITECTURE.md,
> CICD_ARCHITECTURE.md and PRODUCTION_READINESS.md; this document remains the plan of record.

| Item | Value |
|---|---|
| Date | 2026-11-18 |
| Purpose | Discovery, technical assessment and the implementation blueprint that Prompt 2 executes |
| Status | **Plan, not implemented.** Nothing in this document exists in code yet unless the row says "exists (verified)" |
| Repository state | `phase5-ai-intelligence` = `f0bf18c`, clean, equal to origin. `main` = `764cd45`, a strict ancestor (21 commits behind, 0 ahead) |
| Live site (probed 2026-11-18) | `https://continuum.gokul.quest/` answers 200 from `16.113.105.253`, with the console's CSP, HSTS and X-Frame-Options DENY. `/actuator/health` gives 404 (API not exposed). `api.continuum.gokul.quest` does not resolve. **The deployed commit was not verified** (no host access in this prompt) |
| Not inspected | AWS account, IAM and instance internals, GitHub Actions results and settings, Broks Forge |

---

## 1. What exists today (verified in code)

| Mandate area | Exists (verified) | Gap to close |
|---|---|---|
| Persistent memory | Bitemporal facts, supersession, conflicts, per-fact evidence links, conclusion dependencies and staleness flags, entity resolution, erasure (`memory.*`, 21 domain classes, V006–V013) | Workspace pages for evidence and for facts and relationships |
| Change intelligence | Deterministic rules with versions and activations, runs, findings with versions, replay (`REPLAY_RUN`), webhooks (HMAC), synthetic connectors (`intelligence.*`, `integration.*`) | A change-intelligence page; real connectors (blocked; section 9) |
| Investigation | Investigations, actions, claims, approvals with separation of duties, read-back verification, outcomes, export with content hashes (`investigation.*`, `InvestigationExportService`) | Deferred M1–M7 read endpoints; signatures; decision records |
| Authentication | A JWT resource server only. Tokens come from an external issuer (`prod`) or the demo key (`demo`). `ContinuumAuthenticationConverter` maps (issuer, tenant claim) through `platform.tenant_identity_mapping`, and the subject to `platform.actor`. The console `/login` is developer-only (sign-in file or pasted token) | **Everything user-facing:** accounts, login, sessions, MFA, onboarding, invitations, memberships, organisation switching |
| Authorisation | Policy-as-data: `platform.policy_rule`, 61 `Action`s, rollout audit. Roles: `tenant_admin`, `analyst`, `auditor_readonly`, `privacy_admin`, `integration_admin`, `action_owner`, `verifier`, `approver`, `risk_acceptor`, plus system roles. `actor_role` is **append-only**, so there is no role revocation; actors have no deactivation | Product role bundles, role revocation, actor and membership suspension, new actions |
| Tenant isolation | Forced RLS (30 statements), least-privileged roles, `DatabaseSecurityVerifier` at startup and on every readiness probe, adversarial tests | New identity tables are cross-tenant by nature and need their own schema and role |
| Cryptography | A SHA-256 hash-chained audit log (`AuditHasher`, `CanonicalJson`); investigation export content hashes; webhook HMAC; RS256 JWT signing for demo tokens (`DemoTokenIssuer`); AES-GCM payload encryption with versioned key references (`PayloadCipher`, `SecretProvider`) | **No digital signatures on records, no key registry, no rotation or revocation, no decision records** |
| AI | The `ModelProvider` interface with Gemini, Groq, Ollama and the stub; `ModelGateway` with circuit breakers; a config-file catalogue with an APPROVED/CANDIDATE gate; tenant AI policy and budget ledger; pseudonymisation; citation validation; four capabilities. Full provenance is already stored: `enrichment.context_package` (content SHA-256, schema and retrieval versions) and `enrichment.invocation` (provider, model, template id, version and SHA-256) | OpenAI and Anthropic adapters; tenant-scoped provider configuration and encrypted credentials; connectivity tests; new capabilities; a DB-backed catalogue |
| Console | Pages: `/`, `/demo`, `/dashboard`, findings, investigations, memory explorer, outdated conclusions, approvals, audit, AI settings, harness. A server-side BFF proxy; signed httpOnly cookie | Real login, organisation selection and switching, 8 new workspace modules, an administration area |
| Deployment | Dockerfiles, `ops/demo` compose with Caddy, the roles script (idempotent `IF NOT EXISTS`), key generation, reset. CI covers backend `verify` and console checks | `deploy.yml`, host deploy script, locking, health gates, rollback, image retention, Playwright and image builds in CI, scans |

## 2. Decisions taken (Prompt 2 implements these unless the owner overrides them in section 3)

**D1. Branch reconciliation.**
- **Merge:** fast-forward `main` from `764cd45` to `f0bf18c`. There are no conflicts: `main` is an ancestor. No history is rewritten and nothing is force-pushed.
- **Verification:** the resulting `main` equals the deployed tree by construction (`git diff f0bf18c main` empty).
- **Afterwards:** all work goes through branches and pull requests into `main`.

**D2. Single process, single database, modular monolith.**
- **What is added:** new packages only: `platform.identity`, `platform.trust`, plus extensions of `platform.ai`. One new database role, `continuum_identity`.
- **What is not added:** Redis, Kafka, a separate IdP server (Keycloak would cost about 1 GB), or extra containers.

**D3. Identity: CONTINUUM is its own token issuer; the console stays a BFF.**
- **Login methods:**
  - Built-in accounts: email and password, hashed with **Argon2id** (Spring Security `Argon2PasswordEncoder` with BouncyCastle; m=19 MiB, t=2, p=1, per OWASP), and **TOTP MFA** (RFC 6238) with hashed recovery codes.
  - **Federated OIDC:** generic OIDC, with presets for Microsoft Entra ID and Google Workspace. It uses Authorization Code with PKCE and nonce. The API exchanges the code server-to-server, validates the ID token (Nimbus, already on the classpath through the resource server) and links the identity to a user. The IdP's `amr` claim is recorded for MFA.
- **Sessions:**
  - **Storage:** server-side rows. The cookie `__Host-ct_session` holds a 256-bit opaque token, and only its SHA-256 is stored.
  - **Cookie flags:** httpOnly, Secure, `SameSite=Lax`. Lax is needed for the OIDC return navigation; CSRF is handled separately (D4).
  - **Expiry:** 30-minute idle and 12-hour absolute.
  - **Rotation and revocation:** the session id rotates on login and MFA. Users can revoke their own sessions; administrators can revoke anyone's.
- **API calls:**
  - **Tokens:** the console exchanges the session for a **5-minute ES256 access JWT** minted by the API for **one membership** (tenant claim, plus subject = that membership's actor id, plus `sid`).
  - **Revocation:** the resource server validates the JWT **and** that `sid` is live, with a cache of at most 15 s. Revocation therefore takes effect within 15 s.
  - **Reuse:** the existing converter path (issuer plus tenant claim to tenant, subject to actor) is reused unchanged.
- **Tenant selection:** the browser can only choose among memberships the server lists for the user. A tenant id from the browser is never trusted.
- **Login protection:**
  - DB-backed counters per account and per address: progressive delay, then a 15-minute lock after 10 failures;
  - a dummy hash for unknown accounts, so timing does not reveal them;
  - uniform error messages.
- **Passwords:** NIST SP 800-63B rules (minimum 12 characters; a bundled common-password list).
- **Email tokens:** used for verification, invitations and reset. Hashed, single-use, 30-minute lifetime (7 days for invitations). Delivered through a `MailSender` port with an SMTP adapter. **Without SMTP credentials**, invitations produce a copyable link for the inviting administrator, and password reset is administrator-initiated. No email is faked as sent.
- **Self-service sign-up:** controlled by `continuum.identity.self-signup`. Off in production by default; on in local and CI.
- **Platform Administrator:** an identity-level flag, not a tenant role. It can create organisations and approve AI catalogue models. It **cannot read tenant data** without a membership. There is no break-glass access.

**D4. CSRF and the BFF.** Every state-changing console route requires the existing `x-continuum-console: 1` header, a same-origin `Origin` check, and the Lax cookie. Tokens never reach the browser, and nothing goes in `localStorage`.

**D5. Product roles are bundles of the existing policy roles.** The policy engine and separation of duties stay unchanged.

| Product role | Existing roles granted |
|---|---|
| Organisation Owner | `tenant_admin`, `integration_admin`, `privacy_admin`, `approver`, `risk_acceptor`, plus membership ownership |
| Organisation Administrator | `tenant_admin`, `integration_admin` |
| GRC Manager | `analyst`, `approver`, `risk_acceptor`, `verifier` |
| Risk Analyst | `analyst` |
| Investigator | `analyst`, `action_owner`, `verifier` |
| Auditor / Read-only Reviewer | `auditor_readonly` |

- **New actions:** `MEMBERSHIP_MANAGE`, `ORGANISATION_MANAGE`, `AI_PROVIDER_MANAGE`, `SIGNING_READ`, `SIGNING_MANAGE`, `SIGNATURE_VERIFY`, `DECISION_RECORD_READ`, `CONNECTOR_CREDENTIAL_MANAGE`.
- **Rollout:** through the existing policy-template and rollout mechanism (V021).
- **Revocation:** `actor_role` stays append-only. A new append-only `platform.actor_role_revocation`, plus actor status events, make role removal and suspension effective. Role resolution becomes granted minus revoked.

**D6. Identity data.**
- **Location:** a new schema `identity`: users, credentials, MFA factors, sessions, login attempts, OIDC providers and links, organisations' membership, invitations and email tokens.
- **Access:** only through the new LOGIN role `continuum_identity`. The app role gets **no** access.
- **Verification:** `DatabaseSecurityVerifier` is extended to assert this.
- **Organisation creation** reuses `platform.provision_tenant`.

**D7. Cryptographic trust.**
- **Algorithm:** **ECDSA P-256 with SHA-256 (ES256)**, which both the JDK and AWS KMS support. Ed25519 is not available in KMS for this use.
- **Canonical form:** the existing `CanonicalJson`, versioned as `cjson-1`, with the canonicalisation rules documented. Digest: SHA-256 over the canonical bytes.
- **Signer port:** `LocalKeyringSigner` (private keys from versioned secret references; used in local, CI and demo), and `AwsKmsSigner` (KMS `Sign` / `GetPublicKey` through AWS SDK v2 `kms` only; for production, once a key exists).
- **Key registry:** `trust.signing_key` stores the kid, algorithm, SPKI public key, backend, status (active, retired or revoked), validity and the revocation reason.
- **Signatures:** `trust.signature` is append-only and under RLS. It stores the tenant, record type, id and version, canonicalisation version, digest, kid, signature and signing time.
- **When signing happens:** through an outbox event **after** the record commits, so no KMS call runs inside a database transaction. A record shows "signature pending" until it is signed.
- **Signed record types:** evidence registration, AI enrichment (recommendations), human decisions (feedback and disposition), approvals, claims, verification results, investigation outcomes and decision records.
- **Verification:** recompute the canonical bytes from the stored record, compare the digest, then verify against the kid's public key. Historical signatures under retired keys stay valid. Under a revoked key, a signature is reported as "signed before or after revocation", with the reason.
- **Public keys:** published at `/.well-known/continuum-signing-keys.json` through the console, and included in investigation exports.
- **Wording:** throughout the UI, a valid signature is described as **integrity and origin only, not correctness**.

**D8. Replayable decision records.**
- **Storage:** `trust.decision_record` is append-only, under RLS and signed.
- **References rather than copies:** it points to provenance that already exists (`enrichment.context_package` with its SHA-256, and `enrichment.invocation` with provider, model and template id, version and SHA-256). It adds the rule and policy versions, evidence references, reviewer, disposition, timestamps, a canonical snapshot digest and signature metadata.
- **What "replay" means:** re-verifying every referenced digest and signature, and re-evaluating deterministic rules at the recorded rule versions with the existing replay machinery. **Re-running a hosted model is not replay**, because the output is not deterministic. Documented as such.

**D9. AI providers.**
- **Adapters:** add **OpenAI** (Chat Completions with JSON-schema structured output) and **Anthropic** (Messages API with a tool-defined schema). Keep Gemini, Groq, Ollama and the stub.
- **Interface:** core logic still calls only `ModelGateway` → `ModelProvider`.
- **Tenant configuration:**
  - Configuration in `platform.ai_provider_config`: provider, enabled flag, model per capability, limits.
  - Credentials in `platform.ai_credential`: **write-only**, envelope-encrypted (AES-256-GCM data key per credential, wrapped by a versioned key-encryption key from the secret store or KMS), with a fingerprint and last-4 characters for display. A credential is never returned or logged, and can be rotated.
- **Catalogue:** moves to `platform.ai_model_catalogue`, seeded from the current config. The **APPROVED gate stays**: a tenant can choose only among models a platform administrator has approved.
- **Ollama:** endpoints are registered by the platform administrator only. A tenant cannot enter a URL (SSRF control).
- **Connectivity test:** a bounded, budgeted test endpoint.
- **New capabilities:** `INVESTIGATION_SUMMARY`, `EVIDENCE_INTERPRETATION` and `NEXT_STEPS`. Each recommendation carries text, evidence references, context references, model identity, an uncertainty statement, known limitations and a suggested human disposition. `SIMILAR_CASES` is extended to past investigations. Each new capability gets a schema, a versioned template, a validator, stub responses and evaluation cases.
- **Rate limit:** per tenant and provider, in memory (single process; documented).
- **Stub labelling:** stub output is labelled **"Deterministic test model"** everywhere and is never shown as hosted AI.
- **Prompt-injection controls:**
  - existing: delimited untrusted content, pseudonymisation, citation validation, schema validation, and no tools or agency;
  - added: an instruction-hierarchy preamble, and a test corpus of adversarial evidence texts.

**D10. Environments.**

| Environment | Where | Profile | Content |
|---|---|---|---|
| Local | Developer machine | `local` | Everything, including developer sign-in |
| Reviewer demo | **Existing EC2**, `continuum.gokul.quest` | `demo` | Public sandboxes. **Product login, registration, live AI and real connectors are off** (`DemoGuard` plus console flag `CONSOLE_PRODUCT=off`). It gains the read-only trust features (signatures and decision records on synthetic data, local keyring) |
| Staging | **Ephemeral in CI**: a compose stack with the `product` profile, built per pull request, with Playwright product tests | `product` | Everything except live providers and SMTP |
| Production | **Not hosted** until the owner decides (Q1) | `product` + `prod` | Built, configured and documented; deployment script parameterised |

A second JVM does not fit beside the demo in 3.2 GiB free, so the product cannot be co-hosted on the current instance without a resize (Q1).

**D11. CI/CD.**
- **`ci.yml`, on every push and pull request:**
  - backend `mvn -B clean verify`;
  - console typecheck, lint, test and build;
  - a **new** job that builds both images and starts the demo stack with generated throwaway keys, runs the Playwright public-demo suite, then the product-profile stack and the product suite;
  - **Trivy** filesystem and image scans (fail on CRITICAL);
  - migration upgrade test (D12).
- **`deploy.yml`:**
  - `on: workflow_run` of `ci`, completed on `main`;
  - `if` conclusion is `success` and the event is `push`;
  - deploys `head_sha` exactly;
  - `concurrency: deploy-reviewer-demo` without cancel;
  - GitHub environment `reviewer-demo`;
  - `permissions: id-token: write`;
  - AWS credentials through **GitHub OIDC**, using `aws-actions/configure-aws-credentials` with a role scoped to `ssm:SendCommand` on one instance and `AWS-RunShellScript`, plus `ssm:GetCommandInvocation`;
  - it runs the host script and polls the result.
- **Host script `ops/deploy/deploy.sh <sha>`:**
  1. Take a `flock` lock.
  2. `git fetch` and a detached checkout of `<sha>`, then verify `HEAD == sha`.
  3. Add any **new** secret variables to `.env` (generated, `chmod 600`, existing values never touched or printed).
  4. Build the API, then the console, **sequentially** (`MAVEN_OPTS=-Xmx768m`, `NODE_OPTIONS=--max-old-space-size=1024`), tagged `<sha>`.
  5. `docker compose config -q`.
  6. Record the previous tag and the Flyway history count.
  7. `up -d` of `db-roles`, `api` and `console` with `CONTINUUM_VERSION=<sha>`.
  8. Wait for API readiness (database security included), console health, and HTTPS 200 through Caddy (`curl --resolve`).
  9. Write `/var/lib/continuum/deployments.log` and `current`.
  10. Keep the 3 most recent images.
  - **Never:** `reset-demo.sh`, `down -v` or volume removal.
- **Failure handling:** restart the previous image tag. Migrations are additive (expand and contract), so the N-1 code runs on the N schema, and Flyway ignores future migrations by default. Migrations are never rolled back automatically. The outcome is reported in the workflow.
- **Pull requests:** created with `gh` (Q5).

**D12. Database.**
- New forward-only migrations V025 to V029 (section 6), all **additive**: no `DROP` of data, and constraint widening only.
- **Upgrade test:** migrate to V024, seed with `DemoScenario`, migrate to the latest version, then assert that the data, the RLS and the security verifier survive.
- **Fresh test:** migrate from V001.
- **Roles script:** `00-roles.sql` gains `continuum_identity` idempotently, and the deploy script supplies its password.

**D13. Connectors.**
- **Kept:** connector contract v1.
- **Added:** per-tenant connector credentials (same envelope encryption), a credential revocation endpoint, sync history and health pages, and audit records.
- **Not built:** real HRIS, IdP, cloud, ITSM, GRC or SIEM connectors. They need vendor sandbox tenants, and none will be claimed as operational.

**D14. Dockerfiles.**
- **Build memory:** capped as in D11.
- **Image labels:** `org.opencontainers.image.revision`.
- **New dependencies:** BouncyCastle (Argon2) and AWS SDK `kms`. Both are justified, and nothing else is added.

## 3. Owner decisions (default applies if not answered in Prompt 2)

| # | Question | Default |
|---|---|---|
| Q1 | Where should production or staging run? | **Not hosted yet.** Alternatives: resize this instance to `c7i-flex.xlarge` (8 GiB) and co-host an invite-only `app.continuum.gokul.quest`, or provision a second instance. Either costs money and is your call |
| Q2 | Identity sources | Built-in accounts with TOTP, plus generic OIDC with Entra and Google presets |
| Q3 | Email | SMTP adapter; without credentials, copyable invitation links and administrator-initiated resets |
| Q4 | Signing keys | Local keyring for demo and CI. KMS adapter for production, used once a key exists |
| Q5 | Merging to `main` | Fast-forward `main` to `f0bf18c` first, then work through pull requests. Requires `gh` (P1). Without it, I push branches and you merge in the GitHub UI |
| Q6 | Where images are built | On the instance, sequentially (as you specified). If it runs out of memory, the fallback is building in GitHub Actions and pushing to ECR |

## 4. External prerequisites (smallest actions)

| # | Needed for | Smallest action |
|---|---|---|
| P1 | Pull requests, reading CI results (P5-AC-01), setting repository variables and environments | Install the GitHub CLI on this machine and run `gh auth login` (repository scope) |
| P2 | Automated deployment | Either let me use the AWS connector in Prompt 2 to create, in `ap-south-2` only: the GitHub OIDC identity provider (if absent), the role `continuum-github-deploy`, and a policy allowing `ssm:SendCommand` to the instance tagged `Name=continuum-reviewer-demo` only. Or run the script I will provide. Nothing touches Broks Forge |
| P3 | Host deployment | Confirm the repository checkout path on the instance, and that the instance can `git fetch` (deploy key). The deploy script checks for swap and log rotation, and reports them |
| P4 | Live AI tests (optional) | One or more provider keys (Gemini, OpenAI, Anthropic) as GitHub secrets for a manual evaluation workflow, plus a spend cap. Without them, the providers are "implemented, not externally configured" |
| P5 | Live SSO and email (optional) | An Entra or Google OIDC app registration (client id and secret, redirect `https://<product host>/auth/callback/<provider>`), and SMTP credentials |
| P6 | Production signing (optional) | A KMS key `ECC_NIST_P256` `SIGN_VERIFY`, with `kms:Sign` and `kms:GetPublicKey` for the production host role |

## 5. Workstreams, in execution order

Each workstream ends with its tests green before the next starts. A workstream that cannot finish is reported as partial, never stubbed.

| # | Workstream | Main deliverables | Done when |
|---|---|---|---|
| W0 | Reconcile and baseline | Fast-forward `main`; commit the two audit documents; confirm the CI baseline | `main` == `f0bf18c` plus documents; CI green (read with `gh`) |
| W1 | CI/CD | `ci.yml` (images, Playwright demo e2e, Trivy, migration upgrade test); `deploy.yml`; `ops/deploy/{deploy,rollback,ensure-env}.sh`; Dockerfile memory caps and labels | A real deployment of `main` to the instance, health verified, and the SHA recorded. A deliberately failing CI run shows that deployment is skipped |
| W2 | Identity and onboarding | `platform.identity`; V025, V026; the auth API (register, verify, login, MFA enrolment and challenge, logout, sessions, revoke, reset, OIDC start and callback, token mint); organisation creation; invitations; memberships; switching; suspension; product roles; console login, MFA, organisation picker and switcher, administration pages | Integration tests for the success and failure paths, expiry, revocation within 15 s, lockout, cross-tenant denial and suspension. Playwright product suite in CI |
| W3 | Trust | `platform.trust`; V027; signers; signing on the outbox for the 8 record types; verification API; key rotation and revocation; well-known keys; decision records; console verification and decision-record pages; signatures in exports | Tests for valid, tampered, wrong-key, rotated, revoked and historical signatures; a decision-record replay test |
| W4 | AI providers | V028; OpenAI and Anthropic adapters; DB catalogue; tenant provider configuration and encrypted credentials; connectivity test; 3 new capabilities; rate limits; console provider configuration and recommendation pages | Adapter tests against a local mock HTTP server (invalid key, timeout, 429, malformed output); injection corpus; tenant separation; no-mutation ArchUnit rule. Live calls only if P4 is provided |
| W5 | Workspace | The 16 modules (table below), each with loading, error and empty states, RBAC-aware controls, and tests | Unit tests plus Playwright coverage per module |
| W6 | Connectors | V029; tenant connector credentials, revocation, health and sync-history pages | Tests; no real vendor connectors claimed |
| W7 | Security review and documentation | Security review against OWASP ASVS L2 themes; the 10 documents the mandate lists; README; CHANGELOG | Documents describe only implemented behaviour |
| W8 | Final verification and delivery | The full suite; a pull request to `main`; automatic deployment; HTTPS checks; the final report | The deployed SHA equals the merged SHA, and the demo e2e passes against the live site |

**Workspace modules:**

| Module | Backend today | Console today | Prompt 2 |
|---|---|---|---|
| Intelligence overview | Yes | `/dashboard` | Product version |
| Organisational memory | Yes | `/memory` | Keep and extend |
| Facts and relationships | Yes | Partial (`/memory/[id]`) | Page |
| Evidence | Yes (Evidence API) | None | Page |
| Change intelligence | Yes (rules, runs) | None | Page |
| Findings | Yes | Yes | Keep |
| Investigations | Yes (M1–M7 gaps) | Yes | Add the M1, M2 and M6 endpoints |
| AI recommendations | Yes (per finding) | Inside findings | List page plus new capabilities |
| Decision records | **New (W3)** | None | Page |
| Cryptographic verification | Audit verify exists; **signatures new** | None | Page |
| Integrations | Yes (IntegrationAdmin) | None | Page |
| Audit trail | Yes | `/audit` | Keep |
| Organisation settings | **New (W2)** | None | Page |
| Users and roles | **New (W2)** | None | Page |
| AI provider configuration | **New (W4)**; AI policy exists | `/ai-settings` (policy, budget) | Extend |
| Security and signing settings | **New (W3)** | None | Page |

## 6. Migrations (all forward-only and additive)

| Version | Content |
|---|---|
| V025 `identity` | The schema and tables for users, password credentials, MFA factors and recovery codes, sessions, login attempts, OIDC providers and identity links, memberships, invitations, email tokens and platform administrators. Grants to `continuum_identity` only |
| V026 `product_roles` | Widens the `actor_role` CHECK constraint (the existing pattern); adds `actor_role_revocation` and `actor_status_event` (append-only, RLS); adds new actions, template rules and the rollout to existing tenants |
| V027 `trust` | `signing_key` (platform), `signature` and `decision_record` (tenant, RLS, append-only, guarded by triggers) |
| V028 `ai_providers` | `ai_model_catalogue` (seeded), `ai_provider_config`, `ai_credential` (ciphertext only), and wider capability CHECK constraints |
| V029 `connector_credentials` | Tenant connector credentials and revocation (ciphertext only) |

**Recovery:** forward-fix only. A failed migration leaves Flyway's history marked failed. The API refuses to start, and the deploy script keeps or restarts the previous image. The fix is a new migration, never an edit. This is documented in `ROLLBACK_PROCEDURE.md`.

## 7. Tests Prompt 2 adds (mapped to mandate section 13)

| Area | Tests |
|---|---|
| Authentication | Login success and failure; lockout; timing for unknown accounts; MFA; session idle and absolute expiry; revocation within 15 s; logout; account deactivation; reset tokens (single-use, expiry); OIDC callback with state, nonce or ID-token tampering (mock IdP) |
| Authorisation and tenancy | Each product role against each module's actions; cross-tenant API access (404); cross-tenant database access (RLS, as the app and identity roles); worker isolation; AI context isolation; switching only to the user's own memberships |
| Cryptography | Valid, tampered, wrong key, rotated key, revoked key, historical verification, canonicalisation stability |
| AI | Adapter contracts against a mock server (invalid credentials, timeout, 429, malformed or oversized output); injection corpus; budget and rate limits; credentials never in responses or logs; no state mutation (ArchUnit); live calls only with P4 |
| Frontend | Unit tests plus Playwright: login, MFA, onboarding, invitation, switching, RBAC-hidden controls (with backend denial checked separately), AI configuration, investigation flow, error states. Existing demo suite unchanged |
| Database | Fresh migration, upgrade migration with demo data, security verifier with the new role |
| Deployment | A real CI → deploy run; a forced CI failure that does not deploy; SHA check on the host; volume survives; health and HTTPS; one deliberate rollback rehearsal (a bad image tag) on the instance, if P2 and P3 are available |

## 8. Honest scope and risks

- **Size.** About 25,000 to 40,000 lines including tests, and a full backend suite of about 20 minutes per run. Prompt 2 will be a long session. Work proceeds in W0–W8 order, so if anything cannot be finished it will be the later, lower-risk items, reported as not implemented.
- **External dependencies decide several statuses.** Without P1, CI results and pull requests stay manual. Without P2 and P3, deployment cannot be automated or verified. Without P4, P5 and P6, live AI, SSO, email and KMS will be **"implemented, not externally configured"**.
- **The production product will not be publicly hosted** after Prompt 2 unless Q1 is decided. The public site stays the reviewer demo, by design (mandate §11.6).
- **Not in scope:** real vendor connectors, a penetration test, external anchoring of the audit chain, multi-instance operation, and acceptance decisions (Phase 5 sign-off remains yours).
- **Every deployment restarts the API**, which ends open demo sessions (in-memory sandbox registry). Pull requests should be merged in batches outside review hours.
