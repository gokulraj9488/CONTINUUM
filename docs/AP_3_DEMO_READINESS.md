# AP-3 demo readiness

All data is **synthetic and fictional** (fictional AI tool, `synthetic-*` source systems, generated employee refs). No real HR data.

## How to run the demonstration
1. Start the console environment (`ops/console/start-console-env.ps1`, JDK 21 and Docker), then serve the console (`npm run build; npm start`, port 3100).
2. Walk it by hand in the console, or run `CONSOLE_URL=http://localhost:3100 npm run e2e -- e2e/22-assurance-ap3.spec.ts`, which performs the flow below and checks every outcome against the seeded data.

## The 16-step flow and where each step is shown
| # | Step | Shown by |
|---|------|----------|
| 1-3 | HR, identity and reviewer-decision import | Assurance > Import population (kinds HR, Identity, Reviewer decisions) |
| 4 | Recertification tests AR-01..07 | Run with a recertification assessment; run page Tests table |
| 5 | Investigation from a finding | Run page > Investigate |
| 6-7 | Updated snapshot makes the run stale, with reasons | Run page > Currency and reassessment |
| 8 | Human-started reassessment, original and signed decision preserved | Start reassessment; original run unchanged |
| 9 | Differences recorded; full history | Reassessments table; investigation page |
| 10 | Entra stub demo | Assurance > Live sources (see limitation) |
| 11-16 | Explanation; AI cannot influence the verdict | Investigation page (deterministic); AI boundary by `AssuranceAiBoundaryIT` and ArchUnit |

## Known limitations (do not claim otherwise)
- The demo is **not** built into the public demo sandbox seeder (`DemoAssurance`/`DemoScenario`) and the guided tour was not extended. It is the Playwright flow over the console environment.
- The Entra stub is in-process for tests. The Live sources screen works against a deployment that enables Entra; in the console environment it shows the source as not configured/disabled and a sync is refused visibly. A populated end-to-end Entra run through the UI was not recorded.
- Entra sync is manual only; there is no scheduler.
- AI: only the existing investigation draft narrative is available for source-opened investigations; there is no dedicated assurance-explaining AI capability. The explainability view is deterministic.
- No manual check against a real Entra directory; CI status unverified; AWS deployment not done (out of scope).
