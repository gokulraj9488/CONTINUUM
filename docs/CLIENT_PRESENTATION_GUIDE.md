# Presenting CONTINUUM to a prospective client evaluator

For the presenter (the product owner). Status as of 2026-12-13: a local demonstration on synthetic data. Nothing is hosted, nothing is externally validated, and CONTINUUM is not production-ready. Before each presentation, re-read [KIRAN_SHOWCASE_READINESS.md](KIRAN_SHOWCASE_READINESS.md) (sections 8 and 9) and [AP_4_READINESS_MATRIX.md](AP_4_READINESS_MATRIX.md), because they are the source of truth for what may be claimed.

Companion documents: [CLIENT_DEMO_SCRIPT.md](CLIENT_DEMO_SCRIPT.md) (what to click and say), [CLIENT_FAQ.md](CLIENT_FAQ.md) (answers to likely questions), [DEMO_RUNBOOK.md](DEMO_RUNBOOK.md) (starting the stack, checklists, recovery).

## 1. The audience and what they care about

Your evaluator is probably an assurance, risk, internal-audit or GRC professional, possibly with a security or engineering colleague. Assume they are sceptical in two ways:

- **Of AI.** They have seen AI tools produce confident, fluent, wrong reports. They will ask whether AI is in the decision path, whether it can be audited, and what happens when it is wrong.
- **Of self-reported compliance.** Their working life is "show me the evidence". A status of "done", a ticket marked closed, or a report saying "all controls passed" is a claim to them until someone independent has checked it.

What they want to see is not a clever feature. They want to see **discipline**: that the product keeps what someone said apart from what was checked, that the person who did the work is not the person who signs it off, and that a conclusion can be re-performed later and gets the same answer. Lead with that. Do not lead with AI.

They will also look for the gap between the demo and reality. Say the limits yourself, early and plainly (section 5). An evaluator who hears the limits from you first trusts the rest; one who finds them later does not.

## 2. The product story (three sentences)

Use these almost word for word.

1. Organisations keep records of what they did and who approved it, but most of those records are claims written by the people who did the work, scattered across tools and easy to overwrite.
2. CONTINUUM keeps what an organisation knows as sourced, versioned, hashed evidence, tests claims against that evidence with deterministic rules, and records every human decision as a separate, attributed, signed act.
3. AI can explain a result and suggest next steps, with citations to the recorded facts, but it has no path to change a finding, a verdict or a decision.

## 3. What the audience must leave with

Six points. Each is demonstrated in the 30-minute script; the short version carries all six in 10 minutes. After the meeting, a good evaluator can repeat them back.

| # | Point | One-line version | Where it is shown | What it does NOT mean |
|---|---|---|---|---|
| 1 | **Claims are not evidence** | "An 'all passed' report is stored as a claim, marked asserted, not verified. Evidence is what CONTINUUM imported and hashed itself." | Assurance, Assessments tab: "Asserted · not verified" badge and the claim viewer; the "Claims tested" table on a run | It does not mean the imported data is true. CONTINUUM tests the claim against the exports it was given; if an export is wrong, the test inherits that. |
| 2 | **Verification is independent** | "The verdict comes from rules run over data we imported, not from the report, and nobody verifies their own claim." | Verdict "Not supported" with PA-03 and AR-03 to AR-06; the core case's failed verification when a ticket is claimed done | "Independent" here means independent of the author of the claim. It is not independent of the source systems the exports came from. |
| 3 | **Human decisions are separate and signed** | "The machine verdict and the person's decision are two records. The decision names who, why, and is cryptographically signed. The verdict is never edited by a decision." | The approver records Accept with qualification, with a reason; "Verify" shows "Signature valid" | A signature proves who recorded what and that it has not changed since. It does not prove the decision was wise. The demonstration signs with a key held on the presenter's machine only. |
| 4 | **Rules are deterministic and replayable** | "Same facts in, same result out. We can re-run an old result from its pinned inputs and test versions and show it is identical." | Replay on the original run: "equivalent", after newer data exists | Replay proves reproducibility and tamper-evidence of the stored result. It does not prove the data or the claim was correct. |
| 5 | **AI is advisory, cited and cannot change anything** | "AI can explain and suggest. Every factual statement cites a recorded fact, guesses are labelled, and the verdict is the same before and after." | "Explain this result (AI)": verified facts with citations, interpretation labelled "not verified", Trace of what was sent | In this demonstration the "AI" is a deterministic stand-in. No live model has been called. We are showing the boundary, not the quality of a model. |
| 6 | **Evidence is immutable and versioned** | "A revised export is a new version beside the old one. History is never overwritten, so an old conclusion can still be reproduced and a new one tested." | Evidence tab with identity export v1 and v2; the reassessment comparison; the original run and its signature untouched | It does not mean erasure is impossible. Personal-data erasure is supported with stated limits (see the FAQ). |

A seventh thing is worth saying once, near the end, because it is the best evidence of honesty: **the reassessment does not turn the verdict green.** After the administrator disables the leaver's account, the critical finding (PA-03) disappears, a lesser one (PA-05) appears, and the verdict stays "Not supported". No rule was changed to produce a cleaner result.

## 4. How to run the meeting

A workable shape for a 60-minute slot:

| Minutes | What |
|---|---|
| 0-5 | Frame. Say what CONTINUUM is, say that everything you will show is synthetic, and say up front what is not done (section 5, opening statement). |
| 5-35 | Demonstration, following [CLIENT_DEMO_SCRIPT.md](CLIENT_DEMO_SCRIPT.md). Use the 10-minute version if the slot is short. |
| 35-55 | Questions. Offer to hand over the keyboard in a fresh sandbox: the evaluator picks a persona (for example the auditor) and tries to find something that does not hold. |
| 55-60 | Agree next steps: what they would need to see to take this further, and what external validations would be needed first. |

Habits that work with this audience:

- **Show the refusal, not just the success.** The most persuasive moments are where the product says no: the self-approval it refuses, the closure it refuses before verification, the page a role cannot open.
- **Say "claim", "evidence", "verdict" and "decision" precisely.** The guided tour's legend defines them; use the same words every time.
- **Let them read.** Pause on the findings table and the evidence viewer. These people read.
- **Name the synthetic data.** The organisation is "Northwind Assurance", fictional. Never describe it as a customer, a pilot or a reference.
- **When you do not know, say so.** Then write the question down and follow up.

### Opening statement (say it before the demo)

"Everything you will see is synthetic: a fictional company called Northwind Assurance. This runs on my own machine. It is not hosted, it has not had an independent security review, and the AI you will see is a deterministic stand-in rather than a live model. I will show you what is built and what has been tested; where something is not done I will say so."

## 5. Questions about what is NOT done

Be explicit. These are the facts, and each has a document behind it. State the item, state what does exist, and state what would close it. Do not soften.

| Topic | The honest position | What does exist | What would close it | Source |
|---|---|---|---|---|
| **Hosting** | Not hosted anywhere. The only place it runs is the presenter's machine. | A hardened local container stack; a free showcase on Render is prepared but not deployed and is not production hosting. | A funded, approved hosted environment and its own validation. | [PRODUCTION_READINESS.md](PRODUCTION_READINESS.md), [AP_4_READINESS_MATRIX.md](AP_4_READINESS_MATRIX.md) |
| **Live AI** | No live AI provider has been called. The demonstration uses a deterministic stub. The "AI-written review" in the demo is a hand-written fixture, not model output. | Adapters for Gemini, Groq, OpenAI, Anthropic and Ollama, contract-tested against mock servers; the boundary (citations, schema validation, no authority) is tested. | Provider keys, approved spend and a quality evaluation. | [AI_PROVIDER_ARCHITECTURE.md](AI_PROVIDER_ARCHITECTURE.md) |
| **Live Entra or SSO tenant** | Never run against a real Microsoft Entra tenant, and sign-in through an organisation's own identity provider has only been tested against a local provider. | A read-only Entra snapshot source verified against an in-process stub of Microsoft Graph. | A test tenant and an app registration; the procedure is written. | [AP_3_ENTRA_VALIDATION.md](AP_3_ENTRA_VALIDATION.md) |
| **CI** | The workflows exist but no run has been observed on a remote CI service. | Local runs of the full backend and console test suites, recorded with counts. | Push the release and watch a green remote run. | [AP_4_READINESS_MATRIX.md](AP_4_READINESS_MATRIX.md) (criterion 1, workstream B) |
| **Independent security review** | None. No penetration test. All review is the team's own plus automated scanners. | Self-review documents, image scans with no high or critical findings, forced row-level security, an audit chain. | An external review of the code, the deployment and the cryptographic design. | [AP_4_RESIDUAL_RISK_ACCEPTANCE.md](AP_4_RESIDUAL_RISK_ACCEPTANCE.md) (R-06) |
| **Usability study** | None with people. Accessibility has been scanned automatically only. | Automated axe-core scan with no serious or critical violations on the scanned pages. | Manual accessibility audit and moderated usability sessions. | R-07 in the same register |

Other limits you should know in case they come up: backups are on the same host as the database; no alert is delivered to anyone; the product owner's written acceptance of residual risks has not been recorded; the demonstration signs records with a local key and reads its secrets from an env file rather than a managed store; only two control families are assessed (privileged access review and user access recertification), and assessments are accepted only in a strict structured JSON format, not as arbitrary PDFs or prose.

A good answer has this shape: **"That is not done. Here is what exists instead, here is how it was tested, and here is what it would take."** Never answer an unfinished item with an adjective.

Use the repository's own status vocabulary when you can: *verified locally* (observed on one machine, synthetic data), *verified against a stub*, *pending external access*, *not done*.

## 6. What not to say

| Never say | Why | Say instead |
|---|---|---|
| "Production-ready", "enterprise-ready", "battle-tested" | It is not. No hosting, no independent review, no remote CI, no usability study. The readiness record explicitly declines the claim. | "It is a working product validated locally on synthetic data. Production readiness is a separate programme that depends on external validation." |
| "The AI decides" / "the AI approves" / "the AI found" | It is false and it is the opposite of the design. The verdict comes from deterministic rules; decisions come from named people. | "The rules produce the verdict. The AI can explain it, with citations, and cannot change it." |
| "Certified", "compliant", "audit-ready", "SOC 2 / ISO 27001 compliant" | No certification of any kind exists. The product helps an organisation produce evidence; it does not certify anything. | "CONTINUUM does not certify anything. It keeps the evidence and the reasoning so that an assessor can check them." |
| "Proves", "guarantees", "tamper-proof", "unhackable" | A hash chain is tamper-evident, not tamper-proof; it does not detect truncation of the tail without external anchoring, which is not built. Replay proves reproducibility, not truth. | "Tamper-evident." "Reproducible." "Detects modification, deletion and reordering inside the chain." |
| "Real customer" / naming any real company as the demo customer | The data is synthetic and the organisation is fictional. | "Northwind Assurance, a fictional organisation." |
| "Live integration with Entra / Okta / Workday..." | Only synthetic connectors and a stub-tested Entra read-only source exist. | "A read-only Entra source verified against a stub; live validation is pending." |
| "It writes back / auto-remediates" | By design it never writes to a source system. | "It reads, tests and records. Fixing the source system is a person's job, and CONTINUUM checks that they did it." |
| Quoting a price, a date, or a roadmap commitment | None is set. | "Pricing has not been set. No further feature phase is planned; what remains is external validation." |
| "The demo shows an AI reviewing your controls" | The assessment is a hand-written fixture and the explanation is from a deterministic stub. | "This is a fixture shaped like an AI tool's output, so we can show how CONTINUUM treats a claim." |
| "The reassessment fixed it" | The verdict stays "Not supported" after reassessment. | "The critical finding is gone and a lesser one appears, because the AI review's claims no longer match the revised data." |

## 7. Pitfalls specific to the demonstration

- **Two meanings of "evidence".** The Assurance Evidence tab holds the imported files with hashes. The navigation entry "Recorded evidence" is the memory module's records. If asked, explain the difference.
- **The signature button.** "Signing pending" can appear for a few seconds after a decision is recorded. Press "Verify again". Do not call it a fault.
- **Alex Rivera and AR-06.** AR-06 ("a leaver was certified") fires for Morgan Ellis, who left before the decisions. It does not fire for Alex Rivera, who left after them. If you are asked why Alex is not an AR-06 finding, the answer is on the run page and in the tour step; it is correct behaviour, not a gap.
- **The person who cannot decide.** The rule is that the person who submitted the assessment cannot review it. The tour states it this way (corrected at the freeze); use the same wording.
- **Start-again destroys the sandbox.** A fresh copy is great for rehearsal. It is not undoable mid-demo.
- **Do not let the audience import real files.** The GRC file import and the evidence upload accept real content. Keep it synthetic.

## 8. Where each claim is backed

| Claim you may make | Backing |
|---|---|
| The full journey runs end to end, in the order of the script | `console/e2e/25-showcase-journey.spec.ts` (11 of 11 on a fresh hardened stack, 2026-12-09) |
| 355 unit and 434 integration backend tests, no failures (final validation, 2026-12-14) | [RELEASE_READINESS_REPORT.md](RELEASE_READINESS_REPORT.md) |
| Rules are deterministic, versioned and pinned to a run | [KIRAN_SHOWCASE_READINESS.md](KIRAN_SHOWCASE_READINESS.md) section 8 |
| AI has no authority | [AI_PROVIDER_ARCHITECTURE.md](AI_PROVIDER_ARCHITECTURE.md), [PHASE5_SECURITY_REVIEW.md](PHASE5_SECURITY_REVIEW.md) |
| Audit chain, signatures, erasure and their limits | [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md), [PHASE2_SECURITY_REVIEW.md](PHASE2_SECURITY_REVIEW.md) |
| Backup and restore rehearsal | [BACKUP_AND_RESTORE.md](BACKUP_AND_RESTORE.md) (same-host, no schedule) |

Everything above is level L1: one local machine, synthetic data, no cost. None of it is external validation.
