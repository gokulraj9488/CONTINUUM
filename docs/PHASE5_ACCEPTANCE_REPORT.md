# Phase 5 acceptance report

| Item | Value |
|---|---|
| Phase | Phase 5: AI Enrichment and Complete Product Demonstration |
| Branch | `phase5-ai-intelligence` (starting point: tag `phase4-complete`, `764cd45`) |
| Verified code commit | `78cdbdc` (every file under `src/`, `console/`, `pom.xml` and `ops/` is identical in the documentation commit that follows it) |
| **Proposed disposition** | **Superseded by sections B and A (2026-11-17).** P5-AC-03, 05, 06, 07 PASS locally; P5-AC-04 PASS locally (wall clock, after the outbox-lane fix); P5-AC-01 BLOCKED (no CI run); P5-AC-02 NOT RUN; P5-AC-08 NOT RUN. The exit gate is not met. Acceptance awaits the product owner |
| **Status** | **Presented for decision.** Nothing has been merged, tagged or pushed. No live provider was called, no human rated an enrichment, no independent security review was held, and none of these is claimed |
| Criteria | [PHASE5_ACCEPTANCE_MATRIX.md](PHASE5_ACCEPTANCE_MATRIX.md), copied verbatim from the roadmap. **No criterion or threshold was changed** |
| Evidence | [PHASE5_TEST_REPORT.md](PHASE5_TEST_REPORT.md) (every executed run and its numbers), [PHASE5_EVALUATION_REPORT.md](PHASE5_EVALUATION_REPORT.md), [PHASE5_SECURITY_REVIEW.md](PHASE5_SECURITY_REVIEW.md), [PHASE5_RELEASE_NOTES.md](PHASE5_RELEASE_NOTES.md), [demo/SIGNATURE_DEMONSTRATION.md](demo/SIGNATURE_DEMONSTRATION.md) |
| Not claimed | Production readiness. Any model's quality (no live run). Usefulness to analysts (no rating session). Independent usability validation (P4-AC-09 remains waived). An executed CI run (the workflow is written; the branch is not pushed) |

## B. Reviewer demonstration and final status (2026-11-17)

**Added (ADR-024).** A public product introduction and a self-service demonstration. Each visitor gets an isolated sandbox tenant seeded through the real pipeline, with predefined people whose roles the API enforces, a guided tour, a fresh start and exit. See [DEMO_GUIDE.md](DEMO_GUIDE.md). Deployment is prepared ([DEPLOYMENT_GUIDE.md](DEPLOYMENT_GUIDE.md) section 9, [AWS_DEPLOYMENT_PLAN.md](AWS_DEPLOYMENT_PLAN.md)) and **not executed**.

**Verification** (commands and counts in [PHASE5_TEST_REPORT.md](PHASE5_TEST_REPORT.md) section 11), all local, on commit `2277226`:
- backend 243 + 320 tests passed, SpotBugs 0;
- console 22 unit tests passed, build compiled;
- browser 54 passed, 2 skipped by design;
- a demo-profile rehearsal passed the 6 public-demonstration browser tests.

**Criteria (thresholds unchanged):**

| Criterion | Status | Note |
|---|---|---|
| P5-AC-01 | **BLOCKED (CI not read)** | Everything the criterion names passes locally. The branch has been pushed; the CI result could not be read from this machine (private repository, no authenticated GitHub client). It becomes PASS only when an actual CI run is confirmed green |
| P5-AC-02 | **NOT RUN** | Needs a configured live provider, credentials supplied through a secret store, and an approved spend limit. Stub half: 66 of 66 non-compliant statements rejected |
| P5-AC-03 | **PASS (local)** | |
| P5-AC-04 | **PASS (local)** | Wall clock with a slow stub; not a live provider |
| P5-AC-05 | **PASS (local)** | |
| P5-AC-06 | **PASS (local)** | Documented limit: names never recorded in the organisation's data are not recognised |
| P5-AC-07 | **PASS (local)** | |
| P5-AC-08 | **NOT RUN** | No reviewers yet; instructions in [evaluation/P5-AC-08_REVIEWER_INSTRUCTIONS.md](evaluation/P5-AC-08_REVIEWER_INSTRUCTIONS.md); the pooled measurement still needs ratification |

**Exit gate not met:** P5-AC-01 (CI), 02 and 08 are open; no recorded demonstration; no product-owner approval. Not production-ready.

## A. Post-audit engineering (2026-11-17): current status

The release-readiness audit of 2026-11-17 (HEAD `0d1e486`) withdrew the PASS of P5-AC-04, judged P5-AC-01 BLOCKED, and confirmed four defects. This section records what was done on top of `0d1e486` and the status of every criterion now. **Sections 2 and 6 below are the original record of 2026-11-16 and are superseded where they differ.** No threshold was changed.

### A.1 Confirmed defects fixed

| Defect (audit) | Fix | Evidence |
|---|---|---|
| AI provider calls shared the outbox worker with rule evaluation; a slow provider delayed finding creation | Outbox lanes (ADR-023): AI and webhook calls on an external lane with its own threads, slots and per-tenant share | `OutboxLaneIsolationIT`: a provider that really sleeps 12 s per call; 5 findings created in 1.4 to 1.6 s with no enrichment finished; one model call and one enrichment per finding; wall-clock termination-to-enrichment p95 49.2 s (6 findings, stub) |
| Stored independence rule never applied; the claimant check of a person-run read-back untested | SEC-50 is the floor under every rule; SOURCE_NOT_CLAIMANT refuses claimant-registered evidence; SOURCE_IS_SYSTEM_OF_RECORD accepts read-back only | `VerificationIndependenceIT` (6 tests) |
| A draft narrative of hypotheses only was accepted; "Use as draft" dropped the labels | A narrative needs a valid cited claim; the draft keeps "[Supported] ... (cites ...)" and "[Hypothesis, not established]" and a provenance header | `DraftNarrativeIntegrityIT` (4), `narrative-draft.test.ts` (3), browser test 07 |
| Other people's names in free-text titles reached the provider and were stored | Directory pass: every name, e-mail and identifier held in the tenant's memory is redacted from all text; every string value is scrubbed | `TextScrubberTest` (7), `FreeTextPrivacyIT` (2), `ContextPackagePrivacyIT` (2) |

### A.2 Reviewer findings (each investigated before fixing)

| Finding | Result | Fix and test |
|---|---|---|
| D2 request stuck after its outbox event is DEAD | Reproduced (no code closed it) | `OutboxHandler.onDead`; request FAILED (`DELIVERY_FAILED`); `OutboxLaneIsolationIT` |
| D5 feedback correction text not erasable | Reproduced (append-only, untouched by erasure) | V024 and `FeedbackErasure`; `FreeTextPrivacyIT` |
| D6 no deadline on the response body | Reproduced: a 4 s stall held a 1 s timeout for 4 s | Watchdog on the body read; `ProviderAdaptersTest` |
| D7 one tenant's error opened the circuit for all; a budget refusal closed a half-open circuit | Confirmed in code | Only AUTH and MODEL_NOT_FOUND are provider-wide; `release` for budget refusals; `CircuitBreakersTest` |
| D8 cost under-counted without reported usage | Confirmed (one output token charged) | Charged at the full reservation; `BudgetIT` with the new `NO_USAGE` stub fault |
| D9 a comparison could present the subject as its own precedent | Confirmed in the validator | Subject alias excluded; `CitationValidatorTest` |
| D11 precedents not time-bounded | Confirmed | Only findings recorded before the subject; code change |
| D12 concurrent scope edits overwrote each other | Reproduced | Optional `expectedVersion`, `detailsVersion`; `DETAILS_VERSION_CONFLICT`; `SignatureCriteriaEvidenceIT` |

### A.3 Acceptance criteria now

| Criterion | Original threshold (unchanged) | Status | Evidence | Remaining |
|---|---|---|---|---|
| P5-AC-01 | All twelve signature-use-case criteria pass in CI with synthetic connectors and the stub provider | **BLOCKED** | Locally: `SignatureUseCaseIT` (AC-03 and AC-10 assertions strengthened) and `SignatureCriteriaEvidenceIT` (AC-02 wall-clock latency p95 338 ms over 30 events; AC-11 with the rule able to fire; AC-12 across 14 refused writes; recurrence; stale-pending) pass | A CI run (needs permission to push) |
| P5-AC-02 | With a live provider, at least 95% of statements cite valid in-context IDs or are labelled hypothesis; uncited non-hypothesis statements rejected 100% of the time | **NOT RUN** | Stub only: `CitationRejectionCompletenessIT`, 66 of 66 non-compliant statements kept out of storage | A live-provider run over at least 200 findings: keys and a spend approval |
| P5-AC-03 | Enrichment never alters severity or state; impossible by construction and policy-denied | **PASS (local)** | ArchUnit (44 rules), `AiActorPolicyIT`, `EnrichmentNeverChangesStateIT` now covering all four capabilities | Enforcement is in the application, not the database |
| P5-AC-04 | Finding-to-enrichment p95 < 10 min; finding creation never blocked by provider outage | **PASS (local)** | Wall clock: `OutboxLaneIsolationIT` (p95 49.2 s, real 12 s provider delay, findings not blocked); simulated-clock profiles F1 and F2: `EnrichmentLatencyFaultIT` | Stub with a real delay, not a live provider; not run in CI |
| P5-AC-05 | Switching provider per tenant needs no code change and is audited | **PASS (local)** | `ProviderSwitchIT`, browser test 07 | |
| P5-AC-06 | No raw payloads; tenant PII redaction policy respected | **PASS (local)** | `ContextPackagePrivacyIT`, `FreeTextPrivacyIT`, `TextScrubberTest` | Names the tenant never recorded are not recognised (documented) |
| P5-AC-07 | Budget exhaustion degrades gracefully with a visible notice | **PASS (local)** | `BudgetIT` (7), `BudgetConcurrencyIT` (12 concurrent reservations for 5 slots: exactly 5 granted), browser test 07 | |
| P5-AC-08 | Internal reviewers rate at least 70% of consequence analyses "useful and correct" | **NOT RUN** | No ratings exist | At least two real reviewers; ratification of the pooled-score definition (D5-08) |

**Exit gate:** "All P5-AC pass; demo of the full signature use case recorded; approval to proceed." **Not met:** P5-AC-01, 02 and 08 are open, no demonstration recording exists, and the product owner has not approved.

### A.4 Verification of this pass

Commands, exit codes and counts are in [PHASE5_TEST_REPORT.md](PHASE5_TEST_REPORT.md) section 10.

## 0. What a person can do with it

On one machine (nothing is publicly deployed; see [DEPLOYMENT_AND_DEMO.md](DEPLOYMENT_AND_DEMO.md)), a person signs in to a synthetic organisation and, through the console against the real backend:

* sees findings the rule engine drew from the synthetic HRIS and identity provider, and why each exists (the rule's relationship path through the organisation's systems, controls, risks, policies and obligations), with what is not known;
* explores organisational memory: any entity's facts now, as they were or as they were known at a chosen time, each with its source, basis, validity, supersessions and conflicts;
* reads the four AI capabilities, each labelled advisory and produced by the deterministic **stub** provider: consequence analysis with cited claims, hypotheses and unknowns; similar earlier cases with their matched features; scope suggestions a person may add to the investigation; and a draft closing narrative a person edits;
* runs the investigation: ownership, scope, actions, approvals against a fixed decision package, claims, independent read-back verification (a false claim fails; the real fix verifies), and closure only through the verification gate or a risk acceptance with expiry;
* shows a recurrence: re-enabling the account at the demo provider raises a new finding linked to the earlier one, and conclusions that relied on the account being disabled are flagged as potentially outdated;
* audits it: the hash-chained audit history verifies, the evidentiary export validates, and another tenant sees nothing.

Added on 2026-11-16 to make this usable (all covered by the verification of section 6): the memory explorer, the finding's evidence path and recurrence link, the demo organisation's governance context, re-enabling at the demo provider, a fix for a finding page that crashed in the browser, a signed session cookie and a demo access code for access beyond this machine, and security headers.

## 1. Decisions for the product owner

1. **P5-AC-02 (live-provider statement compliance): NOT RUN.** The harness, the metrics and the independent check exist and were executed with the deterministic stub (section 3). A live run needs provider keys and a spend ceiling (decision D5-05), which engineering does not hold. Options: (a) accept Phase 5 with P5-AC-02 recorded as NOT RUN and as a condition that must pass before any model is `APPROVED` and before any real tenant data is sent (today no model is approved and the gateway refuses candidate models outside the harness); or (b) hold acceptance until the live run is recorded.
2. **P5-AC-08 (internal reviewers rate at least 70% of consequence analyses useful and correct): HUMAN VERIFICATION PENDING.** The blinded rating sheet exists (section 4). It needs at least two internal reviewers who did not build the enrichment (decision D5-09). Nothing was simulated and no rating is claimed. Options as for P5-AC-02: accept with the session as a recorded condition, or hold.
3. **Measurement definitions (D5-08).** The definitions proposed in the acceptance matrix, section 4, were used as written (F1 and F2 fault profiles, test-clock latency, the compliance and rejection measures, the blind-rating rule). They are reported here for ratification; they do not alter the criteria.
4. **No model is approved.** The four hosted catalogue entries stay `CANDIDATE` until a recorded live run meets the gates of the implementation specification (section 5.4). Approving one is a product-owner decision after that run.

## 2. Acceptance criteria

Evidence is executed and reproducible on this tree. Backend tests run on real PostgreSQL with forced row-level security as the non-owner application role, with the deterministic stub provider; browser tests drive Chromium against the real backend started by `ConsoleEnvironmentIT`. Test names and numbers: [PHASE5_TEST_REPORT.md](PHASE5_TEST_REPORT.md).

| ID | Criterion (verbatim) | Disposition | Evidence |
|---|---|---|---|
| P5-AC-01 | All twelve signature-use-case criteria (PRODUCT_REQUIREMENTS §7) pass in CI with synthetic connectors and the stub provider | **PASS** (on this machine; the CI workflow itself has not run, see section 7) | `SignatureUseCaseIT`: AC-01 to AC-12 in one run, in order, with AI enrichment (AC-03: the consequence analysis attaches after the finding's transaction committed, created by `system:continuum-ai`, every statement cited or a hypothesis, severity and versions unchanged). `DeterministicDemonstrationIT`: two tenants, identical transcripts and byte-identical model views, equal to the committed `docs/demo/SIGNATURE_DEMONSTRATION.md` with its AI section |
| P5-AC-02 | With a live provider, ≥ 95% of enrichment statements either cite valid in-context IDs or are labelled hypothesis; uncited non-hypothesis statements are rejected 100% of the time | **NOT RUN** (live half). The stub half is executed: see section 3 | `CitationValidatorTest` (3,000-output mutation suite: the production validator and the independent check agree on every output; rejection of uncited claims 100%); `EnrichmentFailureHandlingIT` (every persisted enrichment re-validates against its stored package); `EvaluationHarnessIT` with the stub (section 3). No live provider was called |
| P5-AC-03 | Enrichment never alters severity or state; attempts are impossible by construction (no code path) and policy-denied (SEC-54) | **PASS** | Static: `ArchitectureTest` (13 new rules: `enrichment` reaches other modules only through read-only classes, nothing depends on it, no raw payloads, pure domain package), `NoRawPayloadAccessInAiTest`. Policy: `AiActorPolicyIT` (every one of the 59 actions except the five reads and `enrichment.system` is an explicit DENY for `ai_system`; the role cannot be granted to anyone else; no human may run the pipeline step). Behaviour: `EnrichmentNeverChangesStateIT` (under every hostile output mode, findings, severities, investigations, actions, approvals, verification, outcomes and facts are identical before and after; no row outside schema `enrichment` names the AI actor) |
| P5-AC-04 | Finding-to-enrichment p95 < 10 min; finding creation is never blocked by provider outage | **PASS** | `EnrichmentLatencyFaultIT` profile F1 (primary fails 30% transiently and times out on 10%, latency 0.5 to 20 s, fallback healthy, test clock): 200 findings, 200 enriched, p95 **30.2 s** (p50 14.3 s, max 37.6 s), evidence in `target/evidence/p5-ac-04-f1.json`. Profile F2 (every provider down for 30 minutes of test time): every finding committed with the same rule results, no AI work inside the finding transaction, enrichment requests failed or retrying, new findings enriched after recovery |
| P5-AC-05 | Switching provider per tenant requires no code change and is audited | **PASS** | `ProviderSwitchIT`: two stub providers under two provider ids; each capability re-routed through `POST /api/v1/ai/policy` alone (no code, no restart); the next enrichment's provenance names the new provider; `ai.policy.update` in the audit chain with both versions, chain valid; another tenant unaffected; stale version refused; only a person may change the policy. Console: an administrator switches the provider, an analyst is refused |
| P5-AC-06 | Context packages contain no raw payloads and respect tenant PII redaction policy | **PASS** | `ContextPackagePrivacyIT` with seeded canaries (a person's name and e-mail from HRIS events, raw-envelope-only values, a second tenant's data): none reaches a package, a captured provider request, a stored output, a log line or the audit log; only the pseudonym token appears; a prompt-injection string on a control description reaches the package only inside an `UNTRUSTED` item and never a log line; free text cannot be switched on by the tenant while the operator forbids it; personal values are never sent whatever the policy says. `NoRawPayloadAccessInAiTest`; the harness's M7 (PII leakage) is 0 on the stub run (section 3) |
| P5-AC-07 | Per-tenant AI budget exhaustion degrades gracefully with a visible notice | **PASS** | `BudgetIT`: a nearly used budget keeps only the priority capabilities; a used-up budget stops AI with a visible notice while findings continue; crash tests at four points settle every attempt once (`OUTCOME_UNKNOWN` when the outcome cannot be established, charged conservatively, never twice). Console: the used-up budget notice on the finding page |
| P5-AC-08 | Internal reviewers rate ≥ 70% of consequence-analysis enrichments as "useful and correct" on a synthetic set | **HUMAN VERIFICATION PENDING** (not a pass, not a fail) | The blinded export exists (section 4). No reviewer has rated anything. Never simulated |

## 3. P5-AC-02 record

* **Live half: NOT RUN.** No request was sent to Gemini, Groq or Ollama at any point. The adapters are tested against recorded responses (`ProviderAdaptersTest`) and the providers' documentation as read on 2026-11-15 (evaluation report, section 2, items V1 to V6).
* **Stub half: executed.** `EvaluationHarnessIT` run `20261116T014800-stub-a` with the deterministic stub: 200 synthetic findings in six families, 483 invocations, 2,468 raw statements; statement compliance 1.000 with a cited-claim rate of 1.000 and a hypothesis rate of 0.094; invalid-citation rate 0; schema validity 1.000; personal-data canary leaks 0; no fallback or retry. Rejection completeness (part 2) is not measurable on healthy stub output (no uncited claim was produced); it is proved by `CitationValidatorTest`, where 3,000 generated violating outputs are rejected 100% and judged identically by the production validator and the independent check. Detail: [PHASE5_EVALUATION_REPORT.md](PHASE5_EVALUATION_REPORT.md), section 5.
* **What the stub run proves and does not prove.** It proves that the harness builds the dataset through the real connectors and rule engine, that the metrics and the independent check work, that uncited claims are rejected completely and that no personal-data canary leaves the system. It proves nothing about any model's quality: the stub answers from the package it receives.
* **How to run the live half** (needs D5-05): keys as secret references, then the command in the evaluation report, section 3, with a spend ceiling at the provider. The result goes to `docs/evaluation/<runId>/` and this report is amended with the disposition.

## 4. P5-AC-08 record

* **Disposition:** HUMAN VERIFICATION PENDING.
* **What exists:** [evaluation/20261116T014800-stub-a/blind-rating-sheet.md](evaluation/20261116T014800-stub-a/blind-rating-sheet.md): 200 consequence analyses in seeded random order, without provider or model identity, with no personal data and no internal identifier. They come from the stub run of section 3.
* **What is needed (D5-09):** at least two internal reviewers who did not build the enrichment rate at least 50 items in the sheet, each `USEFUL_CORRECT`, `USEFUL_WITH_ERRORS`, `CORRECT_NOT_USEFUL` or `NOT_USEFUL_INCORRECT`; the pooled share of `USEFUL_CORRECT` must be at least 0.70. The key file is kept apart from the sheet and is opened only after the ratings are in. The result is recorded as `docs/evaluation/blind-rating-<date>.md` with the reviewers' roles, per-reviewer shares and agreement.
* **Caveat the reviewers must know:** the items in the current sheet come from the stub, not from a model. A rating session on stub output measures the pipeline's readability, not a model's usefulness; the session that counts for P5-AC-08 should rate the output of the live run.

## 5. Design-review corrections A to E

| Correction | Where it is | Proof |
|---|---|---|
| A. Personal data: EXCLUDE by default, pseudonymised when included, never a raw value | `PersonalDataRules`, `TextScrubber`, `ContextPackager`; policy defaults in `AiPolicy` (human-entered and evidence text off, operator permission required; record names, titles and descriptions sent only as untrusted text) | `EnrichmentDomainTest`, `AiPlatformUnitTest`, `ContextPackagePrivacyIT` |
| B. Budget: reservation before every call, `OUTCOME_UNKNOWN`, idempotent settlement, nothing charged twice | `BudgetLedger`, `InvokeHandler`, `CrashPoints` | `BudgetIT` (four crash points), `EnrichmentFailureHandlingIT` |
| C. Two-phase outbox: prepare and complete in short tenant transactions, the model call outside any transaction, leases and fencing, kill switch re-checked before persisting | `TwoPhaseOutboxHandler`, `OutboxCheckpoints`, `InvokeHandler` | `EnrichmentFailureHandlingIT` (`DISCARDED_KILLED`), `BudgetIT`, `EnrichmentLatencyFaultIT`, `EnrichmentNeverChangesStateIT` |
| D. AI boundary: the actor `system:continuum-ai` with the reserved role `ai_system`, explicit denials, read-only access, enrichment-only persistence, build-time enforcement | V023 (75 rules: 6 ALLOW and 53 explicit DENY for `ai_system`, `enrichment.system` denied to every human role, 15 human reads), `ArchitectureTest`, `platform.guard_ai_system_role` | `AiActorPolicyIT`, `EnrichmentNeverChangesStateIT`, `ProvisioningIT` (three actors, 184 template rules), `SignatureUseCaseIT` (AC-10, AC-12) |
| E. Evaluation integrity: compliance next to cited-claim, hypothesis and invalid-citation rates, an independent check, all-hypothesis output rejected, real reviewers only | `EvaluationHarnessIT`, `IndependentCitationCheck`, `CitationValidator` (`REJECTED_NO_VALID_CLAIM`) | `CitationValidatorTest`, the stub run (section 3), the blind export (section 4) |

## 6. Verification on the final tree

Executed for this report on 2026-11-16, on commit `78cdbdc`, sequentially on one developer machine (7.5 GB RAM, Docker Desktop). Full commands and logs: [PHASE5_TEST_REPORT.md](PHASE5_TEST_REPORT.md), sections 2, 5 and 6.

| Check | Result |
|---|---|
| Backend: `mvn -B -o clean verify` | **BUILD SUCCESS**, exit code 0, 20:01 min. 229 unit and architecture tests + 293 integration tests = **522 tests, 0 failures, 0 errors, 0 skipped** |
| SpotBugs | `BugInstance size is 0` |
| Spotless | 318 files clean, 0 need changes |
| Architecture tests | `ArchitectureTest`: 44 rules (13 new), all passing; `NoRawPayloadAccessInAiTest` passing |
| Migrations | V001 to V023 applied to an empty PostgreSQL 16 by every integration test class; `MigrationAndPrivilegeIT` passing |
| REST contract | `OpenApiContractIT` and `TenantIsolationApiIT` passing (72 of 72 operations, each with a cross-tenant case) |
| Signature use case with AI | `SignatureUseCaseIT` passed (AC-01 to AC-12 in order); `DeterministicDemonstrationIT` passed (two tenants identical, equal to the committed transcript) |
| Stub evaluation harness | `EvaluationHarnessIT` passed, run `20261116T014800-stub-a`: 200 findings, 483 invocations, compliance 1.000, canary leaks 0 |
| Console | typecheck and lint clean; Vitest 17 passed; `next build` succeeded |
| Browser end-to-end | Playwright (Chromium) against a freshly started backend: **48 passed, 0 failed, 1 skipped** (screenshot helper, by design), exit code 0 |

## 7. Known limitations

* P5-AC-02 NOT RUN and P5-AC-08 HUMAN VERIFICATION PENDING (sections 3 and 4). No model is approved; the AI is not usable in production with a hosted model until a live run is recorded and a model approved.
* The GitHub Actions workflow is written and not executed; "pass in CI" for P5-AC-01 is shown by the same commands on one developer machine.
* No independent (second-person) security review and no second-person review of the prompt templates. The security review in `PHASE5_SECURITY_REVIEW.md` is the engineer's own.
* Residency (SEC-16) needs a Vertex AI adapter, which is not built; Ollama was not run.
* The AI actor shares the application's database role; PostgreSQL does not distinguish it (the separation is the authorisation boundary, the architecture rules and the absence of code paths).
* Single-instance circuit-breaker state; no retention purge of packages and outputs; no load test of the AI path with many tenants.
* One timing-sensitive Phase 3 test (`WebhookIngestionIT`, rate limiting) fails under heavy machine load and passes alone; unchanged.
* P4-AC-09 (usability) remains waived from Phase 4; the console's AI screens were tested by an engineer-written browser suite only.
* Synthetic data and synthetic connectors only. **Not production-ready.**

## 8. Release readiness (as presented for approval)

| Check | Result |
|---|---|
| `main` (`764cd45`, tag `phase4-complete`) is an ancestor of `phase5-ai-intelligence` | Yes; a fast-forward merge is possible |
| Phase 4 history and tags | Unchanged; no historical acceptance report was altered |
| Working tree | Clean after the documentation commit, except untracked local logs that are not committed. `console-session/` (tokens) is gitignored and is removed when the environment stops. No token, credential or environment file is tracked |
| Secrets | No key, token or credential is tracked (`NoHardcodedSecretsTest`); `console-session/` is gitignored and was removed after the browser runs |
| Release tag proposed | `phase5-complete` (annotated). **Not created** |

Commands for the product owner to authorise (**not executed**; nothing has been merged, tagged or pushed):

```
git checkout main
git merge --ff-only phase5-ai-intelligence
git tag -a phase5-complete -m "Phase 5 accepted: P5-AC-01, 03, 04, 05, 06, 07 pass; P5-AC-02 not run; P5-AC-08 human verification pending"
git log --oneline -3 && git tag -n1 phase5-complete
```

Pushing, if wanted, is a separate decision.

## 9. Approval

Awaiting the product owner's decision on section 1. This section is filled in only with the product owner's own words.
