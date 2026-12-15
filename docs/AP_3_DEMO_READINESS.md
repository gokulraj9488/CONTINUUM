# AP-3 demo readiness

All data is **synthetic and fictional** (fictional AI tool, `synthetic-*` source systems, generated employee refs). No real HR data.

## How to run the demonstration
1. **Public sandbox (the real demo).** Open `/demo` and press start. The sandbox seeder (`DemoScenario` + `DemoAssurance`, through the real assurance services, synthetic data only) builds the privileged access review run, the user access recertification run (UAR-2026-Q4), a signed-decision-ready review queue and an investigation opened from the leaver finding. The guided tour now has 27 steps: the 18 earlier steps plus nine AP-3 steps (second AI claim, recertification tests, investigation, provenance, AI explanation, organisational change, stale, reassess, history), and a legend that separates **claims** (what an AI tool says), **verified evidence** (imported, hashed data), **deterministic verdicts** (rules over that data) and **human decisions** (signed by a person).
2. **Console environment** (`ops/console/start-console-env.ps1`, JDK 21 and Docker), served on port 3100: `CONSOLE_URL=http://localhost:3100 npx playwright test e2e/23-demo-ap3-tour.spec.ts` drives the real sandbox and tour end to end (8 steps); `e2e/22-assurance-ap3.spec.ts` covers the API-level flow.

## The 16-step flow and where each step is shown
| # | Step | Shown by |
|---|------|----------|
| 1-3 | HR, identity and reviewer-decision import | Seeded in the sandbox; Assurance > Populations |
| 4 | Recertification tests AR-01..07; planted defects: AR-03 (no decision), AR-04 (revoked but enabled), AR-05 (self-review), **AR-06 (a leaver, Morgan Ellis, who left before the decision was certified; corrected 2026-12-08: until then the seed did not trigger AR-06)** | Tour step "Tests AR-01 to AR-07"; run page |
| 5 | Investigation from a finding | Tour "Open an investigation"; already opened in the seed |
| 6-7 | Org change makes both runs stale, with reasons | Harness button "Publish revised HR export" (tour step); run page Currency |
| 8 | Human-started reassessment, original and signed decision preserved | Tour "A person starts the reassessment" |
| 9 | Differences recorded; full history | Reassessments table; investigation page; replay still EQUIVALENT |
| 10 | Entra stub | Assurance > Live sources (status and visible refusal only; see limitations) |
| 11-16 | Explanation; AI cannot influence the verdict | Tour "Ask AI to explain"; run page panel (Verified facts / AI interpretation / For a person to decide); Trace |

Playwright (`23-demo-ap3-tour.spec.ts`, 8 passed against a real sandbox) covers: tour legend and steps, the recertification run with AR-03..AR-06 and verdict from the data, the investigation, the AI explanation with cited facts and the run unchanged afterwards, a human decision by a different person, org change making both runs stale, reassessment preserving the original and its decision, replay.

## Known limitations (do not claim otherwise)
- The Entra source is verified against an in-process stub only. **PENDING EXTERNAL ACCESS** for a real directory; the procedure is `AP_3_ENTRA_VALIDATION.md`. In the console environment the source is disabled, so the Live sources screen shows its status and a visibly refused sync. A populated Entra sync through the UI was not recorded.
- Entra sync is manual only; there is no scheduler.
- The AI explanation runs on the deterministic stub provider; no live model was used or approved. Narrative-claim extraction remains deferred.
- Sandbox creation took about 17 seconds in AP-3 and 2.5 to 3 seconds with the warm pool (measured 2026-12-08); the console limits starts per address (a deliberate control), so repeated demo starts from one address are refused for a while.
- CI status unverified (no GitHub CLI access here); AWS deployment not done (out of scope).

> **Superseded in part** by `docs/KIRAN_SHOWCASE_READINESS.md` (2026-12-08): AR-06 now fires as described above, a revised identity export (new evidence version) makes the reassessment change the result, and the comparison is shown in readable form.
