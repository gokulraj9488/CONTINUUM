# Phase 4 acceptance report

| Item | Value |
|---|---|
| Phase | Phase 4: Persistent Investigation and Independent Verification |
| Branch | `phase4-investigations` (starting point: tag `phase3-complete`, `bed2301`) |
| Verified code commit | `5da163c` (every file under `src/`, `console/`, `pom.xml`, `ops/` is identical in the documentation commits that follow it; checked by `git diff 5da163c HEAD -- src console pom.xml ops docs/api`) |
| **Disposition** | **PHASE 4 ACCEPTED WITH DOCUMENTED PRODUCT-OWNER WAIVER OF P4-AC-09 AND DEFERRED ADDITIVE BACKEND IMPROVEMENTS** (approved by the product owner, 2026-11-15) |
| **Status** | **ACCEPTED AND RELEASED.** The product owner reviewed this report and explicitly authorised the merge, the release tag `phase4-complete` and publication to GitHub (section 9) |
| Not claimed | Production readiness. Independent usability validation. Any AI capability (Phase 5) |

## 1. Product-owner decisions

1. **P4-AC-09: WAIVED, PRODUCT OWNER DECISION.** See section 3.
2. **All additive backend improvements are DEFERRED.** See section 4. None was implemented.

## 2. Acceptance criteria

Evidence is executed and reproducible. Backend tests run on real PostgreSQL with forced row-level security. Console tests drive a browser against the real backend started by `ConsoleEnvironmentIT`; no business outcome in them is simulated. Detail: [PHASE4_IMPLEMENTATION_PLAN.md](PHASE4_IMPLEMENTATION_PLAN.md) sections 6, 7 and 9; [CONSOLE_SCOPE_AND_API_MAPPING.md](CONSOLE_SCOPE_AND_API_MAPPING.md) section 4.

| ID | Criterion | Disposition | Evidence |
|---|---|---|---|
| P4-AC-01 | AC-04 to AC-08 and AC-10 of the signature use case with synthetic connectors, no AI | **MET** | `SignatureInvestigationE2EIT`; the same scenario through the console (`04-signature-scenario`); the deterministic transcript `docs/demo/SIGNATURE_DEMONSTRATION.md` |
| P4-AC-02 | Closure as resolved impossible without verification; bypass rejected and audited | **MET** | `InvestigationControlsIT` (every state, other outcomes, over HTTP); `InvestigationStateMachineTest`; console: refusal `CLOSURE_REQUIRES_VERIFIED_STATE` shown, `REJECTED` record in the audit chain |
| P4-AC-03 | Claimant cannot verify own action; requester cannot approve own request; owner cannot accept own risk | **MET** | `InvestigationControlsIT`; console tests with people who hold the roles but are refused by the rule (refusals confirmed in the audit history) |
| P4-AC-04 | Failed verification reopens the action and notifies within 1 minute | **MET** | `SignatureInvestigationE2EIT` (notification time minus result time); console shows the failed attempt and the notice |
| P4-AC-05 | Inconclusive verification retries by policy, escalates after the maximum | **MET, by backend tests only.** There is no complete console demonstration | `InvestigationControlsIT` (retry on the policy interval, escalation after the maximum, no further retries, a person can still run it). The console displays the retry status from the requirement's policy and results; the demonstration environment has no control to make the source unavailable (deferred, section 4) |
| P4-AC-06 | Risk acceptance expiry reopens automatically | **MET** | `InvestigationControlsIT` (time travel); console test with a real expiry |
| P4-AC-07 | Approval decision package immutable and as rendered | **MET** | `InvestigationControlsIT`; console: displayed fingerprint equals the stored one, decision bound to it, second decision refused (409) |
| P4-AC-08 | Point-in-time query returns the historical state | **MET** | `SignatureInvestigationE2EIT`; console point-in-time view |
| P4-AC-09 | Moderated usability session without engineering assistance | **WAIVED, PRODUCT OWNER DECISION** (not a pass) | Section 3 |
| P4-AC-10 | Export validates against a published schema and contains every evidence hash | **MET** | `InvestigationExportIT` against `docs/api/investigation-export.schema.json`; console download checked |

## 3. P4-AC-09 waiver record

* **Disposition:** WAIVED, PRODUCT OWNER DECISION (recorded 2026-11-15).
* **Rationale given by the product owner:** the independent non-engineer usability session was not conducted; no participant, timings, observations or usability outcome are claimed; the product owner explicitly accepts this limitation to avoid indefinitely blocking Phase 4; the waiver does not constitute a usability pass.
* **What exists:** a minimal operator console, tested for function, authorisation, tenant isolation and error states by an engineer-written browser suite; a self-contained session procedure ([usability/P4_AC_09_RUNSHEET.md](usability/P4_AC_09_RUNSHEET.md), marked as not held).
* **What does not exist:** any evidence that a real analyst can complete J2 to J4 unassisted. No participant, no timings, no observations, no `outcome.txt`.
* **Consequence:** whether the console is usable by its intended people is **unknown**. The run sheet remains available if the product owner later wants the session.

## 4. Deferred additive backend improvements

Decided 2026-11-15: not implemented now. Until they are done, each limitation below stands. (Findings M1 to M7 in [CONSOLE_SCOPE_AND_API_MAPPING.md](CONSOLE_SCOPE_AND_API_MAPPING.md) section 3.)

| Deferred improvement | Limitation until then |
|---|---|
| Approval list endpoint (M1) | The approvals inbox and dashboard tile discover requests by reading every open investigation's actions and timeline: correct, but it does not scale to many investigations |
| Claims read endpoint (M2) | A claim's statement and cited evidence are readable only in the export, which only auditors may read; analysts and approvers see that a claim exists, not its text |
| Readable people and identity endpoint (M3) | No "who am I"; names come from the demonstration sign-in file, otherwise the console shows short identifiers |
| Richer decision-package readability (M4) | The package holds identifiers; approvers cannot read the entities, so the scope shows as locked identifiers |
| Source-unavailable demonstration control (M7) | The inconclusive retry and escalation path is covered by backend tests only, not shown in the console |
| Operator-facing separation-of-duty explanations (M6) | A refusal is a plain "not permitted"; the reason is recorded in the audit history, which auditors can read |
| Not on the product owner's list, also unaddressed (M5) | The read-back account reference at the source system must be typed by the analyst |

## 5. Console

Architecture and run instructions: [console/README.md](../console/README.md). A thin Next.js, TypeScript and Tailwind client of the REST contract through an allow-listed server-side proxy; httpOnly same-site session cookie; no business logic, no database access, no AI. Supported workflows: dashboard; findings and opening an investigation; investigation ownership, scope, hypothesis, state, timeline and point-in-time view; actions, claims and evidence references; approvals against the fixed decision package; verification requirements, runs, attestations, exceptions and attempts; closure, risk acceptance with expiry, reopening and outcome history; audit history and chain verification; export; notifications. The sign-in is a demonstration stand-in for OpenID Connect.

## 6. Verification on the final tree

Executed for this report on commit `5da163c` (no source changed since the previous report; these are new runs, not carried over).

| Check | Result |
|---|---|
| Backend: `mvn -B clean verify` | **BUILD SUCCESS**, 15:22 min, finished 2026-11-15T03:44:20+05:30. 190 unit and architecture tests + 263 integration tests = **453 tests, 0 failures, 0 errors, 0 skipped** |
| SpotBugs | BugInstance size is 0 |
| Spotless | 246 files clean, 0 need changes |
| Architecture tests | `ArchitectureTest`: 31 rules, all passing |
| REST contract coverage | `OpenApiContractIT`: 63 of 63 operations covered; `TenantIsolationApiIT` passing (every endpoint's cross-tenant behaviour) |
| Signature demonstration | `DeterministicDemonstrationIT` passed: the scenario run twice in two tenants gives identical transcripts, equal to the committed `docs/demo/SIGNATURE_DEMONSTRATION.md`. `SignatureInvestigationE2EIT`, `InvestigationControlsIT` (12) and `InvestigationExportIT` also passed |
| Frontend typecheck | `tsc --noEmit` clean |
| Frontend lint | ESLint clean |
| Frontend unit tests | Vitest: 3 files, 14 tests passed |
| Frontend production build | `next build` succeeded |
| Browser end-to-end tests | Playwright (Chromium) against the real backend started fresh by `ConsoleEnvironmentIT` for this run: **36 passed**, 0 failed; 1 screenshot helper skipped by design |
| Source identity | `git diff 5da163c HEAD -- src console pom.xml ops docs/api` is empty |

## 7. Known limitations

* P4-AC-09 waived; no independent usability evidence; usability of the console is unknown.
* Deferred backend improvements in section 4.
* Verification timing is `immediate` only; the two-person independence rule and periodic re-verification are not available (refused with a clear code). Templates, PDF export and scope editing are not built. No outbound notification channel exists (a stored record and the timeline).
* Read-back runs inside the command transaction, acceptable for the synthetic connectors and to be moved out for a slow real connector.
* Scoped roles (organisational unit, impact class) are not implemented; approvals are by role and by the separation-of-duty rules.
* Demonstration sign-in only; no OpenID Connect sign-in. One tenant per person, one machine, no load test of this module, no security penetration test of the console.
* Synthetic data and synthetic connectors only. **Not production-ready.**

## 8. Release readiness (as presented for approval)

| Check | Result |
|---|---|
| `main` (`bed2301`, tag `phase3-complete`) is an ancestor of `phase4-investigations` | Yes |
| Fast-forward merge possible | Yes; the branch is 6 commits ahead of `main` and `main` has no commit the branch lacks |
| Release commit | The head of `phase4-investigations` after the documentation commit that adds this report (`git rev-parse phase4-investigations`). Verified code: `5da163c`; the documentation commits after it change only `docs/`, `README.md` and `CHANGELOG.md` |
| Working tree | Clean except untracked local logs, which are not committed. The sign-in file with tokens (`console-session/`) is gitignored and was removed after the runs. No token, credential or environment file is tracked |
| Release tag proposed | `phase4-complete` (annotated). **Not created** |

Commands for the product owner to authorise (**not executed**; nothing has been merged, tagged or pushed):

```
git checkout main
git merge --ff-only phase4-investigations
git tag -a phase4-complete -m "Phase 4 accepted with a documented product-owner waiver of P4-AC-09 and deferred additive backend improvements"
git log --oneline -3 && git tag -n1 phase4-complete
```

Pushing, if wanted, is a separate decision.

## 9. Approval and release

* **Product-owner decision (2026-11-15):** "I explicitly AUTHORISE the completion and release of CONTINUUM Phase 4." Approved: P4-AC-09 WAIVED, PRODUCT OWNER DECISION (no independent usability session was conducted; no participant or usability pass is claimed); additive backend improvements deferred (approval list, claims read, readable people and identity, richer decision-package readability, source-unavailable demonstration control, additional separation-of-duty explanations); disposition **PHASE 4 ACCEPTED WITH DOCUMENTED PRODUCT-OWNER WAIVER OF P4-AC-09 AND DEFERRED ADDITIVE BACKEND IMPROVEMENTS**.
* **Release:** `phase4-investigations` fast-forward merged into `main`; annotated tag `phase4-complete` on the merge result; `main`, the tag and the branch pushed to `https://github.com/gokulraj9488/CONTINUUM.git`. The release commit is the commit that adds this section (`git rev-parse phase4-complete^{commit}`); it changes documentation only, so the verification of section 6 applies to it unchanged.
* **Not claimed:** production readiness, independent usability validation, any AI capability.
