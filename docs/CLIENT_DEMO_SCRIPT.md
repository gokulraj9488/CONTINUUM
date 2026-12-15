# Client demonstration script

Minute-by-minute script for presenting CONTINUUM to a prospective client evaluator. Two versions: the **30-minute** walk (section 3) and a **10-minute** short version (section 4), plus optional segments (section 5) and a recovery section (section 6).

Everything shown is synthetic data about a fictional organisation, **Northwind Assurance**. It runs on the presenter's machine; nothing is hosted. Read [CLIENT_PRESENTATION_GUIDE.md](CLIENT_PRESENTATION_GUIDE.md) first for the story, the six points and what not to say. Set the stack up with [DEMO_RUNBOOK.md](DEMO_RUNBOOK.md).

## 1. How this script was built

| Source | Used for |
|---|---|
| [guided-tour.tsx](../console/src/components/demo/guided-tour.tsx) | The tour's 28 steps (ids in the tables below), their wording and the person to act as |
| [25-showcase-journey.spec.ts](../console/e2e/25-showcase-journey.spec.ts) | The 11-point journey, in the order that is verified automatically (11 of 11 on a fresh hardened stack, 2026-12-09) |
| [23-demo-ap3-tour.spec.ts](../console/e2e/23-demo-ap3-tour.spec.ts) | Persona switches, the AI explanation, staleness and reassessment checks |
| [26-final-features.spec.ts](../console/e2e/26-final-features.spec.ts) | The optional segments: templates, PDF export, GRC import, dashboard tiles |
| [KIRAN_SHOWCASE_READINESS.md](KIRAN_SHOWCASE_READINESS.md), [DEMO_GUIDE.md](DEMO_GUIDE.md), [PRESENTER_SETUP.md](PRESENTER_SETUP.md) | Expected values, what must not be claimed, setup |

The eleven points of the journey: **1** claim marked asserted; **2** original evidence and provenance; **3** planted defects found by tests, including a certified leaver (AR-06); **4** human decision, signed; **5** investigation; **6** revised identity export stored as a new evidence version; **7** reassessment with a real comparison (PA-03 disappears, PA-05 appears, verdict still "Not supported", no rule changed); **8** history of both runs; **9** signature verification; **10** replay equivalent; **11** AI explanation with citations, verdict unchanged.

The script follows the spec's order, not the tour's. The tour is a checklist the audience can follow on their own; the spec's order is the one that has been proven to work and tells the better story (decision and AI before the data changes). Where a step corresponds to a tour step, its id is given as `tour: id`.

## 2. Before you start

- Stack running and the URL reachable: `https://localhost:8447/demo` (use `localhost`, not an IP address).
- Browser window at **1440x900**, zoom 100%, a Chromium-based browser (the automated runs used Chromium), local certificate authority trusted so there is no warning.
- Start the real sandbox no earlier than about 90 minutes before the end of the meeting (a sandbox lasts 2 hours). A sandbox is private to your browser (a cookie); starts are limited to 6 per hour per address.
- Have an unused fresh sandbox for the audience. Actions in a sandbox cannot be undone: after a rehearsal, use **Start again** in the amber DEMO strip to get a clean copy.
- Keep [docs/evidence/kiran-showcase/](evidence/kiran-showcase/) open in another window as a fallback (18 screenshots at 1440x900 of the same journey).
- Names to know. The "Acting as" selector in the DEMO strip lists predefined people. Keys and names:

| Key | Person | Role in this script |
|---|---|---|
| analyst | Priya Raman, security analyst | The default. Imports, reassesses, investigates |
| approver | Hannah Brooks, approver | Records the signed decision; verifies the signature; replays |
| iam | Imran Qureshi, IAM administrator | Core case only |
| verifier | Mei Tanaka, independent verifier | Not used |
| riskacceptor | Daniel Okafor, risk acceptor | Not used |
| auditor | Alicia Moreno, auditor | Reads everything, changes nothing; PDF export |
| admin | Tenant Administrator | Dashboard connector tile |

Switching person reloads the page, so every panel reads again as the new person.

## 3. The 30-minute walk

Total 30 minutes. Times are cumulative and are a target; the segments marked **(flex)** can shrink to hold the time.

### 0:00 to 2:00. Frame, then start (about 2 min)

| | |
|---|---|
| Go to | `https://localhost:8447/demo`. Optionally show `/` (the product introduction) for 20 seconds first. |
| Click | **Start the demo**. The button reads "Preparing your organisation..." for a few seconds (up to about half a minute on a cold start). |
| Audience sees | "Before you start": Northwind Assurance is fictional; predefined people with enforced permissions; isolated; ends after two hours. Then the dashboard as Priya Raman, an amber **DEMO** strip (organisation, end time, "Acting as", Guided tour, Start again, Exit demo) and the guided tour docked on the right (28 steps). The dashboard may show skeleton placeholders for a few seconds; wait. |
| Say | "Everything here is synthetic. The company is fictional, this runs on my machine, and the AI you will see is a deterministic stand-in rather than a live model. I will show you what is built and tell you where something is not done." |
| Then | Point at the tour's legend ("How to read what follows"): claim, evidence, verdict, human decision. Say: "I will use these four words precisely." Then click the X (**Hide the guided tour**) so the content has the full width. Reopen any time with **Guided tour** in the DEMO strip. |

### 2:00 to 4:30. 1. The claim, marked asserted (2.5 min) `tour: assure-claim`, `uar-claim`

| | |
|---|---|
| Persona | Priya Raman (analyst) |
| Go to | **Assurance** in the left navigation, then the **Assessments** tab |
| Audience sees | Two rows, PAR-2026-Q4 (privileged access review) and UAR-2026-Q4 (access recertification), each with an amber **Asserted · not verified** badge. UAR reads "5 claims" and "7 accounts declared in scope"; PAR reads "1 privileged account reviewed". |
| Click | **View claims** on PAR-2026-Q4 |
| Audience sees | The claim viewer: produced by "GRC Copilot" (a fictional AI tool), labelled **Asserted · not verified**, with the claims, including "No leaver holds privileged access", and the document's hash. Press Escape to close. |
| Say | "An AI tool signed off the privileged access review as passed. CONTINUUM stores that as exactly what it is: a claim, asserted and not verified. A report that says all clear proves nothing by itself." |
| Honesty line | "That AI tool is a fixture I wrote in the shape of such a tool's output. I want to show how CONTINUUM treats a claim, not to evaluate a real product." |

### 4:30 to 7:00. 2. Original evidence and provenance (2.5 min) `tour: assure-verdict` (first half)

| | |
|---|---|
| Go to | **Evidence** tab (still on Assurance) |
| Audience sees | A table of the stored items with logical reference, purpose, SHA-256, state and retention. |
| Click | **View content** on `par-2026-q4-ai-signoff` |
| Audience sees | The read-only evidence viewer. The content begins "SYNTHETIC DEMONSTRATION DATA" and ends "Conclusion: PASSED". A **hash re-verified** badge; the source `synthetic-grc`; the content hash, whose first characters match the one in the list. No edit, replace, delete or upload control anywhere in the viewer. Escape to close. |
| Click | **View content** on `idp-export-PAR-2026-Q4` (shown as version 1) |
| Audience sees | The identity export as imported, including the row `arivera,E2002,ENABLED,true`: the leaver's privileged account is enabled. Escape to close. |
| Say | "The original files are stored with their hash, who imported them and where they came from. Opening one re-computes the hash. There is no way to edit it from here. This is the data the tests will use, imported by CONTINUUM, not supplied by the author of the report." |
| Honesty line | "Hashing proves the file has not changed since import. It does not prove the export was complete or correct in the source system." |

### 7:00 to 11:00. 3. The tests find the planted defects (4 min) `tour: assure-verdict`, `uar-tests`

The Runs tab lists runs by an 8-character id only. Reach them with the tour's **Go there** links (reopen the tour): step "Tests AR-01 to AR-07 judge the recertification" opens the recertification run; "Open an investigation from a finding" opens the privileged access review run.

**Privileged access review run (about 1.5 min).**

| | |
|---|---|
| Audience sees | Verdict **Not supported**. In the Tests table, **PA-03** reads fail. The Findings table names **arivera**: a critical confirmed discrepancy, with the snapshot, row and source record behind it. In "Claims tested", the claim "No leaver holds privileged access" is **contradicted**. |
| Say | "The report claimed no leaver holds privileged access. CONTINUUM reconciled the HR export and the identity export itself and found Alex Rivera, who left three days ago, still has an enabled privileged account. The verdict comes from deterministic tests over imported data. No AI is involved." |

**Recertification run (about 2.5 min).**

| | |
|---|---|
| Audience sees | Verdict **Not supported**. Tests **AR-03, AR-04, AR-05, AR-06** fail; **AR-07** passes. Findings: AR-03, an account (snovak) with no review decision; AR-04, a revocation that was recorded but not carried out (jlee still enabled); AR-05, a reviewer who reviewed their own access (rchen); **AR-06**, the account **mellis**, "although its holder" had already left when it was certified. |
| Say | "Same engine, different control family. Four of the report's claims fail against the reviewers' own decisions and the HR data. AR-06 is the interesting one: Morgan Ellis had left before the decision, and the account was certified anyway." |
| If asked why not Alex | "Alex left after the decisions were made, so certifying Alex was correct when it happened. The access review finds the live account instead. The rule is specific, and that is a feature." |
| Then say | "Each finding cites the snapshot ids and rows it rests on. The test versions are pinned to the run, which matters in a few minutes when I replay it." |

### 11:00 to 14:00. 4 and 9. A human decision, signed, and its signature (3 min) `tour: assure-decision`

| | |
|---|---|
| Persona | Switch **Acting as** to **Hannah Brooks: Approver** |
| Go to | The privileged access review run again (the page reloads after the switch and stays where it was) |
| Click | In **Human review**: disposition **Accept with qualification**; reason, for example "Qualified: the leaver's account is a confirmed discrepancy; remediation is under way"; **Record review** |
| Audience sees | A row in the review table: "qualify", marked current, by Hannah Brooks, with the reason and a Signature cell with a **Verify** button. The verdict above it still reads **Not supported**. |
| Click | **Verify** in the Signature cell |
| Audience sees | "Signature valid". If it first says "Signing pending", wait a couple of seconds and press **Verify again**: signing happens just after a record is written. |
| Say | "The machine verdict and the human decision are two separate records. The decision names who, when and why, and is cryptographically signed. It never edits the verdict. The person who submitted the assessment cannot review it; the approver can." |
| Honesty line | "The signing key here is a local demonstration key. A managed key is part of production hosting, which is not done." |

### 14:00 to 15:00. Roles are visible, and enforced by the server (1 min, flex)

| | |
|---|---|
| Persona | Switch back to **Priya Raman** |
| Audience sees | In the left navigation, **Audit**, **Integrations** and **AI settings** are shown as unavailable, each saying it needs "an administrator or auditor". |
| Optional | Switch to **Alicia Moreno: Auditor**: Audit is now available. Switch back to Priya and type `/audit` in the address bar: a "not permitted" panel. |
| Say | "The navigation tells you why a page is closed, but it is not the protection. The API refuses the request regardless of what the menu shows." |

### 15:00 to 17:00. 5. The investigation (2 min) `tour: investigate`, `provenance`

| | |
|---|---|
| Persona | Priya Raman |
| Go to | The privileged access review run |
| Click | **Investigate** next to the leaver finding (arivera) |
| Audience sees | The investigation page: a narrative of why it was opened, the finding and test it rests on (linked findings mention arivera / discrepancy), the run's verdict and currency, the human decision, and any reassessments. |
| Say | "A finding is not a dead end. It becomes an owned, tracked investigation, linked back to the exact run and finding it came from. Press Investigate again and you get the same investigation, not a second one. The explanation is assembled by rules from stored records." |

### 17:00 to 19:30. 11. AI explanation, cited, verdict unchanged (2.5 min) `tour: explain-ai`

| | |
|---|---|
| Go to | Back to the privileged access review run |
| Click | **Explain this result (AI)** (it may take a few seconds; the automated test allows up to 90 seconds) |
| Audience sees | A panel marked **AI-generated, explanatory only**. It separates verified facts (each cites an item of the run, shown as T-numbered citations you can open), AI interpretation (labelled not verified) and suggestions for a person. **Trace** shows exactly what was sent. |
| Then | Reload the page. The verdict still reads **Not supported**. |
| Say | "AI can explain. It cannot change the verdict, a test, the evidence or a decision, and if it is switched off everything you have seen so far still works. Every factual statement has to cite a recorded fact or be labelled a hypothesis; uncited statements are rejected." |
| Honesty line | "In this demonstration the model is a deterministic stub, so I am showing you the boundary, not model quality. No live AI provider has been called." |

### 19:30 to 22:00. 6. The revised identity export becomes a new evidence version (2.5 min) `tour: identity-change`

| | |
|---|---|
| Persona | Priya Raman |
| Go to | **Demo identity provider** (bottom of the left navigation) |
| Say first | "Now the administrator fixes the account. This page stands in for the outside world: it is not part of the product." |
| Click | **Publish revised identity export** |
| Audience sees | A confirmation: "Revised identity export published as a new evidence version. Earlier assurance runs are now stale." |
| Go to | **Assurance**, **Evidence** tab |
| Audience sees | Two rows for `idp-export-PAR-2026-Q4`: **v1** and **v2**. View content of v1: `arivera,E2002,ENABLED,true`. View content of v2: `arivera,E2002,DISABLED,true`. |
| Go to | The original privileged access review run |
| Audience sees | "Currency and reassessment" reads **stale**, with the reason. The verdict is still **Not supported**. The tests table and the signed review are exactly as before. |
| Say | "A revised export is a new version beside the old one. The original is untouched, so the old conclusion can still be reproduced and a new one tested. Stale is not wrong and it is not a verdict. It says the result may no longer reflect the data that exists now." |
| Do not | Do not also press **Publish revised HR export** before the reassessment. It is a separate step (`tour: org-change`) that is not part of the verified journey order. |

### 22:00 to 26:00. 7 and 8. Reassessment, a real comparison, and the history of both runs (4 min) `tour: reassess`

| | |
|---|---|
| Persona | Priya Raman |
| Go to | The original privileged access review run, "Currency and reassessment" |
| Click | Enter a reason ("The administrator disabled the leaver's privileged account") and **Start reassessment** |
| Audience sees | A new run, currency **current**. In its Tests table **PA-03 now passes** and **PA-05 fails**. The Findings table lists PA-05 and no longer PA-03. |
| Say | "A person started this; nothing happens by itself. The same deterministic tests ran over the latest evidence. The critical finding about Alex's account is gone. A lesser finding has appeared: the AI review still declares one privileged account, and the revised data has none enabled. The claims were made about the earlier data." |
| Go to | The original run again (browser Back, or the Runs tab: it is the older run) |
| Audience sees | The **reassessment comparison**: verdict from **Not supported** to **Not supported**, **unchanged**; findings removed: PA-03 (critical); findings added: PA-05; tests whose result changed (PA-03 fail to pass, PA-05 pass to fail); evidence versions used, `idp-export-PAR-2026-Q4 v1` to `v2`. The text "The original run, its findings, its human decision and its signature are unchanged". A disclosure, **Raw comparison record (JSON)**, holds the raw record. |
| Say | "This is the point I would most like you to remember. The verdict stays Not supported. The rules were not changed to produce a cleaner result. History is never overwritten: you can always see what was concluded, when, and what changed since." |

### 26:00 to 29:00. 9 and 10. The signature still holds, and the original replays (3 min) `tour: history`

| | |
|---|---|
| Persona | **Hannah Brooks: Approver** |
| Go to | The original privileged access review run |
| Click | **Verify** in the review table. Then **Replay** in the Replay card |
| Audience sees | "Signature valid" still, after the data changed. The replays table shows **equivalent**, with a note that the pinned inputs and test versions reproduce it. |
| Say | "Replay re-computes the original result from the inputs and test versions pinned to it, even though newer data now exists, and reports whether it is identical. An auditor can re-perform any past result exactly, and separately see what the data says today." |
| Honesty line | "Be clear about what replay proves. It proves the stored result is reproducible and has not been altered. It does not prove the data or the claim was correct." |

### 29:00 to 30:00. Close (1 min)

| | |
|---|---|
| Say | "Six things to take away. A claim is not evidence. Verification is independent of the author. A human decision is separate and signed. The rules are deterministic and replayable. AI explains, with citations, and cannot change a result. Evidence is versioned and never overwritten." |
| Then | "What is not done: it is not hosted, no live AI provider has been called, no live Entra tenant has been used, no remote CI run has been observed, there has been no independent security review or penetration test, and no usability study. I would rather you hear that from me." |
| Offer | Start a fresh sandbox and hand over the keyboard as the auditor. |

## 4. The 10-minute version

Skips: the roles segment, the investigation, the original claim document's detail, and most of the recertification run. Same order as the full walk. Mention each skipped item in one sentence if time allows ("There is also an investigation opened from the finding, and a second control family; ask me after").

| Time | Step | Persona and page | Click | One sentence |
|---|---|---|---|---|
| 0:00 to 1:00 | Start | (none) `/demo` | **Start the demo** | "Fictional organisation, synthetic data, on my machine, not hosted; the AI is a deterministic stand-in." Hide the tour. |
| 1:00 to 2:30 | Claim | Priya; Assurance, Assessments | **View claims** on PAR-2026-Q4 | "An AI-written review says passed. We store it as a claim: asserted, not verified." |
| 2:30 to 3:30 | Evidence | Assurance, Evidence | **View content** on `idp-export-PAR-2026-Q4` | "The original export, hashed on import, read-only. It shows arivera enabled." |
| 3:30 to 5:00 | Defects | Privileged access review run (tour **Go there**, "Open an investigation from a finding") | Show the verdict, PA-03, arivera, the contradicted claim; glance at the recertification run (AR-06, Morgan Ellis) | "The verdict comes from deterministic tests over data we imported. No AI." |
| 5:00 to 6:00 | Decision | Hannah Brooks; same run | **Accept with qualification**, a reason, **Record review**, **Verify** | "A separate, attributed, signed decision. The verdict does not change." |
| 6:00 to 7:00 | AI | Same run | **Explain this result (AI)** | "Cited facts, labelled interpretation, and the verdict is unchanged." |
| 7:00 to 9:30 | Change and compare | Priya; **Demo identity provider**; the run | **Publish revised identity export**; Evidence shows v1 and v2; **Start reassessment** with a reason; open the original run | "New evidence version, old one untouched. PA-03 gone, PA-05 added, verdict still Not supported, and no rule was changed." |
| 9:30 to 10:00 | Replay and close | Hannah; original run | **Replay** | "Equivalent: reproducible from pinned inputs. That is reproducibility, not proof the data was right." Then the six takeaways and the not-done list in one breath. |

## 5. Optional segments

Use after the main walk, or in place of a skipped segment. Each assumes the stack and a sandbox as above. All were exercised by [26-final-features.spec.ts](../console/e2e/26-final-features.spec.ts) in one real sandbox; the Alex Rivera case by [09-public-demo.spec.ts](../console/e2e/09-public-demo.spec.ts).

### A. The core case: Alex Rivera, a leaver's account (8 to 10 min) `tour: hr` to `audit`

The tour's first 14 steps. The audience's sceptical question is answered most directly here: a ticket marked done is only a claim, and an independent read-back catches it.

| Step | Persona | What happens | One sentence |
|---|---|---|---|
| `hr`, `enabled` | Priya | On the finding, open Alex Rivera in memory: employment TERMINATED, reported by the HR system, with when it became true and when CONTINUUM learned it. The account arivera is still enabled, per the identity provider. | "Two systems disagree. Neither alone would notice." |
| `finding`, `evidence` | Priya | R-ACCESS-001 produced a Critical finding. Follow "Why": person, account, payroll system, controls, risks and obligations. | "Severity comes from the rule, never from AI." |
| `ai`, `similar` | Priya | The violet AI panel: claims cite recorded facts, guesses are labelled Hypothesis, **Trace** shows what was sent. Similar cases and scope suggestions: a person decides. | "AI helps people think. It cannot change the finding." |
| `approve` | Hannah | Approvals: approve the request to disable Alex's privileged account. | "High-impact actions need an accountable person. The requester could not approve their own request." |
| `claim`, `fail` | Imran | Claim the action is complete without disabling anything. Within seconds the independent read-back finds the account still enabled; the verification fails and the action reopens. | "A ticket marked done is only a claim. Nobody verifies their own claim." |
| `disable`, `verified` | Imran | On the demo identity provider (the outside system) disable arivera; claim again; the read-back passes and the investigation becomes Verified. | "Only an independently verified outcome counts." |
| `close` | Priya | Close as "resolved, verified"; try closing earlier and the system refuses. | "Closure is only possible after verification." |
| `recur` | Imran | Enable arivera again at the provider. A new finding appears, linked to the earlier one; the earlier conclusion is flagged on the **Outdated** page; the investigation closed as "resolved, verified" is **reopened by rule**, and its original closure stays in the record. | "Resolved is not forever. It keeps watching." |
| `audit` | Alicia | **Audit**, **Verify the chain**; export the investigation. | "Every step is attributed to a named person or a system process." |

The core case changes the sandbox (an approval, a verified investigation, a recurrence finding). The core case and the assurance journey have only been verified in separate sandboxes, so run this segment in its own sandbox (**Start again** first, or after the main walk). If you are short of time, run only `claim` and `fail`.

### B. Investigation templates (3 min)

| | |
|---|---|
| Persona | Priya Raman |
| Go to | **Investigations**, then the **Templates** button at the top right |
| Click | **Define a template**. Name: "Leaver access follow-up". Starting hypothesis: "The leaver process missed this account". One action: "Confirm the access review owner was told", done when "The owner confirms in writing", impact **Medium**, verified by **attestation**, and under "What the independent person confirms": "The owner was informed". **Submit**. |
| Audience sees | The template listed as **v1**. Each template can be revised (a new version) or retired. |
| Then | Open an investigation that is **Open** or **Investigating**. The one opened from the assurance finding ("Leaver's privileged account...") is the likely choice; Alex Rivera's is awaiting approval and does not offer the button. If it is Open, press **Start investigating**. On **Actions and claims**, press **Apply a template**, check the preview, pick who the actions are assigned to, **Apply template**. |
| Audience sees | A new ordinary action and a new verification requirement on the investigation, not verified. |
| Say | "A template is standard work for a recurring finding type. Applying it creates ordinary actions and requirements under the usual rules. It verifies nothing, closes nothing, and a high-impact action still needs an approver." |

### C. PDF export of the evidentiary record (2 min)

| | |
|---|---|
| Persona | **Alicia Moreno: Auditor** |
| Go to | **Investigations**, open a closed one (Dana Whitfield's case), then the **Audit and export** tab |
| Click | **Export PDF** (the browser downloads a `.pdf`) |
| Audience sees | A panel stating the PDF's size, the **record content hash**, and the **SHA-256 of the PDF file** itself. **Export JSON** gives the same record content hash. |
| Say | "The PDF is for reading. The JSON stays authoritative. Both state the content hash of the record, so a printed copy can be checked against the stored one." |

### D. GRC file import, "Check the file" first (3 min)

Have a small CSV ready (synthetic only). Use the example on the page under **File layout**:

```
ref,type,identifier,title,description,satisfies,implements,mitigates
OBL-1,OBLIGATION,ISO27001-A.5.18,,,,,
POL-1,POLICY,,Access control policy,,OBL-1,,
CTL-1,CONTROL,AC-02,,Leavers' accounts are disabled within one day,,POL-1,RSK-1
RSK-1,RISK,,Unauthorised access by former staff,,,,
```

| | |
|---|---|
| Persona | Priya Raman |
| Go to | **Memory**, the card "Import obligations, policies, controls and risks" |
| Click | Choose the file, then **Check the file** first |
| Audience sees | A blue badge **Checked, nothing written**, "4 records, 4 new, 0 already in memory", the file's SHA-256 and a table where each row says "would be created". |
| Click | **Import** |
| Audience sees | **Imported**, with "facts recorded"; each row now links to its entity in memory. |
| Click | Choose the same file and **Import** again |
| Audience sees | "0 new, 4 already in memory, 0 facts recorded", and a count of unchanged facts. |
| Say | "Every value becomes an asserted fact by the person importing, citing the file and the row; the file itself is kept by CONTINUUM as evidence, encrypted, with a SHA-256 that CONTINUUM computes from the content, and it can be downloaded again byte for byte. Check validates the whole file without writing. Importing the same file again changes nothing." |
| Do not | Let the audience import a real register. The file limit is 512 KB; the sandbox is synthetic. |

### E. The dashboard's second row of tiles (1.5 min)

| | |
|---|---|
| Persona | Priya Raman, then **Tenant Administrator** |
| Go to | **Dashboard** |
| Audience sees | The first row: open investigations, pending approvals, verification needing attention, findings not yet investigated. The second row: **Closed without verification**, **Actions past their due date**, **Outdated conclusions**, **Connector health**. As the analyst, connector health reads **n/a** ("administrators and auditors only"). As the Tenant Administrator it reads "N of M" sources active. |
| Say | "These read live from the backend. Closing as 'risk accepted' or 'false positive' is allowed, but it is counted here so it is visible. Where a role cannot read something, the tile says n/a instead of guessing." |

## 6. Recovery

Stay calm and say what you see. Never skip a failure silently with this audience; a calm "that is a real error, let me recover" is credible. More detail, including host-level problems, is in [DEMO_RUNBOOK.md](DEMO_RUNBOOK.md) section 6.

| Situation | What to do |
|---|---|
| **Sandbox start is slow** | The page says it can take up to half a minute. Wait; talk through the opening statement. If the button returns with an error, press it once more. If it says you have started several demonstrations recently (a limit of 6 per hour per address), use **Continue my demonstration** if you have one, or wait. If it persists for over a minute, go to the runbook (API health). |
| **The dashboard shows skeletons or zeros** | Wait a few seconds. The first load can be slow. |
| **A page shows an error panel** | Use the panel's **Retry**, then reload the page. Check you are the right person: a "not permitted" panel usually means the wrong persona for that page. |
| **The tour's Go there link does nothing or goes to the list** | The tour resolves run ids asynchronously; wait a moment and try again, or open **Assurance**, **Runs** and pick the older run for each family (the tour opens the oldest). |
| **The persona switch does not change** | The page should reload and the name beside the strip should change. If it does not: wait for the reload; try the tour's **Act as** button for the step; reload the page and check the selector; if the person you want is not listed or you are sent to `/demo`, the sandbox has ended (2 hours) or the API restarted, so start a fresh one. |
| **"Signing pending" on a signature** | Not a fault. Wait a couple of seconds and press **Verify again**. |
| **The AI explanation is slow or fails** | Wait up to a minute and a half. If it fails, say so: "The explanation is optional and separate. The verdict, the tests and the decision are unaffected," and carry on. Press **Explain again** if there is time. |
| **You pressed something twice** | Publishing the revised HR export or identity export is not idempotent (each press adds a snapshot or a version). If the comparison no longer looks as scripted, start a fresh sandbox and use the screenshots for the part you lost. |
| **The comparison does not show PA-03 and PA-05** | Check that **Publish revised identity export** was pressed once, before the reassessment, and that the reassessment started from the privileged access review run (PAR), not the recertification run. If not, start again; do not edit anything to force it. |
| **The browser warns about the certificate** | The stack uses a local certificate authority. Do not disable checks. Trust the authority beforehand (see the runbook) or proceed deliberately in the browser if you accept the risk on your own machine. |
| **Everything is stuck** | Show the screenshots in [evidence/kiran-showcase/](evidence/kiran-showcase/) and say they are from the same journey run on 2026-12-09. Do not present them as live. |
