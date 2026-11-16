# Phase 5 test report: AI enrichment

| Item | Value |
|---|---|
| Phase | Phase 5: AI Enrichment and Complete Product Demonstration |
| Branch | `phase5-ai-intelligence` (starting point: tag `phase4-complete`, `764cd45`) |
| Date of the final runs | 2026-11-16 |
| Machine | One Windows 11 developer machine, 7.5 GB RAM, Docker Desktop (WSL 2), JDK 21.0.11, Maven offline (`-o`), PostgreSQL 16.4 in Testcontainers. Not a CI machine: see section 8 for what the load on it did to the runs |
| Disposition of the criteria | [PHASE5_ACCEPTANCE_REPORT.md](PHASE5_ACCEPTANCE_REPORT.md) |
| Method | Every number below was produced by a run on this tree. Nothing is carried over from design documents. A run that did not happen says so |

## 1. What is tested, and how

Backend tests run on real PostgreSQL with forced row-level security, as the non-owner application role, with the deterministic stub model provider (`StubModelProvider`): it answers from the context package it receives, so a healthy stub produces schema-valid, correctly cited output, and it is scripted per call or seeded per profile with faults (timeouts, 5xx, auth failures, malformed envelopes, refusals, malformed JSON, schema-invalid output, uncited claims, foreign citations, wrong citation types, undeclared aliases in text, instruction echo, all-hypotheses, only-invalid-claims, and a crash after the provider accepted the request). No live provider is called by any test. Browser tests drive Chromium against the real backend started by `ConsoleEnvironmentIT` with AI enabled through the stub; no business outcome in them is simulated.

Test selection: the normal build (`mvn verify`) excludes the groups `benchmark`, `usability`, `console` and `evaluation`. The evaluation harness runs under the Maven profile `evaluation`; the console environment under the profile `console`.

## 2. Commands and results of the final runs

{{PENDING_REGRESSION}}

## 3. Unit and architecture tests (no Docker)

| Class | Tests | What it proves |
|---|---|---|
| `ArchitectureTest` | 44 rules (31 before Phase 5, 13 new) | New rules: AI policy internals are private to their package; only `enrichment` uses the model gateway; only the gateway uses providers; nothing depends on `enrichment`; the domain modules (`memory`, `intelligence`, `investigation`, `integration`) do not use `platform.ai` or `enrichment`; `enrichment` does not use `integration`; `enrichment` reads the other modules through read-only classes only (`MemoryQueryService`, `FindingQueryService`, `InvestigationReadService`, `EvidenceService` reads, `PredicateCatalogueService`); `enrichment` never registers evidence; the enrichment domain package is pure (no Spring, no persistence, no I/O); provider adapters know no tenant or domain type; enrichment controllers never touch persistence; provider adapters and the HTTP client are package-private. The outbound-HTTP rule now names `ModelHttpClient` as the one permitted egress class of `platform.ai` |
| `NoRawPayloadAccessInAiTest` | 1 | A source scan of `enrichment` and `platform.ai`: no mention of the raw event store (`payload`, `raw_event`, `integration.event` tables or their repositories) |
| `CitationValidatorTest` | 6 | Strict validation of every rule of specification section 10 (foreign citation, wrong citation type for a topic, uncited claim, undeclared alias in text, forbidden content such as links and markup, structure limits), plus a mutation suite: 3,000 generated outputs with seeded violations, every one judged identically by the production validator and by `IndependentCitationCheck`, a second implementation that shares no code with it. Rejection of uncited non-hypothesis statements: 100% |
| `OutputSchemaValidatorTest` | 2 | Strict parsing rejects duplicate keys, trailing content and non-objects; for every capability the in-house validator and the project's JSON Schema checker (`SchemaCheck`, draft 2020-12) both accept the valid output and both reject each mutation (an extra instruction field, a missing uncertainty block, a wrong statement kind or topic, over-long text, an identifier instead of an alias, a tool-call field, no statements, the wrong capability) |
| `EnrichmentDomainTest` | 5 | Aliases are deterministic per kind and round-trip without loss; similar cases are scored deterministically with their matched features; untrusted text is scrubbed of known and patterned personal values and capped; personal predicates are mapped and unmapped ones fail closed; the canonical hash ignores key order |
| `AiPlatformUnitTest` | 3 | The default policy round-trips, keeps AI off and free text excluded; unknown keys, real personal values and free text without the operator's permission are refused; the audited list of changed keys names what changed and never a value |
| `CircuitBreakersTest` | 3 | Opens after five consecutive transient failures and then admits one probe; a permanent failure opens it at once and a failed probe reopens it; opens on the failure rate of recent calls |
| `ProviderAdaptersTest` | 6 | Gemini, Groq and Ollama adapters against a local HTTP server with recorded responses: Gemini sends the instructions separately, the response schema and the key header, opts out of storage and parses usage; Gemini prompt blocks and safety stops are refusals; Groq uses a strict JSON schema, `max_completion_tokens` and a bearer key; HTTP statuses map to failure kinds with conservative billing; Ollama is local-only, uses the `format` schema and is never billed; hosted providers require HTTPS and a request is never sent when the key is missing |
| Existing unit tests | unchanged | Phase 2 to 4 unit tests, unchanged |

## 4. Integration tests on real PostgreSQL

### 4.1 New test classes

| Class | Tests | What it proves | Criterion |
|---|---|---|---|
| `SignatureUseCaseIT` | 1 | AC-01 to AC-12 of the signature use case in one run, in order, with AI enrichment: the termination event is ingested and its raw event readable by an authorised role; the finding cites the rule, the person, the account, the control, an obligation and a risk with a freshness statement; **AC-03:** the consequence analysis attaches after the finding's transaction committed, created by `system:continuum-ai`, every persisted statement cites an alias of its own package or is a hypothesis (re-validated independently), the finding's severity and versions are unchanged; AC-04 to AC-11 as in Phase 4; AC-12: the auditor reads the enrichments and the traces including raw output and can change nothing, including feedback; a person from another tenant reads none of it | P5-AC-01 |
| `DeterministicDemonstrationIT` | 1 | The signature scenario run twice in two tenants with AI enabled produces identical transcripts, equal to the committed [demo/SIGNATURE_DEMONSTRATION.md](demo/SIGNATURE_DEMONSTRATION.md) (the AI section included: statements, citations, unknowns, provenance with the package hash, the enrichment commands in the audit trail). The exact model view of each tenant's run is written to `target/demo/` and the two were byte-identical | P5-AC-01 |
| `EnrichmentPipelineIT` | 6 | Automatic enrichment of a recorded finding by the AI actor with only cited or hypothesis statements; every AI step a separate audited command of `system:continuum-ai` after the finding's own command; the trace (package hash, model view with `KNEW_AT`, redaction report, invocation with routing, validation report, usage and cost; raw output visible to auditors only); ratings and corrections as human-asserted, audited by hash, refused to auditors; the draft narrative made only when a person asks and citing the investigation record; an enrichment becomes potentially outdated when a cited fact changes value and not when it is merely re-observed with the same value; with the tenant policy off nothing is sent and the API says so | FR-C-05, FR-E-01 to 03 |
| `AiActorPolicyIT` | 3 | Iterates `Action.values()`: for an `ai_system` actor every action except the five reads and `enrichment.system` is denied, and every state-changing action is an **explicit** DENY rule; the database trigger refuses any attempt to give the `ai_system` role to a human or to any subject other than the AI actor; humans are denied `enrichment.system` | P5-AC-03 |
| `EnrichmentNeverChangesStateIT` | 1 | Under hostile model output (every content fault mode in turn) finding versions, severities and assessments, investigation and action states, approvals, verification results, outcomes and memory facts are identical before and after, and no row outside the `enrichment` schema has the AI actor as its author | P5-AC-03 |
| `EnrichmentLatencyFaultIT` | 2 | **F1:** the primary stub fails 30% of calls transiently and times out on 10%, latency drawn from 0.5 to 20 s, fallback healthy, time advanced by the test clock: 200 findings, 200 enriched, finding-to-enrichment p50 14,298 ms, p95 30,189 ms, max 37,649 ms (202 primary calls, 81 fallback calls); evidence written to `target/evidence/p5-ac-04-f1.json`. **F2:** every provider fails for 30 minutes of test time: every finding is committed with the same rule results and the finding transaction contains no AI work; enrichment requests show the failure or retry; after recovery new findings are enriched | P5-AC-04 |
| `ProviderSwitchIT` | 2 | Two stub providers under two provider ids; each capability can be routed to its own provider through the policy API alone (no code, no restart), the next enrichment's provenance shows the new provider, the audit chain holds `ai.policy.update` with both versions and validates, and another tenant is unaffected; a stale `expectedVersion` is refused and only a person may change the policy | P5-AC-05 |
| `ContextPackagePrivacyIT` | 2 | Seeded canaries (a person's name and e-mail from HRIS events, raw-envelope-only values, a prompt-injection string on a control description, a second tenant's data): none reaches a package, a stub-captured provider request, a stored output, a log line (captured with a Logback appender) or the audit log; only the pseudonym token appears; the tenant cannot switch free text on while the operator forbids it, and personal values are never sent whatever the policy says | P5-AC-06 |
| `BudgetIT` | 6 | A nearly used budget keeps only the priority capabilities and a used-up budget stops AI with a visible notice while findings continue; **crash tests at four points** through `CrashPoints` and the stub's `CRASH_AFTER_ACCEPT` (after the reservation before the call; after the provider accepted the request; after the response before completion; after completion before acknowledgement): the attempt is charged conservatively, recovered idempotently, nothing is called or charged twice, and an outcome that cannot be established is closed as `OUTCOME_UNKNOWN` with the duplicate-call risk recorded; automatic retries never bypass the budget | P5-AC-07, design-review correction B |
| `EnrichmentFailureHandlingIT` | 5 | A transient failure falls back to the next provider at once; rejected output is tried once on each other provider and never repaired (the request ends `REJECTED` with every outcome recorded); a refusal or a permanent failure falls back and a permanent failure opens the circuit; a response arriving after the tenant switched AI off is discarded, charged and never shown (`DISCARDED_KILLED`); every persisted enrichment re-validates against its own stored package | SEC-42, corrections B and C |
| `EvaluationHarnessIT` (profile `evaluation`, not in the normal build) | 1 | Section 5 | P5-AC-02 (stub half), P5-AC-08 export |

### 4.2 Existing test classes extended

| Class | Change |
|---|---|
| `OpenApiContractIT` | 72 of 72 operations covered (9 new); the OpenAPI snapshot regenerated |
| `TenantIsolationApiIT` | 72 of 72 endpoints: every new endpoint has a cross-tenant case |
| `MigrationAndPrivilegeIT` | Migration V023 in the expected list; `DatabaseSecurityVerifier` checks the `investigation` and `enrichment` schemas (forced RLS, insert-only, no UPDATE or DELETE privilege for the application role) |
| `ProvisioningIT` | A new tenant has three actors (`HUMAN:tenant_admin`, `SYSTEM:ai_system`, `SYSTEM:platform_system`) and 184 policy template rules |
| `ConsoleEnvironmentIT` (profile `console`) | Enables AI in tenant A with two stub providers, so the browser suite covers the AI screens |

## 5. Evaluation harness with the stub (CI half of P5-AC-02)

`EvaluationHarnessIT` with `-Devaluation.route=stub-a`, run `20261116T014800-stub-a`: **1 test, 0 failures** (18,693 s under heavy memory pressure). 200 findings, 483 invocations, 2,468 raw statements; M1 compliance 1.000, cited-claim rate 1.000, hypothesis rate 0.094, invalid-citation rate 0.000, M3 schema validity 1.000, M7 personal-data canary leaks 0, no fallback or retry. M6 (injection) is 0 but was not exercised: no package of this dataset reached the organisational unit that carries the injection string. M2 is not computed because a healthy stub produced no uncited claim (rejection is proved by `CitationValidatorTest`). Full table, interpretation and the blind-rating export: [PHASE5_EVALUATION_REPORT.md](PHASE5_EVALUATION_REPORT.md), section 5; outputs committed under [evaluation/20261116T014800-stub-a/](evaluation/20261116T014800-stub-a/). This is evidence for the pipeline and the harness, not for any model.

## 6. Console

{{PENDING_CONSOLE}}

## 7. Static analysis

| Check | Result |
|---|---|
| SpotBugs (effort max, threshold medium) | `BugInstance size is 0` on the final tree. The first run on the Phase 5 code reported 10 findings (a caught `NullPointerException`, three validating constructors on non-final classes, and the stub provider's synchronisation on `this`); all were fixed in code, not excluded |
| Spotless (google-java-format) | Applied; `spotless:check` clean in the final build |
| `-Xlint:all` | Compiles without warnings in the final build |
| ArchUnit | 44 rules passing |

## 8. Defects and anomalies the runs found

| Found by | What | Resolution |
|---|---|---|
| `EvaluationHarnessIT` (first run) | The default tenant budget (2M tokens) was exhausted after about 60 findings, and a control shared by every leaver re-versioned every earlier finding on each new link, so the run exploded | The harness sets an evaluation budget and gives every leaver its own control, risk, policy and obligation; the trigger handler no longer re-runs a capability after a terminal non-success state of the same bindings (once per episode) |
| `EvaluationHarnessIT` (second run) | The synthetic identity provider's read-back re-observes `enabled` every poll (Phase 3 stale-observation refresh), superseding cited facts with the same value and marking every enrichment outdated | Staleness is value-aware: a re-observation with the same value is not `CITED_FACT_SUPERSEDED`; a changed value is (`EnrichmentPipelineIT` covers both) |
| `DeterministicDemonstrationIT` | Two tenants produced identical statements but different package hashes: the rule engine orders bindings, paths, unknowns, freshness statements and evidence by identifier | The packager orders all of them by tenant-independent keys (what an entity or fact says, never its identifier); the two model views are now byte-identical |
| `ContextPackagePrivacyIT` | An injection canary on an asset's `name` was outranked by the identity provider's observed name and never reached the package | The canary is seeded on a control's `description` (a human-asserted untrusted field) |
| `EvaluationHarnessIT` (third run, under heavy machine load) | The run took 80 minutes and failed with `EmptyResultDataAccess` on a person lookup: Hikari reported connection validation failures and an outbox event of type `integration.event.received` failed, so one HRIS hire was never ingested | Environmental (the machine had under 100 MB free and two orphaned JVMs from stopped runs). Not a product defect; the run was repeated (section 5) |
| Pre-existing `WebhookIngestionIT.aSourceThatSendsTooManyRequestsIsRateLimited` | Uses a real-time token bucket; fails when the machine is heavily loaded and passes when run alone | Not changed (Phase 3 test; not a Phase 5 defect). Recorded in the security review as a residual |

## 9. What these tests do not cover

- No live provider was called: adapter behaviour against Gemini, Groq or Ollama is verified against recorded responses and the providers' documentation as read on 2026-11-15, not against a live service. P5-AC-02 is therefore **NOT RUN**.
- No human rated any enrichment: the blind export exists; P5-AC-08 is **HUMAN VERIFICATION PENDING**.
- The GitHub Actions workflow is written, not executed (the branch is not pushed).
- Performance under many tenants, multi-instance circuit-breaker state and retention purge are out of scope (as recorded in the security review).
- One machine, one tenant at a time in most tests; no penetration test of the new endpoints beyond the contract, authorisation and cross-tenant cases.
