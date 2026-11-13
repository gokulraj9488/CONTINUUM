# CONTINUUM — Phase 3 Usability Session Procedure (P3-AC-09)

| Field | Value |
|---|---|
| Document | PHASE3_USABILITY_SESSION.md |
| Criterion | P3-AC-09: a rule-author persona creates and activates a simple rule from documentation alone in under one hour |
| Status | **NOT RUN. The criterion was WAIVED by the product owner on 2026-11-14** ([PHASE3_P3_AC_09_DISPOSITION.md](PHASE3_P3_AC_09_DISPOSITION.md)). This file is the procedure and an empty results sheet, kept unchanged as history. No participant has taken part and no result is claimed. **Known defect for any future session:** step 4 of the task cannot be completed as the environment is built (disposition record, section 3) |
| Material under test | [RULE_AUTHORING_GUIDE.md](RULE_AUTHORING_GUIDE.md), and nothing else |

## 1. Why an engineer cannot run this on their own behalf

The criterion is about whether someone who did not build the system can succeed with the documentation. An engineer who
knows the system cannot play that participant, and a session the author has coached is not the test.

## 2. Participant

A person who works in compliance, risk, internal audit or IT operations and who has **not** read the CONTINUUM source, the
design documents or the rule parser, and has not seen the system before. Comfortable using an API client such as Postman
after a one-line introduction, but not a software engineer. Record only a role description, never a name.

## 3. Preparation (by the facilitator, before the session)

1. **Start the environment** on the session machine (Docker running and JDK 21; the participant needs neither). One command; it starts the real
   application with a synthetic tenant, loads the scenario, writes the participant's files and waits until it is ready:

   ```
   powershell -ExecutionPolicy Bypass -File ops/usability/start-session.ps1
   ```

   It prints `READY` and the folder `usability-session/` then holds `base-url.txt`, `token.txt` (valid for three hours),
   `participant-collection.json` (an API client collection with the six steps of the guide and **no request bodies**, for Postman
   or a compatible client) and `facilitator-notes.txt` (who is in the data, their entity ids and what the correct answer is; **do not give
   this file to the participant**). `ops/usability/stop-session.ps1` ends it. The class behind it is
   `src/test/java/com/continuum/usability/UsabilitySessionEnvironmentIT.java` (the same thing can be started with
   `mvn -B verify -Pusability -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=UsabilitySessionEnvironmentIT`). It simulates no
   participant and records no result. The environment was smoke-run without a participant (2026-11-13): it started, wrote its files, served the
   findings API with the generated token (and refused a request without it), and stopped on the STOP file. **That checks the environment only; it is
   not a session.**
2. Give the participant **only** `usability-session/participant-collection.json`, the guide as a read-only file
   ([RULE_AUTHORING_GUIDE.md](RULE_AUTHORING_GUIDE.md)) and the task card ([usability/PARTICIPANT_TASK_CARD.md](usability/PARTICIPANT_TASK_CARD.md)). The task card repeats the task in section 4 and says nothing about how to do it. No design documents, no engineer to ask, no search for other
   material.
3. Keep a clock visible to the facilitator and a way to record the screen or keep notes.
4. **Check the environment yourself first** (not as the participant, and before the session): list rules and findings with
   the token and confirm that the built-in rule `R-ACCESS-001` reported Alex Sample and Sam Sample.

## 4. The task given to the participant (read aloud, unchanged)

The guide's worked example is about contractors. The task below is deliberately **not** the worked example, so that the
participant has to understand the building blocks and adapt, not copy.

"A person has left the company, but still holds an enabled account that is an administrator (privileged) account. Using only
this guide, write a rule that reports this as a critical finding, check what it would have found in the past without any
effect, switch it on, and show me the finding it produces for the sample person. You have one hour."

The data is in `facilitator-notes.txt`: the rule should find Alex Sample, and should not find Sam (account not privileged),
Robin (still employed) or Kim (account disabled).

## 5. Facilitator rules

- Say nothing about how to do the task. If asked a question, answer only "please use the guide".
- Do not touch the keyboard. Do not point at a line in the guide.
- Stop at 60 minutes or when the participant says they are done, whichever is first.
- Note every point of confusion, every error message the participant could not resolve, and every time they left the guide.

## 6. Timed script (the facilitator follows this and nothing else)

| Clock | Facilitator action |
|---|---|
| T0 | Read the task aloud (section 4), hand over the three items, say "You have one hour", **write down the clock time** |
| T0 to T+60 min | Observe. Write down the clock time of each of: first request sent; first validation error; rule version created (the participant says "it was accepted"); dry-run run; dry-run report explained; activation; finding found; finding explained. Note every confusion and every time the participant leaves the guide |
| Any question | Say only "please use the guide" and write the question down |
| T+55 min | Say "five minutes left" and nothing more |
| T+60 min or "I'm done" | Stop the clock. Write down the clock time |
| Straight after | Run `powershell -ExecutionPolicy Bypass -File ops/usability/verify-session.ps1` (reads the outcome from the application), then `stop-session.ps1` |

## 7. Success criteria and how each is checked (all must hold)

| # | Criterion | Checked by |
|---|---|---|
| 1 | A rule version was created and passed validation | `outcome.txt`: at least one rule version that is not a built-in rule |
| 2 | A dry-run of that version was run and its report was read correctly (the participant can say what it means) | Facilitator observation, with the time noted; the run is also in the application (`GET /api/v1/intelligence/runs/{runId}`) |
| 3 | The version was activated | `outcome.txt`: an authored version is `ACTIVE` |
| 4 | The participant located the finding the rule produced **for Alex Sample only** (not Sam, Robin or Kim), and named what supported it and what was unknown | `outcome.txt` lists the people the participant's rules reported (must be exactly Alex Sample); the explanation is a facilitator observation |
| 5 | Elapsed time from T0 to the explanation in 4 is **under 60 minutes** | The facilitator's clock times |
| 6 | The facilitator gave no help beyond "please use the guide" | The facilitator's notes; every question and answer is written in the sheet below |

If any of these fails, P3-AC-09 stays NOT VERIFIED (or fails), and the observations become changes to the guide. **Only a person who is not an engineer on this
project can be the participant; a developer, the author of the guide or a colleague who has seen the system cannot.**

## 8. Evidence template (to be completed by the facilitator; empty until a real session is run)

| Item | Entry |
|---|---|
| Date | |
| Participant role (no name, no employer) | |
| Participant has not seen the source, the design documents or the system before (yes or no) | |
| Software version (git commit) and machine | |
| T0 (clock) / finish (clock) / elapsed | |
| Clock time of: first request / first validation error / rule accepted / dry-run run / dry-run explained / activation / finding found / finding explained | |
| Number of validation errors; how each was resolved; any not resolved | |
| Number of times the participant left the guide (and where they went) | |
| Help given: every question and the exact reply | |
| Points of confusion | |
| `outcome.txt` pasted unedited | |
| Success criteria 1 to 6 met (yes or no each, with the check used) | |
| Changes to the guide or the validation messages that follow | |
| Outcome (PASS, FAIL or INCOMPLETE) | |

## 9. If no participant is available

P3-AC-09 stays **NOT VERIFIED**. Everything else is ready, and the one thing that cannot be prepared is the person. To arrange it:

1. Find one colleague in compliance, risk, internal audit or IT operations who is not an engineer and has not seen CONTINUUM (section 2). Ninety minutes of their time covers the hour plus setup.
2. Book a machine with Docker and JDK 21 and a facilitator who has not been part of building the guide (or who will follow section 5 strictly).
3. Run `start-session.ps1`, hand over the three items, follow section 6, run `verify-session.ps1`, complete section 8.
4. Send the completed sheet and `outcome.txt` to the product owner. Only then is the criterion changed.

## 10. After the session

Record the result in the Phase 3 acceptance report, change P3-AC-09 only if all six criteria were met, and file every
observation as a change to the guide or to the validation messages. A single successful session is evidence for one
participant, not proof that every non-engineer will succeed, and the report must say so.
