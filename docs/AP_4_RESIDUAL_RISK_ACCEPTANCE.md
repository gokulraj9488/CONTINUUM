# AP-4 residual risk register for product-owner review

Prepared 2026-12-08 for the product owner. **This document records risks; it does not record acceptance.** No risk below has been accepted, and nothing here has been signed. Acceptance, rejection or deferral is the product owner's decision, to be entered in the fields provided. Engineering recommendations are labelled as recommendations, not decisions.

Scope: the L1 local production-like validation of CONTINUUM (one developer machine, synthetic data, ₹0). The L2 hosted-production level has not been attempted. Accepting these risks would not make the product production-ready; several of them must be resolved, not accepted, before real customer data is hosted.

Rating: **Impact** and **Likelihood** are engineering judgements for a hosted deployment with real data (not measured values). Severity of consequence: High / Medium / Low.

## Register

| ID | Risk | Evidence and current state | Impact if it occurs | Needed to close (not done) | Engineering recommendation | Owner decision |
|---|---|---|---|---|---|---|
| R-01 | **Backups live on the same host as the database.** A disk, host or account loss destroys data and backups together. | `BACKUP_AND_RESTORE.md`: backups, source and restore target all on one machine. | High | Off-host, scheduled, retained copy with a restore drill; a second failure domain. | Must be resolved before any real data. Not acceptable for production. | ☐ Accept ☐ Reject ☐ Defer to L2 |
| R-02 | **Backup encryption is AES-256-CBC with HMAC-SHA256 (encrypt-then-MAC), not an authenticated cipher mode**, assembled from `openssl` commands and not independently reviewed. Master key is a local file. | MAC checked before decrypt; tamper, wrong-key and flipped-byte cases were refused in rehearsal. | Medium | Independent review, or replacement by a reviewed AEAD tool; managed key with rotation. | Replace before production. Acceptable for local demonstration only. | ☐ Accept ☐ Reject ☐ Defer to L2 |
| R-03 | **No alert is delivered to anyone.** The monitor writes local files only; it runs on the host it monitors. | Fault suite shows alerts fire and resolve; no email, chat, pager or external check exists. | High (an outage or integrity failure goes unnoticed) | A notification channel and an external uptime check, tested end to end. | Must be resolved before hosting. | ☐ Accept ☐ Reject ☐ Defer to L2 |
| R-04 | **Eight development-dependency audit findings** in the console (1 critical, 7 moderate: `cross-spawn`, `minimatch`, the `@typescript-eslint` chain). They are in lint tooling, not in any image. `npm audit --omit=dev` reports 0. | `npm audit` 2026-12-08; Trivy on both images: 0 HIGH or CRITICAL. | Low for the running product; Medium for developer machines and CI | Upgrade or replace the affected tooling; re-audit. | Fix in the next maintenance change; low urgency. | ☐ Accept ☐ Reject ☐ Defer |
| R-05 | **Content Security Policy allows `'unsafe-inline'` scripts** (a Next.js limitation). | Noted since the 2026-11-18 review; unchanged. | Medium (weakens XSS defence in depth; React escaping and same-origin checks remain) | Nonce-based CSP and testing. | Plan a nonce-based CSP before hosting. | ☐ Accept ☐ Reject ☐ Defer |
| R-06 | **No independent security review or penetration test.** All review so far is the engineering team's own, with automated scanners. | `AP_2_SECURITY_REVIEW.md`, `PHASE2_SECURITY_REVIEW.md`, scans in `AP_4_HARDENED_STACK.md`. | High (self-review misses what an outsider finds) | An external review of the code, the deployment and the cryptographic design. | Required before real data. | ☐ Accept ☐ Reject ☐ Defer to L2 |
| R-07 | **No manual accessibility or usability testing.** Only an automated axe-core scan (0 violations on 18 pages after fixes) was run. No keyboard-only, screen-reader or user sessions; P3-AC-09 remains waived. | `console/e2e/24-accessibility.spec.ts`. | Medium (WCAG 2.1 AA conformance, NFR-14, is not established) | Manual audit and at least one moderated usability session. | Do before onboarding users. | ☐ Accept ☐ Reject ☐ Defer |
| R-08 | **No live Entra (or other external identity provider) validation.** OIDC is tested only against a local provider. | `AP_3_ENTRA_VALIDATION.md`; PENDING EXTERNAL ACCESS. | Medium (real-tenant behaviour such as claims, consent and token lifetimes is unobserved) | An app registration and a test tenant. | Validate before offering SSO. | ☐ Accept ☐ Reject ☐ Defer to L2 |
| R-09 | **No remote CI verification.** The workflows exist but have never been observed running on GitHub; AP-4 work is uncommitted. | `.github/workflows/ci.yml`, `deploy.yml` unexecuted; no authenticated GitHub client. | Medium (the gate that protects releases is unproven) | Commit, push with authorisation, observe a green run. | Do before relying on CI. | ☐ Accept ☐ Reject ☐ Defer |
| R-10 | **No hosted deployment.** Nothing runs outside one machine: no public TLS, DNS, managed secrets or KMS, no availability design exercised. NFR-07 (availability) is not established. | L2 is unfunded (₹0) and not started. | High | A funded, approved hosted environment and its own validation. | This is the L2 programme, not a residual risk to accept for L1 closure. | ☐ Acknowledge |
| R-11 | **No live AI provider validation.** Provider adapters are tested against mock servers; no real model, quality, cost or terms review. | `AI_PROVIDER_ARCHITECTURE.md`; deterministic model only. | Medium | Provider keys, approved spend, the P5-AC-02 evaluation. | Keep AI disabled in any hosted deployment until validated. | ☐ Accept ☐ Reject ☐ Defer to L2 |
| R-12 | **No off-machine disaster recovery.** If the machine is lost, so are the repository's uncommitted AP-4 work, the volumes and the backups. | Working tree is uncommitted; no remote copy has been pushed (not authorised). | High | A pushed remote and off-host data copies. | Authorise a commit and a remote copy of the source at least. | ☐ Accept ☐ Reject ☐ Defer |

## Other limitations the owner should know (not on the requested list)

- Only one stack ran at a time on a 7.4 GB host; under memory pressure API calls took 10 to 70 s and test timeouts were scaled (`E2E_TIMEOUT_SCALE=4`). Performance figures are in `AP_4_PERFORMANCE_MEASUREMENTS.md` and are not capacity claims.
- Secrets reach the containers from an env file, not a secret store.
- The application's own per-tenant verification endpoints were not run on restored data in the hardened rehearsals.
- Image builds use `apk upgrade` (not reproducible); images are not pinned by digest.
- No point-in-time recovery, backup schedule or retention policy.
- Five monitoring rule families (HttpsSlow, DatabaseConnectionsHigh, CertExpiringSoon, DiskLow, MemoryHigh) were proven only at lowered thresholds; see `AP_4_FINAL_VALIDATION_REPORT.md`.

## Owner review block (to be completed by the product owner only)

| Field | Entry |
|---|---|
| Reviewed by (name, role) | |
| Date of review | |
| Risks accepted (IDs) | |
| Risks rejected, to be fixed first (IDs) | |
| Risks deferred to L2 (IDs) | |
| Conditions or comments | |
| Signature | |

Until this block is completed by the product owner, **no residual risk is accepted**.
