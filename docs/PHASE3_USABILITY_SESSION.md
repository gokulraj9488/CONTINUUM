# CONTINUUM — Phase 3 Usability Session Procedure (P3-AC-09)

| Field | Value |
|---|---|
| Document | PHASE3_USABILITY_SESSION.md |
| Criterion | P3-AC-09: a rule-author persona creates and activates a simple rule from documentation alone in under one hour |
| Status | **NOT RUN. P3-AC-09 is NOT VERIFIED.** This file is the procedure and an empty results sheet. No participant has taken part and no result is claimed |
| Material under test | [RULE_AUTHORING_GUIDE.md](RULE_AUTHORING_GUIDE.md), and nothing else |

## 1. Why an engineer cannot run this on their own behalf

The criterion is about whether someone who did not build the system can succeed with the documentation. An engineer who
knows the system cannot play that participant, and a session the author has coached is not the test.

## 2. Participant

A person who works in compliance, risk, internal audit or IT operations and who has **not** read the CONTINUUM source, the
design documents or the rule parser, and has not seen the system before. Comfortable using an API client such as Postman
after a one-line introduction, but not a software engineer. Record only a role description, never a name.

## 3. Preparation (by the facilitator, before the session)

1. **Start the environment** on the session machine (Docker and JDK 21 required). It starts the real application and a
   synthetic tenant, loads the scenario, writes the participant's files and keeps running until it is stopped:

   ```
   mvn -B verify -Pusability -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=UsabilitySessionEnvironmentIT
   ```

   When the console prints `USABILITY SESSION ENVIRONMENT READY`, the folder `usability-session/` holds `base-url.txt`,
   `token.txt` (valid for three hours), `participant-collection.json` (an API client collection with the six steps of the
   guide and **no request bodies**, for Postman or a compatible client) and `facilitator-notes.txt` (who is in the data and
   what the correct answer is; **do not give this file to the participant**). Put a file named `STOP` in that folder to end
   the environment. The class is `src/test/java/com/continuum/usability/UsabilitySessionEnvironmentIT.java`. It simulates no
   participant and records no result. It was smoke-run once without a participant (2026-11-13): it started, wrote the four files,
   served the findings API with the generated token (and refused a request without it), and stopped on the STOP file. That checks the
   environment only; it is not a session.
2. Give the participant **only** `usability-session/participant-collection.json` and the guide as a read-only file
   ([RULE_AUTHORING_GUIDE.md](RULE_AUTHORING_GUIDE.md)). No design documents, no engineer to ask, no search for other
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

## 6. Success criteria (all must hold)

1. A rule version was created, and it passed validation.
2. A dry-run of that version was run and its report was read correctly (the participant can say what it means).
3. The version was activated.
4. The participant located the finding the rule produced **for Alex Sample only** (not Sam, Robin or Kim), and named what supported it and what was unknown.
5. Elapsed time from the start of the task to step 4 is **under 60 minutes**.
6. The facilitator gave no help beyond "please use the guide".

If any of these fails, P3-AC-09 stays NOT VERIFIED (or fails), and the observations become changes to the guide.

## 7. Results sheet (to be completed by the facilitator; empty until a session is run)

| Item | Entry |
|---|---|
| Date | |
| Participant role (no name) | |
| Environment and software version | |
| Start time / finish time / elapsed | |
| Success criteria 1 to 6 met (yes or no each) | |
| Help given (quote it) | |
| Points of confusion | |
| Validation messages that were hard to act on | |
| Changes to the guide that follow | |
| Outcome (PASS, FAIL or INCOMPLETE) | |

## 8. After the session

Record the result in the Phase 3 acceptance report, change P3-AC-09 only if all six criteria were met, and file every
observation as a change to the guide or to the validation messages. A single successful session is evidence for one
participant, not proof that every non-engineer will succeed, and the report must say so.
