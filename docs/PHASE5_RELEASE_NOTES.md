# Phase 5 release notes: AI Enrichment and Complete Product Demonstration

| Item | Value |
|---|---|
| Branch | `phase5-ai-intelligence` (starting point: tag `phase4-complete`, `764cd45`) |
| Status | **Implemented; acceptance awaits the product owner.** Not merged, not tagged, not pushed. Dispositions: [PHASE5_ACCEPTANCE_REPORT.md](PHASE5_ACCEPTANCE_REPORT.md) |
| Specification version | 0.6.0 |

## What Phase 5 adds

**AI enrichment that explains, never decides.** After the deterministic rule engine records a finding, the AI actor adds advisory, cited statements: a consequence analysis (what changed, who and what is affected, which controls, obligations and risks are involved, what is unknown), similar earlier cases found by deterministic structured scoring, scope suggestions a person can apply, and, on request, a draft closing narrative a person edits. Every statement is a CLAIM that cites records of its own context package or a HYPOTHESIS labelled as such; statements that cite anything else are discarded and counted. Severity, assessment, investigation state, approvals, verification, outcomes and facts are never touched by AI: there is no code path, the AI actor is explicitly denied every such action, and a test proves nothing changes under hostile model output.

**The pipeline.** Context package built from memory under tenant isolation (`KNEW_AT` the build time, allow-listed fields, personal values pseudonymised, no raw payloads, no internal identifiers, human-entered investigation text and evidence text excluded unless both the tenant and the operator allow it, names, titles and descriptions of organisation records sent only as scrubbed, capped text marked untrusted) → tenant policy, kill switches and budget reservation → the model call outside any database transaction → strict schema validation → citation validation against the exact package → insert-only `Enrichment` records with provenance (provider, model, template version, package hash, routing, validation report, tokens, cost, latency) → the console. Every step is an audited command of `system:continuum-ai`.

**Providers.** Gemini and Groq through plain HTTPS adapters (no vendor SDK), keys through the secret provider; optional local Ollama; a deterministic stub with fault modes for CI, the demonstration and fault injection. A platform catalogue pins model ids; nothing is routable until an evaluation run approves it. Deterministic routing per capability with fallback, circuit breakers, retries at 1, 3 and 6 minutes, and a lease per attempt so that an attempt whose outcome cannot be established is closed as `OUTCOME_UNKNOWN`, charged conservatively and never counted twice.

**Tenant control.** `POST /api/v1/ai/policy`: the tenant kill switch, allowed providers, models per capability, capability switches, monthly token and cost caps (near-limit keeps only the two priority capabilities; exhaustion stops AI with a visible notice; findings continue). Nine new REST operations (72 in all), every one with a contract test and a cross-tenant case.

**Console.** Finding detail with the AI panel, citation chips that resolve to the records (through the viewer's own permissions), the explainability trace, rating and correction, scope suggestions applied by the person, the draft narrative that fills the close dialog only when the person chooses, the budget notice, the potentially-outdated page and AI settings. Auditors read everything including raw model output and can change nothing.

**Demonstration.** `SignatureUseCaseIT` runs all twelve signature criteria in order with AI enrichment (AC-03 is new); `docs/demo/SIGNATURE_DEMONSTRATION.md` is regenerated with the AI section and is identical across two tenants.

**Engineering.** Migration V023 (AI actor and reserved role, 75 policy template rules with explicit denials, schema `enrichment`, policy versions, usage ledger; existing tenants rolled out inside the migration), a two-phase outbox handler with checkpoints and fencing, 13 new architecture rules (44), a source scan for raw-payload mentions, the evaluation harness (Maven profile `evaluation`), a GitHub Actions workflow (stub only, no secrets; written, not executed).

## What Phase 5 does not claim

- **P5-AC-02 is NOT RUN:** no live-provider evaluation has been executed (needs paid provider access and a spend ceiling). The adapters are tested against recorded responses only.
- **P5-AC-08 is HUMAN VERIFICATION PENDING:** the blind rating export exists; no reviewer has rated anything; nothing was simulated.
- No model is approved; residency routing has no Vertex AI adapter; the local provider was not run.
- The CI workflow has not run (the branch is not pushed).
- No independent security review and no second-person template review.
- SEC-44 was amended (AI writes Enrichment records only, no facts); the `inference_engine` role stays unused.

## Upgrade notes

- V023 adds the AI actor to every tenant and rolls the new policy rules out to existing tenants through the audited rollout (one new policy version per tenant).
- AI stays off until `continuum.ai.enabled=true` **and** a tenant administrator enables the tenant policy. Production refuses the stub and candidate-model routing.
- Existing endpoints, state machines, rules, tables and tests are unchanged in behaviour; `DatabaseSecurityVerifier` now also checks the `investigation` and `enrichment` schemas.
