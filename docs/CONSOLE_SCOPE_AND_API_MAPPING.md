# Operator console: scope, API mapping and evidence

| Item | Value |
|---|---|
| Status | Console built and tested against the real backend. **P4-AC-09 is WAIVED, PRODUCT OWNER DECISION** (section 5); the findings in section 3 are DEFERRED by the product owner. Phase 4 disposition: [PHASE4_ACCEPTANCE_REPORT.md](PHASE4_ACCEPTANCE_REPORT.md) |
| Branch | `phase4-investigations` (not merged, not tagged) |
| Product-owner decision | 2026-11-15: build a minimal operator console before Phase 4 acceptance. A thin interface over the existing backend; no backend redesign; no AI |
| Where | [`console/`](../console/README.md) (Next.js, TypeScript, Tailwind CSS); environment host `src/test/java/com/continuum/console/ConsoleEnvironmentIT.java`; scripts `ops/console/` |

## 1. What P4-AC-09 requires

From [PHASE_ROADMAP.md](PHASE_ROADMAP.md): *"Operator console: an analyst persona completes J2–J4 with synthetic data in a moderated session without engineering assistance."* Measure: usability session. The journeys are in [PRODUCT_REQUIREMENTS.md](PRODUCT_REQUIREMENTS.md) section 3:

* **J2** triage and investigation creation: see the finding in the queue, review it, open an investigation with an owner, a scope and a hypothesis, with the required verification.
* **J3** remediation, approval and verification: request an action assigned to the IAM administrator (an approval for a high-impact one), the administrator claims it done, verification runs and succeeds, fails (the action is reopened and the owner told) or is inconclusive (retry; a person may attest with a recorded justification).
* **J4** closure: the analyst records the outcome with a closing summary; memory is updated by the verified observation; nothing is deleted.

The console makes J2 to J4 possible through the REST API. Whether a real analyst can do them **without engineering assistance** is exactly what a session measures, and no session has been held (section 5).

## 2. The console: operations and the endpoints that serve them

The console is a client of the REST/OpenAPI contract through a thin server-side proxy that adds the caller's bearer token and returns the backend's answer unchanged (an allow-list of paths; `console/src/lib/proxy-policy.ts`). It contains no business logic: it never decides who may do what and never computes a state transition.

| Required area | Screen | Operations and endpoints (all `/api/v1`) |
|---|---|---|
| Dashboard | `/` | `GET investigations`, `GET investigations/{id}`, `GET investigations/{id}/timeline`, `GET investigations/approval-requests/{id}`, `GET intelligence/findings` (tiles: open investigations, pending approvals, verification needing attention, findings not yet investigated; verification table; by-state list; finding queue) |
| Findings | `/findings` | `GET intelligence/findings`, `GET intelligence/findings/{id}`, `POST investigations` (open an investigation; idempotent, a finding belongs to at most one), `GET memory/entities/{id}/facts` (names) |
| Investigation list and detail | `/investigations`, `/investigations/{id}` | `GET investigations?state=`, `GET investigations/{id}?asOf=`, `GET investigations/{id}/timeline?asOf=`, `POST investigations/{id}/start`, `POST investigations/{id}/details` (owner, hypothesis; scope is displayed) |
| Claims | detail, Actions and claims | `POST investigations/{id}/actions`, `POST investigations/actions/{id}/start`, `.../withdraw`, `.../claims`; `POST memory/evidence` (evidence references cited by a claim); `GET investigations/{id}/export` (claim statements, auditors) |
| Approvals | `/approvals`, detail, Approvals | `GET investigations/approval-requests/{id}` (fixed decision package and its SHA-256), `POST .../decision` (quotes the displayed hash) |
| Verification | detail, Verification | `POST investigations/{id}/verification-requirements`, `POST investigations/verification-requirements/{id}/runs`, `.../attestations`, `POST investigations/{id}/verification-exceptions`, `GET memory/evidence/{id}` |
| Outcome | detail, Outcome | `POST investigations/{id}/outcomes`, `POST investigations/{id}/risk-acceptance-proposals`, `POST investigations/{id}/reopen` (outcome history with expiry; reopening history) |
| Audit history | `/audit`, detail, Audit and export | `GET audit/records`, `POST audit/verification`; `GET investigations/{id}/export` (download) |
| Notifications | top bar | `GET investigations/notifications` |
| Demo identity provider (demo sign-in only) | `/harness` | not CONTINUUM: a control of the synthetic provider hosted by the environment, so a person can play the administrator who really disabled the account; CONTINUUM learns of it only by read-back |

## 3. Backend capabilities that are missing or limited (reported; DEFERRED by the product owner on 2026-11-15; none implemented)

No backend behaviour was changed for the console. These are findings for the product owner:

| # | Finding | Effect on the console now | Suggested additive follow-up (needs approval) |
|---|---|---|---|
| M1 | There is no list of approval requests. | The approvals inbox and the dashboard tile discover requests from each open investigation's actions and timeline (several reads per investigation). Correct, but it does not scale to many investigations. | `GET investigations/approval-requests?decision=none` |
| M2 | A claim's statement and cited evidence are readable only in the export, which only `auditor_readonly` may read. | Analysts and approvers see that a claim was made, by whom and when, marked "asserted, not verified", but not its text. Auditors can load the statements. | A read endpoint for the claims of an action |
| M3 | There is no "who am I" and no readable list of people for non-administrators. | Names come from the demonstration sign-in file; with a pasted token the console shows short identifiers and asks for an actor identifier where a person must be chosen. | `GET /me`; display names in the read models |
| M4 | The decision package holds identifiers only, and approvers may not read entities. | An approver sees the title, action, impact and fingerprint but the scope as locked identifiers. | Put readable labels in the package when it is made, or allow approvers to read the entities in scope |
| M5 | The account identifier at the source system (the read-back predicate's `sourceRef`) cannot be derived from the entity's facts. | The analyst types it (the demonstration page lists it). | Expose the source reference of an entity |
| M6 | A separation-of-duty refusal is answered with a plain 403. | The console says "Not permitted"; the reason (for example SEC-51) is in the audit history, which auditors can read. This is deliberate non-disclosure, not a defect. | none |
| M7 | The demonstration environment has no control to degrade the source system. | The console shows retry and escalation status from the requirement's policy and results, but the inconclusive path is covered only by the backend test (`InvestigationControlsIT`), not by a console test. | A "make the provider unavailable" control in the environment host |

## 4. Evidence, criterion by criterion

Console end-to-end tests are in `console/e2e`, run in a browser against the real backend started by `ConsoleEnvironmentIT` (real rules, outbox, connector read-back; no mocks of any business outcome). Backend evidence is unchanged from [PHASE4_IMPLEMENTATION_PLAN.md](PHASE4_IMPLEMENTATION_PLAN.md) section 6.

| Criterion | Through the console | Backend test |
|---|---|---|
| P4-AC-01 signature scenario | `04-signature-scenario`: analyst opens the finding, owns it and plans; IAM administrator claims (memory unchanged); read-back finds the account enabled and fails; the administrator really disables it at the provider and claims again; read-back verifies and writes the observed fact; analyst closes | `SignatureInvestigationE2EIT` |
| P4-AC-02 closure bypass | `04`: closing as resolved before verification is refused with `CLOSURE_REQUIRES_VERIFIED_STATE`, shown in the form and as a notice; state unchanged; a `REJECTED` record is in the audit chain | `InvestigationControlsIT` |
| P4-AC-03 separation of duty | `06`: a requester who is also an approver, a claimant who is also a verifier and an owner who is also a risk acceptor are each refused; the refusals are in the audit history | `InvestigationControlsIT` |
| P4-AC-04 failed verification reopens and notifies | `04`: the failed attempt is shown with what was seen; the action is back to work; the administrator's bell shows the notice | `SignatureInvestigationE2EIT` |
| P4-AC-05 inconclusive retry and escalation | Not exercised through the console (finding M7) | `InvestigationControlsIT` |
| P4-AC-06 risk acceptance expiry reopens | `05`: proposal, acceptance by a risk acceptor, closure as risk accepted with expiry, automatic reopening when it expires, earlier closure kept in the history | `InvestigationControlsIT` |
| P4-AC-07 package immutable and as rendered | `05`: the fingerprint shown equals the stored one; the decision is bound to it; a second decision is refused (409) | `InvestigationControlsIT` |
| P4-AC-08 point in time | `04`: the investigation viewed as it was between the failure and the second claim shows the earlier state, one attempt, no outcome, read-only | `SignatureInvestigationE2EIT` |
| P4-AC-09 usability | **WAIVED, PRODUCT OWNER DECISION** (section 5) | not applicable |
| P4-AC-10 export | `04`: an auditor downloads the export; it holds the closed state, both claims and the evidence fingerprint | `InvestigationExportIT` (published schema) |

Other console checks: sign-in, sign-out and a pasted-token check by the backend; the token never reaches page scripts (httpOnly, same-site cookie); the proxy forwards only allow-listed calls and requires a header on state-changing calls; **tenant isolation** (another organisation's analyst cannot open, decide on, start, export or list the working tenant's records, by any route the proxy offers); **forbidden actions** are rejected by the server and shown (analyst deciding an approval, IAM administrator planning remediation, approver closing, analyst exporting, approver reading findings, a person without audit permission reading audit); **loading, empty and error states** (slow answer, empty tenant, unreachable server with retry, unknown record).

## 5. P4-AC-09 disposition: WAIVED, PRODUCT OWNER DECISION

The product owner waived the criterion on 2026-11-15 (record: [PHASE4_ACCEPTANCE_REPORT.md](PHASE4_ACCEPTANCE_REPORT.md) section 3). The waiver is not a usability pass. No usability session has been held and none is claimed. Nothing in this branch simulates a participant, timings or an outcome. What a real session needs is in [usability/P4_AC_09_RUNSHEET.md](usability/P4_AC_09_RUNSHEET.md): one person who is not an engineer and has not seen the console, playing the analyst; a facilitator who does not help; the console environment started with `ops/console/start-console-env.ps1`; the three journeys as tasks; the results recorded by the facilitator from what happened. Such a session remains possible if the product owner later wants it.

## 6. Phase 5 additions (AI enrichment)

| Screen and control | Endpoint(s) | Who may (decided by the backend) |
|---|---|---|
| Finding detail: the AI panel (consequence analysis, similar cases, scope suggestions), status chips, provenance, "Potentially outdated" badge | `GET /api/v1/enrichment/enrichments?subjectKind=FINDING&subjectId=` | analyst, tenant_admin, auditor_readonly (`enrichment.read`) |
| Citation chips resolving to facts, entities, evidence, findings, investigations | `GET /api/v1/memory/facts/{id}`, `GET /api/v1/memory/entities/{id}/facts`, `GET /api/v1/memory/evidence/{id}`, `GET /api/v1/intelligence/findings/{id}`, `GET /api/v1/investigations/{id}` | the viewer's own read permissions; a fact the role cannot read shows as restricted |
| "Trace" drawer: package metadata and hash, model and template, routing, validation report, tokens, cost, latency, attempts (fallback and retry history, failure codes, duplicate-call risk); raw output | `GET /api/v1/enrichment/enrichments/{id}/trace` | `enrichment.trace.read`; raw output only with `enrichment.raw.read` (auditor_readonly) |
| "Run", "Run again", "Draft closing narrative" | `POST /api/v1/enrichment/requests` (202) | analyst (`enrichment.request`, human) |
| Rating and correction | `POST /api/v1/enrichment/enrichments/{id}/feedback` | analyst (`enrichment.feedback`, human); refused for auditors |
| Investigation overview: "Add to scope" on a suggestion | `POST /api/v1/investigations/{id}/details` (the existing command, as the signed-in person) | analyst |
| Outcome tab: "Use as draft of the closing summary" | fills the existing close dialog; `POST /api/v1/investigations/{id}/outcomes` when the person submits | analyst |
| AI settings: policy, kill switch, providers, routes, budget; catalogue and provider health; budget state | `GET/POST /api/v1/ai/policy`, `GET /api/v1/ai/budget`, `GET /api/v1/ai/catalogue` | tenant_admin (`ai.policy.manage`, `ai.policy.read`); budget readable by analyst, tenant_admin, auditor_readonly |
| Dashboard and finding detail: budget notice | `GET /api/v1/ai/budget` | `ai.budget.read` |
| Potentially outdated | `GET /api/v1/memory/conclusions/stale` | analyst, tenant_admin, auditor_readonly |

Proxy allow-list additions: `src/lib/proxy-policy.ts` (tested in `tests/proxy-policy.test.ts`). Browser tests: `e2e/07-ai-enrichment.spec.ts` (9 tests) against the real backend with the stub model; results in [PHASE5_TEST_REPORT.md](PHASE5_TEST_REPORT.md).
