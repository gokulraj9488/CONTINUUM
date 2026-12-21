# Changelog

All notable changes to CONTINUUM. Dates are in ISO format. This project has no released version yet; Phase 2 is
conditionally accepted and Phase 3 is accepted (2026-11-14) with a documented product-owner waiver of P3-AC-09 (no independent usability session). Phase 4 is accepted (2026-11-15) with a documented product-owner waiver of P4-AC-09 and deferred additive backend improvements. Phase 5 is implemented (2026-11-16) and awaits acceptance. Section versions below are **specification** versions; the build version in
`pom.xml` (0.1.0-SNAPSHOT) is separate.

## [Unreleased] - Final product completion and freeze (2026-12-13; L1, not a release, nothing hosted)

Completes the documented product scope. Verified locally with synthetic data at ₹0. Live AI, live Entra, SSO, remote CI,
hosting and independent review remain pending external access. Nothing here makes the product production-ready.

### Removed and fixed (2026-12-21; working tree, not committed)

- Removed the end-to-end scenario feature from the product: the `scenario` module and its endpoints, the `/scenario` page, navigation entry, dashboard banner and landing redirect, proxy rules, tests and the two unified-demonstration documents. V043 stays in the migration history (its schema and the two unused permission codes remain); no tenant data is touched. A manual browser walkthrough is in `docs/MANUAL_END_TO_END_WALKTHROUGH.md`.
- Dashboard `BACKEND_TIMEOUT`: the work queue no longer asks the API for every investigation, timeline and approval request at once (at most four calls in flight, same data flow). The dashboard also no longer makes the scenario request.

### Added: reversible organisation archive (2026-12-21; branch feature/archive-organisation, not merged, not deployed)

- Platform administrators can archive (and restore) one explicitly designated organisation: it leaves the organisation picker, access tokens and invitations are refused, and nothing is deleted. Only organisations named in `continuum.identity.archivable-organisations` (empty by default) can be archived, and only when the typed identifier matches, a reason is given and the caller is its only member.
- V044 adds `archived_at`, `archived_by` and `archive_reason` to `identity.organisation` (existing rows unchanged). Events `ORGANISATION_ARCHIVED` / `ORGANISATION_RESTORED`. Endpoints `POST /api/v1/identity/organisations/archive|restore`; console control on the organisation page.
- Tests: `OrganisationArchiveGuardTest` (unit), `IdentityIT` archive test (CI). Doc: `docs/ORGANISATION_ARCHIVE.md`.

### Added for a hosted acceptance deployment (2026-12-16; branch deploy/render-full-product, prepared, not applied)

- `ops/render/render-product.yaml`: Render Free blueprint for the full product (two web services; the database is a Neon Free project). Live AI and scheduled Entra sync stay off; synthetic data only.
- `ops/render/generate-product-secrets.sh`, `ops/render/init-neon-roles.sh` (with a rolled-back `--check` dry run), `docs/RENDER_NEON_PRODUCT_DEPLOYMENT.md`.
- Console: the session cookie's `Secure` attribute is forced on behind a TLS proxy or when `CONSOLE_PUBLIC_BASE_URL` is https (`cookieSecure`, 5 tests; console tests now 76).

### Fixed during owner acceptance (from 2026-12-15; in the source, not yet in an image)
- **"The CONTINUUM API cannot be reached" although the organisation was created.** The console gave up after 20 s and
  reported every failure with that text. Timeouts (`BACKEND_TIMEOUT`), lost connections (`BACKEND_CONNECTION_LOST`) and
  an unreachable API (`BACKEND_UNAVAILABLE`) are now distinct and logged without personal data. Creating an
  organisation has its own 90 s limit. After an unknown outcome the console looks for the organisation and never
  resends the request. A slow API no longer signs a person out. Organisation creation that fails part-way is reported
  and is finished by repeating it; before, its identifier was blocked for good. The API logs the time of each step.
  Why the observed creation took 20 s is not established.
- **BUG-06 authenticator for privileged roles (owner decision 2026-12-15).** Platform administrators and anyone whose
  organisation policy allows approval, risk acceptance, assurance review or administration (members, policy,
  integrations, credentials, AI settings, retention, holds, erasure) must use an authenticator; ordinary roles are not
  forced. Checked at sign-in (password and single sign-on) and at every access-token mint, so a role granted later takes
  effect within 5 minutes; sticky once set. `PrivilegedAccess`, `IdentityIT` (+1), `console/tests/mfa-policy.test.ts`.
  See `docs/MFA_POLICY.md`.
- **BUG-01** `/demo` is a 404 in the full product. **BUG-02** the session endpoint answers 401 without a session.
  **BUG-05** the import card no longer says the file's content is not kept.
- **Security updates.** OpenTelemetry 1.67.0 (CVE-2026-118259, `pom.xml` override of the Boot-managed 1.62.0) and npm
  overrides for `cross-spawn` (7.1.2) and `typescript-eslint` (8.76.0, `minimatch` 11) clearing all eight development
  advisories (`npm audit`: 0).

### Added
- **FR-I-13 Periodic re-verification.** A read-back verification requirement may be checked again every N days, M times
  after closure. If the result still holds, nothing changes. If the result drifts, the investigation reopens by rule and the
  original closure is kept. A reopening by a person makes the scheduled check a no-op. Console: "When to check" on the
  requirement form. `PeriodicReverificationIT` (4).
- **FR-I-14 Investigation templates.** Migration V037 (`investigation.template`: append-only, versioned, RLS) and policy
  rules 381 to 387 (analyst and tenant administrator manage, auditor reads, AI actor denied). Endpoints
  `/api/v1/investigation-templates` (create, new version, list, get) and
  `POST /api/v1/investigations/{id}/template-applications`. Applying a template creates ordinary actions and
  requirements under the usual rules: a high-impact action still needs an approver, and nothing is verified. A template
  cannot carry an account or loosen independence. Console: Investigations → Templates, and "Apply a template".
  `InvestigationTemplateIT` (5).
- **FR-I-15 PDF export.** `GET /api/v1/investigations/{id}/export/pdf` (Apache PDFBox 3.0.8, Apache-2.0) renders the
  evidentiary record with its content hash, under the same authorisation as the JSON export. The JSON export remains
  authoritative. Console: "Export PDF" on the Audit tab. `InvestigationPdfExportIT`.
- **FR-M-12 GRC file import.** `POST /api/v1/memory/imports` takes a CSV or JSON file of obligations, policies,
  controls and risks, and supports a dry run. Each value becomes an ASSERTED fact by the importing person, citing the
  file (kept as encrypted evidence since FR-M-11 below) and its row. Re-importing the same file changes nothing. The whole file is
  refused if one row is invalid, and personal-data attributes are refused. Console: Memory page. `GrcImportIT` (4).
- **FR-I-01 Manual investigation and further findings.** `POST /api/v1/investigations` without `findingId` opens an
  investigation with a title (1 to 200 characters), an optional hypothesis and priority, and no finding.
  `POST /api/v1/investigations/{id}/findings` links a further finding: linking it again changes nothing, a finding
  already in another investigation is refused (`FINDING_ALREADY_INVESTIGATED`), and a closed investigation is refused.
  Same permissions as before (`investigation.create`, `investigation.update`; the AI actor is denied both). Console:
  "New investigation" on the list and "Link a finding" on the Overview tab. `ManualInvestigationIT`.
- **FR-I-05 Scheduled verification timing.** A verification requirement may say "check at time T, not before"
  (`{"kind":"scheduled","at":…}`, later than now and at most 366 days ahead, any method). A read-back runs by itself at
  T, or when the action is claimed if that is later (`investigation.verification_due` outbox event; `VERIFICATION_DUE_AT`
  recorded). Running or attesting early is refused (`VERIFICATION_NOT_DUE`). Templates cannot carry a fixed date
  (`TEMPLATE_TIMING_SCHEDULED`). Console: "At a set time" on the requirement form. `ScheduledVerificationIT` (3).
- **FR-M-11 Memory evidence content (closes the Phase 1 evidence-content gap for memory evidence).** Migration V038:
  `memory.evidence` gains the `RETAINED` kind (`content_type`, `size_bytes`, hash computed by CONTINUUM,
  `hash_verified` true) beside `REFERENCE_ONLY`; new `memory.evidence_content` holds the bytes sealed with AES-256-GCM
  (same key reference as assurance evidence; AAD binds tenant, evidence and hash). The app role can only insert; the
  payload role reads; the eraser role deletes during a data-subject erasure (`memory.erase_evidence_content`); the table
  is otherwise append-only. Endpoints `POST /api/v1/memory/evidence/files` (PDF, PNG, JPEG, text, CSV, JSON; up to
  4 MiB; type checked against the bytes) and `GET /api/v1/memory/evidence/{id}/content` (re-verifies the hash, audited,
  409 on altered, erased or reference-only evidence). New action `memory.evidence.content.read` (policy rules 388 to
  393: human analyst, action owner, verifier, auditor, tenant administrator; AI actor denied). The GRC import now keeps
  its file. `DatabaseSecurityVerifier` checks the app role cannot read either sealed table. Console: "Keep the file" in
  the evidence picker, "Download" on the Evidence page and in the evidence dialog. `MemoryEvidenceContentIT` (4).
- **FR-A-04 Dashboard.** A second row of tiles: closed without verification, actions past their due date, outdated
  conclusions, connector health.
- **FR-C-08 Scheduled polling.** `ConnectorPollScheduler` polls every ACTIVE source on
  `continuum.connectors.poll-interval` (default 15 minutes; `continuum.connectors.polling-enabled=false` turns it off),
  as the integration system process, so state facts are refreshed with no person or event involved.
  `ScheduledConnectorPollingIT`, `ConnectorScheduleDefaultsTest`.
- **FR-I-10 Reopen by rule on a contradicting event (ADR-019 revised).** When a closed investigation's condition is
  observed again, the investigation reopens by rule (`REOPENED_BY_RULE`, the closure kept) instead of only opening a
  new episode. `SignatureCriteriaEvidenceIT`.
- **FR-A-02 Tenant roles and permissions.** Migration V039 (`platform.policy.manage`, custom roles `custom_…`, a database
  guard that no rule may name the AI actor or give a system role a custom role). `GET /api/v1/platform/policy`,
  `POST /api/v1/platform/policy/changes` (grant and revoke with a reason; publishes the next insert-only policy version)
  and `PUT /api/v1/platform/actors/{actorId}/custom-roles`. The tenant administrator's own administration permissions
  are locked. Console: Settings → "Roles and permissions", and "Custom roles" on Members. `TenantPolicyAdministrationIT`.
- **FR-A-03** `ConfigurationAuditIT`: source registration, source state change and member role change are each audited
  once, and the chain verifies.
- **FR-I-06 Two-person verification.** The `TWO_PERSON` independence rule, previously refused, is now enforced for the
  attestation methods. The first VERIFIED attestation is recorded as INCONCLUSIVE (`AWAITING_SECOND_PERSON`). A second,
  different person who did not claim the action must also attest VERIFIED. A FAILED attestation counts at once. A
  read-back cannot use the rule. `VerificationIndependenceIT` (2 new tests). Console: the option on the requirement form.
- **FR-I-09** `InvestigationControlsIT.duplicateSupersededAndNotApplicableClosuresKeepTheirReasonAndReference`: the three
  closures tested through the service, not only the state machine.
- **FR-I-12 Draft action descriptions.** AI capability `DRAFT_ACTIONS` (template `draft_actions/v1`, migration V040):
  on request, a cited draft of proposed actions, completion checks and open points. It creates no action and changes no
  state. Console: "Draft action descriptions" on the Actions tab. `EnrichmentPipelineIT`, `EnrichmentNeverChangesStateIT`.
- **FR-X-05 Investigation webhooks.** Migration V041 (`webhook_subscription.event_kinds`); a subscription may receive
  `FINDING`, `INVESTIGATION` or both (default `FINDING`, the earlier behaviour). Investigation state changes are sent as
  signed CloudEvents `com.continuum.investigation.changed` without title, reason or tenant. `WebhookDeliveryIT`.
- **NFR-09 Per-tenant data keys.** New tenant data is sealed under a key derived per tenant by HKDF-SHA256 from the
  master key (`TenantKeys`; key versions carry a derived-key marker). Raw payloads, assurance evidence, memory evidence
  content, the subject vault and AI credentials use it. Values sealed earlier still open under their master version;
  nothing stored is rewritten. TOTP seeds stay under the master key (they belong to a person, not a tenant).
  `TenantKeysTest` (RFC 5869 vector), `PayloadCipherTest`.
- **NFR-10 Per-tenant observability.** Rule evaluation timer and duplicate counter per rule, outcome and tenant; AI
  invocation and cost meters gain a tenant tag; each tenant transaction is an observation (trace span), and logs carry
  `tenantId` in the MDC. The OpenTelemetry tracing bridge and OTLP exporter are included, but nothing is exported
  unless `MANAGEMENT_OPENTELEMETRY_TRACING_EXPORT_OTLP_ENDPOINT` is set. `ObservabilityIT`.
- **Render Free showcase preparation (not deployed).** The opt-in `ApiGatewayKeyFilter`: when
  `continuum.security.gateway-key-ref` is set, the API answers only requests carrying the console's gateway key, except its
  health probes. The console sends the key from its server (`CONSOLE_API_GATEWAY_KEY`). The public demonstration start now
  honours `CONSOLE_DEMO_ACCESS_CODE`. Added `ops/render/render.yaml` (free plans only; secrets entered by hand or
  generated by Render), `generate-render-secrets.sh` and `init-db-roles.sh` (with a CREATEROLE pre-flight).
- Tests that close verification gaps:
  - `RelationshipSemanticsIT` (FR-M-08: direction, type, no value, validity interval, readable from either end);
  - `NoVectorStoreTest` (ADR-004, and ADR-003 no graph database);
  - `ResidencyRoutingIT` (NFR-13 AI routing half);
  - an `IdentityIT` assertion that a member role change is audited (FR-A-03);
  - `ApiGatewayKeyFilterTest`;
  - `console/e2e/26-final-features.spec.ts`.
- Documentation set for the freeze: the final overview, user guide, feature catalogue, limitations, architecture,
  domain model, data model and flows, API reference, security and trust, local setup, demo runbook, troubleshooting,
  release readiness, client presentation guide, demo script, FAQ, and the Render Free guide, limitations, environment
  variables, database and backup, and assessment documents.

### Changed
- `ActionService.request`, `VerificationService.define` and `EvidenceService.register` were split into validation and a
  "within" step, so that compound commands (template apply, GRC import) reuse exactly the same rules in one transaction
  and one audit record. Behaviour is unchanged.
- `docs/api/openapi.json` regenerated: ten operations added (the seven above, `linkInvestigationFinding`,
  `registerEvidenceWithContent` and `getEvidenceContent`), `EvidenceView` gains `contentType` and `sizeBytes`, and the
  `createInvestigation` and `registerEvidence` summaries were updated; none removed.
- API schema names are now unique: two request records were both named `LinkFindingRequest`, so the generated document
  described the assurance "link finding" body with the investigation one (caught by `OpenApiContractIT`). The
  investigation record is now `InvestigationFindingLink`, and four older collisions in the identity, organisation and
  demo controllers (visible only in those profiles' runtime document) got explicit `@Schema` names. The JSON on the wire
  is unchanged. `ApiSchemaNamesTest` fails the build if two types ever publish under one schema name again.
- `PeriodicReverificationIT` used `scheduled` as its example of an unsupported timing kind; it now uses an unknown kind,
  because `scheduled` is supported (FR-I-05 above).
- Console truthfulness fixes: a read-back requirement offers only "Run verification now" (an attestation there was always
  refused); "Ask to allow an attestation" appears only where the backend would accept it; the Audit tab shows a note
  instead of the export buttons to sandbox and product roles that cannot export; an approval decision cannot be submitted
  without its (already mandatory) justification; the tour's review step now says "the person who submitted the assessment cannot review it"
  (it said "the person who ran the test"; the enforced rule is `SELF_REVIEW` on the submitter).
- `NoRawPayloadAccessInIntelligenceTest` allows `memory/persistence/EvidenceContentStore.java`, the memory counterpart
  of `PostgresEvidenceStore`, to name the payload connection (it reads sealed memory evidence bytes, which the
  application role cannot read). Every other class is still checked.
- `docs/api/openapi.json` regenerated again: three operations added (`/platform/policy`, `/platform/policy/changes`,
  `/platform/actors/{actorId}/custom-roles`); `SubscribeRequest` and `SubscriptionView` gain `events`. None removed.
- Console: the dashboard's second-row counts moved into `lib/workqueue.ts` (`unverifiedClosures`, `overdueActions`) with
  unit tests; behaviour unchanged. The webhook list now uses the API's real field names.
- `docs/AP_4_REQUIREMENTS_TRACEABILITY.md`: the rows above were rewritten with their tests, and the statuses were
  mapped to the final-mandate vocabulary.

### Fixed
- First start on a fresh database volume could fail with `service "db-roles" didn't complete successfully: exit 2`. The
  Postgres healthcheck (`pg_isready -U postgres -d continuum`) used the Unix socket, which the image's temporary
  initialisation server also answers on, so Compose could report the database healthy before it accepted TCP connections;
  `db-roles` then connected to `postgres:5432` and was refused. The healthchecks in `docker-compose.yml`,
  `ops/demo/docker-compose.demo.yml` and `ops/product/docker-compose.product.yml`, and the readiness loop in
  `ops/backup/rehearse-restore.sh`, now use `-h 127.0.0.1` (TCP only answers once initialisation has finished). Seen twice in
  two hardened demo runs on 2026-12-13; no security setting changed.
- Accessibility (NFR-14): form labels were not tied to their controls. `Field` rendered a `<label>` without `for` unless the
  caller passed `htmlFor`, which about 60 fields did not (axe-core reported `select-name`, critical, on `/memory`; the
  others sit in forms the scan does not open). `Field` now generates an id for its single control when none is given,
  and links its hint with `aria-describedby`; covered by `console/tests/field-label.test.ts`.
- Demo bar: choosing the person who is already acting reloaded the page for nothing (and, in the browser tests, the late
  reload cancelled the next navigation with `net::ERR_ABORTED`). It now does nothing.
- `ops/backup/verify-db.py` fingerprinted 17 hand-picked tables, which did not include the stored evidence bytes
  (`memory.evidence_content`, `assurance.evidence_content`) or any table added since V035. It now fingerprints every base
  table of the nine application schemas, read from the catalogue; `rehearse-restore.sh` expects V041 by default; it also
  chooses a Python that actually runs (on Windows `python3` can be the Microsoft Store stub, which stopped the rehearsal).
- **Gateway key (Render showcase): the API refused the console's correct key.** `ConfiguredSecretProvider` decodes every
  secret value from Base64, and `ApiGatewayKeyFilter` compared the request header with those decoded bytes read as text,
  so the value the console sends (the same configured string, linked in `ops/render/render.yaml`) never matched: on Render
  every console call would have been answered 404 and the demonstration could not start ("not available on this
  installation"). Found by the 512 MB / 0.1 CPU rehearsal on 2026-12-13. The filter now decodes the header exactly as the
  secret is decoded and compares the bytes in constant time; a key must still be at least 24 bytes (32 Base64
  characters). `ApiGatewayKeyFilterTest` now uses the real provider (its fake held raw bytes, which hid the defect) and
  covers a Render-style generated value, a hex value and the decoded-as-text form that must be refused.
- Key and secret generators kept a carriage return in some values when run from Git Bash on Windows, whose `openssl`
  ends lines with CRLF: `tr -d '\n'` removed only the line feed. Found in the Render rehearsal of 2026-12-13
  (`render-secrets.env` held two values ending in CR). `ops/render/generate-render-secrets.sh`,
  `ops/demo/generate-demo-keys.sh`, `ops/product/generate-product-keys.sh`, `ops/deploy/ensure-env.sh`,
  `ops/presenter/start-demo.sh` and the IV in `ops/backup/backup.sh` now strip `\r` as well. Compose already trimmed
  the CR, so the local stacks were not affected; a value pasted into a hosting dashboard could have been.
- `ops/monitoring/fault-test.py`: waits (bounded, five single readings) for one clean reading before its three-cycle
  baseline, so a stack that was just restarted is not reported unhealthy; and accepts `--set threshold=value` for every
  case (a case that lowers a threshold still overrides it). Used on 2026-12-13 with `http_timeout_s=20` and
  `latency_warn_ms=20000` because the 7.4 GB host had 100 to 250 MB free and one HTTPS reading in a few exceeded 5 s.
- Browser tests: spec 23 waits for "Revised HR export published" before navigating away (the navigation could cancel
  the request on a slow host); spec 09 waits for the start-again dialog to close.
- SpotBugs (found by the final full build, after every test had passed): `ConnectorPollScheduler` and
  `TenantTransactions` are now `final` (a constructor that can throw in a non-final class, CT_CONSTRUCTOR_THROW; the
  same pattern `OutboxWorker` already used), and `TenantPolicyService.currentView` iterates `entrySet` instead of
  looking up each key (WMI_WRONG_MAP_ITERATOR). No exclusion added; SpotBugs 0.
- Reassessment comparison showed raw subject tokens (`idp/~S:…~`) instead of the account (found 2026-12-14 while
  reviewing the showcase screenshots 14 to 16). The stored comparison deliberately keeps subjects as vault tokens so an
  erasure removes them; `ReassessmentService` now reveals them when the comparison is read or returned, as runs and
  reviews already did (an erased subject reads as erased). `AssuranceChangeIT` asserts the API returns no token and the
  stored record still holds only tokens.
- Documentation: `docs/RELEASE_READINESS_REPORT.md` was cited by several documents but did not exist; it is now written
  with the results of the final validation round. In the traceability matrix, AP4-PERF said performance was not
  measured in AP-4 although `AP_4_PERFORMANCE_MEASUREMENTS.md` exists (now PARTIAL), and AP4-L1-MONITOR still said
  "13 of 13" and "5 of 16 families have no fault test" after the 18-of-18 run of 2026-12-08; both are corrected, the
  summary count is recomputed from the rows, and `FINAL_PRODUCT_OVERVIEW.md` states the final verdict.
- Console image sent `X-Powered-By: Next.js` although `next.config.ts` sets `poweredByHeader: false`: the runtime stage
  of `console/Dockerfile` copied `.next`, `node_modules` and `package.json` but not the config file, so `next start` ran
  with default run-time options (the response headers were unaffected because they are compiled into `.next`). Found by
  the TLS and header check on the hardened stack, 2026-12-14. The runtime stage now copies `next.config.ts`.
- FR-I-10 evidence: `PeriodicReverificationIT` now also asserts that after a rule reopen the original closure is the same
  outcome record and its signature still verifies (status VALID, same digest and signing time). Test-only. Because
  the scenario runs on a simulated clock months before the database's wall clock, the test moves the pending signature
  request's due time to the simulated clock before draining (the worker would otherwise not see it as due); the record
  and its signature are produced by the product code. 4 of 4 passed, 2026-12-14.
- Documentation, final acceptance round (2026-12-14): `AP_4_PERFORMANCE_MEASUREMENTS.md` records the rerun ingestion
  and point-in-time benchmarks (raw reports `docs/benchmarks/r13-*`, `r14-*`), including the burst backlog and the
  latency tail under host memory pressure; the traceability rows NFR-04, NFR-06, NFR-08, FR-I-10 and AP4-PERF cite the
  new evidence (no status changed); `RELEASE_READINESS_REPORT.md` section 8 records the round; the new
  `MANUAL_ACCEPTANCE_CHECKLIST.md` gives the product owner's acceptance checks, with two labels corrected against the
  screens; `DEMO_RUNBOOK.md` notes that fallback screenshots 14 to 16 predate the reassessment fix.
- Invitations were enforced as single-use in code but no test asserted it: `IdentityIT` now tries every invitation
  link a second time and expects `400 INVITATION_INVALID`. Test-only; 10 of 10 passed, 2026-12-14.
- Documentation: a crash leaves claimed background events locked until their 5-minute lease expires, so processing
  resumes late but nothing is lost. This was the cause of the earlier 17-of-18 fault-test result. `PRODUCT_LIMITATIONS.md`
  and `TROUBLESHOOTING.md` now describe it; the 18-of-18 re-run of 2026-12-14 is recorded in the traceability matrix.
- Documentation, from a check of the client-facing documents against the code (2026-12-14): the scheduled read-back
  default is 5 minutes, not 15; recorded evidence can be kept by CONTINUUM (the user guide said it never was); the
  tenant administrator keeps eight locked permissions (`audit.verify` was missing); there are six AI capabilities, not
  four; the three rules that reopen an investigation (risk acceptance expiry, failed periodic re-check, recurrence after
  a "resolved, verified" closure) are now listed together; test counts in the FAQ and presentation guide updated to the
  final run; "no violations" in the accessibility wording corrected to "no serious or critical violations"; references
  to a public reviewer site now say it was never deployed; Entra is described as stub-tested with manual sync; the
  security document lists what the application encrypts and under which key; the API reference explains how to verify
  outbound webhooks; the Render documents now state the 5-second health-check timeout, the up-to-five-minute wake, the
  14-day grace after the free database expires, that a blank `CONSOLE_DEMO_ACCESS_CODE` disables the code, and the data
  that must never be put on the showcase. The traceability matrix's closing count said 54 not-verified rows; it is 51.

## [Unreleased] - Showcase remediation F1 to F8 (L1; demonstration truthfulness, not a release)

Remediation of `docs/KIRAN_SHOWCASE_READINESS.md`; nothing here makes the product production-ready or externally validated.
- **F1** The demonstration's recertification data now triggers AR-06 for the condition it tests (Morgan Ellis left before the Q4 decisions and was certified). Tour and `AP_3_DEMO_READINESS.md` corrected; `DemoSandboxIT` asserts the exact findings (AR-03 snovak, AR-04 jlee, AR-05 rchen, AR-06 mellis) and that no AR-06 finding exists for Alex Rivera.
- **F2** New demonstration action "Publish revised identity export" (`POST /api/v1/demo/identity-change`): a new version (v2) of the same identity evidence with the leaver's privileged account disabled; v1, every run and every signed decision stay unchanged. Reassessment runs the unchanged deterministic tests: PA-03 (critical) is removed, PA-05 (medium) appears, the verdict stays UNSUPPORTED. Recorded differences now include the evidence reference, version and hash used by each side.
- **F3** The reassessment comparison is readable (verdicts, findings removed/added/unchanged, tests changed, evidence versions, timestamp); the raw JSON is behind a disclosure.
- **F4** Read-only evidence viewer and submitted-assessment viewer on the Assurance page. The console proxy now forwards `GET /api/v1/assurance/evidence/{id}/content` (before: blocked); the backend authorises per role and tenant, re-verifies the hash and audits each read. No write path.
- **F5** Migration V036 adds template rule 380: `approver` may `trust.signature.verify` (read-only). Existing tenants receive it through the audited policy rollout. Negative tests: the approver still cannot submit assessments, import, or start runs; the auditor can verify but cannot review.
- **F5 (usability)** The signature check keeps a "Verify again" button while the result is "Signing pending" (signing runs just after a record is written), instead of a dead badge.
- **F6** The guided tour is docked at the right (320 px, `lg` and up), hideable, with the content reflowing; a short bottom sheet below `lg`.
- **F7** `ops/presenter/start-demo.sh` (`--check`, `--build`, `--down`), documented in `docs/PRESENTER_SETUP.md`: prerequisite and configuration checks, secrets outside the repository, own Compose project and volume, TLS verified against the proxy's local CA without disabling verification, never deletes data.
- **F8** Navigation shows which pages the persona's role cannot open (Integrations, Audit, AI settings) and what they need; the memory "Evidence" entry is "Recorded evidence" and its empty state points to the assurance evidence; the assessment list states scope correctly ("7 accounts declared in scope" for recertification, "1 privileged account reviewed" for the access review). No permission was broadened.

## [Unreleased] - AP-4 local production-like validation (L1; not a release, nothing hosted)

AP-2 and AP-3 work is recorded in `docs/AP_2_*.md` and `docs/AP_3_*.md` and checkpoint 496925b; it is not backfilled here.
Everything below was verified on one developer machine with synthetic data, at a cost of ₹0. **It is local validation (L1).
Hosted production (L2), live Entra, remote CI, independent security review and live AI remain pending external access.**
See `docs/AP_4_READINESS_MATRIX.md`.

### Added
- `ops/backup/`: encrypted real-schema backup (AES-256-CBC + HMAC-SHA256, encrypt-then-MAC), MAC-checked restore that refuses a
  non-empty target, an independent read-only verifier (migrations, forced RLS, audit hash chain, ES256 signatures, 17-table
  fingerprints) and an end-to-end restore rehearsal. `docs/BACKUP_AND_RESTORE.md`.
- `ops/hardened/`: Compose overlay (read-only root, `cap_drop: ALL`, no-new-privileges, non-root, resource limits, enumerated
  tmpfs, local-CA TLS through Caddy, only the proxy publishes a port) and `run-e2e.sh` for isolated Playwright runs.
- `ops/monitoring/`: local monitor (16 alert rule families, persisted alert state, OOM detection from the Docker event log, local files only) and a
  fault-injection suite (18 of 18 cases; all 16 families fire and resolve; 5 at lowered thresholds). `docs/AP_4_HARDENED_STACK.md`.
- `console/e2e/24-accessibility.spec.ts`: axe-core WCAG 2.0/2.1 A and AA scan of 3 public pages and 15 workspace screens
  (axe-core is now a direct development dependency).
- `console/playwright.config.ts`: `CONSOLE_INSECURE_TLS=1` (local CA only) and `E2E_TIMEOUT_SCALE` (slow hosts).
- `ops/perf/bench.py` (small, bounded local performance measurement).
- `docs/AP_4_EXECUTION_PLAN.md`, `docs/AP_4_HARDENED_STACK.md`, `docs/AP_4_READINESS_MATRIX.md`, `docs/AP_4_FINAL_VALIDATION_REPORT.md`, `docs/AP_4_PERFORMANCE_MEASUREMENTS.md`, `docs/AP_4_REQUIREMENTS_TRACEABILITY.md`, `docs/AP_4_RESIDUAL_RISK_ACCEPTANCE.md` (blank owner decision block), `docs/BACKUP_AND_RESTORE.md`.

### Fixed
- Console redirects behind a TLS proxy used the internal origin (`https://localhost:3100/`); they now return a relative
  `Location` (`console/src/lib/server/redirect.ts`, 27 unit tests).
- Colour-contrast failures (WCAG AA) on every workspace screen: DEMO badge text, sidebar footer, slate-500/slate-400 text,
  amber text, low-opacity code lines.
- Images: both final images apply OS package fixes; the console image no longer ships npm (1 critical and 32 high findings in the
  bundled npm) and starts Next.js with `node`. Trivy: 0 HIGH or CRITICAL on both.
- `WebhookIngestionIT.aSourceThatSendsTooManyRequestsIsRateLimited` pinned its clock (it depended on the machine being fast).
- Test races in specs 09 and 23 (hydration, asynchronously resolved tour links).

### Known and open
- `npm audit` reports 8 issues in development tooling (1 critical, 7 moderate); none is in an image.
- Backups are same-host; AES-CBC with HMAC is not an AEAD construction; no schedule, retention or point-in-time recovery.
- Monitoring has no notification channel; five alert families were proven only at lowered thresholds.
- Accessibility was checked by automation only.

## [0.7.0] - 2026-11-18 - Product evolution: identity, cryptographic trust, AI providers, workspace, CI/CD

### Added
- **Product identity** (V025, V026; docs/AUTHENTICATION_AND_IDENTITY.md): built-in accounts (Argon2id), authenticator
  MFA (TOTP) with recovery codes, lockout, server-side sessions (30 min idle, 12 h absolute, revocation effective within
  15 s), CONTINUUM-issued five-minute ES256 access tokens per membership, OpenID Connect sign-in (Entra ID, Google,
  generic; PKCE, state, nonce), organisations, invitations, organisation switching, six product roles as bundles of the
  existing policy roles, role removal and member suspension without deleting history, first-administrator bootstrap,
  e-mail (SMTP, or disabled with links shown to administrators). Identity data is reachable only by the new
  `continuum_identity` login.
- **Cryptographic trust** (V027; docs/CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md): ECDSA P-256 signatures over a canonical
  form of evidence, claims, verification results, approvals, outcomes, AI recommendations, human reviews and decision
  records, requested by database triggers; local key store or AWS KMS; key registry with rotation and revocation;
  verification with tamper and erasure detection; public keys published; replayable decision records with replay that
  re-checks fingerprints and signatures and re-runs deterministic rules (never the AI model).
- **AI providers** (V028; docs/AI_PROVIDER_ARCHITECTURE.md): OpenAI and Anthropic adapters; organisation-held,
  write-only, sealed provider keys with rotation and revocation; connectivity test; usage view.
- **Workspace** (console): product sign-in, MFA, organisation selection and switching, invitations, password reset,
  registration (when enabled); new screens for evidence, change intelligence, AI recommendations, decision records,
  cryptographic verification, integrations, organisation settings, users and roles, AI providers, security and signing.
- **CI/CD** (docs/CICD_ARCHITECTURE.md): image builds, Trivy scan, browser tests of the reviewer demo and of an isolated
  product environment on every push; automatic reviewer-demo deployment from `main` after green CI through GitHub OIDC
  and a restricted SSM document; host deployment with locking, sequential builds, migration-downgrade refusal, health
  and HTTPS checks, revision tracking and automatic application rollback.
- Tests: IdentityIT, OidcIT, TrustIT, TrustCryptoTest, AiCredentialIT, NewProviderAdaptersTest, MigrationUpgradeIT,
  console e2e `20-product.spec.ts`.

### Changed
- `main` fast-forwarded to the Phase 5 line (no rewritten history).
- Authentication refuses suspended actors; role resolution honours revocations.
- The reviewer demo signs its records with a local key (new variable `CONTINUUM_TRUST_SIGNING_KEY`).

### Not done
- The authenticated product is not hosted (hosting deferred); it runs only in isolated test environments.
- No live AI provider call, no real SSO tenant, no SMTP, no KMS key (external credentials not supplied).
- Three blueprint AI capabilities (investigation summary, evidence interpretation, next steps) not implemented.
- Real vendor connectors (HRIS, IdP, cloud, ITSM, GRC, SIEM) not implemented.

## [0.6.2] - 2026-11-17 - Self-service reviewer demonstration (not deployed)

### Added
- **Public product introduction** (`/`) and **demonstration introduction** (`/demo`), with no account needed. The dashboard moved to `/dashboard`.
- **Demonstration sandboxes** (ADR-024, package `com.continuum.demo`): one isolated tenant per visitor, provisioned by the `continuum_provisioner` login and seeded by `DemoScenario` through the real services. The developer environment uses the same seeder.
- **Access:** two anonymous endpoints, existing only with `continuum.demo.enabled`, with rate and capacity limits. A sandbox secret buys tokens for nine predefined personas only.
- **Supporting pieces:**
  - `DemoGuard` refuses the `prod` profile or a real identity provider;
  - a warm pool;
  - synthetic identity-provider controls per sandbox.
- **Console:**
  - the DEMO strip (persona switch, guided tour, start again, exit);
  - a 14-step guided tour;
  - sandbox sessions with server-side tokens;
  - a per-address start limit;
  - a single-step exit.
- **Deployment preparation:**
  - the `demo` profile;
  - `Dockerfile` and `console/Dockerfile`;
  - `ops/demo/` (compose, Caddy TLS, key generation, reset);
  - `docs/DEMO_GUIDE.md` and `docs/AWS_DEPLOYMENT_PLAN.md`;
  - P5-AC-08 reviewer instructions.
- **Tests:**
  - `DemoSandboxIT` (3);
  - `DemoGuardAndLimitsTest` (2);
  - `09-public-demo.spec.ts` (6, including the guided path from approval to verified closure);
  - console unit tests for incomplete demonstration cookies and the start limit.

### Changed
- An incomplete demonstration cookie is never read as another kind of session.
- The guided tour stays open across pages until the visitor closes it.

### Not done
- Not deployed.
- Container images not built here (offline).
- No live AI provider.
- No console sign-in through an organisation's identity provider.

## [0.6.0] - 2026-11-16 - Phase 5: AI Enrichment and Complete Product Demonstration (implemented; acceptance awaits the product owner)

### Added
- **AI enrichment, advisory and cited:** consequence analysis, similar earlier cases (deterministic structured scoring, no embeddings), scope suggestions and, on request, a draft closing narrative. Statements are CLAIMs citing the context package or labelled HYPOTHESES; everything else is discarded and counted. AI never changes severity, findings, investigations, approvals, verification, outcomes or facts (no code path, explicit policy denials, behavioural test).
- **Context packages** built from memory under tenant isolation: allow-listed fields, personal values pseudonymised or redacted by tenant policy (never sent), no raw payloads, no internal identifiers, human-entered investigation text and evidence text excluded unless the tenant and the operator both allow it, names, titles and descriptions of organisation records sent only as scrubbed, capped text marked untrusted, typed aliases, SHA-256 of what was sent, redaction report.
- **Provider layer** (`platform.ai`): Gemini and Groq over plain HTTPS (no SDK), optional Ollama, deterministic stub with fault modes; model catalogue with pinned ids and approval status; deterministic routing with fallback, circuit breakers and bounded retries; one egress client (HTTPS, exact host, no redirects).
- **Two-phase outbox execution:** prepare and complete in short tenant transactions, the model call with no transaction; leases, `OUTCOME_UNKNOWN`, fencing of acknowledgements; kill switches re-checked before persisting.
- **Tenant AI policy and budgets:** versioned, audited policy with the tenant kill switch, providers, routes and capability switches; monthly token and cost caps with reservation before every call and conservative settlement under uncertain outcomes; near-limit and exhausted states with visible notices.
- **Explainability trace and feedback:** provenance per enrichment; trace with the package as sent, routing, validation report, usage and every attempt; raw output for auditors only; human ratings and corrections, insert-only.
- Migration V023; AI system actor `system:continuum-ai` with the reserved role `ai_system`; 75 policy template rules (54 explicit DENYs: each of the 53 actions the AI actor may not perform, and `enrichment.system` for every human role); 9 REST operations (72 in all); 13 ArchUnit rules (44 in all); the source scan `NoRawPayloadAccessInAiTest`.
- Console: finding detail with the AI panel and citations, trace drawer, rating, scope suggestions, draft narrative, budget notice, potentially-outdated page, AI settings; 9 browser tests against the real backend with the stub model.
- Console: **organisational memory** explorer (an entity's facts now, as they were, or as they were known; incoming and outgoing relationships; superseded and learned-later facts; per fact its source, basis, validity, evidence, dependencies, supersessions and conflicts); the finding page shows the rule's relationship path (why the finding exists) and links a recurrence to the earlier finding; governance records are shown by their recorded names; 2 browser tests.
- Demonstration environment: Northwind Assurance's governance context (systems, controls, risks, a policy, obligations, ownership, a unit) recorded by a named GRC analyst before anyone leaves; the demo identity provider can enable an account again, so a recurrence (a new finding linked to the earlier one) can be shown live; the browser scenario covers it.
- Console hardening for access beyond the developer's machine: signed session cookie (`CONSOLE_SESSION_SECRET`), demo access code (`CONSOLE_DEMO_ACCESS_CODE`), Content-Security-Policy, Permissions-Policy and HSTS headers. [docs/DEPLOYMENT_AND_DEMO.md](docs/DEPLOYMENT_AND_DEMO.md): how to run and show CONTINUUM.

### Fixed
- The finding page crashed in the browser (it read finding ids from the investigation list, which does not carry them); found by the first run of the AI browser tests.
- Documentation: the free-text guarantee was overstated. Human-entered and evidence text are excluded by default; names, titles and descriptions of organisation records are always sent as scrubbed, capped, untrusted text. Prompt injection through them is mitigated, not eliminated.
- `SignatureUseCaseIT` (AC-01 to AC-12 in one run with AI), the demonstration transcript with the AI section, `EvaluationHarnessIT` (profile `evaluation`), `.github/workflows/ci.yml` (stub only, no secrets).
- Documents: PHASE5_ACCEPTANCE_REPORT, PHASE5_TEST_REPORT, PHASE5_SECURITY_REVIEW, PHASE5_EVALUATION_REPORT, PHASE5_RELEASE_NOTES; SEC-44 amended; ADR-020 to ADR-022 accepted and implemented.

### Not done
- P5-AC-02 NOT RUN (no live-provider run; needs paid access); P5-AC-08 HUMAN VERIFICATION PENDING (no reviewers yet); no model approved; CI workflow not executed (not pushed).

## [0.5.0] - 2026-11-14 - Phase 4: Persistent Investigation and Independent Verification (accepted 2026-11-15 with a documented waiver of P4-AC-09; tag `phase4-complete`)

### Added
- **Investigations** created from findings (a finding belongs to at most one), with owner, scope and hypothesis as insert-only versions, a timeline, point-in-time reads (`asOf`) and a JSON export validated by a published schema (`docs/api/investigation-export.schema.json`).
- **Remediation actions and claims:** a claim is an assertion by its assignee and writes no fact to memory; high and critical impact actions need an approval whose decision package is hashed and cannot be edited.
- **Independent verification:** connector read-back (recorded as an observed fact), human attestation with cited evidence, method preference with an approved exception, independence rules, retry and escalation of inconclusive results through delayed outbox events.
- **Outcomes and reopening:** closure as resolved is impossible unless every required verification is verified; risk acceptance needs a separate approver, a justification and an expiry and reopens the investigation when it expires; authorised people can reopen, and the earlier closure stays in the history.
- Separation of duty enforced in the services (SEC-50, 51, 52), new roles `action_owner`, `verifier`, `approver`, `risk_acceptor`, 28 policy template rules (existing tenants receive them through the audited policy rollout), migration V022, 21 REST operations (63 in all).
- `docs/demo/SIGNATURE_DEMONSTRATION.md`: a deterministic transcript of the signature scenario, checked by a test that runs it twice in two tenants. No AI was involved in Phase 4. *(Note 2026-11-17: in Phase 5 the same file was regenerated and now includes the AI enrichment run on the deterministic stub.)*
- 453 tests in the verified build (190 unit and architecture, 263 integration), 31 ArchUnit rules.

### Operator console (added to 0.5.0, 2026-11-15)
- `console/`: a minimal operator console (Next.js, TypeScript, Tailwind CSS), a thin client of the REST API with an allow-listed server-side proxy; dashboard, findings, investigations (ownership, scope, hypothesis, state, timeline, point-in-time view), claims, approvals with the fixed decision package, verification, outcomes, audit and export. No backend behaviour changed; no AI.
- Test-side: `ConsoleEnvironmentIT` and the `console` Maven profile (not part of the normal build), `ops/console/` scripts. 14 unit tests and 36 browser tests against the real backend; backend regression unchanged at 453 tests.
- P4-AC-09 is WAIVED by the product owner (2026-11-15; not a usability pass; run sheet kept: `docs/usability/P4_AC_09_RUNSHEET.md`). Backend findings M1 to M7 are DEFERRED: `docs/CONSOLE_SCOPE_AND_API_MAPPING.md`.
- Phase 4 acceptance report: `docs/PHASE4_ACCEPTANCE_REPORT.md` (accepted with a documented product-owner waiver of P4-AC-09 and deferred additive backend improvements).

### Known limitations
Operator console and P4-AC-09 not built; verification timing is immediate only, the two-person rule and periodic re-verification are not available; scoped roles are not implemented; see [docs/PHASE4_IMPLEMENTATION_PLAN.md](docs/PHASE4_IMPLEMENTATION_PLAN.md) section 7.

## [0.4.0] - 2026-11-12 - Phase 3: Continuous Change Intelligence (accepted 2026-11-14 with a documented product-owner waiver of P3-AC-09)

### Added
- **Event ingestion:** CloudEvents-compatible canonical envelope with strict validation and compatibility rules; source
  registry bound to a system actor; authenticated API ingestion (ingest scope, source scope, registered actor) and
  HMAC-signed webhooks with bounded timestamps, replay handling and rate limiting; idempotent, durable, acknowledged only
  after commit; processing log, failure classes, retries and dead letters; refusals recorded as metadata only.
- **Raw payload protection:** AES-256-GCM with per-payload nonces and authenticated additional data, key reference and
  version stored, a secret-provider interface, production start-up guards, audited access for `integration_admin` and
  `auditor_readonly`.
- **Normalisation:** versioned declarative mappings from seven person and identity event types to observed facts, with an
  exact event-to-fact link; late events bounded so they cannot overwrite newer state.
- **Entity resolution:** deterministic candidate generation and classification (exact, strong, ambiguous, weak, none); only
  an exact source-issued identifier links automatically; review API; no merge operation.
- **Rules and findings:** declarative non-Turing-complete rules with a validating parser and a pure evaluator; five
  built-in rules; delayed time-based evaluation; consequence analysis as linkage with explicit unknowns; findings with
  immutable versions, deduplication, freshness statements, derived conclusions that use Phase 2 staleness propagation.
- **Dry-run and replay** with result hashes and a database-enforced zero-live-mutation check.
- **Connectors:** read-only contract v1; synthetic HRIS and identity provider; read-back; health probes and health-driven
  reassessment.
- **Outbound finding webhooks:** HMAC signing, destination allowlist, SSRF protection, retry with backoff, idempotent delivery.
- **Platform:** `memory.fact.recorded` events; `integration_admin`; 42 new policy template rules; audited policy rollout for
  existing tenants; outbox worker drains a backlog; handlers can act as the system actor.
- **Migrations V011 to V021.** V019 replaces `fact_by_object` with `(tenant_id, object_entity_id, predicate)`; V020 moves the encrypted raw payload to `integration.raw_payload`, readable only by a new database role `continuum_payload` (**re-run `ops/db/00-roles.sql` with the new `__PAYLOAD_PASSWORD__` placeholder on an existing database before upgrading**; new settings `continuum.database.payload.*`); V021 publishes `platform.policy.rolled_out` so a policy rollout is a record in the hash-chained audit log. 24 new API operations (42 total); the 13 Phase 2 paths and schemas are unchanged.
- **Tests and tooling:** ArchUnit rules for the new modules (24 in all; 426 tests in the final build), a raw-payload source scan, contract tests for all
  42 operations, cross-tenant cases for every new endpoint, an ingestion benchmark harness.
- **Documents:** Phase 3 plan, implementation, database design, security review, test report, acceptance report, rule
  authoring guide, usability session procedure; ADR-017, ADR-018, ADR-019.

### Changed
- **Release (2026-11-14):** Phase 3 closed by the product owner with a documented waiver of P3-AC-09; connector contract v1 frozen (2026-11-13); release tag `phase3-complete` (and `connector-contract-v1`). See docs/PHASE3_P3_AC_09_DISPOSITION.md and docs/PHASE3_ACCEPTANCE_RECORD.md.
- **Completion pass:** evaluation reads ask for one predicate (`Snapshot.entries(entity, incoming, predicate)`, `MemoryQueryService.queryWithinCommand`, `FactRepository.pointInTime`), proven identical to the unrestricted read (`PredicateReadEquivalenceIT`); the full 9,000,000-event dry-run completes (run R12-C, 360 slices, every assertion). **Fixed:** an incoming read of a many-valued relationship collapsed different subjects into one entry; the envelope's `correlationid` did not reach the outbox rows. Raw payloads can no longer be read by the application database role. The benchmark harness can attach to an already loaded history (`BENCH_EXTERNAL_DB_URL`).
- The outbox worker keeps claiming batches while a full batch is returned (it previously did one batch per interval).
- Acceptance closure: the outbox worker processes a claimed batch with tenant affinity (`continuum.outbox.parallelism`, default 6 in `application.yml`); pools are 20 (application) and 8 (worker), with two idle connections; `ReplayService.dryRunSliced` (audited start, per-slice and finish commands; the API dry-run is unchanged); a bulk change-history loader and a full-volume benchmark (tagged, outside the normal build); a hosted P3-AC-09 session environment (`usability` profile). Tests: 406 (175 unit, 231 integration).
- `ContinuumAuthentication` carries token scopes; `EntityService`, `FactCommandService` and `MemoryQueryService` gained
  in-command variants; `StalenessHandler` announces flagged conclusions.

### Known limitations
See [docs/PHASE3_SECURITY_REVIEW.md](docs/PHASE3_SECURITY_REVIEW.md) and [docs/PHASE3_ACCEPTANCE_REPORT.md](docs/PHASE3_ACCEPTANCE_REPORT.md):
raw payloads are outside erasure and share one key reference; no secrets manager or KMS; the payload and application pools share one JVM; entitlement revocation unsupported; the independent rule-authoring usability session was not held (P3-AC-09 WAIVED by the product owner; no independent usability success is claimed; a self-run rehearsal found that the session task's last step cannot be completed as the environment is built); a dry-run does not checkpoint (an interruption restarts it; follow-up task recorded); the connector contract v1 was frozen by product-owner decision on 2026-11-13 (tag pending the merge) and D-7 and ADR-019 were accepted, with the causation identifier (CC-2) deferred; no real connectors.

## [0.3.0] - 2026-11-12 - Phase 2: Persistent Memory Core and Platform (implemented, awaiting acceptance)

### Added
- **Application foundation:** Spring Boot 4.1.2 / Java 21 modular monolith with `platform` and `memory` modules;
  Maven with Enforcer rules (Java 21 only; no Hibernate, JPA or in-memory databases); validated configuration with
  `local` and `prod` profiles; health and readiness endpoints; RFC 9457 problem responses; correlation ids;
  structured logging in production.
- **PostgreSQL foundation:** database roles script (`ops/db/00-roles.sql`); Flyway migrations V001 to V010;
  HikariCP pools for the application and worker roles; startup self-check that refuses to run with an unsafe role.
- **Tenant isolation:** forced row-level security on every tenant table; transaction-local tenant context;
  fail-closed and fail-loud behaviour; tenant resolved from a validated token claim; operator-only provisioning
  function.
- **Persistent memory:** immutable bitemporal facts; insert-only supersession recording the overlap interval;
  conflict records; basis precedence (`observed > derived > asserted > inferred`) with same-source supersession for
  equal rank; point-in-time reads in four modes; provenance on every fact; evidence metadata (no blob store);
  conclusion dependencies and staleness flags; 13 entity types and a predicate catalogue.
- **Write path:** authorisation by basis and source grant, validation, idempotency, supersession, outbox event and
  audit in one transaction.
- **Audit:** per-tenant hash chain with deterministic canonical details and a verification endpoint; one record per
  command including denied, rejected and failed commands.
- **Authorisation:** policy-as-data evaluated by a pure, deterministic Java evaluator; default deny; DENY overrides.
- **Controlled erasure:** narrowly scoped database function, authorised role, audited.
- **Transactional outbox:** atomic with the business write; worker with its own least-privilege role; retry with
  backoff; dead-event visibility; idempotent consumption.
- **REST API:** 14 operations under `/api/v1`, OpenAPI with a committed snapshot.
- **Tests:** unit, architecture (12 ArchUnit rules), PostgreSQL integration, adversarial tenant isolation, reference-model
  differential, audit tamper, erasure, outbox, API contract; benchmark harness and deterministic synthetic data generator.
- **Tooling:** Spotless formatting check; SpotBugs; OSV dependency scan script.
- **Documentation:** Phase 2 implementation notes, database design, security review, test report, acceptance report;
  README.

### Changed
- ADR-002 (immutable facts, insert-only supersession), ADR-006 (limits of the hash chain stated), ADR-011 (policy-as-data
  through a central Java boundary; no policy engine), ADR-014 (precedence algorithm) revised to the decisions approved in the
  Phase 2 directive. Decisions D-1, D-3, D-4, D-5 and D-6 recorded as approved.
- Domain model and system architecture updated: supersession is a separate insert-only record, not a field of the fact.
- NFR-01 wording corrected: a hash chain alone does not detect tail truncation or a consistent rewrite.

### Fixed during implementation (found by the tests)
- Advisory-lock statements read a `void` result as a number, which would have failed every command.
- Controllers returned persistence row types (caught by an architecture rule); read models moved to the domain package.
- OpenAPI did not declare JSON responses, the 201/200 duplicate response, or nullable fields (caught by contract tests);
  controllers now declare JSON, both responses are documented, and absent optional values are omitted.

### Final audit corrections (2026-11-12)
- **Security:** `ProductionAuthenticationGuard` refuses to start the production profile without a token issuer and a
  non-blank audience (a blank audience silently disabled audience validation). Tests: `ProductionJwtDecoderTest` (6),
  `ProductionAudienceJarIT` (3). Full build: 279 tests, 0 failed.
- **Documentation:** P2-AC-05 clarified (data volume versus event rate; what the benchmark does and does not prove);
  recorded-time semantics documented; erasure limits stated uniformly; specification headers aligned to 0.3.0.
  P2-AC-05 remains PARTIAL.

### Not implemented (by decision)
AI and LLM integration, change-intelligence rules, investigations, production connectors, frontend, dashboards, a GRC
register, write-back, a blob store, a message broker, audit anchoring, dedicated tenancy.

### Known limitations
See [docs/PHASE2_SECURITY_REVIEW.md](docs/PHASE2_SECURITY_REVIEW.md) (erasure and backups, hash-chain limits, no real
identity provider) and [docs/PHASE2_ACCEPTANCE_REPORT.md](docs/PHASE2_ACCEPTANCE_REPORT.md).

## [0.2.1] - 2026-11-12 - Phase 1 documentation
- Specification v0.2.1: five-phase roadmap with two post-build milestones; Java 21 and Spring Boot approved; Phase 2
  Stage 1 review.

## [0.2.0] - 2026-11-12 - Phase 1 decision update
- ADR-010 finalised; roadmap reconciled.

## [0.1.0] - 2026-11-12 - Phase 1 documentation
- Nine specification documents.
