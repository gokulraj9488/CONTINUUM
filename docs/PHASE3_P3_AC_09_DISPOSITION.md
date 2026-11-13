# CONTINUUM — P3-AC-09 Disposition Record

| Field | Value |
|---|---|
| Document | PHASE3_P3_AC_09_DISPOSITION.md |
| Criterion | P3-AC-09: a rule-author persona creates and activates a simple rule from documentation alone in under one hour (usability session, internal) |
| **Disposition** | **WAIVED — PRODUCT OWNER DECISION** (2026-11-14) |
| What this is not | **Not a pass. The independent non-engineer usability session was not conducted. No independent usability success is claimed.** The criterion as written was neither met nor failed; the product owner waived it |
| Phase 3 outcome | **PHASE 3 ACCEPTED WITH DOCUMENTED PRODUCT-OWNER WAIVER OF P3-AC-09** |
| History kept | [PHASE3_USABILITY_SESSION.md](PHASE3_USABILITY_SESSION.md) (procedure and empty results sheet), [usability/P3_AC_09_RUNSHEET.md](usability/P3_AC_09_RUNSHEET.md) and the earlier statuses (NOT RUN, NOT VERIFIED) in the commit history are unchanged |

## 1. The decision (product owner, 2026-11-14, quoted)

> I am making an explicit product-owner decision to close Phase 3 and proceed to Phase 4. The independent non-engineer participant required for P3-AC-09 is unavailable. I do not want the entire product roadmap blocked indefinitely by this external dependency. Change P3-AC-09 from NOT VERIFIED to: WAIVED — PRODUCT OWNER DECISION. [...] The independent non-engineer usability session was not conducted. No independent usability success is claimed. The product owner accepts this limitation and authorises proceeding without the independent usability evidence. Do not fabricate a participant, timings, observations or outcome.txt.

## 2. Rationale, as recorded (what was and was not done)

| Statement | Status, stated precisely |
|---|---|
| The application and the usability environment were smoke-tested | True. `UsabilitySessionEnvironmentIT` smoke run (2026-11-13, no participant) and a live environment started 2026-11-14 01:16 IST by `ops/usability/start-session.ps1` on JDK 21 |
| Facilitator authentication and API prechecks passed | True (2026-11-14 01:25 IST): unauthenticated requests and a forged token received 401; the generated token received 200; the five built-in rules were listed and ACTIVE |
| Initial findings verified: Alex Sample CRITICAL, Sam Sample HIGH | True. `R-ACCESS-001` produced exactly two findings: Alex Sample CRITICAL, Sam Sample HIGH. Robin Sample (still employed) and Kim Sample (account disabled) have none |
| The six-request Postman collection was imported and exercised | **Corrected.** The collection was **inspected** (six requests, no request bodies, bearer token set) and its **six requests were exercised over HTTP from a command line** in the self-run rehearsal below. It was **not imported into Postman**; that was not done and is not claimed |
| The independent non-engineer session was not conducted | True |
| No independent usability success is claimed | True |
| The product owner accepts the limitation | The product owner's decision (section 1) |

## 3. SELF-RUN REHEARSAL — NOT INDEPENDENT USABILITY EVIDENCE

**This is not a usability session, a participant or a result.** It was run on 2026-11-14 at about 01:58 to 02:00 IST by the engineer (Claude) who wrote the guide and the session environment and who knows the system. It does not satisfy, and is not offered in place of, the participant criterion. No timing is recorded because none is meaningful. The files are `selfrun-rehearsal-outcome.txt` and `precheck-verify-no-participant.txt` in the untracked, uncommitted `usability-session/` folder, which also holds a token and the facilitator notes and is never committed. There is no `outcome.txt`: none was produced and none is invented.

The six requests of the participant collection, with a rule written for the task in [PHASE3_USABILITY_SESSION.md](PHASE3_USABILITY_SESSION.md) section 4 (`R-LEAVER-PRIVILEGED`: the person's `employment_status` is `TERMINATED`, and an enabled account with `privileged` true is held):

| # | Request | Result |
|---|---|---|
| 1 | `POST /api/v1/intelligence/rules` | 201; version 1, `INACTIVE`; accepted on the first attempt (no validation error) |
| 2 | `POST /api/v1/intelligence/runs/dry-run`, window 2026-10-01 to 2026-12-31 | 200; 8 evaluations, 1 `MATCH`, 7 `NO_MATCH`, 0 `INDETERMINATE`; `wouldCreateFindings` 1, the sample is Alex Sample's entity, `CRITICAL`; live finding versions 2 before and 2 after (nothing changed); 371 ms |
| 3 | `POST .../R-LEAVER-PRIVILEGED/versions/1/activation` | 200; `ACTIVE` |
| 4 | `GET /api/v1/intelligence/findings?ruleKey=R-LEAVER-PRIVILEGED` | 200; **no finding after 30 seconds of watching** (see the observation below) |
| 5 | `GET /api/v1/intelligence/findings/{id}` (Alex's finding from the built-in rule) | 200 |
| 6 | `POST .../R-LEAVER-PRIVILEGED/deactivation` | 200; `INACTIVE` |

What the application itself read back afterwards (`selfrun-rehearsal-outcome.txt`): one authored version, none active (deactivated in step 6), no finding by the authored rule.

### Observation that matters if a session is ever held

**Activating a rule does not produce a live finding for people who were already in the data**: evaluation is triggered by new facts (the guide's section 7 says so in general terms: "the rule is active but nothing appears: no new fact has triggered it yet"). The dry-run does find Alex Sample. The task in the procedure asks the participant to "show me the finding it produces for the sample person" (and success criterion 4 reads the participant's *live* findings in `outcome.txt`). With the environment as built, **step 4 cannot be completed as written**: a participant who activates a correct rule would see no finding. This is a defect of the session design (environment and task), not of the rule engine and not of the dry-run; it was found by the rehearsal and is **not fixed** here, because the product owner waived the session and fixing it is outside this closure.

Recorded follow-up (not started, not scheduled): before any future session, make the environment raise a fresh trigger after activation (for example a new observation of the leaver's account state) or change the task and criterion 4 to accept the dry-run sample; then re-run the environment smoke test.

### What the rehearsal does support, and what it does not

* It supports that the rule language, the validation path, the dry-run report and the activation and deactivation requests work together through the real API and give the correct answer (Alex only) for the task's data.
* It does **not** show that a non-engineer can author the rule from the guide in under an hour, unaided. That is exactly the question the criterion asks and it stays unanswered.

## 4. Limitation accepted with the waiver

The usability of rule authoring for non-engineers is **unverified**. The guide ([RULE_AUTHORING_GUIDE.md](RULE_AUTHORING_GUIDE.md)) was written by its author, its example rule is parsed by a test, and nobody else has used it. The session procedure, environment, task card and run sheet remain in the repository and may be used later; a future session passing would add evidence and could be recorded here without changing this waiver's history. The step 4 defect above must be dealt with first.
