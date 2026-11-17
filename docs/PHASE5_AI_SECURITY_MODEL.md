# Phase 5 AI security model

| Item | Value |
|---|---|
| Document | PHASE5_AI_SECURITY_MODEL.md |
| Status | **IMPLEMENTED (2026-11-16), with the exceptions in section 0.** The review of the implementation against this model is [PHASE5_SECURITY_REVIEW.md](PHASE5_SECURITY_REVIEW.md). This document extends [SECURITY_AND_TRUST.md](SECURITY_AND_TRUST.md) (threats T4, T5, T6, T9; SEC-14, 16, 24, 40 to 46, 54) for Phase 5 and is the input to the Phase 5 security review gate (SEC-83) |
| Related | [PHASE5_IMPLEMENTATION_SPEC.md](PHASE5_IMPLEMENTATION_SPEC.md), [PHASE5_ACCEPTANCE_MATRIX.md](PHASE5_ACCEPTANCE_MATRIX.md), ADR-020 to ADR-022 (accepted and implemented) |

## 0. Implemented, tested, not verified (post-audit, 2026-11-17)

| Control | State |
|---|---|
| Pseudonymised context packages, no raw payloads, tenant-partitioned | Implemented and tested (`ContextPackagePrivacyIT`) |
| Free text: names, e-mails and identifiers held anywhere in the tenant's memory are redacted (directory pass), plus contact-detail and identifier patterns | Implemented and tested (`TextScrubberTest`, `FreeTextPrivacyIT`), 2026-11-17. **Limit:** a name the tenant's memory does not hold (a contractor typed into a title) is not recognised. Pattern and dictionary redaction is not general personal-data detection; pseudonymisation is not anonymisation |
| Erasure of feedback corrections | Implemented and tested (V024, `FreeTextPrivacyIT`), 2026-11-17 |
| AI actor least privilege (6 ALLOW, 53 DENY, application-enforced) | Implemented and tested (`AiActorPolicyIT`); enforced by the application's authorisation service, not by PostgreSQL roles |
| Citation validation | Implemented and tested; checks that citations exist in the package and have an allowed type, not that they are relevant |
| Provider calls isolated from deterministic processing | Implemented and tested (ADR-023, `OutboxLaneIsolationIT`), 2026-11-17 |
| Residency routing (SEC-16) | Implemented in routing; **not tested**; no residency-specific provider (for example Vertex AI in a region) is configured |
| Prompt-template review (SEC-45 "templates are reviewed") | **Not done.** Templates are versioned and hashed; no human review has been recorded |
| Live providers (Gemini, Groq, Ollama) | Adapters tested against a local fake server only; **no live call has been made** |
| Independent security review | **Not done** |

## 1. Trust boundaries

```mermaid
flowchart LR
  subgraph Trusted["Inside CONTINUUM (trusted code, tenant-scoped)"]
    MEM[(Memory, findings,<br/>investigations)]
    PKG[Context packager<br/>allow-list, redaction,<br/>aliases]
    VAL[Validator<br/>schema + citations]
    ENR[(Enrichment records)]
  end
  subgraph Untrusted["Outside the trust boundary"]
    PRV((Model provider))
    TXT[/Free text inside memory:<br/>display values, evidence titles,<br/>human-entered text/]
  end
  MEM --> PKG
  TXT -. "treated as untrusted data" .-> PKG
  PKG -- "minimised, pseudonymised model view" --> PRV
  PRV -- "untrusted output" --> VAL
  VAL -- "validated, advisory only" --> ENR
  ENR -- "read-only, labelled" --> UI[Console]
```

Rules that follow from the boundary (SECURITY_AND_TRUST principle 7: "Assume the model provider is outside the trust boundary"):
1. Everything sent to a provider is minimised, pseudonymised and recorded.
2. Everything received is untrusted until validated, and even then it is advisory text, never a command.
3. Text that originated outside CONTINUUM (source systems, people) is data inside a package and is never treated as an instruction.

## 2. Assets

| Asset | Why it matters |
|---|---|
| Tenant memory, including personal data | Confidentiality; privacy law; tenant isolation |
| Investigation, verification and approval state | The evidentiary value of the product; SEC-54 |
| Rule-derived severity and assessments | FR-C-06; the deterministic core |
| Provider API keys | Cost and abuse exposure |
| Tenant AI budget | Availability of enrichment; cost |
| Enrichment records and traces | Explainability to auditors and regulators |
| Templates | Integrity of AI behaviour |

## 3. Threats and controls

| ID | Threat | Controls | Test or evidence |
|---|---|---|---|
| AI-T1 | **Prompt injection** through text in memory (display names, evidence titles, human-entered text) steering the model | Personal values pseudonymised, so injected names never reach the model; evidence and human text excluded by default; when included, labelled `UNTRUSTED`, length-capped and delimited; fixed instructions say data is never an instruction; output limited to a closed schema; no tools; output is advisory and acts on nothing (SEC-40, SEC-45) | Injection canaries (M6) in the evaluation set; `ContextPackagePrivacyIT` |
| AI-T2 | **Fabricated or foreign citations** that make a guess look evidenced | Model sees only aliases of its own package; every citation must be an alias of that package and of an allowed type; claims without a valid citation are discarded and counted (SEC-42) | `CitationValidatorTest` mutation suite; `EnrichmentInvariantIT` |
| AI-T3 | **Output injected into the console** (markup, links, scripts) | Output text is plain text only; URLs and markup are rejected by validation; the console never renders model text as HTML or Markdown | Validator tests; console spec |
| AI-T4 | **AI changing state** (severity, findings, investigations, approvals, verification, outcomes, facts) | No code path: ArchUnit A1 to A4. Policy: the `ai_system` role has an explicit DENY on every state-changing action, and AI runs as its own actor. Data: AI writes only to schema `enrichment` (SEC-54, ADR-014, ADR-022) | P5-AC-03 tests |
| AI-T5 | **AI used to trigger human actions** ("approve this", "close now") | Output schema has no field for an instruction or action; humans act only through existing commands with existing authorisation and separation of duty; scope and narrative suggestions are applied only by a person | Schema tests; console flows |
| AI-T6 | **Cross-tenant leakage** through retrieval, similar cases or shared state | Packages are built inside the tenant's transaction under forced row-level security; similar-case retrieval uses the same RLS-bound queries; aliases are resolved per package; no cross-tenant cache; no provider-side prompt caching is enabled (SEC-14) | Tenant B canary in `ContextPackagePrivacyIT`; `TenantIsolationApiIT` for the new endpoints |
| AI-T7 | **Raw payload leakage** | The application database role cannot read raw payloads (V020); A7 source scan; packages built from normalised facts only (SEC-24, SEC-40) | Raw-envelope canary (P5-AC-06) |
| AI-T8 | **Personal data sent to a provider** | Category map over the catalogue's `personal_data` flag (fail closed); pseudonymise or redact by tenant policy; pattern scrubbing of included free text; real personal values never sent in Phase 5 (D5-13) | PII canaries (P5-AC-06); M7 leakage = 0 |
| AI-T9 | **Provider retains or trains on data**, or processes it outside the tenant's region | Approved catalogue entries only; unpaid or free tiers allowed for synthetic data only; Vertex AI regional endpoints or the local provider for residency (SEC-16); verification items V1 to V6 before any real data | Catalogue review record; residency routing test |
| AI-T10 | **Key leakage** | Keys only through `SecretProvider` references; never in configuration files, logs, traces, audit or responses; one HTTP client adds them as headers | Log-capture test; ArchUnit A9 |
| AI-T11 | **Server-side request forgery** through a provider base URL | Base URLs are deployment configuration, not tenant input; HTTPS with certificate checks for hosted providers; exact host match; no redirects; Ollama only on an explicit loopback or private address | Egress tests (A6, `ModelHttpClient` tests) |
| AI-T12 | **Denial of wallet**: repeated manual requests, oversized packages, a model looping on output | Per-tenant monthly token and cost caps with reservation before every call; package and output size caps; `maxOutputTokens`; human requests need `enrichment.request` and are audited; no repair loop | `BudgetDegradationIT` |
| AI-T13 | **Provider outage or slowness** blocks the product | Calls are asynchronous, outside the finding transaction, with timeouts, fallback, circuit breakers and bounded retries | P5-AC-04 tests |
| AI-T14 | **Silent model change** at the provider alters behaviour | Pinned model ids (no "latest" aliases); `reportedModelVersion` stored per invocation; re-selection run on any change; catalogue status | Selection records; trace |
| AI-T15 | **Template tampering** | Templates in the repository, immutable once released (`templates.lock` hash test), reviewed by a second person, never tenant-authored (OQ-S4) | Template lock test |
| AI-T16 | **Over-exposure of traces and raw outputs** | Trace readable by analyst, tenant admin and auditor; raw output by auditor only; no personal values stored (D5-13); same retention class as evidence (SEC-43) | Authorisation tests per endpoint |
| AI-T17 | **Feedback abused to change behaviour** | Feedback is human-asserted data used by an engineering process only; nothing self-modifies (SEC-46) | Design; no code path from feedback to templates or routing |
| AI-T18 | **Holding database resources** during slow calls (availability) | Model calls run outside any transaction (two-phase handler, D5-01); timeouts below the outbox lease | Outbox extension tests |

## 4. SEC-54 enforcement in layers

| Layer | Control | Strength |
|---|---|---|
| Build | ArchUnit A1 to A4: `enrichment` cannot reach any write service; nothing depends on `enrichment` | Prevents the code path from existing ("by construction") |
| Policy | `ai_system` role: explicit DENY on every state-changing action, ALLOW only on five reads and `enrichment.system` | Refuses even if a code path appeared; audited as `DENIED` |
| Identity | A dedicated `SYSTEM` actor `system:continuum-ai`; the role cannot be given to anyone else | Every AI step is attributable and separable from `system:continuum` |
| Data | AI writes only to schema `enrichment` | Limits what AI could ever have changed |
| Residual | The AI actor uses the same database role as the rest of the application (one JVM), so the database itself cannot tell the AI actor apart. This is the same residual risk ADR-012 already states for tenancy | Stated, not hidden |

## 5. Prompt-injection defence in depth

Prompt injection cannot be fully prevented. The design limits what a successful injection can achieve and makes it visible.
1. **Reduce exposure:** pseudonymisation and the default exclusion of human-entered and evidence text keep most injection carriers from the model; names, titles and descriptions of organisation records still reach it, as untrusted text.
2. **Separate data from instructions:** fixed instructions; the package as one delimited JSON document; untrusted text marked.
3. **Constrain the output:** closed schema, closed topics, aliases only, no URLs or markup.
4. **No capability:** no tools, no actions, no writes outside `enrichment`.
5. **Human in the loop:** every use of AI content is a human act through existing authorised commands.
6. **Measure:** injection canaries and a reported success rate in each evaluation run. A successful injection produces, at most, wrong advisory text that is labelled AI and carries citations a person can check.

## 6. Personal data and provider data handling

| Rule | Detail |
|---|---|
| Minimise | Only allow-listed fields; no raw payloads; no human-entered or evidence text by default; names, titles and descriptions of records only as untrusted text |
| Pseudonymise | Personal-data predicates replaced by alias-bound tokens; the console re-identifies for authorised viewers through normal permissions |
| Never send real personal values (Phase 5) | No policy setting allows it (D5-13); this keeps stored AI records free of personal values and outside the erasure function's scope |
| Record what crossed the boundary | The exact model view, its hash, the provider, model and template are stored per invocation (SEC-43) |
| Purpose limitation | The AI policy cannot extend processing purposes (SEC-73) |
| Free tiers | Allowed only for synthetic data and demonstration tenants |

## 7. Verification items before a provider carries real tenant data

These are items to check against the providers' current terms and documentation. They are not settled facts.

| Item | Provider | Question |
|---|---|---|
| V1 | Gemini | Current data-use terms of the unpaid and paid tiers of the Developer API (training use, human review, retention) |
| V2 | Gemini | Vertex AI regions and data-residency commitments for the chosen models; service-account authentication without a vendor SDK |
| V3 | Groq | Which hosted models support JSON-schema structured output, and their deprecation schedule |
| V4 | Groq | Data retention, training-use terms and processing regions |
| V5 | Ollama | Minimum version supporting JSON-schema `format`; hardware needed for acceptable latency |
| V6 | All | Sub-processors, breach notification, and a data-processing agreement suitable for the tenant agreement |

## 8. Secrets and egress

- **Keys:** obtained only through `SecretProvider` (ADR-017), referenced by configuration, rotated by adding a version, and never written anywhere.
- **Egress:** confined to `ModelHttpClient`, with HTTPS, exact host, no redirects, size and time limits. A local provider is reachable only on an explicit loopback or private address.
- **Production refusal:** production refuses to start when AI is enabled without the keys of approved providers, or with the stub enabled.

## 9. Residual risks, stated plainly

| Residual risk | Why it remains | Mitigation |
|---|---|---|
| A cited statement can still be wrong | Validation checks citations, not truth | Advisory labelling; human action required; ratings and corrections; P5-AC-08 measures usefulness |
| Injection through text in the context package | Possible by default through names, titles and descriptions of organisation records, and also whenever a tenant enables evidence or human text | Untrusted labelling, scrubbing and caps, no tools, strict validation, measured. Mitigated, not eliminated |
| Provider-side retention outside CONTINUUM's control | Contractual, not technical | V1 to V6; free tiers only for synthetic data; local provider option |
| Same database role for AI and the application | One JVM | Build-time rules and policy; stated as for ADR-012 |
| Single-instance circuit state | As for the outbox | Documented; multi-instance is post-build |
| P5-AC-08 depends on people | Needs reviewers | D5-09; never simulated |

## 10. Security tests required in Phase 5

`AiActorPolicyIT`, `EnrichmentNeverChangesStateIT`, the ArchUnit rules A1 to A9, `ContextPackagePrivacyIT` (canaries, two tenants), `CitationValidatorTest` (mutation suite), `EnrichmentInvariantIT`, `TenantIsolationApiIT` and `OpenApiContractIT` for every new endpoint, a log-capture test for canaries and keys, `ModelHttpClient` egress tests, the template lock test, authorisation tests for trace and raw-output access, and `BudgetDegradationIT`.

## 11. Reconciliations with SECURITY_AND_TRUST.md (applied on 2026-11-16: SEC-44 amended, SEC-43 and SEC-45 clarified, the `ai_system` role added to the roles table, the T4/T5 review note replaced)

| Item | Current text | Proposal |
|---|---|---|
| SEC-44 | AI components "write only `Enrichment` and `inferred` facts" | Phase 5 writes **Enrichment records only**. Either tighten SEC-44 to that, or keep SEC-44 as an upper bound that Phase 5 does not use (D5-04) |
| T4, T5 review note | "not applicable until connectors and AI exist" (Phase 2 review) | Replace with the Phase 5 review of AI-T1 to AI-T18 at the phase exit (SEC-83) |
| SEC-43 retention | Context packages kept "per tenant retention policy" | Add: no personal values are stored in Phase 5 (D5-13); purge is post-build, as for the other insert-only stores |
