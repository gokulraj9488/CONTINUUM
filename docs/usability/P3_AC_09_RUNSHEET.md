# P3-AC-09: one-page session run sheet

> **Status 2026-11-14: the criterion was waived by the product owner and no session is scheduled.** Kept for a future session. Before using it, read the known defect in [../PHASE3_P3_AC_09_DISPOSITION.md](../PHASE3_P3_AC_09_DISPOSITION.md) section 3: with the environment as built, step 4 cannot be completed.

Everything needed already exists. This page is the shortest path through it. It adds no new procedure and weakens no criterion (the criterion stays "a non-engineer, from the guide alone, in under one hour"; the session cannot be shorter than the task allows). Full procedure: [../PHASE3_USABILITY_SESSION.md](../PHASE3_USABILITY_SESSION.md).

## What you need to arrange (the only thing that cannot be prepared)

| Item | Detail |
|---|---|
| One participant | Works in compliance, risk, internal audit or IT operations; **not an engineer**; has not seen CONTINUUM, its source or its design documents; can use Postman after a one-line introduction. Record a role description only, never a name |
| One facilitator | Anyone who follows the rules below and says nothing but "please use the guide". It may be you; it may not be someone who will coach |
| One machine | Docker running and JDK 21 (the participant needs neither). About 90 minutes: 10 setup, up to 60 session, 10 to 20 recording |

## What the participant must do (nothing else is asked)

Given three items only: `usability-session/participant-collection.json`, `docs/RULE_AUTHORING_GUIDE.md` (read-only) and `docs/usability/PARTICIPANT_TASK_CARD.md`.

Task, read aloud unchanged: *"A person has left the company, but still holds an enabled account that is an administrator (privileged) account. Using only this guide, write a rule that reports this as a critical finding, check what it would have found in the past without any effect, switch it on, and show me the finding it produces for the sample person. You have one hour."*

| Step | The participant | Success looks like |
|---|---|---|
| 1 | Writes a rule and has it accepted | A non-built-in rule version exists and passed validation |
| 2 | Runs a dry-run and says what the report means | Facilitator notes the time and whether the explanation was right |
| 3 | Switches the rule on | An authored version is `ACTIVE` |
| 4 | Finds the finding and says what supported it and what is unknown | The rule reported **Alex Sample only** (not Sam, Robin or Kim) |
| 5 | All of it in under 60 minutes, with no help | Clock times T0 to step 4 under 60 min; only "please use the guide" was said |

## Commands (facilitator, from the repository root of `phase3-completion`)

```
powershell -ExecutionPolicy Bypass -File ops/usability/start-session.ps1      # prints READY; wait for it
# check yourself first: list rules and findings with usability-session/token.txt; R-ACCESS-001 must report Alex Sample and Sam Sample
# hand over the three items; read the task; write down T0; observe; say "please use the guide" to any question
powershell -ExecutionPolicy Bypass -File ops/usability/verify-session.ps1     # BEFORE stopping; writes usability-session/outcome.txt
powershell -ExecutionPolicy Bypass -File ops/usability/stop-session.ps1
```

Never give the participant `facilitator-notes.txt`.

## How the result is recorded (and the only way P3-AC-09 changes)

1. Fill in the evidence table in [../PHASE3_USABILITY_SESSION.md](../PHASE3_USABILITY_SESSION.md) section 8 (date, role, commit, clock times, questions and exact replies, confusions, errors) and paste `outcome.txt` unedited.
2. Mark criteria 1 to 6 (section 7) yes or no, each with the check used.
3. Outcome is exactly one of **PASS** (all six met), **FAIL** or **INCOMPLETE**. A FAIL or INCOMPLETE is recorded as such; P3-AC-09 stays NOT VERIFIED (or fails), the observations become guide changes, and Phase 3 is not ready until a later session passes.
4. Send the completed sheet and `outcome.txt` to the engineer or paste them into the chat. Engineering then copies them into [../PHASE3_ACCEPTANCE_RECORD.md](../PHASE3_ACCEPTANCE_RECORD.md) section 3 **unchanged** and flips the P3-AC-09 row only on a PASS.

A single successful session is evidence for one participant, not for every non-engineer. The record says so.
