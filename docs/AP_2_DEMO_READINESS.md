# CONTINUUM — AP-2 Demo Readiness

Date 2026-12-07. Branch `phase-1-foundation` @ `9da365d`, **uncommitted working tree**. All data is synthetic (fictional Northwind Assurance). Nothing is committed, pushed or deployed. AP-3 not started.

## 1. The demonstrated story (all through real services and the persisted database)

1. A fictional AI tool ("GRC Copilot") produced privileged access review `PAR-2026-Q4` claiming PASSED. Its sign-off is stored as evidence (content hashed, keyed hash verified on read).
2. HR and identity-provider CSV snapshots are imported and validated.
3. The assessment is submitted (immutable version, claims ASSERTED) and the run executes the deterministic tests (PA-01..06) independently of the claim.
4. Result: leaver Alex Rivera's privileged account `arivera` is still enabled → confirmed discrepancy → verdict **UNSUPPORTED**, with evidence references per finding in the run page.
5. A different person (approver) records ACCEPT / REJECT / QUALIFY with a reason; the decision is stored apart from the verdict and signed (signature VALID). The submitter cannot decide.
6. Replay of the preserved run: EQUIVALENT.

## 2. Verified in this pass (actual results)

| Check | Result |
|---|---|
| Console `tsc --noEmit`, `eslint .`, `vitest run` (24/24), `next build` (with the new tour steps and finding-evidence line) | clean |
| `DemoSandboxIT` (3/3) in the same run as Spotless check and **SpotBugs: BugInstance size 0**: sandbox seeded with exactly one assurance run, UNSUPPORTED, UNREVIEWED, detail names `arivera`; approver REJECT recorded (201, verdictReviewed UNSUPPORTED, reviewState REJECT); replay EQUIVALENT | pass |
| Earlier in this task: full `mvn verify` (IT 370; only 2 environmental `DemoSandboxIT` failures — machine suspension/Docker — which pass on re-run); Playwright `21-assurance` 8/8; ErasureIT 8/8; AssuranceIT 22/22 | see `AP_2_TEST_RESULTS.md` |
| Key generators `ops/*/generate-*-keys.sh` emit `CONTINUUM_ASSURANCE_EVIDENCE_KEY` (a mangled `tr` line was fixed; `sh -n` clean) | syntax verified only; not run against a deployment |

## 3. NOT verified (stated plainly)

- **Restart persistence.** In the demo profile sandboxes live in the API process by design (DEMO_GUIDE §4): after an API restart every sandbox ends and visitors start again; a new sandbox re-seeds the whole scenario, including the assurance run, deterministically (asserted by `DemoSandboxIT`). Persistence of assurance data across a restart in the *product* profile (PostgreSQL-backed) was **not** exercised by a restart test in this pass. I did not run a local jar restart.
- **A Playwright spec for the seeded demo run** was not added; the server-side journey is covered by `DemoSandboxIT`, the browser journey of the same features by `21-assurance` (8/8). The four new guided-tour steps compile, lint and build but were not exercised in a browser.
- **A full single-piece `mvn verify` after the last demo changes** was not re-run (ArchUnit, NoRawPayload, DemoSandboxIT re-run individually: pass).
- **CI**: unverified (no remote run, no `gh`).

## 4. Reproduce from a clean session

Prerequisites: Docker Desktop, Java 21, Maven, Node 20+.

- **Local, fast (recommended for rehearsal):** `mvn -B verify -Dit.test=DemoSandboxIT` proves the seeded scenario and journey. For the browser: `mvn -Pconsole -Dit.test=ConsoleEnvironmentIT verify` (see `ops/console/start-console-env.ps1`), then `cd console && npm ci && npm run build && npx playwright test e2e/21-assurance.spec.ts`.
- **Demo stack (Docker):** `sh ops/demo/generate-demo-keys.sh > ops/demo/.env` (never commit it), then `docker compose -f ops/demo/docker-compose.demo.yml up -d` (services: postgres, db-roles, api, console, proxy). Open `/demo`, start a sandbox, follow the 18-step tour (steps 15–18 are the assurance journey: switch to the approver for step 17).
- Required env: the generated keys (including `CONTINUUM_ASSURANCE_EVIDENCE_KEY`), the DB role passwords from `ops/db/00-roles.sql`, the demo token key pair. Without the assurance key the module fails closed and the sandbox cannot seed.

## 5. Readiness verdict

Ready for a **rehearsed, supervised** demo of the story above on synthetic data. Not claimed: restart persistence of demo state (not applicable by design), a browser run of the new tour steps, CI green, independent security assessment, real HR data (not approved; see `AP_2_SECURITY_REVIEW.md` §2.5). Next actions: (1) rehearse the 18-step tour once in the Docker demo stack; (2) add a Playwright spec for steps 15–18; (3) obtain a real CI run; (4) a restart test in the product profile.

## 6. AP-3 handoff (not started)

- **Delivered by AP-2:** immutable assessment versions, hashed evidence, HR/identity populations, deterministic versioned tests, explainable verdicts, human decisions separate from verdicts and signed, replay, retention/legal hold/cryptographic subject erasure, console and API.
- **Preserve:** no AI in deterministic decisions; forced RLS and tenant transactions; assurance module boundary (only app services used from outside); fail-closed key provisioning; opaque subject tokens in derived/signed records; append-only erasure records; migrations never edited once applied.
- **Known limits:** free text, originals until purged, backups (erasure); synthetic data only; no live connectors; no load testing; CI unverified.
- **Suggested start:** a second control family reusing the same claim → population → test → verdict → decision → replay pipeline, plus a live connector behind the existing connector contract.
