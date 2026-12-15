# Production readiness (2026-11-18; AP-4 local validation added 2026-12-08)

**The authenticated product is not production-ready and is not hosted.** It is implemented and tested in isolated
environments. The public reviewer demonstration is the only deployed environment, with fictional data only. Passing
tests are evidence of behaviour, not a security certification.

## Two levels of readiness (AP-4, 2026-12-08)

| Level | Meaning | State |
|---|---|---|
| **L1: local production-like validated** | The product runs from its built images on one developer machine with production-style hardening, backup and tested restore, monitoring with fault injection, free scans and automated accessibility checks. Costs nothing. | **Reached for the items listed in `AP_4_READINESS_MATRIX.md` (final record: `AP_4_FINAL_VALIDATION_REPORT.md`), on one machine, with synthetic data. AP-4 is not declared complete: the owner's written risk decision (`AP_4_RESIDUAL_RISK_ACCEPTANCE.md`) is outstanding.** |
| **L2: hosted production** | A hosted environment with public TLS, off-site backups, managed secrets/KMS, external monitoring, remote CI observed green, an independent security review, live identity provider and live AI. | **NOT reached. PENDING EXTERNAL ACCESS and unfunded (infrastructure budget is ₹0).** |

L1 is evidence about the software and its operating procedures. It is not a statement that the product is ready to host real
customers. The rows below that say "No backups", "No alerting" and "No container memory limits" describe the 2026-11-18 state;
what has changed is stated in the AP-4 notes added to those rows and in `AP_4_HARDENED_STACK.md`, `BACKUP_AND_RESTORE.md` and
`AP_4_READINESS_MATRIX.md`. The residual risks remain, and no existing limitation has been removed.

## Verification performed (2026-11-18, developer machine, Docker Desktop)

| Check | Result |
|---|---|
| Backend unit and architecture tests (`mvn verify`) | 252 run, 0 failed (44 architecture rules) |
| Backend integration tests (Testcontainers PostgreSQL 16.4) | 340 run; 339 passed in the full run; `WebhookIngestionIT.aSourceThatSendsTooManyRequestsIsRateLimited` failed under CPU contention (a timing-based rate-limit test, unchanged code) and passed in two re-runs. After the final SpotBugs fixes, the affected classes were re-run: all passed |
| SpotBugs, Spotless | 0 bugs; formatting clean |
| OpenAPI contract and cross-tenant coverage | every operation exercised with real responses; every mapped endpoint has a cross-tenant case |
| Migration upgrade (V024 with data → V028) | passed |
| Console | typecheck, lint, 22 unit tests, production build: passed |
| Container images | both built for the first time (`docker build`, as CI and the host do); Trivy 0.57: 0 fixable CRITICAL |
| Reviewer demo from the images | healthy; `/api/health` reports the exact revision; **6 of 6** public-demo browser tests passed; product sign-in absent (console 404, identity API 401); records signed (134 signatures, 10 decision records in one run) |
| Isolated product environment from the images | healthy; **4 of 4** product browser tests passed (uniform failure, MFA enrolment, organisation creation, invitation, role-limited view, role change, immediate suspension, workspace screens) |
| CI on GitHub, AWS deployment | **not observed** (no authenticated GitHub client; AWS connector required re-authentication) |

Defects found and fixed by these checks: signing-key ids collided across environments (now fingerprinted); decision-record
arrays were documented as objects; the console proxy failed on 204 responses (role changes, suspensions); a page did
not refresh after a 204; an architecture boundary (controller to persistence record); ten SpotBugs findings.

## Status by capability

| Capability | Implemented | Tested | Externally configured | Deployed |
|---|---|---|---|---|
| Accounts, Argon2id, lockout, sessions, revocation | yes | IdentityIT, product browser test | n/a | no (product not hosted) |
| Authenticator MFA (TOTP), recovery codes | yes | IdentityIT, product browser test | n/a | no |
| Single sign-on (Entra ID, Google, generic OIDC) | yes | OidcIT against a local OIDC provider | **no** (no app registration) | no |
| Organisations, invitations, switching, product roles, removal, suspension | yes | IdentityIT, product browser test | n/a | no |
| E-mail (verification, reset, invitations) | yes | IdentityIT (capture mode) | **no** (no SMTP) | no |
| Record signing, verification, rotation, revocation | yes | TrustIT, TrustCryptoTest | local key: yes on the demo host after deployment; **KMS: no** | demo: on the next deployment of this version |
| Decision records and replay | yes | TrustIT | n/a | demo: on the next deployment |
| OpenAI, Anthropic adapters; Gemini, Groq, Ollama | yes | contract tests (mock servers) | **no** (no keys) | demo uses the deterministic model only |
| Organisation-held AI keys, connectivity test, usage | yes | AiCredentialIT | n/a | no (product only) |
| Workspace screens (16) | 15 screens; facts and relationships are the memory entity pages | console unit tests, browser tests | n/a | demo: workspace screens without product settings |
| CI with images, scan, browser tests | yes | YAML validated; **not observed running** | GitHub: runs on push | n/a |
| Automatic reviewer-demo deployment | yes | scripts reviewed; **not executed** | **no** (AWS role, SSM document, GitHub variables) | no |

## Security review summary (self-review; no independent penetration test)

| Area | Controls in place | Residual risk |
|---|---|---|
| Authentication | Argon2id; uniform failures; lockout per account and address; TOTP with replay protection; session rotation at MFA; 5-minute tokens; revocation ≤ 15 s | No WebAuthn; per-address limits rely on the proxy's X-Forwarded-For (Caddy overwrites it) |
| Authorisation | Backend policy-as-data on every command; product roles are bundles (least-privilege defaults); a tenant administrator can grant and revoke permissions and custom roles (audited, versioned; V039); separation of duties unchanged; console hides controls only for convenience | The roles page has no browser test yet; policy changes are per tenant, with no cross-tenant template editor |
| Tenant isolation | Forced RLS on every tenant table (now including trust and AI-credential tables); identity schema reachable only by its own login; startup and readiness verification; cross-organisation tests | A platform administrator can create organisations but reads no tenant data; no break-glass access exists |
| Secrets | Versioned secret references; sealed TOTP seeds and AI keys (AES-256-GCM, bound to owner); tokens stored as SHA-256; no secret in Git, images or logs (`NoHardcodedSecretsTest`) | Demo secrets live in a file on the host (chmod 600); production needs a managed secret store |
| CSRF / XSS | SameSite cookies; console header and same-origin checks on every state change; CSP; React escaping | CSP allows `'unsafe-inline'` scripts (Next.js) |
| SSRF | Outbound HTTP only in the model client (configured hosts, HTTPS), webhook delivery (validated destinations) and OIDC (operator-configured issuers, HTTPS); ArchUnit rule | Discovery documents of a configured issuer are trusted |
| Injection | Explicit SQL with bind parameters; table names in signing are constants | — |
| Audit integrity | Hash-chained audit log; record signatures; replay | No external anchoring of the chain |
| Dependencies and images | Trivy image scan in CI (fixable CRITICAL fails); `npm audit` production dependencies clean (2026-11-17). **AP-4 (L1, 2026-12-08):** Trivy 0.57 on both final images: 0 HIGH or CRITICAL (including Java libraries); Trivy filesystem scan for secrets and misconfiguration: 0 findings; `npm audit` production: 0, all dependencies: 8 (1 critical, 7 moderate), all in development tooling that is not in an image | No OWASP Dependency-Check or other second Java scanner was run; scanner databases are point-in-time; the development-tooling findings are open |
| Containers | Non-root images; only the proxy publishes ports. **AP-4 (L1):** the hardened overlay adds read-only root filesystems, all capabilities dropped (one added back for the proxy), no-new-privileges, memory/CPU/process limits, an enumerated tmpfs for every writable path, and local-CA TLS; the console image no longer ships npm and both images apply OS package fixes. | The overlay is validated on one machine only; hosted container runtime, public TLS and secret delivery are not. Secrets still come from an env file. |
| Backup and recovery | Demo data is disposable. **AP-4 (L1):** encrypted backup, restore into a clean cluster and an independent verifier (migrations, forced RLS, audit chain, signatures, 17-table fingerprints) rehearsed on the product and demo databases; tampering detected (`BACKUP_AND_RESTORE.md`) | AES-CBC with HMAC (not AEAD), **same-host backups**, no schedule, no retention, no point-in-time recovery, no RPO/RTO claim, key in a local file. **Production still needs off-host backups and a managed key** |
| Monitoring | Health and readiness; deployment log; structured logs. **AP-4 (L1):** a local monitor with 16 alert rule families and a fault-injection suite (**18 of 18 cases pass in one uninterrupted run; all 16 families fire and resolve; 12 cases use real faults and five (HttpsSlow, DatabaseConnectionsHigh, CertExpiringSoon, DiskLow, MemoryHigh) use lowered thresholds**) | Alerts are written to local files only: **no notification channel, no external uptime monitoring, no log retention**; the monitor runs on the host it watches |

## Before the product can be hosted

1. A production host (not the 4 GiB demo instance), a managed secret store, backups with a tested restore, monitoring
   and alerting.
2. An SMTP service, at least one SSO registration, and a KMS key for signing.
3. Live AI: provider keys, an approved spend, the P5-AC-02 evaluation, provider terms re-verified.
4. An independent security review or penetration test.
5. Product-owner acceptance of Phase 5 and of this evolution.
