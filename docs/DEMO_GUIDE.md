# CONTINUUM self-service demonstration

| Item | Value |
|---|---|
| Audience | Whoever runs or reviews the reviewer demonstration (for example at `https://continuum.gokul.quest`), and whoever approves exposing it |
| Status | **Implemented and tested locally** (backend `DemoSandboxIT` and `DemoGuardAndLimitsTest`; browser `09-public-demo.spec.ts`). A local **deployment rehearsal** of the `demo` profile, the real role script and generated keys passed the same browser tests (2026-11-17). **Not deployed anywhere** |
| Decision | ADR-024 in [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md) |
| Related | [DEPLOYMENT_GUIDE.md](DEPLOYMENT_GUIDE.md) section 9, [AWS_DEPLOYMENT_PLAN.md](AWS_DEPLOYMENT_PLAN.md), [DEPLOYMENT_AND_DEMO.md](DEPLOYMENT_AND_DEMO.md) (the developer environment) |

## 1. What a visitor sees

1. **`/`: the product introduction.** It covers:
   - what CONTINUUM is and the problem it solves;
   - why disconnected tools and AI agents are not enough;
   - the three capabilities;
   - a plain-language example (an employee leaves);
   - what the demonstration contains, and what is real versus synthetic.
2. **`/demo`: before you start.** A short explanation:
   - the organisation is fictional, and no real company data is used;
   - the scenario;
   - predefined people with enforced permissions;
   - the demo is isolated, can be restarted, and ends after two hours.

   It offers **Start the demo** and a way back to the introduction.
3. **The application**, signed in as Priya Raman (security analyst) of *Northwind Assurance (demonstration)*, with:
   - **a DEMO strip:**
     - the fictional organisation and its end time;
     - an **Acting as** selector of the predefined people;
     - **Guided tour**, **Start again** (with confirmation) and **Exit demo**;
   - **the guided tour:** 28 steps (as of the 2026-12-13 freeze) following Alex Rivera's case. Each step names:
     - the person to act as (one click switches);
     - where to go (a link to the real record);
     - what to look at;
     - why it matters.

     Progress is kept in the browser only. On wide screens the tour is a side panel; otherwise a bottom sheet.

Everything behind the strip is the real application: the same pages, the same API, the same rules, roles and audit trail as for any organisation.

## 2. The scenario

Built by `DemoScenario` (backend, `com.continuum.demo`) through the real services, exactly as the developer console environment builds it:
- synthetic HRIS and identity provider over connector contract v1;
- ingestion, the outbox and the rule engine;
- people created through the actor administration;
- investigations through the investigation services.

Nothing is written to a table directly.

| Person (fictional) | State |
|---|---|
| Alex Rivera | Left three days ago; **privileged** account still enabled. Critical finding; investigation *awaiting approval* of a critical action. **The guided path** |
| Dana Whitfield | Left; investigation complete: a false first claim failed verification, the real fix verified, closed as resolved |
| Jordan Lee, Morgan Ellis, Sasha Novak | Left; accounts still enabled; findings without an investigation yet |
| Kim Alvarez | Left; account disabled in time |
| Robin Chen | Still employed |

Organisational context, recorded by a fictional GRC analyst: the payroll and claims systems, controls AC-07 and AC-12, two risks, the access management policy, SOX-ITGC-AC-04 and GDPR-ART-32, and Alex's unit and owned system.

AI is enabled and routed to the deterministic in-process stub: no provider, no key, no cost, nothing leaves the deployment.

### The guided steps

1. HR recorded a termination (memory, provenance).
2. The account is still enabled.
3. CONTINUUM raised a finding (deterministic rule; severity never from AI).
4. Evidence and relationships ("Why").
5. AI consequence analysis (claims cite facts; hypotheses labelled; the trace).
6. Similar cases and scope suggestions.
7. As the approver: approve the critical action against its fingerprinted package.
8. As the IAM administrator: claim completion without doing it.
9. Independent read-back finds the account still enabled; verification fails and the action reopens.
10. Disable the account at the demo identity provider (the outside system).
11. Claim again; verification succeeds.
12. As the analyst: close as resolved, verified (closing earlier is refused).
13. Enable the account again at the demo identity provider; a recurrence is detected and the earlier conclusion is flagged as outdated.
14. As the auditor: read everything, change nothing; the audit chain verifies; export.
15. **AP-2 assurance.** An AI tool (fictional, "GRC Copilot") signed off privileged access review `PAR-2026-Q4` as PASSED. The claims are only asserted.
16. CONTINUUM tests the claims against the HR and identity data and the stored evidence: verdict **Not supported**, with a confirmed discrepancy naming Alex Rivera's enabled privileged account, the evidence behind each finding, and the test versions used.
17. As the approver (not the person who ran it): record ACCEPT, REJECT or QUALIFY with a reason. The decision is stored separately from the machine verdict and signed.
18. Replay the preserved run: the result is EQUIVALENT (same test versions, same inputs).

The assurance run is created at sandbox start through the same services the console uses (evidence ingested and hashed, HR and identity CSV snapshots imported, assessment submitted, run executed) and is left unreviewed for the visitor. All of it is synthetic and labelled as such. The server-side path of steps 15 to 18 (seeded verdict, approver decision, replay) is asserted by `DemoSandboxIT`.

Steps 7 to 12 are executed by the browser test `the guided path works in a sandbox` on every run.

## 3. How it works

```
Visitor ──HTTPS──► Console (/ /demo /dashboard …) ──server-side──► CONTINUUM API (profile demo)
                    cookie: sandbox id + secret + person            POST /api/v1/demo/sandboxes            (anonymous)
                    (httpOnly, signed, SameSite=Strict)             POST /api/v1/demo/sandboxes/{id}/token (secret)
                    tokens stay on the console server               /api/v1/demo/idp/** (token of that sandbox)
                                                                    everything else: unchanged API, token required
```

- **One sandbox per visitor.**
  - **Start the demo:**
    1. The console asks the API for a sandbox.
    2. The API provisions a new tenant through the `continuum_provisioner` login, whose only privilege is `platform.provision_tenant`.
    3. It seeds the scenario and returns the sandbox id, a 256-bit secret, and the list of people.
  - **The secret is shown once.** The API keeps only its SHA-256 hash.
  - **The console keeps the secret** in the visitor's httpOnly cookie and exchanges it for short-lived tokens of the sandbox's predefined people. Tokens are cached on the console server and never reach page scripts.
- **Warm pool.** Seeding takes about 15 to 20 seconds on a developer machine. With `continuum.demo.warm-pool-size` (2 in the `demo` profile), sandboxes are prepared ahead in the background, and starting takes about 0.1 s: 108 ms was measured in the rehearsal.
- **Isolation** is the product's own:
  - each sandbox is a tenant under forced row-level security;
  - tokens name the sandbox's tenant;
  - roles and separation of duties are enforced by the API exactly as for any tenant.

  `DemoSandboxIT` shows that:
  - two sandboxes cannot see each other;
  - one sandbox's secret does not open another;
  - an unknown person is refused;
  - an auditor cannot write;
  - only a sandbox's own people can operate its synthetic identity provider.
- **The baseline cannot be damaged.** The scenario is code. Every visitor gets a new copy. **Start again** gives a fresh one.

## 4. Limits and restrictions

| Restriction | Why |
|---|---|
| Only the 9 predefined people of the visitor's own sandbox | Role switching is a demonstration of enforced roles, not a way to gain anything a person lacks |
| Tokens from any issuer other than the demonstration are refused (the sign-in page's "bearer token" form exists but accepts nothing else) | The API trusts only the demonstration key (`public-key-location`), and visitors never see a token |
| No access to any organisation but one's own sandbox; no administrative access to the deployment | A sandbox's tenant administrator administers that sandbox only |
| AI is the deterministic stub | No provider credentials exist in the demonstration; no visitor data reaches a third party |
| Sandboxes last 2 hours and live in the API process | The synthetic connectors are in memory: an API restart ends every sandbox (visitors start again). Tokens expire with the sandbox |
| At most 6 starts per hour per address (console), 60 per hour overall and 200 per process (API) | Abuse limits; the API answers `DEMO_RATE_LIMITED` or `DEMO_CAPACITY`, shown to the visitor |
| A single API instance | The sandbox registry is in memory |

**Safety switches:**
- `DemoGuard` refuses to start the API with `continuum.demo.enabled=true` when the `prod` profile is active or when an organisation's OpenID Connect issuer is configured.
- The two anonymous endpoints exist only when the demonstration is enabled.

## 5. Running it

- **Developer machine:**
  - Use the console environment of [DEPLOYMENT_AND_DEMO.md](DEPLOYMENT_AND_DEMO.md). It enables the demonstration API too.
  - Open `http://localhost:3100/` and choose **Explore the interactive demo**.
  - The sign-in-file people (tenant A) remain available on `/login`.
- **A demonstration deployment:** see [DEPLOYMENT_GUIDE.md](DEPLOYMENT_GUIDE.md) section 9 and [AWS_DEPLOYMENT_PLAN.md](AWS_DEPLOYMENT_PLAN.md). In outline:
  1. Generate the keys and secrets (`ops/demo/generate-demo-keys.sh`).
  2. Keep them in the secret store.
  3. Run the API with `SPRING_PROFILES_ACTIVE=demo`, and the console with `CONSOLE_SESSION_SECRET` set and no sign-in file.
- **Reset:** sandboxes reset themselves (a new one per visitor). To discard every sandbox at once, recreate the demonstration database: `ops/demo/reset-demo.sh` (compose), or a fresh RDS database. The demonstration database must never hold anything else.

## 6. What is synthetic and what is real

| Real (the product) | Synthetic or simulated |
|---|---|
| The application, its API, rules, investigation workflow, approvals, verification, separation of duties, row-level security, audit chain, AI pipeline (packaging, validation, citations) | The organisation, people, accounts and systems |
| | The HRIS and identity provider (synthetic connectors over the real connector contract) |
| | The AI model (deterministic stub) |
| | Time: the scenario's history is placed in the past relative to the moment the sandbox is created |

Not implemented: connectors for real HR and identity systems, and sign-in through an organisation's own identity provider in the console. CONTINUUM is not production-ready.
