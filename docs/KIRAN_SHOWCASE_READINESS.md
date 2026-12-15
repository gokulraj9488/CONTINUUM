# CONTINUUM: showcase readiness review (technical evaluator, AI/GRC engineering)

Date: 2026-12-09 · Status: **F1 to F8 implemented and verified locally; uncommitted, awaiting review** · Level: **L1** (one local machine, synthetic data, ₹0). Not production-ready, not externally validated.

> Sections 1 to 6 are the original pre-remediation assessment and are kept as written (they describe the product **before** F1 to F8). Section 7 records what was changed, the test results and the evidence; sections 8 to 10 are updated.

## 1. How this was assessed

| Method | What it covers |
|---|---|
| Code reading (DemoScenario, DemoAssurance, assurance domain/app/api, console pages) | What each step does, what the UI shows, what is API-only |
| **Three live walkthroughs** (2026-12-08) of a fresh sandbox, driven in Chromium against throwaway project `cv-e2e-demo-kiran` on the hardened images `ap4-hard3`; text captured from the real pages, screenshots taken | Every step of the journey in section 3 except where marked "not walked" |
| AP-4 automated suites on the same images: Playwright 09 (6/6), 23 (8/8), 24 accessibility (2/2); backend 334 unit + 395 IT, 0 failures | Regression evidence, not re-run today |

The throwaway project and its own volume were removed afterwards. Preserved volumes, tags and the checkpoint commit were not touched. The screenshots and captured text are in the session scratchpad (not durable, not in the repository).

Not walked live today (covered only by earlier automated tests): the Alex Rivera core scenario (approve, claim, failed verification, disable, verified, close, recurrence), the Run assurance / Import population / Upload evidence dialogs, and a refused self-review.

## 2. Product capabilities verified

Verified live or by code, on synthetic data:

1. **Public sandbox.** `/demo` starts a private fictional organisation (Northwind Assurance), signed in as analyst Priya Raman. Measured start: **2.5 s** (warm pool). Persona switch to approver, auditor and others works. 2-hour sandbox life.
2. **Claims are first-class and labelled.** Two assessments (PAR-2026-Q4 privileged access review, UAR-2026-Q4 recertification) are listed as "Asserted · not verified", producer's conclusion "passed". The run page has a "Claims tested" table: each claim, "asserted", outcome (supported or contradicted), and the test that decided it.
3. **Independent deterministic tests.** PAR run: PA-01..PA-06; UAR run: AR-01..AR-07. Verdict "Not supported", from rules over imported HR, identity and reviewer-decision data. Result hash and a signature on the run.
4. **Planted defect, with evidence.** PAR: leaver Alex Rivera (E2002, left 2026-12-05) still holds an enabled privileged account, a critical confirmed discrepancy that contradicts the claim "no leaver holds privileged access". Each finding lists the snapshot ids, row numbers and source record ids it rests on.
5. **Human decision.** Approver Hannah Brooks recorded QUALIFY with a reason; stored separately from the machine verdict, ECDSA P-256 signed, signature verified valid by analyst, auditor and admin. Separation of duties is enforced in code (assessment submitter cannot review; only the approver role can).
6. **Investigation from a finding.** Opens (or returns) a persistent investigation that states why it was opened, which finding and test, the run verdict and currency, and decisions. Already seeded.
7. **Staleness.** "Publish revised HR export" imports a new HR snapshot through the ordinary import. Both runs turn **stale** with two stated reasons (newer snapshot; organisation change: "0 added, 0 removed, 1 status change"). The verdict and the signed decision stay as they were.
8. **Reassessment.** A person enters a reason and starts it; a new run is created on the latest snapshots; the original run, verdict and decision are unchanged; a Reassessments row links both.
9. **Replay.** Replay on the original run returns **equivalent** ("the pinned inputs and test versions reproduce it").
10. **AI is advisory and separate.** "Explain this result (AI)" returns "verified facts" each citing an item of the run (S1.. cites T1..), then labelled interpretation. Deterministic stub provider in the demo: no external model, key or cost. The verdict was unchanged after it ran.
11. **Surrounding product.** Findings queue, investigations lifecycle, approvals, outdated conclusions, change intelligence (rule versions, re-run), cryptographic verification page, decision records, AI recommendations, audit chain, memory with fact provenance. Accessibility automation (axe, WCAG A/AA) passes on 15 screens.

## 3. The demonstration journey, step by step

"Result" is what the live walk showed.

| # | Step | Where | Result | Verdict |
|---|---|---|---|---|
| 1 | Introduce product | `/` then `/demo` | Landing states the proposition; `/demo` states fictional org, synthetic data, 2-h life | Works |
| 2 | Present the AI claim | Assurance, Assessments tab | Row: UAR-2026-Q4 / PAR-2026-Q4, "Asserted · not verified", "passed", "4 claims, 1 accounts", "5 claims, 0 accounts". **The claim document itself is not shown**; per-claim text appears only on the run page | Partial |
| 3 | Original evidence and provenance | Evidence and Populations tabs; finding evidence line | Evidence tab: reference, purpose, SHA-256, state, retention. Findings cite snapshot ids and row numbers. **The original export rows cannot be opened in the UI** (a content endpoint exists, API only). Importer identity is stored but not displayed. Populations tab shows no hash | Partial |
| 4 | Run independent assurance | Runs tab | Runs are **pre-run at seeding**; the tour says "open the run". The "Run assurance" dialog exists but was not walked. The viewer never sees a run execute | Partial |
| 5 | Planted defect contradicts claim | PAR run | PA-03 fails on arivera; claim "No leaver holds privileged access" = contradicted. Clear and strong. **UAR: see defect D1** | Works (PAR) / **Wrong in tour (UAR)** |
| 6 | Explain the verdict | Run page | Verdict panel, "Claims tested", Findings, Tests, Reconciliation table, optional AI explanation with citations | Works |
| 7 | Human decision | Run page as approver | ACCEPT / QUALIFY / REJECT with reason, signed. **The Verify button on a signature shows "Not authorised for trust.signature.verify" when the approver (the signer) presses it** (D4) | Works with a visible error |
| 8 | Open the investigation | Run page, "Investigate"; tour | Opens existing investigation with provenance narrative | Works |
| 9 | Introduce a revised source export | `/harness`, "Publish revised HR export" | One button; synthetic; imports a new HR snapshot. Not a visitor-supplied file (the Import population dialog accepts real CSV; not walked) | Works (scripted) |
| 10 | Staleness, reassessment, compare | Run page | Stale with reasons, reassess works. **The comparison shows nothing changed**: verdict UNSUPPORTED to UNSUPPORTED, findings 0 added / 0 removed / 3 (PAR: 1) unchanged. The difference is displayed as raw JSON (D2, D3) | Works, anticlimactic |
| 11 | Replay | Run page | "equivalent", with the meaning text | Works |

What replay proves: the stored result is reproduced by the same code over the same pinned snapshots and test versions (hash match). It does **not** prove the exports are true or complete, that they match the live systems, or that the claim is right. It is deterministic, so a match is expected; it is a reproducibility and tamper check, not independent validation.

## 4. Required seed data and setup

- **Data**: seeded automatically per sandbox. Seven synthetic employees (six terminated, Robin Chen active); one privileged account (arivera); HR (7 rows), identity (7), reviewer decisions (6); two assessments; two runs; one assurance investigation; the core scenario (Alex's action awaiting approval, Dana's closed case, three further findings). Personas: Priya (analyst), Imran (IAM), Mei (verifier), Hannah (approver), Daniel (risk acceptor), Alicia (auditor), Tenant admin, Peter (lead), Olivia (dual).
- **Run it** (the only supported place today is the presenter's machine; there is no hosted instance): Docker, images `continuum-api` and `continuum-console`, the demo compose file plus the hardened overlay, an env file with generated keys, then `/demo`.
- **Gap found**: `ops/demo/.env` does not exist and is deliberately outside the repository. For this review I had to rebuild an env file from the stopped containers' environment. A new presenter would run `ops/demo/generate-demo-keys.sh` and assemble it by hand (D5).
- **Caddy local CA**: the hardened stack serves HTTPS from a local CA; a browser shows a certificate warning unless the CA is trusted. Use `localhost` (not an IP; TLS fails without SNI).
- **Limits**: 6 sandbox starts per hour per address in the console; the API's lifetime cap of 200 sandboxes is never decremented until a restart or reset; sandboxes live in process memory (a restart loses them). Memory: the Docker VM has 3.6 GB on this host; run one stack at a time.

## 5. Expected output at each step (fresh sandbox, seeded data)

| Step | Expected |
|---|---|
| Start | Dashboard: open investigations 2 (1 closed), pending approvals 1, findings not yet investigated 3; DEMO badge; 27-step tour panel |
| Assessments | UAR-2026-Q4 "passed, 5 claims, 0 accounts"; PAR-2026-Q4 "passed, 4 claims, 1 accounts" |
| PAR run | Verdict Not supported; 1 critical confirmed discrepancy (PA-03, idp/arivera, E2002); claims: "No leaver holds privileged access" contradicted; the other three supported |
| UAR run | Verdict Not supported; 3 findings: **AR-03** snovak has no decision (confirmed discrepancy, high); **AR-04** jlee revoked but still enabled (control failure); **AR-05** reviewer E2005 reviewed own account rchen (control failure). **AR-06 passes**, AR-07 passes. Claims contradicted: all accounts reviewed, revocations executed, reviewers independent; supported: no leaver certified, completed on time |
| Decision as approver | A "qualify" (or other) review row with reviewer name, reason, signature "valid" when verified by a permitted persona |
| Org change | Both runs "stale": newer HR snapshot; org change "0 added, 0 removed, 1 status changes, 0 date changes" |
| Reassess | New run; verdict UNSUPPORTED unchanged; findings unchanged; HR snapshot id changed, identity snapshot unchanged |
| Replay | "equivalent" |

## 6. Findings, classified

No P0 was found: the journey ran end to end three times from a cold start on the hardened images without a failure. P0 means "cannot be demonstrated reliably"; the caveat is that this is one machine and one operator, and that the preserved-env/keys setup is manual (D5).

### P1: important workflow or explanation missing or confusing

| ID | Finding | Evidence |
|---|---|---|
| **D1** | **The tour and the AP-3 demo document say AR-06 catches a certified leaver, but the live run shows AR-06 passes** ("None of 3 retained account(s) belongs to a leaver"). AR-06 fires only if the account holder left *before the decision date*; the seeded decisions are 15 days ago and the leavers left later. So the claim "no leaver was certified" is shown as **supported**. The tour step "a leaver was certified (AR-06)" and `docs/AP_3_DEMO_READINESS.md` ("planted defects AR-03..06") are wrong for this data. The existing Playwright test only checks that "AR-06" appears in the table, which it always does. | Live UAR run, tests table; `AccessRecertificationTests.java` (leftBefore decidedAt); `DemoAssurance` seed |
| **D2** | **The reassessment comparison shows no change**, so the "detect change, reassess, compare" climax has nothing to compare. The planted change (Robin Chen terminated) does not alter any finding, test outcome or verdict, and the identity export is not refreshed. | Live: findings added [] removed [], verdict changed false, 3 unchanged |
| **D3** | **Reassessment "Differences" is raw JSON** in a table cell (note, snapshot ids, test arrays). An evaluator cannot read it. | Screenshot of UAR run, Reassessments row |
| **D6** | **Original evidence cannot be inspected in the UI.** Step 3 ("show the original evidence") reduces to a hash and snapshot ids. The assessment's claim document and the export rows are not viewable, although `GET /api/v1/assurance/evidence/{id}/content` (hash re-verified, audited, analyst and auditor roles) exists. | Evidence and Assessments tabs; no console call to `/content` |
| **D4** | **Signature "Verify" shows "Not authorised for trust.signature.verify"** for the approver who just signed (approver lacks the permission; analyst, auditor and admin have it). | Live, verify-as-approver |
| **D7** | **Tour panel covers 45 % of the viewport** at 1440×900 (fixed bottom drawer below the 2xl breakpoint) and hides the content being explained; it lists 27 steps. | Screenshots of run and assessments pages |
| **D5** | **No one-command setup**; env/keys must be generated and assembled by hand, images exist only as local tags, and the local-CA certificate warning appears. | Section 4 |

### P2: polish and usability

- D8: **Navigation shows pages the default persona cannot open.** As analyst: Integrations, Audit and AI settings return "You are not permitted to see this / Not authorised for …". Tour step 14 switches to the auditor for Audit, but the others are dead ends for a curious evaluator.
- D9: The **Evidence** nav item (memory module) says "No evidence yet" while Assurance has five evidence items. Two meanings of "evidence".
- D10: "5 claims, 0 accounts" for UAR reads as a defect (it is an account count that recertification does not use).
- D11: Run pages are identified by an 8-character hex id only; the list does not show the control family or assessment name next to the run.
- D12: The dashboard first renders "Loading" skeletons; wait a few seconds before presenting.
- D13: "Publish revised HR export" is not idempotent (each click adds a snapshot) and is shown to personas that lack the import permission.
- D14: The tour says the person who ran the test cannot decide it; the code enforces that the person who *submitted the assessment* cannot review. In the seed both are Priya, so it holds there, but the wording is not exact.
- D15: `AP_3_DEMO_READINESS.md` says sandbox creation takes about 17 s; measured today 2.5 s with the warm pool.
- D16: Live sources (Entra) can only show "disabled by this deployment" or a refusal; it needs a real tenant.

### P3: future enhancements (not showcase blockers)

Live Entra source validation and scheduled syncs; live AI provider and narrative-claim extraction from real documents (PDF, XLSX, prose) instead of a strict JSON schema; more control families than the two implemented; hosted deployment; independent security review; manual usability testing; off-machine backups.

## 7. Remediation F1 to F8: implemented and verified (L1: local, synthetic data, nothing hosted)

Implemented on the working tree only. **Nothing is committed or pushed**; HEAD is still `496925b` on `ap-3-complete-checkpoint`.

| Fix | Status | What changed (and what the evidence is) |
|---|---|---|
| F1 AR-06 | Done | The predicate fires only if the holder left **before** the decision date (decisions are dated now-15d). Alex Rivera left 3 days ago, so AR-06 correctly does **not** fire for Alex. The seed now gives Morgan Ellis an HR end date 20 days ago, so AR-06 fires for `mellis`. `DemoSandboxIT` asserts the exact findings (AR-03 snovak, AR-04 jlee, AR-05 rchen, AR-06 mellis, classification LEAVER_CERTIFIED) and that there is no arivera finding. Tour text and `AP_3_DEMO_READINESS.md` corrected. |
| F2 Revised identity export | Done | `POST /api/v1/demo/identity-change` (harness card "Publish revised identity export") imports a **new version (v2)** of `idp-export-PAR-2026-Q4` with arivera, dwhitfield and kalvarez disabled. Exactly one new evidence item; v1 is untouched; the original run body is byte-identical before and after; the signed decision stays. Reassessment uses the latest snapshots and runs the real tests. |
| F3 Readable comparison | Done | Verdict from/to, findings removed/added/unchanged, tests whose result changed, evidence versions with hash, timestamp and reason; the raw JSON is behind a disclosure. The recorded differences now carry per-kind evidence versions (`ReassessmentService`). |
| F4 Evidence viewer | Done | Read-only viewer (evidence and the submitted assessment) using the existing audited, tenant-isolated, hash-re-verifying endpoint. It shows provenance, the content hash and a "hash re-verified" badge, and explains 403/404/409/422. No editing path. The console proxy now forwards that **one** GET path (an explicit reversal of an AP-2 decision; POST/PUT/PATCH/DELETE, non-UUID paths and sub-paths stay blocked, unit-tested). |
| F5 Signature verification | Done | Cause: the approver role had no `trust.signature.verify` rule. Migration `V036` adds template rule 380 (read-only ALLOW for `approver`); existing tenants receive it through the audited policy rollout. Negative tests: the approver still cannot submit an assessment, call org-change or identity-change; the auditor can verify but cannot review. Also: the signature check keeps a "Verify again" button while the result is "Signing pending". |
| F6 Tour layout | Done | Docked at the right (320 px) at `lg` and up, hideable, with the content reflowing; a short bottom sheet below `lg`. Screenshot 01. |
| F7 One-command setup | Done | `ops/presenter/start-demo.sh` (`--check`, `--build`, `--down`); see `PRESENTER_SETUP.md`. TLS is verified against the proxy's local CA with a negative control; verification is never disabled; nothing is deleted. |
| F8 Persona-aware navigation | Done | Integrations, Audit and AI settings are labelled "needs an administrator or auditor" for roles without access; no permission was broadened. Memory "Evidence" is "Recorded evidence" and its empty state points to the assurance Evidence tab. The assessment list shows "7 accounts declared in scope" (recertification) and "1 privileged account reviewed" (access review). |

### The honest outcome of the reassessment (do not oversell)
The revised identity export **removes the critical finding PA-03** (a leaver's enabled privileged account) and the test flips from fail to pass. It also **adds a medium finding, PA-05**: the AI-style assessment still declares one privileged account while the revised identity data now contains none enabled. **The verdict therefore stays "Not supported".** The rules were not changed to produce a cleaner result. The story to tell is "the critical finding is gone and the system noticed that the claim no longer matches the data", not "the verdict turned green".

### Files changed for F1 to F8
Backend: `src/main/java/com/continuum/demo/{DemoAssurance,DemoScenario,DemoSandboxService,DemoController}.java`, `src/main/java/com/continuum/assurance/app/ReassessmentService.java`, `src/main/resources/db/migration/V036__approver_signature_verify.sql` (new). Backend tests: `DemoSandboxIT`, `MigrationAndPrivilegeIT` (migration list), `ProvisioningIT` (rule count 290 to 291).
Console (new): `src/components/{evidence-viewer,reassessment-diff}.tsx`, `src/lib/nav-access.ts`, `tests/nav-access.test.ts`, `e2e/25-showcase-journey.spec.ts`.
Console (changed): `src/app/(app)/assurance/page.tsx`, `src/app/(app)/assurance/runs/[id]/page.tsx`, `src/app/(app)/harness/page.tsx`, `src/app/(app)/evidence/page.tsx`, `src/app/api/harness/[...path]/route.ts`, `src/components/{shell,trust}.tsx`, `src/components/demo/guided-tour.tsx`, `src/lib/proxy-policy.ts`, `tests/proxy-policy.test.ts`, `e2e/23-demo-ap3-tour.spec.ts`.
Ops and docs: `ops/presenter/start-demo.sh`, `docs/PRESENTER_SETUP.md`, `docs/AP_3_DEMO_READINESS.md`, `docs/KIRAN_SHOWCASE_READINESS.md`, `CHANGELOG.md`, `docs/evidence/kiran-showcase/*.png`.

### Tests executed and results
| Check | Result |
|---|---|
| Backend `mvn -B verify` (scratch mirror of the working tree) | 334 unit + 395 integration tests, 0 failures, 0 skipped; Spotless clean (449 files); SpotBugs passed; BUILD SUCCESS. The backend was not changed after this run. |
| Console `tsc --noEmit`, ESLint (`--max-warnings=0`), Vitest | all clean; 31 of 31 tests (7 files), run after the last console change |
| Playwright on a **fresh, isolated, hardened stack** (own Compose project `continuum-presenter`, own volume, local-CA TLS, 1440x900) | `25-showcase-journey` 11/11; `23-demo-ap3-tour` 8/8; `09-public-demo` 6/6; `24-accessibility` (axe, WCAG A/AA, all screens) 2/2 |
| Presenter script on a fresh state directory | READY, 0 warnings, HTTPS verified against the local CA, negative control passed |

Issues found by running things (and fixed): a first journey run showed "Signing pending" with no way to ask again (now "Verify again"); two of my own test assumptions about the outcome were wrong and were corrected to the real, honest behaviour; the presenter script had four Windows/Git Bash path and TLS issues that only a real run exposed.

### Journey evidence: the eleven points (screenshots in `docs/evidence/kiran-showcase/`, 1440x900)
1 claim asserted, not verified: `02`, `03`. 2 original evidence, provenance and hash: `04`. 3 planted defects found by tests (PA-03 critical; AR-03/04/05/06): `05`, `06`. 4 human decision and signature: `07`. 5 investigation: `08`. 6 revised identity export as a new version: `10`, `11`, `12` (v1 shows arivera ENABLED, v2 DISABLED). 7 new assessment and comparison: `13`, `14`, `15`. 8 original and revised history: `14`. 9 signature verification: `07`, `16`. 10 replay equivalent: `16`. 11 AI explanation with citations, verdict unchanged: `09`. Persona navigation: `17`, `18`. The same journey is asserted by `console/e2e/25-showcase-journey.spec.ts`.

### Unresolved or known limitations
- The comparison lists a removed finding by its evidence subject reference (`idp/~S:...~`), not by a username; the recorded difference does not store a display name.
- The reassessment verdict stays "Not supported" (see above); this is correct for the rules, and it must be presented that way.
- Evidence content viewing is now reachable through the console proxy for the one GET path; the backend still enforces role, tenant and audit. This reverses an AP-2 decision and should be reviewed by the owner.
- On Windows, curl (Schannel) cannot check revocation for the private CA, so the script skips only that lookup and says so.
- The screenshots are of a synthetic, fictional organisation; a sandbox is lost when the API restarts; 6 sandbox starts per hour per address.
- Live Entra, live AI, remote CI, independent review and hosted production remain PENDING.

### Safeguards confirmation
- Git: HEAD `496925b`, branch `ap-3-complete-checkpoint`, 8 tags and 7 branches unchanged, no stash, **no commit, no push, no reset, no clean**. New files are untracked, changes are uncommitted. No `.env`, key or personas file is in the working tree changes.
- Docker: the six preserved volumes (`continuum-9m-original-backup`, `continuum-ap4_pgdata`, `continuum-ap4-demo_pgdata`, `continuum-hd_pgdata`, `continuum-hp_pgdata`, `continuum-hp2_pgdata`) all exist with their original creation timestamps; nothing was mounted writable by the new work, removed or pruned. Testing used only the throwaway project `continuum-presenter` and its own volume.
- Cost: INR 0; no paid service or external API was used.

## 8. What can honestly be claimed in a technical discussion

- A claim (a structured AI-style assessment) is stored and shown as **asserted, not verified**, separately from evidence, verdict and human decision.
- Source data is imported as hashed, sealed, versioned snapshots; every finding cites the snapshot ids, row numbers and source record ids it rests on.
- The verdict is produced by **deterministic, versioned tests** over that data; the same inputs give the same result; AI is not in the verdict path. The tests pinned to a run are recorded.
- A contradiction between a claim and the data is detected and explained (PAR: a leaver's enabled privileged account; UAR: an unreviewed account, a revoked-but-enabled account, a self-reviewed account).
- The human decision is a separate, attributed, signed record; submitter and reviewer are separated; decisions are append-only.
- A change in the underlying data is noticed (stale, with reasons) without changing the earlier verdict or decision; reassessment is a person's action that creates a new run and keeps the old one.
- Replay recomputes a past result from its pinned inputs and reports whether it is identical.
- AI is advisory only, cited, labelled and cannot alter a verdict (shown with a deterministic stub, no cost).
- Backend 334 unit + 395 integration tests, console tests, accessibility automation, hardened container stack, backup and restore rehearsals, zero high/critical image findings (all L1, local, on this machine).

## 9. What must not be claimed

- Production readiness, hosted availability, or any L2 result.
- Live Microsoft Entra validation (verified against an in-process stub only).
- A live AI model or AI-quality evaluation: the AI is a deterministic stub; the "AI-generated claim" is a hand-written fixture, not model output.
- That CONTINUUM reads arbitrary AI reports (PDF, prose): only the strict schema-v1 JSON for two control families is accepted.
- That a replay "proves the data or the claim is correct" (it proves reproducibility).
- That the product has been independently security-reviewed, usability-tested with people, or load-tested for capacity (measurements only, read-only, one machine).
- That reassessment turns the verdict green: after the revised identity export the verdict stays "Not supported" (PA-03 removed, PA-05 added).
- That the AI explanation, the replay or the signature proves the claim or the data is correct.
- Remote CI verification, off-machine disaster recovery, notification delivery, compliance certification of any kind.
- Anything about the residual-risk acceptance: the owner has not decided (see `AP_4_RESIDUAL_RISK_ACCEPTANCE.md`).

## 10. Presenter path (about 10 minutes; verified by `25-showcase-journey.spec.ts`)

1. `ops/presenter/start-demo.sh`, open `https://localhost:8447/demo`, start the sandbox, state that data is synthetic.
2. Assurance, Assessments: the AI claim, labelled asserted, with its scope. Open "View claims".
3. Evidence tab, "View content": the original exports, provenance and the re-verified hash.
4. PAR run: Not supported; PA-03 (critical) with its citations. UAR run: AR-03, AR-04, AR-05 and AR-06 (Morgan Ellis, certified after leaving); explain why Alex Rivera is not an AR-06 case.
5. As approver: Qualify with a reason; verify the signature (valid).
6. Investigation: why it was opened and from which finding. Request the AI explanation: cited facts, verdict unchanged.
7. Harness: "Publish revised identity export"; show identity v1 (enabled) and v2 (disabled); the original run is stale and unchanged.
8. Reassess: PA-03 removed, PA-05 added, verdict still Not supported; the comparison panel; the original, its decision and its signature preserved.
9. Replay the original: equivalent; say what that does and does not prove (reproducibility, not correctness).
