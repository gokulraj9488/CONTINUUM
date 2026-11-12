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

1. A test environment with synthetic data: the signature scenario loaded, built-in rules installed, one synthetic HRIS and
   one synthetic identity provider, and at least one open finding.
2. A token for the participant that allows `rule.author` and `rule.activate`, loaded into the API client. A client
   collection with the six endpoints from section 6 of the guide, **without** any request bodies.
3. The guide, as a read-only file. Nothing else: no design documents, no engineer to ask, no search for other material.
4. A clock visible to the facilitator, and a way to record the screen or keep notes.

## 4. The task given to the participant (read aloud, unchanged)

"A contractor's contract has ended but they still hold an enabled account. Using only this guide, write a rule that
reports this, check what it would have found in the past without any effect, switch it on, and show me the finding it
produces for the sample contractor. You have one hour."

## 5. Facilitator rules

- Say nothing about how to do the task. If asked a question, answer only "please use the guide".
- Do not touch the keyboard. Do not point at a line in the guide.
- Stop at 60 minutes or when the participant says they are done, whichever is first.
- Note every point of confusion, every error message the participant could not resolve, and every time they left the guide.

## 6. Success criteria (all must hold)

1. A rule version was created, and it passed validation.
2. A dry-run of that version was run and its report was read correctly (the participant can say what it means).
3. The version was activated.
4. The participant located the finding the rule produced and named what supported it and what was unknown.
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
