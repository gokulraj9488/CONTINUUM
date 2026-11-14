# P4-AC-09 session run sheet (operator console)

> **Status: NOT HELD. P4-AC-09 is WAIVED, PRODUCT OWNER DECISION (2026-11-15), which is not a usability pass.** This is kept for a future session. Nothing below has been performed, and nothing may be filled in by the project team on a participant's behalf. See [../PHASE4_ACCEPTANCE_REPORT.md](../PHASE4_ACCEPTANCE_REPORT.md) section 3.

**Criterion.** An analyst persona completes J2 to J4 with synthetic data in a moderated session without engineering assistance (PHASE_ROADMAP.md, P4-AC-09).

## Participant

One person who is not an engineer, has not seen the console and has the working knowledge of an analyst (or is willing to be told what an analyst does in two sentences). The facilitator is not the person who built the console.

## Set up (facilitator, before the participant arrives)

1. `powershell -ExecutionPolicy Bypass -File ops/console/start-console-env.ps1`
2. In `console/`: `npm install`, `npm run build`, `npm start`; open `http://localhost:3100`.
3. Check that the participant sees the sign-in page; **do not** hand over `console-session/personas.json` (it holds tokens).
4. The facilitator reads the participant only the task text below. The participant signs in as **Priya Raman, Security analyst**. The facilitator plays the other people (IAM administrator, approver) by signing in as them in a second window **only when the task needs them**, and says so.

## Tasks (read out; do not explain the screens)

1. **Triage (J2).** "There is a finding about a person who left the company. Take it up, make yourself responsible, and note what you think happened."
2. **Remediation and verification (J3).** "Ask the IAM administrator, Imran Qureshi, to disable that person's account, and set it up so that someone other than Imran can check that it was really done." (Facilitator, as Imran: claims it done before disabling anything, so that verification fails; then disables the account on the Demo identity provider page and claims again.)
3. **Closure (J4).** "When it is verified, close the investigation, and show me where it records what happened."

## What the facilitator records (only what is observed)

| Item | Record |
|---|---|
| Participant role and prior experience (no names) | |
| Start and end time of each task | |
| Did the participant complete the task without help? (yes / no / with a prompt, and the prompt given) | |
| Every point where the participant hesitated for more than 30 seconds or took a wrong path, and where | |
| Every message of the system the participant did not understand | |
| Verbatim comments | |
| Facilitator interventions (each one counts as engineering assistance) | |

## Pass rule

Pass only if the participant completed all three tasks with **no** facilitator intervention other than reading the task. Any prompt means the criterion is not met for that session; record it as such. The outcome is written by the facilitator after the session, in a file `outcome.txt` that states what happened, not what was hoped.
