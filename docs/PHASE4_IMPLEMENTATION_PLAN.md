# CONTINUUM — Phase 4 Implementation Plan

| Field | Value |
|---|---|
| Document | PHASE4_IMPLEMENTATION_PLAN.md |
| Phase | 4: Persistent Investigation and Independent Verification |
| Starting point | Tag `phase3-complete` (commit `bed2301`; source identical to the tested commit `352c54b`). Branch `phase4-investigations`, worktree `ContinuumP4` |
| Authority | The existing approved specification only: [PHASE_ROADMAP.md](PHASE_ROADMAP.md) Phase 4, [DOMAIN_MODEL.md](DOMAIN_MODEL.md) sections 3.3, 6, 7 and 9, [PRODUCT_REQUIREMENTS.md](PRODUCT_REQUIREMENTS.md) FR-I-01 to FR-I-11 and signature criteria AC-04 to AC-12, [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md) SEC-50 to SEC-54. Product-owner instruction of 2026-11-14: implement persistent investigations, ownership, action claims, approval controls, independent outcome verification, reopening and the deterministic demonstration; **no AI (Phase 5)**; no scope expansion; no architecture redesign |
| Status | Backend implemented and verified (section 7); minimal operator console built and tested (section 9). **Proposed: accepted with a documented product-owner waiver of P4-AC-09 and deferred additive backend improvements; READY FOR PRODUCT-OWNER ACCEPTANCE AND RELEASE APPROVAL** ([PHASE4_ACCEPTANCE_REPORT.md](PHASE4_ACCEPTANCE_REPORT.md)). Not yet formally accepted, not merged |

## 1. Scope

**In scope (the product owner's list):** investigations created from findings with owner, scope, hypothesis and timeline; remediation actions; claims; approvals with immutable decision packages; verification requirements, independence enforcement and results; closure outcomes including `risk_accepted` with expiry; reopening (by rule and by an authorised human); a point-in-time view; the investigation export; the deterministic end-to-end demonstration (the signature scenario AC-04 to AC-12 on the synthetic connectors).

**Deliberately not in this implementation, and why (for the product owner to confirm or change):**

| Item in the Phase 4 spec | Decision here |
|---|---|
| Minimal operator console (Next.js and TypeScript) and **P4-AC-09** | Console **built** on the product owner's decision of 2026-11-15 (section 9; [CONSOLE_SCOPE_AND_API_MAPPING.md](CONSOLE_SCOPE_AND_API_MAPPING.md)). **P4-AC-09 is WAIVED, PRODUCT OWNER DECISION** (2026-11-15; not a usability pass; no session held) |
| FR-I-12 AI drafting, FR-I-13 periodic re-verification, FR-I-14 templates, FR-I-15 PDF export | AI is Phase 5. Periodic re-verification, templates and PDF are "Should" requirements outside the list; the JSON export (FR-I-15, P4-AC-10) is in scope. Periodic re-verification is a thin extension of the reopen rule and is added only if time allows, labelled as such |
| Real connectors, write-back | Out of scope (spec, D-5). Verification reads back from the synthetic connectors |

## 2. Architecture (no redesign)

A new module `investigation` beside `platform`, `memory`, `integration`, `intelligence`, with its own PostgreSQL schema and the same layering (`api`, `app`, `domain`, `persistence`). It follows the established patterns, nothing new:

* **Commands** go through `CommandRunner`: one tenant transaction, one audit record per command (success, denied, rejected or failed), hash-chained. This is what makes domain invariant 6 (every transition audited with a human or named-process actor) true by construction.
* **Authorisation** through `AuthorisationService` with new actions and template policy rules, rolled out to existing tenants by the audited `platform.roll_out_policy_template` (as in V011, V016, V021). Separation-of-duty rules SEC-50, 51 and 52 are enforced **in the service, in addition to the roles**, because they depend on who did what earlier.
* **State is insert-only.** Investigation state, action state, claims, approvals, requirements, results and outcomes are insert-only tables (current state = latest row). Nothing is updated or deleted, so the history is the record, the closure history survives reopening, and a point-in-time query is "latest row with `recorded_at <= T`".
* **Row-level security forced** on every table, `continuum_app` insert and select only, as in V014; `MigrationAndPrivilegeIT` and the startup verifier are extended, not relaxed.
* **Time-based behaviour** (retry of an inconclusive verification, escalation, risk-acceptance expiry) uses delayed outbox events, the mechanism Phase 3 already uses for time conditions. No scheduler is added.
* **Memory is not written by claims.** A claim is a row in `investigation.claim` with basis `asserted`; it creates no fact (domain invariant 2, FR-I-04). Only a connector read-back writes an `observed` fact, through the existing read-back path.
* **The state machine is a pure domain class** (`InvestigationStateMachine`) with the guards of DOMAIN_MODEL 6.1 as code, unit-tested exhaustively; the database has CHECK constraints on the allowed state names as a second line.
* **No AI code path exists** in the module (SEC-54): an ArchUnit rule forbids it from depending on anything AI-related (none exists yet) and the only actors that can transition state are human users and the tenant's internal system actor (`system:continuum`, the named process that runs the outbox handlers).

## 3. Data model (migration V022, schema `investigation`)

| Table | Purpose |
|---|---|
| `investigation` | Identity: id, title, priority, opened by and at |
| `investigation_version` | Insert-only: owner, scope entity ids, hypothesis (changes are new versions) |
| `investigation_finding` | Links findings to investigations; **a finding belongs to at most one investigation** (AC-11: raising it again returns the existing one, linked, no duplicate) |
| `investigation_state` | Insert-only transitions: state, outcome kind (when closed), reason, actor, time |
| `investigation_event` | The timeline (state change, comment, evidence added, assignment); mirrored by the audit record |
| `action`, `action_state` | Remediation actions (assignee, acceptance criteria, due, impact class) and their states |
| `claim` | Claimant, statement, evidence ids, time; basis `asserted` |
| `approval_request`, `approval` | A request holds the decision package (evidence refs, summary, hash); a decision records the package hash the approver saw; the decision is refused if the package changed since it was shown |
| `verification_requirement` | Predicate, method, independence rule, timing, retry policy, `required` |
| `verification_result` | Attempt, method, source, actor or process, result, evidence snapshot, failure reason |
| `outcome` | Kind, recorded by, summary, approval, expiry (risk acceptance), reference (duplicate or superseded) |
| `notification` | Insert-only record of who was told what and when (P4-AC-04, P4-AC-05); also published as an outbox event |

## 4. Roles and separation of duty

Roles are the existing SECURITY_AND_TRUST 5.1 set: `analyst` (investigations, actions, outcomes except `risk_accepted`), `action_owner` (claim), `verifier` (attest), `approver`, `risk_acceptor`, `auditor_readonly` (read and export), `tenant_admin` (read only here). New authorisable actions are added to `Action`; the template rules are added in V022 and rolled out through the existing audited function.

| Rule | Enforced |
|---|---|
| SEC-50 claimant cannot record the verification result | `VerificationService`: refuses and audits when the verifier is the claimant of the action |
| SEC-51 requester cannot approve | `ApprovalService`: refuses and audits |
| SEC-52 owner cannot record `risk_accepted` | `OutcomeService`: refuses and audits |
| SEC-54 AI cannot transition | No AI actor exists; the module's authorisations are `HUMAN` actors or the named process `investigation_system`; policy tests |

## 5. Verification and closure rules (DOMAIN_MODEL 6.1 and 7, as code)

* `resolved_verified` is accepted only if every `required` requirement's latest result is `verified` **and** no action is open; otherwise the API refuses it (409) and an audit record `REJECTED` is written (P4-AC-02).
* A `connector_readback` verification reads the account's state through the connector read-back capability. Result `verified` iff the predicate holds with freshness inside the window; `failed` if it does not (the action returns to `requested`, the assignee is notified, P4-AC-04); `inconclusive` if the source is down or degraded (retry per policy, then escalate, P4-AC-05).
* Independence rule `source_not_claimant` (default) is checked on every result. A human `independent_attestation` is refused when a connector read-back is possible for the predicate unless an approver recorded an exception (the method-preference rule of 7).
* `risk_accepted` needs an approval by a `risk_acceptor`, a justification and an expiry; expiry publishes a delayed event that reopens the investigation by the named process (P4-AC-06).
* `Closed` to `Open`: by rule (failed re-verification, expired risk acceptance) or by an authorised human, with the prior closure kept in history (FR-I-10).

## 6. Acceptance mapping (what proves each criterion)

| Criterion | Proof (an executed test) |
|---|---|
| P4-AC-01 AC-04 to AC-08 and AC-10 on synthetic connectors, no AI | `SignatureInvestigationE2EIT`: termination, finding, investigation, action, claim (memory still shows enabled, no fact written), failed verification, account disabled, verified, closed; audit chain valid |
| P4-AC-02 closure blocked without verification, bypass rejected and audited | `InvestigationControlsIT.closureAsResolvedIsRefusedInEveryStateBeforeVerification...` (every state, other outcomes, and over HTTP); `InvestigationStateMachineTest` |
| P4-AC-03 claimant, requester, owner separation | `InvestigationControlsIT`: `theClaimantCannotVerifyTheirOwnAction`, `theRequesterCannotApproveTheirOwnRequest...`, `theOwnerCannotAcceptTheRiskOfTheirOwnInvestigation`, `aPersonWithoutTheRiskAcceptorRole...` |
| P4-AC-04 failed verification reopens the action and notifies within 1 minute | `SignatureInvestigationE2EIT` (notification time minus result time) |
| P4-AC-05 inconclusive retries then escalates | `InvestigationControlsIT.anInconclusiveVerificationRetries...` (retry on the policy interval, escalation after the maximum, no further retries, a person can still run it) |
| P4-AC-06 risk acceptance expiry reopens | `InvestigationControlsIT.aRiskAcceptanceReopensTheInvestigationWhenItExpires...` and `anExpiryThatArrivesAfterAPersonAlreadyReopened...` (time-travel with the test clock) |
| P4-AC-07 approval package immutable and equal to what was shown | `InvestigationControlsIT.anApprovalPackageIsImmutable...` (hash of the rendered package, a decision bound to that hash, the table refuses an update) |
| P4-AC-08 / AC-09 point-in-time | `SignatureInvestigationE2EIT` (investigation and memory as of a moment between the first claim and the verified result) |
| P4-AC-10 export validates against a published schema, every evidence hash | `InvestigationExportIT` against `docs/api/investigation-export.schema.json` |
| AC-11 no duplicate investigation | `SignatureInvestigationE2EIT` and `OpenApiContractIT` (200 on the second request) |
| AC-12 auditor read-only, cross-tenant isolation | `SignatureInvestigationE2EIT`; `TenantIsolationApiIT` (a cross-tenant case for each of the 21 new endpoints, 100 percent coverage enforced) |
| Deterministic demonstration | `DeterministicDemonstrationIT`: the scenario runs twice in two tenants, the transcripts are byte-identical and equal to the committed `docs/demo/SIGNATURE_DEMONSTRATION.md` |
| Existing guarantees | `mvn -B clean verify`; 31 ArchUnit rules (7 new); `OpenApiContractIT` 63 of 63 operations against `docs/api/openapi.json` |
| P4-AC-09 | **Not built** (section 1) |

## 7. Implementation log (executed results only)

| Item | Result |
|---|---|
| Starting point | Tag `phase3-complete` (`bed2301`), source identical to the tested `352c54b`. Release verification on `main` before any Phase 4 work: `mvn -B clean verify` **BUILD SUCCESS**, 15 min 10 s, 178 unit and architecture + 248 integration = 426 tests, 0 failures, SpotBugs 0, Spotless clean |
| Final build of the Phase 4 work | `mvn -B clean verify` on the committed branch (commit `1004c45`): **BUILD SUCCESS**, 10:24 min, finished 2026-11-14T03:07:40+05:30. **190 unit and architecture tests + 263 integration tests = 453 tests, 0 failures, 0 errors, 0 skipped.** SpotBugs: BugInstance size is 0. Spotless: 245 files clean. ArchUnit: 31 rules passing (24 before, 7 new). `OpenApiContractIT`: 63 of 63 operations covered (42 before, 21 new) |
| New code | Migration V022 (schema `investigation`, 14 insert-only tables with forced RLS, new roles and 28 policy template rules); package `com.continuum.investigation` (domain, persistence, app, api); 21 REST operations; additive accessors `FindingQueryService.getWithinCommand`, `EvidenceService.getWithinCommand`, `ConnectorService.readBackWithinCommand` and `canReadBack`; `docs/api/investigation-export.schema.json`; `docs/demo/SIGNATURE_DEMONSTRATION.md` |
| New tests | `InvestigationStateMachineTest` (5: every ordered pair of states, closure guards), `SignatureInvestigationE2EIT` (1: AC-04 to AC-12), `InvestigationControlsIT` (12: separation of duty, closure bypass, approval package, retry and escalation, risk-acceptance expiry, method preference and exception, reopening, ownership versioning), `InvestigationExportIT` (1), `DeterministicDemonstrationIT` (1), 7 ArchUnit rules; existing `OpenApiContractIT`, `TenantIsolationApiIT`, `MigrationAndPrivilegeIT` and `ProvisioningIT` extended, not relaxed |
| Defects found by the tests while building | A role-to-actor-type matrix in `ActorAdminService` did not know the new roles; a claim or attestation could cite evidence that does not exist (found by the export; now refused when recorded); the demonstration transcript said an early closure was refused although the scenario had not tried one (the scenario now does, and the audit trail shows the `REJECTED` record) |
| Additions to the specified state machine | One edge: AWAITING_ACTION to INVESTIGATING when the last open action is withdrawn (DOMAIN_MODEL 6.2 allows any action to be withdrawn; the diagram had no way back). Risk acceptance may be proposed from INVESTIGATING as well as AWAITING_ACTION |
| Limits, stated | No operator console and no P4-AC-09 session (section 1). Verification timing is `immediate` only; the two-person independence rule and `periodic` re-verification are not available (refused with a clear code). Finding "rejected" status (DOMAIN_MODEL 6.3) is represented by the investigation outcome, not by a change to the finding, which stays immutable. Approvals are by role and by the separation-of-duty rules; scoped roles (organisational unit, impact class) are not implemented. Read-back is run inside the command transaction, which is acceptable for the synthetic connectors and would need to move out of the transaction for a slow real connector. The notification is a stored record plus the timeline; no outbound channel exists. One tenant and one machine; no load test of this module |

## 8. Decisions for the product owner

1. **Operator console and P4-AC-09.** DECIDED 2026-11-15 by the product owner: build a minimal console before acceptance (section 9). P4-AC-09 WAIVED by the product owner on 2026-11-15; the session procedure is kept in [usability/P4_AC_09_RUNSHEET.md](usability/P4_AC_09_RUNSHEET.md). All additive backend improvements DEFERRED the same day.
2. **Periodic re-verification (FR-I-13) and templates (FR-I-14), PDF export.** "Should" requirements outside the list. Default here: not built.

## 9. Operator console (executed results only)

Decision of 2026-11-15: build a minimal operator console before acceptance, as an interface over the existing backend. Scope, endpoint mapping, backend findings M1 to M7 and criterion-by-criterion evidence: [CONSOLE_SCOPE_AND_API_MAPPING.md](CONSOLE_SCOPE_AND_API_MAPPING.md).

| Item | Result |
|---|---|
| Backend behaviour changed | **None.** Additions are test-side and build-side only: a `console` Maven profile and test group (excluded from the normal build), `ConsoleEnvironmentIT` (hosts the real application with a synthetic tenant, one person per role created through the real actor administration, two investigations run through the real services, two tenants), scripts in `ops/console/`, `.gitignore` entries for the sign-in file (it holds tokens) |
| Console | `console/`: Next.js 16, React 19, TypeScript, Tailwind CSS 4; 8 screens (sign-in, dashboard, findings, investigation list, investigation detail with seven panels, approvals, audit, demo identity provider); allow-listed server-side proxy; httpOnly same-site session cookie |
| Frontend checks | `tsc --noEmit` clean; ESLint clean; 14 unit tests pass (Vitest: allow-list, session cookie, aggregation, display helpers); `next build` succeeds |
| Console end-to-end tests | 36 browser tests (Playwright, Chromium) against the real backend on a freshly started environment: **36 passed**, 0 failed (one screenshot helper is skipped by design). Covers sign-in and token handling, dashboard, loading, empty and error states, tenant isolation, forbidden actions, the signature scenario, approvals, risk acceptance with automatic reopening, separation of duty, reopening, point in time, audit chain verification and export |
| Backend regression on the final tree | `mvn -B clean verify`: **BUILD SUCCESS**, 12:13 min, finished 2026-11-15T03:05:52+05:30. 190 unit and architecture + 263 integration = **453 tests**, 0 failures, 0 errors, 0 skipped; SpotBugs 0; Spotless 246 files clean; 63 of 63 operations covered by the contract test. The deterministic demonstration test (`DeterministicDemonstrationIT`) passed, so the signature demonstration and its committed transcript are unchanged |
| Defects found by the console tests while building | The console's own: a rebuilt-while-served stale server (test harness), an action's "done when" is required by the backend and the form now requires it, an attestation must cite evidence and the form now requires it, a lifecycle bar that ticked stages that were never passed (now ticks only visited states), claim statements were hidden once an investigation closed (now loadable by auditors). No backend defect was found |
| Not built | PDF export, templates, periodic re-verification, scope editing, OpenID Connect sign-in. The inconclusive-retry path has no console test (finding M7) |
| P4-AC-09 | **WAIVED, PRODUCT OWNER DECISION.** No participant, no session, no timings and no outcome exist or are claimed |
