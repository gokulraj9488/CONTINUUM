# Unified demonstration: the end-to-end scenario in the hosted product

Status: implemented on branch `feature/unified-scenario`. Not merged and not deployed. Deployment needs the owner's approval.

## What it is

A reviewer signs in to the hosted CONTINUUM product as a read-only auditor in a dedicated synthetic organisation (Northwind). The first page they see is a completed end-to-end run of the signature scenario. A terminated employee keeps privileged access, and the run shows the following steps:

1. CONTINUUM ingests events from a synthetic HR system and a synthetic identity provider, and records the people, the account and the GRC context in memory.
2. The rule engine raises the finding.
3. An analyst opens an investigation.
4. A lead requests that the access be removed. Self-approval is refused, and a separate approver approves.
5. A premature claim of completion fails verification. A later claim is verified independently by reading the account back from the identity provider.
6. The investigation closes as resolved and verified.
7. The account is re-enabled. The rule fires again and reopens the investigation.
8. The rule replay reproduces the findings without changing live data.
9. The audit chain verifies and an evidence report is exported.

The reviewer can also start a fresh run. It uses new synthetic people, accounts and sources, never changes the completed run, and never touches another organisation.

The scenario is not a separate demo application. It is the `scenario` module of the product (`src/main/java/com/continuum/scenario/`). Every step calls the product's own services, so the same authorisation, tenant isolation, audit and verification rules apply as for any user:

- ingestion
- memory
- rules
- findings
- investigations
- actions and approvals
- verification
- outcomes
- replay
- audit
- export
- AI enrichment

The sandbox demo mode (`DemoGuard`) is not used and stays refused in production.

## How a stage becomes COMPLETE

`ScenarioRunner` performs the steps as synthetic personas, each with the role a real person would need:

| Persona | Role |
|---|---|
| Operator | tenant_admin |
| GRC analyst | analyst |
| Priya Raman | analyst |
| Peter Nolan | analyst and approver |
| Hannah Brooks | approver |
| Imran Qureshi | action_owner |
| Alicia Moreno | auditor_readonly |

The personas are HUMAN actors with no login.

`ScenarioEvaluator` then checks each of the 12 stages by reading the stored records back through the product's query services, as the read-only auditor persona. Examples of what it checks:

- the finding exists and was triggered by the termination event
- the approval was decided by someone other than the requester
- the verification result is VERIFIED by a source that is not the claimant
- the audit chain validates

A stage is COMPLETE only when every condition holds. Otherwise it is FAILED (with the failed conditions listed), or BLOCKED when an earlier stage it depends on did not complete. Nothing in the code writes COMPLETE without a check.

The AI stage is COMPLETE only when a configured provider produced an explanation with at least one statement that passed citation validation. With no provider routed for the organisation it is BLOCKED, and it says so.

The provider may be the deterministic stub. The Render blueprint (`ops/render/render-product.yaml`) configures the stub (provider `stub`, model `stub-model-1`, catalogue key `stub-a`), and when the stub is in the catalogue and the organisation has not enabled an AI policy of its own, the runner enables it for the showcase organisation. The AI stage may therefore complete using the stub, and the reviewer sees the provider named as `stub`. The stub is a fixed, local, test-only model. It is not a live AI provider, no request leaves the process, and a COMPLETE AI stage on the stub is not evidence of live AI. Whether the running hosted service has these values has not been verified: the blueprint is the intended configuration, and the live values are visible only in the Render dashboard and in the stage's own detail after the run.

## Data model (migration V043)

Schema `scenario`, three insert-only tables. Each has forced row-level security per tenant, and its update, delete and truncate triggers reject the change.

- `scenario.run`: one row per run. Kind is `SHOWCASE`, which is unique per organisation, or `FRESH`. Each row holds the synthetic dataset and its SHA-256.
- `scenario.stage_result`: every evaluation of every stage. Stage 0 is the run result. A re-evaluation adds a row and never overwrites.
- `scenario.replay`: every replay, with its result and SHA-256.

## Permissions

| Permission | Granted to |
|---|---|
| `scenario.read` | tenant_admin, analyst, auditor_readonly, integration_admin, action_owner, verifier, approver, risk_acceptor |
| `scenario.run` | tenant_admin, analyst, auditor_readonly (HUMAN actors only) |

The AI actor (`ai_system`) is explicitly denied both permissions.

New organisations receive these rules from the policy template. Migrations never change an existing organisation's policy. An existing organisation receives the rules only when its administrator applies the audited policy rollout. The Northwind organisation is created after deployment, so it has them from the start.

Starting a run or replay is also refused unless the organisation is designated as a showcase organisation (below). The first run (the completed showcase) also needs `platform.actor.create`, which only an organisation administrator holds, because it creates the synthetic personas.

Granting `scenario.run` to `auditor_readonly` is a deliberate, bounded exception, for these reasons:

- It only adds new synthetic records in a designated synthetic organisation.
- It is rate-limited (`maxRunsPerDay`, default 20).
- It is audited as `scenario.run.start` and `scenario.run.replay`.

The reviewer still cannot change an investigation, claim, approval or any other record. `ScenarioRunIT` asserts that the reviewer's direct attempts are refused.

## API (`/api/v1/scenario`, only when `continuum.scenario.enabled=true`)

| Method and path | Purpose |
|---|---|
| `GET /runs` | Overview: whether this is a showcase organisation, whether the completed run exists, the runs |
| `POST /runs` | Start a run (202). The first run is the showcase |
| `GET /runs/{id}` | The run, latest stage results, full stage history, replays, record identifiers |
| `POST /runs/{id}/replay` | Replay without changing live data. The result is stored and hashed |
| `GET /runs/{id}/report` | The evidence report (JSON) with its own SHA-256 |
| `GET /compare?a=&b=` | Stage-by-stage comparison of two runs |

These operations are not in `docs/api/openapi.json`. Like the other deployment-conditional controllers, the module is off in the contract test profile. The console proxy forwards exactly these six operations (`console/src/lib/proxy-policy.ts`).

## Console

`/scenario` has two clearly separated tabs:

- **Explore completed scenario** (default): the original run, marked "original, read-only".
- **Run a fresh scenario**: start a run, list the fresh runs, and open one, marked "separate from the original".

Each run has the following views:

- stages, with what was checked for each
- execution timeline
- evidence: links to the real employee, account, finding and investigation records, the audit page and the integrations page, plus the dataset
- AI explanation
- replay and comparison with the completed run
- report download

A synthetic-data notice is always shown. In a showcase organisation, the dashboard shows a banner and the first dashboard visit of a browser session opens `/scenario`. Other organisations see no change.

## Enabling it on the hosted product (after approval)

The operator does these steps. Nothing is set in the repository blueprint.

1. Deploy the branch's images, as for any release. Flyway applies V043 at start-up, and it only adds things.
2. Open the owner's console and create a new organisation. Suggested name and slug: "Northwind (synthetic)" and `northwind-demo`. Do not use the owner's own organisation.
3. On the `continuum-api` service in the Render dashboard, set:
   - `CONTINUUM_SCENARIO_ENABLED=true`
   - `CONTINUUM_SCENARIO_SHOWCASETENANTS=northwind-demo` (comma-separated if more than one)
   - optionally, `CONTINUUM_SCENARIO_MAXRUNSPERDAY=20`

   Then restart the service.
4. Sign in as the administrator of the Northwind organisation and open **End-to-end scenario**. Press **Prepare the completed scenario** and keep the page open until it finishes. It usually takes a few minutes on the free tier, and the open page also keeps the free instance awake. Check that all deterministic stages show COMPLETE.
5. In **Users and roles**, invite the reviewer with the role **Auditor (read-only reviewer)**. The reviewer sets their own password and authenticator. No password is shared.
6. The AI stage under the intended configuration: if the service has the blueprint's stub settings, the stage can complete using the deterministic stub, with no external call and no cost. After preparing the showcase, open the AI stage and check which provider it names. If it names `stub`, tell the reviewer it is the deterministic test model. If no provider is configured for the service, the stage is BLOCKED and every other stage is unaffected. Live AI stays off under the current ₹0 rule. To use a live provider (not part of this plan), configure an approved provider for the Northwind organisation in **AI providers** and route consequence analysis to it before step 4. A live provider bills per call and needs your explicit approval first.

To switch the module off, set `CONTINUUM_SCENARIO_ENABLED=false` and restart. The API endpoints disappear, while the stored runs and every other record stay.

## Limitations

- **Synthetic sources only.** The HR system and identity provider are CONTINUUM's synthetic connectors.
- **The identity provider state is lost on restart.** The synthetic identity provider keeps its state in the API's memory. After a restart, earlier runs can still be read, replayed and exported, but a source read-back for those runs is no longer possible. The verification evidence already recorded is unaffected.
- **An unsuccessful showcase is kept.** The completed run is created once per organisation and records are never changed. If preparing it ends FAILED or INTERRUPTED (for example the free instance restarted mid-run), that is what it shows. To start again cleanly, designate a new synthetic organisation and prepare it there.
- **One run at a time.** Only one run executes at a time per API instance.
- **Possible slowness on the free tier.** On Render Free the first request after idling is slow while the instance wakes.
