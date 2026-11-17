# Production readiness (2026-11-18)

**The authenticated product is not production-ready and is not hosted.** It is implemented and tested in isolated
environments. The public reviewer demonstration is the only deployed environment, with fictional data only. Passing
tests are evidence of behaviour, not a security certification.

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
| Authorisation | Backend policy-as-data on every command; product roles are bundles; separation of duties unchanged; console hides controls only for convenience | Role bundles are fixed in code |
| Tenant isolation | Forced RLS on every tenant table (now including trust and AI-credential tables); identity schema reachable only by its own login; startup and readiness verification; cross-organisation tests | A platform administrator can create organisations but reads no tenant data; no break-glass access exists |
| Secrets | Versioned secret references; sealed TOTP seeds and AI keys (AES-256-GCM, bound to owner); tokens stored as SHA-256; no secret in Git, images or logs (`NoHardcodedSecretsTest`) | Demo secrets live in a file on the host (chmod 600); production needs a managed secret store |
| CSRF / XSS | SameSite cookies; console header and same-origin checks on every state change; CSP; React escaping | CSP allows `'unsafe-inline'` scripts (Next.js) |
| SSRF | Outbound HTTP only in the model client (configured hosts, HTTPS), webhook delivery (validated destinations) and OIDC (operator-configured issuers, HTTPS); ArchUnit rule | Discovery documents of a configured issuer are trusted |
| Injection | Explicit SQL with bind parameters; table names in signing are constants | — |
| Audit integrity | Hash-chained audit log; record signatures; replay | No external anchoring of the chain |
| Dependencies and images | Trivy image scan in CI (fixable CRITICAL fails); `npm audit` production dependencies clean (2026-11-17) | No OWASP Dependency-Check for Java beyond the image scan |
| Containers | Non-root images; only the proxy publishes ports | No container memory limits |
| Backup and recovery | Demo data is disposable | **No backups or tested restore for the product**: a prerequisite of production |
| Monitoring | Health and readiness; deployment log; structured logs | No alerting, uptime monitoring or log retention configured |

## Before the product can be hosted

1. A production host (not the 4 GiB demo instance), a managed secret store, backups with a tested restore, monitoring
   and alerting.
2. An SMTP service, at least one SSO registration, and a KMS key for signing.
3. Live AI: provider keys, an approved spend, the P5-AC-02 evaluation, provider terms re-verified.
4. An independent security review or penetration test.
5. Product-owner acceptance of Phase 5 and of this evolution.
