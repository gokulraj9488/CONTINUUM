# CONTINUUM API reference

This reference is for integrators and engineers who call the CONTINUUM REST API from a client. It lists every operation in the published OpenAPI document and describes the conventions that apply to all of them.

- Source of truth: `docs/api/openapi.json`, generated from the running application by `OpenApiContractIT`.
- Operations documented: **135**, in **14** tags.
- This file is generated from that JSON, plus the notes on newer operations that were read from the code. Request and response schemas are not repeated here; read them from the JSON (`components.schemas`).

## Conventions

### Base path and format

All operations are under `/api/v1`. Requests and responses are JSON (`application/json`); errors are `application/problem+json`. Identifiers are UUIDs unless the schema says otherwise.

### Authentication

The API is a stateless bearer-token API. Send `Authorization: Bearer <JWT>` on every call except the ones listed under "Endpoints that need no bearer token" below. There is no session, no cookie authentication and no default user.

- The token must be a valid JWT. The tenant is resolved from the token: the `iss` claim together with the configured tenant claim (default name `tenant`, property `continuum.security.tenant-claim`) must map to exactly one active tenant, and `sub` must be a registered actor of that tenant. A token that does not resolve is answered with 401.
- Tokens are issued by CONTINUUM's own identity service or, where configured, by an organisation's own issuer. See `docs/AUTHENTICATION_AND_IDENTITY.md`.
- The OpenAPI document declares one security scheme, `bearerAuth` (HTTP bearer, format JWT), declared once for the whole document. The document does not override it on the operations that are open by design (`receiveSignedWebhook`, `listSigningKeys`), so the list below, not the per-operation security metadata, tells you which calls need no token.

### Errors

Errors are RFC 7807 problem documents (`application/problem+json`; the schema in the OpenAPI document cites RFC 9457, which obsoletes 7807). The `Problem` schema has these properties: `type`, `title`, `status`, `detail`, `code`, `correlationId` and `violations` (a list of strings, present for validation failures). Additional properties are allowed.

- `code` is a stable, machine-readable string. Branch on `code`, not on `detail`, which is a human-readable sentence and may change.
- Quote `correlationId` when you report a problem.
- The status classes declared in the specification are 400 (invalid request), 401 (missing, invalid or unacceptable bearer token), 403 (not authorised for this action under the tenant's policy), 404 (resource not found in the caller's tenant), 409 (conflict with existing state) and 500 (unexpected server error). 128 operations declare exactly these. One operation, `receiveSignedWebhook`, also declares 429 (rate limit exceeded).
- The generic codes seen in the exception handler are `NOT_FOUND` (404), `FORBIDDEN` (403), `VALIDATION_FAILED`, `INVALID_PARAMETER` and `MALFORMED_REQUEST` (400), and `INTERNAL_ERROR` (500). Domain errors carry their own codes (for example `TEMPLATE_VERSION_CONFLICT`); the codes of the newer operations are listed below.

### Commands and audit

Every state-changing call is executed as one audited command: it either takes effect completely and is written to the tenant's hash-chained audit log, or it has no effect. Read calls do not change state. The audit log can be read through the Audit operations.

### Authorisation

Authorisation is decided per action and role, as policy data held by the tenant, not by URL patterns. The caller's roles come from the actor registered for the token's subject. A 403 is therefore a normal answer for a role that does not hold the permission; it is not a fault, and it is not an authentication problem (that is 401). Some rules also carry conditions (for example, only a human actor). A call can need more than one permission: applying an investigation template, for example, needs several (see that section).

### Tenant isolation

Every call is scoped to the tenant resolved from the token. Another tenant's identifier answers 404 (`NOT_FOUND`), the same as an identifier that does not exist, so a client cannot learn whether it exists elsewhere. A URL path never selects the tenant (the one exception is the signed webhook, which names the tenant in the path and proves authenticity by signature).

### The console and the API

The CONTINUUM console never exposes the API to the browser. Its server proxies a fixed allow-list of paths and methods (`console/src/lib/proxy-policy.ts`) and refuses everything else before it leaves the console; authorisation is still decided by the backend. Integrators call the API directly with their own token; the allow-list applies to the console only. Not every operation in this reference is reachable through the console.

### Gateway key (deployments with a public API host)

Where the API's address is reachable by others (the platform offers no private network between the console and the API), the API can be configured with a gateway key (`continuum.security.gateway-key-ref`). When it is set, every request must carry the header `X-Continuum-Gateway-Key` with that key, or the API answers 404 with a bare problem document. The key is held only on the console's server. This check is added on top of the bearer-token rules and relaxes none of them. Only `GET /actuator/health`, `GET /actuator/health/liveness` and `GET /actuator/health/readiness` are answered without it. The filter is `src/main/java/com/continuum/platform/security/ApiGatewayKeyFilter.java`. It is off unless the property is set; if it is set, the key must be at least 32 characters or the application does not start.

### Health

| Path | Purpose |
|---|---|
| `/actuator/health/liveness` | The process is running. |
| `/actuator/health/readiness` | The process can serve requests. |

Both are outside `/api/v1`, are not part of the OpenAPI document and need no token.

### Endpoints that need no bearer token

From `src/main/java/com/continuum/platform/security/SecurityConfig.java`. Every other request requires a valid bearer token.

| Endpoint | Why it is open | What protects it |
|---|---|---|
| `GET /actuator/health`, `/actuator/health/**` | Health probes | They reveal a status only. |
| `POST /api/v1/integration/webhooks/{tenantSlug}/{sourceKey}` (`receiveSignedWebhook`) | Source systems call it | An HMAC signature, sent in the `X-Continuum-Timestamp` and `X-Continuum-Signature` headers, which the controller verifies before anything is stored. Declares 200/202 and 429. |
| `GET /api/v1/trust/public-keys` (`listSigningKeys`) | Anyone may verify an exported signature | It publishes public keys only. |
| `POST /api/v1/demo/sandboxes` and `POST /api/v1/demo/sandboxes/{id}/token` | Demonstration deployments only (`continuum.demo.enabled=true`): start a sandbox, then exchange the sandbox secret for a token of one of its predefined personas | Not in the OpenAPI document. Absent from non-demo deployments. |
| `/api/v1/identity/**` | Sign-in, MFA and session calls, when the identity service is enabled | Not in the OpenAPI document. Answered only to the console, which presents `X-Continuum-Console-Key`; not for integrators. |
| `/v3/api-docs`, `/v3/api-docs/**` | The generated OpenAPI document | Open only when `continuum.security.public-api-docs` is true (true in `application-local.yml`, false in the demo and prod profiles). |

In a demonstration deployment, every other call, including those made with a persona token, needs a bearer token like any other call.

## Operations by tag

The specification has no top-level `tags` array, so the sections below follow the order in which each tag first appears in `docs/api/openapi.json`. Each operation carries exactly one tag. The success status is the 2xx response declared in the specification.

| Tag | Operations |
|---|---|
| Platform | 7 |
| AI policy | 4 |
| AI | 5 |
| Assurance | 26 |
| Assurance change intelligence | 6 |
| Assurance live sources | 4 |
| Audit | 2 |
| AI enrichment | 6 |
| Integration | 9 |
| Intelligence | 16 |
| Investigation templates | 5 |
| Investigations | 23 |
| Memory | 15 |
| Trust | 7 |
| **Total** | **135** |

### Platform

7 operations.

| Method | Path | operationId | Summary | Success status |
|---|---|---|---|---|
| GET | `/api/v1/actors` | `listActors` | List the tenant's actors | 200 |
| POST | `/api/v1/actors` | `createActor` | Register an actor with roles and source-system grants | 201 |
| GET | `/api/v1/outbox/dead` | `listDeadOutboxEvents` | List events that exhausted their retries (failure visibility) | 200 |
| PUT | `/api/v1/platform/actors/{actorId}/custom-roles` | `setCustomRoles` | Set a person's custom roles; their built-in roles are kept | 200 |
| GET | `/api/v1/platform/policy` | `getTenantPolicy` | The tenant's active policy: each person's role and custom role with what it may do, the permissions that can be handed out, and the history of changes | 200 |
| GET | `/api/v1/platform/policy-rollouts` | `listPolicyRollouts` | Policy versions rolled out to this tenant after provisioning | 200 |
| POST | `/api/v1/platform/policy/changes` | `changeTenantPolicy` | Grant or revoke permissions of people's roles and custom roles; publishes the next policy version (tenant administrator; a reason is required) | 201 |

#### Tenant roles and permissions (FR-A-02)

Source: `platform/api/PolicyController.java`, `platform/authz/TenantPolicyService.java`, `platform/actor/ActorMembershipService.java`.

- `GET /api/v1/platform/policy` (`platform.policy.read`) returns the tenant's active policy version. It lists each role people can hold, with its permissions, any custom roles, the permissions that can be handed out (`delegableActions`), and the change history.
- `POST /api/v1/platform/policy/changes` (`platform.policy.manage`, a person only) grants and revokes permissions. Body (`ChangeCommand`):
  - `grant` and `revoke`: lists of `{role, action}`, at most 100 changes in all.
  - `reason`: required, 1 to 300 characters.
  - A role is either a built-in role people hold or a custom role named `custom_` followed by 3 to 40 lower-case letters, digits or underscores. A custom role is created by its first grant.
  - Each change is insert-only: it publishes the next policy version and is audited. Earlier versions are never rewritten.
  - Refusals:
    - 400: `REASON_REQUIRED`, `NO_CHANGE`, `TOO_MANY_CHANGES`, `ROLE_ACTION_REQUIRED`, `ROLE_NOT_CONFIGURABLE` (system and AI roles cannot be configured), `DUPLICATE_CHANGE`, `ACTION_NOT_DELEGABLE` (a permission that belongs to system processes, or does not exist).
    - 409: `ALREADY_GRANTED`, `NOT_GRANTED`, `PERMISSION_LOCKED`. The tenant administrator always keeps `platform.policy.read`, `platform.policy.manage`, `platform.actor.read`, `platform.actor.create`, `organisation.member.read`, `organisation.member.manage`, `audit.read` and `audit.verify`.
    - The database also refuses any rule that would give a permission to the AI actor.
- `PUT /api/v1/platform/actors/{actorId}/custom-roles` (`organisation.member.manage`) sets a person's custom roles; their built-in roles are kept. Body: `customRoles` (custom role names, may be empty) and `reason` (required, at most 300 characters). Refusals:
  - 400 `ROLE_NOT_CUSTOM`, `CUSTOM_ROLE_UNKNOWN` (no permission has been granted to it yet), `ROLE_NOT_ALLOWED` (the member is not a person).
  - 404 `NOT_FOUND`.

### AI policy

4 operations.

| Method | Path | operationId | Summary | Success status |
|---|---|---|---|---|
| GET | `/api/v1/ai/budget` | `getAiBudget` | The tenant's AI budget for the current month: usage, caps and state | 200 |
| GET | `/api/v1/ai/catalogue` | `listAiModels` | The models this installation can route to, with provider health (no secrets) | 200 |
| GET | `/api/v1/ai/policy` | `getAiPolicy` | The tenant's current AI policy | 200 |
| POST | `/api/v1/ai/policy` | `updateAiPolicy` | Replace the tenant's AI policy (audited; includes the tenant kill switch) | 200 |

### AI

5 operations.

| Method | Path | operationId | Summary | Success status |
|---|---|---|---|---|
| GET | `/api/v1/ai/providers` | `listAiProviders` | Configured providers, approved models, key status | 200 |
| GET | `/api/v1/ai/providers/usage` | `aiProviderUsage` | Model calls by provider and model, last 30 days | 200 |
| PUT | `/api/v1/ai/providers/{provider}/credential` | `setAiCredential` | Set or rotate the organisation's API key (write-only) | 200 |
| POST | `/api/v1/ai/providers/{provider}/credential/revoke` | `revokeAiCredential` | Revoke the organisation's API key | 204 |
| POST | `/api/v1/ai/providers/{provider}/test` | `testAiProvider` | Minimal connectivity test (at most 16 output tokens) | 200 |

### Assurance

26 operations.

| Method | Path | operationId | Summary | Success status |
|---|---|---|---|---|
| GET | `/api/v1/assurance/assessments` | `listAssessments` | Assessment versions (asserted claims) | 200 |
| POST | `/api/v1/assurance/assessments` | `submitAssessment` | Submit a structured assessment (schema version 1); its claims are ASSERTED | 201 |
| GET | `/api/v1/assurance/assessments/{versionId}` | `getAssessment` | One immutable assessment version | 200 |
| GET | `/api/v1/assurance/erasures` | `listAssuranceErasures` | Non-identifying erasure records | 200 |
| GET | `/api/v1/assurance/evidence` | `listAssuranceEvidence` | Evidence metadata (never content) | 200 |
| POST | `/api/v1/assurance/evidence` | `ingestEvidence` | Store evidence: hashed, sealed with the platform key, immutable | 201 |
| GET | `/api/v1/assurance/evidence/deletions` | `listEvidenceDeletions` | Records that evidence existed and was deleted (no content, no personal data) | 200 |
| GET | `/api/v1/assurance/evidence/{id}` | `getAssuranceEvidence` | One evidence item's metadata | 200 |
| GET | `/api/v1/assurance/evidence/{id}/content` | `readEvidenceContent` | The original bytes, only after their digest is re-verified (audited) | 200 |
| POST | `/api/v1/assurance/evidence/{id}/hold` | `placeEvidenceHold` | Place a legal hold (blocks deletion) | 200 |
| POST | `/api/v1/assurance/evidence/{id}/hold/release` | `releaseEvidenceHold` | Release a legal hold | 200 |
| POST | `/api/v1/assurance/evidence/{id}/purge` | `purgeEvidence` | Delete the content and the personal data derived from it; keep a minimal record | 200 |
| POST | `/api/v1/assurance/evidence/{id}/verify` | `verifyEvidence` | Re-open the evidence and compare its SHA-256 with the recorded digest | 200 |
| GET | `/api/v1/assurance/retention` | `getRetention` | Retention days per sensitivity | 200 |
| PUT | `/api/v1/assurance/retention/{sensitivity}` | `setRetention` | Set retention for a sensitivity (applies to evidence ingested afterwards) | 200 |
| GET | `/api/v1/assurance/runs` | `listAssuranceRuns` | Assurance runs | 200 |
| POST | `/api/v1/assurance/runs` | `startAssuranceRun` | Test an assessment's claims against the pinned evidence and populations | 201 |
| GET | `/api/v1/assurance/runs/{id}` | `getAssuranceRun` | A run: verdict, reasons, tests, claim outcomes, findings, reconciliation, reviews | 200 |
| POST | `/api/v1/assurance/runs/{id}/replay` | `replayAssuranceRun` | Re-compute a run from its pinned inputs and test versions | 200 |
| GET | `/api/v1/assurance/runs/{id}/reviews` | `listRunReviews` | Human reviews of a run, with supersession | 200 |
| POST | `/api/v1/assurance/runs/{id}/reviews` | `recordRunReview` | Record ACCEPT, REJECT or QUALIFY on a run's verdict (signed, append-only) | 201 |
| GET | `/api/v1/assurance/snapshots` | `listSnapshots` | Imported population snapshots | 200 |
| POST | `/api/v1/assurance/snapshots` | `importSnapshot` | Import an HR or identity CSV; rejected rows are reported, never dropped silently | 201 |
| GET | `/api/v1/assurance/snapshots/{id}` | `getSnapshot` | One snapshot with its validation issues | 200 |
| POST | `/api/v1/assurance/subjects/erase` | `eraseAssuranceSubjects` | Erase named subjects' personal data; signed records keep only unresolvable tokens | 200 |
| GET | `/api/v1/assurance/tests` | `listControlTests` | The versioned control-test registry | 200 |

### Assurance change intelligence

6 operations.

| Method | Path | operationId | Summary | Success status |
|---|---|---|---|---|
| GET | `/api/v1/assurance/investigations/{investigationId}/explanation` | `explainAssuranceInvestigation` | Why an investigation was opened, what changed since, and the human decisions | 200 |
| POST | `/api/v1/assurance/investigations/{investigationId}/findings` | `linkFindingToInvestigation` | Link another assurance finding to an existing investigation | 201 |
| POST | `/api/v1/assurance/runs/{id}/findings/{findingNo}/investigation` | `openInvestigationFromFinding` | Open an investigation from an assurance finding (or return the existing one) | 201 |
| POST | `/api/v1/assurance/runs/{id}/reassess` | `reassessAssuranceRun` | A person starts a reassessment: a new run, with the differences recorded | 201 |
| GET | `/api/v1/assurance/runs/{id}/reassessments` | `listRunReassessments` | Reassessments of, or resulting in, a run, with the recorded differences | 200 |
| GET | `/api/v1/assurance/runs/{id}/staleness` | `getRunStaleness` | Whether a run still reflects its data, with every reason it may not | 200 |

### Assurance live sources

4 operations.

| Method | Path | operationId | Summary | Success status |
|---|---|---|---|---|
| GET | `/api/v1/assurance/sources` | `listSnapshotSources` | Live sources with their health and lag | 200 |
| PUT | `/api/v1/assurance/sources/entra-id` | `configureEntraSource` | Name the Entra directory to read and the secret reference that holds its credential | 200 |
| GET | `/api/v1/assurance/sources/entra-id/fetches` | `listEntraFetches` | Synchronisation attempts, newest first | 200 |
| POST | `/api/v1/assurance/sources/entra-id/sync` | `syncEntraSource` | Read the whole directory now; on success the population becomes an identity snapshot | 200 |

### Audit

2 operations.

| Method | Path | operationId | Summary | Success status |
|---|---|---|---|---|
| GET | `/api/v1/audit/records` | `listAuditRecords` | List the tenant's audit records in sequence order | 200 |
| POST | `/api/v1/audit/verification` | `verifyAuditChain` | Recompute the tenant's audit hash chain and report the first inconsistency, with its limits | 200 |

### AI enrichment

6 operations.

| Method | Path | operationId | Summary | Success status |
|---|---|---|---|---|
| GET | `/api/v1/enrichment/enrichments` | `listEnrichments` | Enrichments of a finding or investigation, with per-capability status and staleness | 200 |
| GET | `/api/v1/enrichment/enrichments/{id}` | `getEnrichment` | One enrichment with provenance and staleness | 200 |
| POST | `/api/v1/enrichment/enrichments/{id}/feedback` | `recordEnrichmentFeedback` | Rate an enrichment or one of its statements, optionally with a correction | 201 |
| GET | `/api/v1/enrichment/enrichments/{id}/trace` | `getEnrichmentTrace` | The explainability trace: context package as sent, redaction report, routing, validation, usage | 200 |
| GET | `/api/v1/enrichment/recent` | `listRecentEnrichments` | The organisation's AI recommendations, newest first, with model identity | 200 |
| POST | `/api/v1/enrichment/requests` | `requestEnrichment` | Ask for an enrichment (a re-run, or a draft narrative); processed asynchronously | 202 |

### Integration

9 operations.

| Method | Path | operationId | Summary | Success status |
|---|---|---|---|---|
| GET | `/api/v1/integration/events` | `listEvents` | Recent accepted event identifiers | 200 |
| POST | `/api/v1/integration/events` | `ingestEvent` | Accept a canonical event. Requires the ingest scope and the source scope. | 200/202 |
| GET | `/api/v1/integration/events/{eventId}` | `getEventStatus` | Processing status, failure class, retries and the facts an event produced | 200 |
| GET | `/api/v1/integration/events/{eventId}/raw` | `readRawEvent` | Decrypt and return the original event. Audited; integration_admin and auditor only. | 200 |
| GET | `/api/v1/integration/rejections` | `listRejections` | Reason codes of recently refused events | 200 |
| GET | `/api/v1/integration/sources` | `listSources` | List source systems | 200 |
| POST | `/api/v1/integration/sources` | `registerSource` | Register a source system | 201 |
| POST | `/api/v1/integration/sources/{sourceId}/state` | `setSourceState` | Activate or suspend a source system | 200 |
| POST | `/api/v1/integration/webhooks/{tenantSlug}/{sourceKey}` | `receiveSignedWebhook` | Accept a canonical event from a signed webhook. Authenticated by HMAC signature and a bounded timestamp, not by a bearer token. | 200/202 |

### Intelligence

16 operations.

| Method | Path | operationId | Summary | Success status |
|---|---|---|---|---|
| GET | `/api/v1/intelligence/evaluations/{evaluationId}` | `getEvaluation` | A stored evaluation with its explicit times, input facts, result hash and reasoning trace | 200 |
| GET | `/api/v1/intelligence/findings` | `listFindings` | List findings, optionally for one entity or rule | 200 |
| GET | `/api/v1/intelligence/findings/{findingId}` | `getFinding` | A finding with every version, its triggering events, supporting facts, relationship paths, unknowns and freshness statements | 200 |
| GET | `/api/v1/intelligence/rules` | `listRules` | List rule versions and whether each is active | 200 |
| POST | `/api/v1/intelligence/rules` | `createRuleVersion` | Create an immutable rule version from a declarative document. Nothing is executed. | 201 |
| POST | `/api/v1/intelligence/rules/builtin` | `installBuiltInRules` | Install and activate the built-in rules for this tenant (idempotent) | 200 |
| POST | `/api/v1/intelligence/rules/{ruleKey}/deactivation` | `deactivateRule` | Deactivate a rule. History is kept. | 200 |
| GET | `/api/v1/intelligence/rules/{ruleKey}/versions/{version}` | `getRuleVersion` | Read one rule version | 200 |
| POST | `/api/v1/intelligence/rules/{ruleKey}/versions/{version}/activation` | `activateRuleVersion` | Activate a rule version from an effective date. This replaces any earlier active version. | 200 |
| POST | `/api/v1/intelligence/runs/dry-run` | `dryRunRule` | Evaluate a rule version against a historical window and report what it would have found. Creates no finding and changes no live state. | 200 |
| POST | `/api/v1/intelligence/runs/replay` | `replayRule` | Re-evaluate stored evaluations of a rule version at their stored times and compare result hashes. Changes no live state. | 200 |
| GET | `/api/v1/intelligence/runs/{runId}` | `getRun` | A dry-run or replay report | 200 |
| GET | `/api/v1/intelligence/webhooks` | `listWebhookSubscriptions` | List webhook subscriptions | 200 |
| POST | `/api/v1/intelligence/webhooks` | `createWebhookSubscription` | Subscribe an allowlisted HTTPS destination to finding changes, investigation changes or both. The signing secret is referenced, never supplied. | 201 |
| GET | `/api/v1/intelligence/webhooks/{subscriptionId}/deliveries` | `listWebhookDeliveries` | Recent delivery attempts and their status | 200 |
| POST | `/api/v1/intelligence/webhooks/{subscriptionId}/disable` | `disableWebhookSubscription` | Stop deliveries to a subscription | 200 |

#### `events` on webhook subscriptions (FR-X-05)

`POST /api/v1/intelligence/webhooks` accepts an optional `events` list: `FINDING`, `INVESTIGATION` or both (default `["FINDING"]`, which is the earlier behaviour). Any other value, or a repeated one, gives 400 `WEBHOOK_EVENTS_INVALID`. `SubscriptionView.events` returns the stored list.

An `INVESTIGATION` subscription receives one signed CloudEvent per investigation state change:
- type `com.continuum.investigation.changed`, source `urn:continuum:investigations`;
- data: `investigationId`, `from`, `to`, `outcome` (when closed) and `version`.

The title, the reason text and the tenant are not sent. Delivery uses the same signing, retry, SSRF and redirect rules as finding events, and is idempotent per subscription, investigation and version.

#### Receiving outbound webhooks (what a subscriber must do)

Each delivery is an HTTPS `POST` with `Content-Type: application/json` (a CloudEvent) and four headers
(`intelligence/app/WebhookHandlers`):

| Header | Meaning |
|---|---|
| `X-Continuum-Timestamp` | Unix time in seconds when the attempt was signed |
| `X-Continuum-Signature` | `v1=` followed by the lower-case hex HMAC-SHA256 of `<timestamp>.<raw body bytes>`, keyed with the subscription's current secret |
| `X-Continuum-Delivery-Id` | Stable for one event across retries: use it to discard duplicates |
| `X-Continuum-Attempt` | 1 for the first attempt, then 2, 3, ... |

A receiver should recompute the HMAC over the exact bytes received, compare in constant time, reject a timestamp too
far from its own clock (choose a window, for example five minutes), and ignore a delivery id it has already processed.
Any 2xx answer counts as delivered; anything else, or no answer, is retried up to `continuum.webhooks.max-attempts`
(default 5) with exponential back-off from `retry-base` (default 5 s). Redirects are never followed and the response
body is never read. Every attempt is listed under `GET /api/v1/intelligence/webhooks/{id}/deliveries`. Tested against a
local receiver only (`WebhookDeliveryIT`); no real external system has received these deliveries.

### Investigation templates

5 operations.

| Method | Path | operationId | Summary | Success status |
|---|---|---|---|---|
| GET | `/api/v1/investigation-templates` | `listInvestigationTemplates` | The latest version of each template, optionally for one finding rule | 200 |
| POST | `/api/v1/investigation-templates` | `createInvestigationTemplate` | Define a template: standard hypothesis, actions and verification requirements for a recurring finding type | 201 |
| GET | `/api/v1/investigation-templates/{templateId}` | `getInvestigationTemplate` | A template, at its latest version or at a stated version | 200 |
| POST | `/api/v1/investigation-templates/{templateId}/versions` | `reviseInvestigationTemplate` | A new version of a template, or its retirement; expectedVersion must be the latest version | 201 |
| POST | `/api/v1/investigations/{id}/template-applications` | `applyInvestigationTemplate` | Apply a template: its actions and requirements are created as if requested by hand, in one audited command | 201 |

#### Request fields and refusals

Source: `investigation/api/InvestigationTemplateController.java` and `investigation/app/TemplateService.java`. A template is guidance, not authority: it records a standard hypothesis, remediation actions and verification requirements for a recurring finding type. Applying one creates ordinary actions and requirements through the same rules as creating them by hand; it verifies and closes nothing. Templates are versioned and append-only.

**Permissions.** `investigation.template.read` is needed to list, get and apply; `investigation.template.manage` to create and revise. In the default policy template, `analyst` and `tenant_admin` hold manage (human actors only) and read, `auditor_readonly` holds read, and `ai_system` is denied both. A tenant's policy can differ. Applying also needs `action.request` and `verification.define` (and `investigation.update` when the template's hypothesis is added); any of these missing answers 403.

**`createInvestigationTemplate` (POST, 201) and `reviseInvestigationTemplate` (POST `/{templateId}/versions`, 201).** Body (`TemplateCommand`):

- `name` (required, up to 200 characters), `description` (up to 2000), `ruleKey` (up to 200; the finding rule the template is for), `hypothesis` (up to 2000).
- `actions` (1 to 20). Each has `key` (unique within the template; lower-case letters, digits and hyphens, at most 64 characters, starting with a letter or digit), `description` and `acceptanceCriteria` (each required, up to 1000), `impactClass` (`LOW`, `MEDIUM`, `HIGH` or `CRITICAL`; `MEDIUM` if omitted) and `dueInDays` (optional, 1 to 366).
- `requirements` (0 to 20). Each has `actionKey` (the key of one of the template's actions), `method`, `independenceRule`, `predicate` (an object), `timing`, `retryPolicy` and `required`. They are validated by the same rules as defining a requirement by hand. The predicate must not contain `entityId` or `sourceRef`: a template names no account.
- Revise only: `expectedVersion` (required; must equal the latest version) and `retired` (true retires the template). A revision is a full new version, so send the whole template again.

The response is a `TemplateView` with `templateId`, `version` (1 on create), the fields above, `retired`, `recordedBy` and `recordedAt`.

Refusal codes (400 unless stated): `BODY_REQUIRED`, `FIELD_REQUIRED`, `FIELD_TOO_LONG`, `TEMPLATE_ACTIONS_INVALID`, `TEMPLATE_REQUIREMENTS_INVALID`, `TEMPLATE_ACTION_KEY_INVALID`, `TEMPLATE_DUE_INVALID`, `TEMPLATE_HIGH_IMPACT_LIMIT` (at most one high- or critical-impact action per template), `TEMPLATE_REQUIREMENT_ACTION_INVALID`, `TEMPLATE_PREDICATE_HAS_IDENTIFIER`, `REQUIREMENT_FIELDS_REQUIRED`, `INDEPENDENCE_NONE_ONLY_FOR_LOW_IMPACT`, plus the codes shared with hand-made actions and requirements: `FIELD_INVALID` (an action `description` or `acceptanceCriteria` that is empty or over 1000 characters), `IMPACT_INVALID`, `METHOD_INVALID`, `PREDICATE_INVALID`, `TIMING_INVALID`, `TIMING_NOT_SUPPORTED`, `RETRY_POLICY_INVALID`, `INDEPENDENCE_RULE_INVALID`, `INDEPENDENCE_RULE_INCOMPATIBLE` and `PERIODIC_NEEDS_READBACK`. Revise: 404 `NOT_FOUND` if the template does not exist in the tenant, 409 `TEMPLATE_VERSION_CONFLICT` if `expectedVersion` is missing or is not the latest version (reload and send the change again). 403 `FORBIDDEN` without the manage permission.

**`listInvestigationTemplates` (GET, 200).** Query: `ruleKey` (optional filter), `includeRetired` (default false), `limit` (default 100; the server clamps it to 1 to 200). Returns the latest version of each template. 403 without the read permission.

**`getInvestigationTemplate` (GET `/{templateId}`, 200).** Query: `version` (optional; the latest if omitted). 404 `NOT_FOUND` for an unknown template or version.

**`applyInvestigationTemplate` (POST `/api/v1/investigations/{id}/template-applications`, 201).** Body (`ApplyCommand`): `templateId` and `assigneeId` (both required), `version` (optional; the latest if omitted), and `entityId` and `sourceRef` (up to 200 characters), which are required only if any of the template's requirements uses the `CONNECTOR_READBACK` method. The response is the investigation view. The whole application is one audited command, and the audit record lists every action and requirement it created. If the investigation has no hypothesis yet, the template's hypothesis is used as a starting one. A template with a high- or critical-impact action creates it last, and it still needs an approver as usual.

Refusal codes: 400 `TEMPLATE_APPLY_FIELDS_REQUIRED` (missing `templateId` or `assigneeId`), 400 `TEMPLATE_ACCOUNT_REQUIRED` (`entityId` or `sourceRef` missing or too long for a read-back template), 400 `TEMPLATE_ENTITY_NOT_IN_SCOPE` (the account is not in the investigation's scope), 404 `NOT_FOUND` (investigation or template), 409 `TEMPLATE_RETIRED`, 409 `ACTION_NOT_ALLOWED_IN_STATE` (the investigation must be investigating or awaiting action), and 403 if the caller lacks any of the permissions listed above.

### Investigations

23 operations.

| Method | Path | operationId | Summary | Success status |
|---|---|---|---|---|
| GET | `/api/v1/investigations` | `listInvestigations` | List investigations, optionally by current state | 200 |
| POST | `/api/v1/investigations` | `createInvestigation` | Create an investigation from a finding, or manually without one (then a title is required). A finding belongs to at most one investigation: asking again returns the existing one (200) and creates nothing | 200/201 |
| POST | `/api/v1/investigations/actions/{actionId}/claims` | `claimRemediationAction` | The assignee claims the action is complete. A claim is an assertion; it changes nothing in memory | 201 |
| POST | `/api/v1/investigations/actions/{actionId}/start` | `startRemediationAction` | Start work on an action | 200 |
| POST | `/api/v1/investigations/actions/{actionId}/withdraw` | `withdrawRemediationAction` | Withdraw an action, by the owner or an approver, with a reason | 200 |
| GET | `/api/v1/investigations/approval-requests/{requestId}` | `getApprovalRequest` | An approval request with the decision package and its hash | 200 |
| POST | `/api/v1/investigations/approval-requests/{requestId}/decision` | `decideApprovalRequest` | Approve or reject, quoting the hash of the package that was shown | 200 |
| GET | `/api/v1/investigations/notifications` | `listMyInvestigationNotifications` | Notifications addressed to the caller | 200 |
| POST | `/api/v1/investigations/verification-requirements/{requirementId}/attestations` | `attestVerification` | Record an independent attestation citing evidence (not by the claimant) | 201 |
| POST | `/api/v1/investigations/verification-requirements/{requirementId}/runs` | `runVerification` | Run a connector read-back verification now (not by the claimant) | 200 |
| GET | `/api/v1/investigations/{id}` | `getInvestigation` | An investigation, now or as it was at asOf (the latest rows recorded at or before that instant) | 200 |
| POST | `/api/v1/investigations/{id}/actions` | `requestRemediationAction` | Request a remediation action. A high or critical impact action creates an approval request | 201 |
| POST | `/api/v1/investigations/{id}/details` | `updateInvestigationDetails` | Change owner, scope or hypothesis (a new version) | 200 |
| GET | `/api/v1/investigations/{id}/export` | `exportInvestigation` | The full evidentiary record as JSON, with every evidence hash and a content hash | 200 |
| GET | `/api/v1/investigations/{id}/export/pdf` | `exportInvestigationPdf` | The same evidentiary record rendered as a PDF (base64, with its SHA-256); the PDF states the record's content hash and the JSON export stays authoritative | 200 |
| POST | `/api/v1/investigations/{id}/findings` | `linkInvestigationFinding` | Link a further finding to an open investigation (a finding belongs to at most one investigation; linking it again changes nothing) | 200 |
| POST | `/api/v1/investigations/{id}/outcomes` | `recordInvestigationOutcome` | Close with an outcome other than risk_accepted; resolved_verified is refused unless every required verification is verified | 200 |
| POST | `/api/v1/investigations/{id}/reopen` | `reopenInvestigation` | Reopen a closed investigation by an authorised person; the closure stays in the history | 200 |
| POST | `/api/v1/investigations/{id}/risk-acceptance-proposals` | `proposeRiskAcceptance` | Propose accepting the risk, with a justification and an expiry; a risk acceptor decides | 201 |
| POST | `/api/v1/investigations/{id}/start` | `startInvestigation` | OPEN to INVESTIGATING: analysis started | 200 |
| GET | `/api/v1/investigations/{id}/timeline` | `getInvestigationTimeline` | The investigation's own timeline | 200 |
| POST | `/api/v1/investigations/{id}/verification-exceptions` | `requestVerificationException` | Ask an approver to allow an attestation where a connector read-back is possible | 201 |
| POST | `/api/v1/investigations/{id}/verification-requirements` | `defineVerificationRequirement` | Define what must be independently verified, by which method and under which independence rule | 201 |

#### Two-person verification (FR-I-06)

A verification requirement with `independenceRule: "TWO_PERSON"` is accepted for the attestation methods only. With `CONNECTOR_READBACK` it is refused: 400 `INDEPENDENCE_RULE_INCOMPATIBLE`.

On `POST /api/v1/investigations/verification-requirements/{requirementId}/attestations`:
- A first `VERIFIED` attestation is recorded as `INCONCLUSIVE` with `failureReason` `AWAITING_SECOND_PERSON`, and changes no state.
- The same person attesting again gets 403.
- A second, different person who did not claim the action must also attest `VERIFIED`. That result is recorded as `VERIFIED`, cites the first (`firstAttestationResultId`), and counts.
- A claim made after the first attestation requires two new attestations.
- A `FAILED` attestation counts at once.
- Evidence registered by a claimant is refused, as under `SOURCE_NOT_CLAIMANT`.

#### `exportInvestigationPdf`

Source: `investigation/app/InvestigationExportService.java`. `GET /api/v1/investigations/{id}/export/pdf` renders the same evidentiary record as the JSON export (`exportInvestigation`) as a PDF for auditors. The JSON export stays the authoritative form; the PDF states the record's content hash. The response is `application/json`, not a binary body, so the API stays uniformly JSON. It is a `PdfExport` object: `fileName` (`investigation-<id>.pdf`), `mediaType` (`application/pdf`), `recordContentHash` (the content hash of the record), `sha256` (SHA-256 of the PDF bytes, hex), `sizeBytes` and `contentBase64` (the PDF, base64-encoded). Decode `contentBase64` and compare with `sha256` to check the transfer.

There is no request body and there are no query parameters. It needs the `investigation.export` permission (403 `FORBIDDEN` otherwise; the AI actor is denied) and answers 404 `NOT_FOUND` if the investigation does not exist in the tenant. The export is built from the append-only tables, so it contains the whole history including earlier closures.

### Memory

15 operations.

| Method | Path | operationId | Summary | Success status |
|---|---|---|---|---|
| GET | `/api/v1/memory/conclusions/stale` | `listStaleConclusions` | Conclusions flagged because an input fact was superseded | 200 |
| POST | `/api/v1/memory/entities` | `createEntity` | Create an identity-only entity. A caller-supplied id makes creation idempotent. | 201 |
| GET | `/api/v1/memory/entities/{id}` | `getEntity` | Read an entity | 200 |
| POST | `/api/v1/memory/entities/{id}/erasure` | `eraseDataSubject` | Controlled erasure of a person's personal content in live storage. Backups, logs and external copies are not reached. | 200 |
| GET | `/api/v1/memory/entities/{id}/facts` | `getEntityFacts` | Point-in-time view of an entity: what was valid, what was known, what was superseded or disputed | 200 |
| GET | `/api/v1/memory/evidence` | `listEvidence` | The organisation's evidence, newest first | 200 |
| POST | `/api/v1/memory/evidence` | `registerEvidence` | Register evidence METADATA only. The artefact is not stored, fetched or verified (see registerEvidenceWithContent to retain it) | 201 |
| POST | `/api/v1/memory/evidence/files` | `registerEvidenceWithContent` | Register evidence and retain its bytes: CONTINUUM computes the SHA-256, checks the media type, and stores the bytes sealed (the row is RETAINED with a verified hash) | 201 |
| GET | `/api/v1/memory/evidence/{id}` | `getEvidence` | Read evidence metadata | 200 |
| GET | `/api/v1/memory/evidence/{id}/content` | `getEvidenceContent` | The retained bytes of evidence, re-verified against their digest (audited; refused if the evidence is a reference only, erased, altered or unreadable) | 200 |
| POST | `/api/v1/memory/facts` | `recordFact` | Append a fact with provenance. Existing facts are superseded or preserved by basis precedence. | 200/201 |
| GET | `/api/v1/memory/facts/{id}` | `getFact` | A fact with its provenance, supersessions, conflicts and dependencies | 200 |
| POST | `/api/v1/memory/imports` | `importGrcRecords` | Import obligations, policies, controls and risks from a CSV or JSON file as asserted facts with the file as provenance; dryRun validates without writing | 200 |
| GET | `/api/v1/memory/matches` | `listPendingMatches` | Proposed identity matches that still need a human decision | 200 |
| POST | `/api/v1/memory/matches/{matchId}/decision` | `decideMatch` | Confirm or reject a proposed match. A confirmation is recorded as an assertion. | 200 |

#### `importGrcRecords`

Source: `memory/api/ImportController.java` and `memory/app/GrcImportService.java`. `POST /api/v1/memory/imports` (200) imports the customer's obligations, policies, controls and risks from a CSV or JSON file.

Body (`ImportCommand`): `fileName` (required; 1 to 200 letters, digits, spaces, dots, hyphens, underscores or round brackets, starting with a letter or digit), `format` (required; `CSV` or `JSON`, case-insensitive), `content` (required; the file text, at most 524,288 characters) and `dryRun` (optional, default false).

File shape:

- JSON: `{"records":[{"ref":"...","type":"...","attributes":{...},"relationships":{"implements":["..."]}}]}`.
- CSV: a header row with the columns `ref` and `type`, then attribute columns named after predicates (for example `title`, `identifier`, `status`) and relationship columns holding refs separated by `;`. RFC 4180 quoting is supported.
- At most 500 records. `ref` is 1 to 64 characters (letters, digits, dot, colon, hyphen, underscore) and unique in the file. `type` is one of `OBLIGATION`, `POLICY`, `CONTROL`, `RISK`.
- Relationships: `satisfies` (a POLICY naming OBLIGATIONs), `implements` (a CONTROL naming POLICYs) and `mitigates` (a CONTROL naming RISKs). Every target must be in the same file.
- Attributes must be attribute predicates of the record's type in the predicate catalogue, must not hold personal data, and are at most 4000 characters.

Behaviour: every value becomes an `ASSERTED` fact attributed to the importer (never an observed one), citing the file, which is registered once as evidence with its SHA-256, and the row it came from. A real import is one audited command: the whole file is recorded or nothing is. Importing the same file again changes nothing; a changed file supersedes the importer's earlier values through the normal supersession rules, and history is kept. With `dryRun` true, the whole file is validated and nothing is written (the response has `dryRun: true` and no `evidenceId`).

The response (`ImportResult`) has `fileName`, `sha256`, `dryRun`, `evidenceId`, `records`, `entitiesCreated`, `entitiesExisting`, `factsRecorded`, `factsUnchanged` and `items` (per record: `ref`, `type`, `entityId`, `existed`, `attributes`, `relationships`).

Permissions: the caller needs `memory.entity.create`, `memory.evidence.register` and `memory.fact.write` for an asserted, manual fact. Missing any answers 403, including for a dry run.

Refusal codes: 400 `IMPORT_CONTENT_REQUIRED`, `IMPORT_TOO_LARGE`, `IMPORT_FILE_NAME_INVALID`, `IMPORT_FORMAT_INVALID`, `IMPORT_PARSE_ERROR`, `IMPORT_EMPTY`, `IMPORT_TOO_MANY_RECORDS`, `IMPORT_ROW_INVALID` (the message names the row; it covers a bad `ref` or `type`, a duplicate `ref`, an attribute or relationship that does not apply to the type, personal data, an over-long value, or a relationship target that is missing or of the wrong type); 409 `ENTITY_ID_IN_USE` (a reference that already identifies an entity of another type in this tenant).

### Trust

7 operations.

| Method | Path | operationId | Summary | Success status |
|---|---|---|---|---|
| GET | `/api/v1/trust/decisions` | `listDecisionRecords` | Replayable decision records | 200 |
| GET | `/api/v1/trust/decisions/{id}` | `getDecisionRecord` | One decision record with its signature | 200 |
| POST | `/api/v1/trust/decisions/{id}/replay` | `replayDecisionRecord` | Re-check fingerprints and signatures; re-run rules | 200 |
| GET | `/api/v1/trust/public-keys` | `listSigningKeys` | Public signing keys and their status (no authentication) | 200 |
| GET | `/api/v1/trust/signatures` | `listSignatures` | Recent signatures | 200 |
| GET | `/api/v1/trust/summary` | `trustSummary` | Signed records by type | 200 |
| POST | `/api/v1/trust/verify` | `verifyRecord` | Verify a record's signature and content | 200 |
