# Onboarding an organisation: from an empty tenant to the first actionable finding

| Item | Value |
|---|---|
| Audience | The operator and the organisation's administrator who bring a new organisation onto CONTINUUM |
| Status | **Design and procedure.** The building blocks marked *implemented* exist and are tested against synthetic sources. **No real HRIS or identity-provider connector exists**, and nothing here has been run with a real organisation's data |
| Related | [DEPLOYMENT_GUIDE.md](DEPLOYMENT_GUIDE.md), [CONNECTOR_CONTRACT_V1.md](CONNECTOR_CONTRACT_V1.md), [RULE_AUTHORING_GUIDE.md](RULE_AUTHORING_GUIDE.md) |

**The 9-million-event dataset is synthetic scalability-test data.** It is not customer data and must never be loaded into a production tenant. Production tenants start empty and fill only from the organisation's own systems.

## The journey at a glance

| Step | Who | What | State |
|---|---|---|---|
| 1. Provision the organisation | Operator | Tenant, identity-provider binding, first administrator | Implemented |
| 2. Provision people | Tenant administrator | People with roles, matched to their identity-provider subjects | Implemented (API) |
| 3. Register sources | Tenant administrator / integration administrator | One source per system (HRIS, identity provider), with its authentication | Implemented |
| 4. Connect the systems | Integration administrator | A connector that speaks contract v1 | Contract implemented; **real connectors not built** |
| 5. Historical load | Connector | Initial state, within a chosen window | Supported by the contract; procedure below |
| 6. Incremental updates | Connector | Events as they happen | Implemented (push and webhook) |
| 7. Governance context | Analysts | Controls, risks, obligations, policies and their links | Implemented |
| 8. Rules on | Tenant administrator | Built-in rules installed, effective from a chosen time | Implemented |
| 9. First finding | The rule engine | A leaver whose account is still enabled | Implemented |
| 10. AI (optional) | Tenant administrator | Per-tenant AI policy, providers, budget | Implemented; no approved model yet |

## 1. Provision the organisation (operator)

```sql
SELECT platform.provision_tenant(
  'northwind',                       -- slug, used in webhook URLs
  'Northwind Assurance',             -- display name
  'https://login.northwind.example', -- the organisation's OpenID Connect issuer
  'northwind',                       -- value of the tenant claim in its tokens
  '00u1abcd',                        -- the first administrator's subject at that issuer
  'Morgan Lee');                     -- their display name
```

This creates, atomically:
- the tenant and its issuer and claim binding;
- the tenant administrator;
- the tenant's named system actors (the internal process and the AI actor, which holds only `ai_system`);
- the tenant's policy, from the current template.

Every table the tenant's data lands in is isolated by forced row-level security. There is no self-service sign-up.

## 2. Provision people (tenant administrator)

The administrator creates each person through `POST /api/v1/actors` with their identity-provider subject and roles:
- `analyst`, `action_owner`, `verifier`, `approver`, `risk_acceptor`;
- `auditor_readonly`, `integration_admin`, `privacy_admin`, `tenant_admin`.

Every action is attributed to the person, and separation of duty applies whatever roles one person holds:
- a requester cannot approve their own request;
- a claimant cannot verify their own claim;
- an owner cannot accept a risk.

## 3. Register sources

`POST /api/v1/integration/sources`: one per system, with its key (for example `hris`, `idp`), kind, the system actor allowed to send for it, and the connector version.

- **Push (API):** the source's actor sends CloudEvents to `POST /api/v1/integration/events` with a token scoped to `continuum.events.ingest continuum.source:<key>`.
- **Webhook:** `POST /api/v1/integration/webhooks/{tenantSlug}/{sourceKey}`, authenticated by an HMAC secret held by reference (`CONTINUUM_SECRETS_REFS_*`), with rotation by version.

A source can be paused or resumed (`/sources/{id}/state`). Its health and last events are visible to the integration administrator.

## 4. Connect the systems

A connector translates the organisation's system into contract v1 events:
- `person.employment.started`, `.changed` and `.terminated`;
- `identity.account.created`, `.state_changed`, `.entitlement_changed` and `.deleted`.

Payloads are closed schemas. Raw events are encrypted at rest and readable only by the integration administrator.

**What exists:**
- the contract;
- ingestion, validation, deduplication, normalisation and the read-back interface (`Connector`);
- synthetic HRIS and identity-provider connectors used by every test and the demonstration.

**What does not:**
- connectors for real systems (Workday, BambooHR, Entra ID, Okta, Google Workspace and others).

Each needs to be built against the contract, with:
- authentication to that system;
- paging and rate limits;
- mapping from that system's fields, including deleted and rehired people;
- a contract test (the pattern is in [CONNECTOR_CONTRACT_V1.md](CONNECTOR_CONTRACT_V1.md) section 9);
- a run against a sandbox of the real system.

They must not be called production-ready before that.

## 5. Historical load

The first load establishes organisational memory: who works here, which accounts exist, what they can reach.

- **Ingestion window.** Choose how far back history matters, for example 24 months of employment changes. Older history adds cost without findings. For each person and account, send at least the current state, with `effectiveAt` set to when that state began.
- **Order.** Load people (HRIS) before accounts (identity provider), so that accounts link to people as they arrive. Out-of-order arrival is tolerated: entity resolution and supersession handle it. The order just keeps the first findings meaningful.
- **Rules off during the load.** Install the rules after the historical load, effective from the load's end (step 8). Otherwise every historical leaver whose account is still enabled becomes a finding at once. That may be wanted, as a baseline, but it should be a decision.
- **Throughput.** Measured at about 9 million synthetic events in the dry-run of Phase 3 ([benchmarks](benchmarks)); a real organisation's first load is usually far smaller.

## 6. Incremental updates

After the load, the connector sends events as they happen (push or webhook). Delivery is at least once; CONTINUUM deduplicates by event id and source, so a resend is recorded as a duplicate, not a second fact.

| Concern | How it is handled |
|---|---|
| Source provenance | Every fact records its source system, source record reference, basis (observed, asserted, derived) and when it was recorded |
| Validation | Envelope and payload schemas; refused events are recorded with a reason code and visible to the integration administrator |
| Duplicates | Event-id deduplication; equal facts re-observed refresh freshness without creating a change |
| Tenant isolation | Source tokens and webhook secrets are bound to one tenant and one source |
| Connector health | Last event, refusals and source state per source |
| Freshness | Rules state how fresh the facts they relied on were; stale facts lower confidence |

## 7. Governance context

Analysts record the organisation's controls, risks, obligations and policies, and how they relate to assets: protects, mitigates, implements, satisfies. These are asserted facts with the analyst as their author. They give findings their meaning: which control failed, which obligation is at stake.

These records' titles and descriptions are free text. They are redacted against the tenant's directory before any AI use, but they should not contain personal data at all.

## 8. Turn the rules on

The tenant administrator installs the built-in rules (`R-ACCESS-001` and others; see [PHASE3_BUILT_IN_RULES.md](PHASE3_BUILT_IN_RULES.md)) effective from a chosen time. Custom rules follow [RULE_AUTHORING_GUIDE.md](RULE_AUTHORING_GUIDE.md). Rules can be run dry against history first: replay shows what they would have found, without creating findings.

## 9. The first actionable finding

When the HRIS reports a termination while the identity provider still reports the person's account enabled, `R-ACCESS-001` creates a finding. It names:
- the person and the account;
- the linked controls, obligations and risks;
- the path of facts that explains it;
- how fresh those facts are.

An analyst takes it up as an investigation, plans the action and its independent verification, and closes it only after verification. See the demonstration path in [DEPLOYMENT_AND_DEMO.md](DEPLOYMENT_AND_DEMO.md).

## 10. AI (optional)

The tenant administrator enables the tenant's AI policy:
- the allowed providers;
- a route per capability;
- a monthly budget.

AI only adds advisory, cited analysis to findings and investigations. Everything above works without it. See [DEPLOYMENT_GUIDE.md](DEPLOYMENT_GUIDE.md) section 4.

## Retention and deletion

| Data | Retention | Deletion |
|---|---|---|
| Facts and evidence metadata | Kept (bitemporal history is the product) | Personal content cleared by data-subject erasure (privacy administrator, audited); structure stays |
| Raw source events | Encrypted at rest; kept | Not reached by erasure today (documented limit, SEC-72) |
| AI context packages and raw outputs | Kept with the enrichment for audit | Contain pseudonyms, aliases and redaction markers only; erasure does not need to reach them |
| AI feedback correction text | Kept | Cleared by erasure when its enrichment referred to the erased person (V024) |
| Audit log | Kept, hash-chained | Never deleted; holds identifiers and counts, not personal content |

There is no automatic retention purge yet: deleting data after a retention period is required work. Erasure does not reach backups, WAL archives, replicas or logs; that is operational.
