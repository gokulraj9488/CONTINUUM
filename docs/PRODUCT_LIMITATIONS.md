# Product limitations

> **Update, 2026-12-17.** The product now also runs as a free acceptance environment with synthetic data, and CI runs on
> GitHub Actions. Statements below that nothing is hosted or that no CI run was observed describe 2026-12-13. The limits
> of the hosted site are in [REVIEWER_GUIDE.md](REVIEWER_GUIDE.md). It is still not production-ready.

Written for the product owner, presenters and client evaluators. This is the complete, plain list of what CONTINUUM
does not do, does only partly, or has not been shown to do, as of the product freeze on 2026-12-13. It is drawn from
[AP_4_REQUIREMENTS_TRACEABILITY.md](AP_4_REQUIREMENTS_TRACEABILITY.md) (statuses are copied, never upgraded here) and
[AP_4_RESIDUAL_RISK_ACCEPTANCE.md](AP_4_RESIDUAL_RISK_ACCEPTANCE.md).

## 1. What the evidence covers

- **Local only.** Every test result comes from one development machine (7.4 GB RAM, Windows, Docker Desktop) with
  synthetic data. No CI run has been observed; nothing is hosted; no independent security review, penetration test,
  accessibility audit or usability study has been done.
- **Not production-ready.** CONTINUUM is complete within its documented product scope for demonstration and evaluation.
  It has not been operated for real users or real data, and it must not be described as production hosting.

## 2. External dependencies and validations pending

These are built and tested against stubs or local substitutes. The real counterpart needs access, keys, people or money
this project does not have (budget ₹0).

| Area | What exists | What is pending |
|---|---|---|
| AI providers (FR-C-05, FR-E-01/02/04, NFR-05, NFR-11, ADR-007/020/021/033) | Adapters for Gemini, Groq, Ollama, OpenAI and Anthropic, tested against mock servers; a deterministic in-process stub used everywhere | No live model call ever made; no provider approved; the evaluation over 200 findings (P5-AC-02) and the reviewer rating (P5-AC-08) not run. The product works fully without AI |
| Microsoft Entra ID (AP3-R5a/b, ADR-032) | Read-only snapshot source, tested against an in-process HTTP stub | A real tenant and app registration; the scheduled sync is implemented and verified against the stub only (never against a real directory) |
| Single sign-on, e-mail, key management (ADR-030) | OIDC against a local provider; e-mail in capture mode; KMS signer against a fake | Real SSO registration, SMTP and KMS |
| Data residency (NFR-13, ADR-013) | AI requests are routed only to models in the tenant's region, otherwise refused (tested) | Pinning the tenant's data to a region needs a chosen cloud and regions |
| Availability (NFR-07) | Restart and recovery behaviour shown locally | Needs a hosted deployment and observed uptime |
| CI (AP3-CI) | Workflows exist in `.github/workflows` | Never observed running; nothing pushed since checkpoint 496925b |
| Usability (P3-AC-09 / P4-AC-09) and accessibility (NFR-14) | Automated axe scan (0 serious or critical violations on the scanned pages, 2026-12-13, after fixing unlabelled form fields that the scan found) | No manual accessibility audit, no keyboard or screen-reader test, no user session |
| Risk acceptance (AP4-RISK) | The residual-risk register | The product owner's written decisions |
| Encryption at rest and keys (NFR-09) | AES-256-GCM sealing of tenant data under per-tenant keys derived from the master key (tested); TLS with a local certificate authority | Database disk encryption, publicly trusted TLS and a key-management service, all of which come with a host |
| Observability (NFR-10) | Per-tenant metrics, trace observations and structured logs (tested in-process); OTLP export available but off by default | A trace collector, external monitoring and a notification channel |

## 3. Partly implemented

| ID | What is missing |
|---|---|
| FR-X-03 Real-system connectors | Only Entra (against a stub); no HRIS or ticketing connector |
| NFR-04, NFR-06, NFR-08 Performance and scale | Measured once on one machine; no soak, load or hosted measurement. AP-4 measurements are local response times, not capacity claims ([AP_4_PERFORMANCE_MEASUREMENTS.md](AP_4_PERFORMANCE_MEASUREMENTS.md)) |
| ADR-006 Audit anchoring | The audit hash chain is verified; anchoring its head outside the system is not built |
| ADR-012 Tenancy tiers | Pooled row-level security and per-tenant derived data keys verified; no dedicated tier |
| Backups (AP4-L1-BACKUP) | Encrypted backup and restore rehearsed and verified independently (every application table compared, including stored evidence bytes), but on the same host, AES-CBC with HMAC (not an authenticated mode, not reviewed), no schedule or retention |
| Monitoring (AP4-L1-MONITOR) | Alerts fire and resolve locally; nobody is notified; all 16 rule families fired and resolved on 2026-12-08, five only at lowered thresholds; in the 2026-12-13 rerun on an overloaded host, OutboxBacklog fired but its resolution was not observed (a real backlog: see "Background processing after a crash" below); the final rerun on 2026-12-14 passed 18 of 18 |
| Background processing after a crash | The outbox worker holds a 5-minute lease (`continuum.outbox.lock-duration`) on the events it has claimed. If the API is killed or stopped while holding claims, those events, and later events of the same partition (ordering is kept per partition), wait until the lease expires: up to about 5 minutes of delay, then they are processed (no loss). Observed in the fault test of 2026-12-14 (17 claims orphaned by the crash case; the OutboxBacklog alert correctly reported the delay and resolved once the leases expired). One API instance only |
| Security scans (AP4-L1-SCANS) | One dependency scanner; 8 development-tooling npm findings open; no DAST; CSP allows `unsafe-inline` |

## 4. Not implemented (by decision)

| ID | Why |
|---|---|
| FR-X-04 Write-back to external systems | Priority C; the connector contract is read-only by design |
| AP3-R5c Scheduled Entra sync | Implemented 2026-12-15 and verified against the stub (off by default; deployment switch `continuum.assurance.entra.scheduled-sync.enabled`, then a per-organisation schedule). Not run against a real directory |
| AP4-PERF Performance measured in AP-4 | Superseded: local measurements exist ([AP_4_PERFORMANCE_MEASUREMENTS.md](AP_4_PERFORMANCE_MEASUREMENTS.md)); no load or soak test was run, by design, on the small host |

Non-goals NG-01 to NG-09 (for example replacing the customer's GRC system, or acting as a SIEM) are out of scope and
confirmed absent.

## 5. Limits of the features added at the product freeze

| Feature | Limit |
|---|---|
| GRC file import (FR-M-12) | CSV or JSON file only, no live GRC connector. The file is kept as encrypted evidence (FR-M-11) and can be downloaded again; it is deleted only by a data-subject erasure that covers it. Imported facts are ASSERTED by the importing person, never OBSERVED. A row or attribute removed from a later file is **not retracted**. 512 KB and 500 records per file. Personal-data attributes are refused |
| Investigation templates (FR-I-14) | Per tenant; none shipped. A template holds no account and at most one high or critical action. Retiring creates a new version; nothing is deleted |
| Periodic re-verification (FR-I-13) | Read-back verification only (a person cannot re-attest on a schedule). Checks run through the background worker, so a stopped or sleeping application delays them |
| PDF export (FR-I-15) | A rendering of the JSON export, which stays authoritative. Not signed, not PDF/A. Characters outside Latin-1 appear as "?" |
| Dashboard tiles (FR-A-04) | Read existing endpoints with the viewer's rights; "actions past their due date" is the SLA measure (no separate SLA configuration). The second tile row is checked by the browser test `e2e/26-final-features.spec.ts` (see the release readiness report for its run) |
| API gateway key | Only needed where the API's address is public (Render Free). It hides the API from anyone without the key, but it is a shared secret, not a network boundary |

## 6. Render Free showcase limits

See [RENDER_FREE_LIMITATIONS.md](RENDER_FREE_LIMITATIONS.md). In short: services sleep after 15 minutes, the free
database expires after 30 days and has no backups, there is no persistent disk, memory is 512 MB per service, and it is
a showcase with synthetic data, never production hosting. It is prepared but not deployed.
