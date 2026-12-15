# AI provider architecture

Status. **Implemented and contract-tested**: Gemini, Groq, Ollama (existing), **OpenAI and Anthropic (new)**,
organisation-held keys, connectivity test, usage view. **Not externally configured**: no live call to any hosted
provider has been made (no key supplied). The reviewer demonstration uses the **deterministic test model only**.

## Layers (unchanged boundary)

Business logic (enrichment capabilities) → `ModelGateway` (routing, budgets, circuit breakers, kill switches) →
`ModelProvider` adapters. ArchUnit rule A1/A8: only the gateway reaches the adapters; no business code knows a vendor
API. Outbound HTTP is confined to the model HTTP client (HTTPS, one configured host per provider, no redirects).

| Provider | Adapter | Structured output | Key header |
|---|---|---|---|
| Google Gemini | `GeminiModelProvider` | response schema | `x-goog-api-key` |
| Groq | `GroqModelProvider` | `response_format` json_schema (strict) | bearer |
| **OpenAI** | `OpenAiModelProvider` | Chat Completions `response_format` json_schema, `strict: true`; `store: false`; refusals are typed failures | bearer |
| **Anthropic Claude** | `AnthropicModelProvider` | one forced tool whose `input_schema` is the capability's output schema; `anthropic-version: 2023-06-01`; 529 overload is transient | `x-api-key` |
| Ollama | `OllamaModelProvider` | format | none (loopback or private address only) |
| Deterministic test model | `StubModelProvider` | fixed, labelled output | none |

Failures are typed (transient, permanent, malformed; billed or not) and drive retries (1, 3, 6 minutes), circuit
breakers and degradation notices. A 30 s timeout with a watchdog bounds every call.

## Configuration and model routing

- Platform: `continuum.ai.providers.<id>.base-url` (and an optional platform key `key-ref`). The **catalogue**
  (`continuum.ai.catalogue[]`) lists models with their status; **only APPROVED models are routable**, and approval
  follows an evaluation run (P5-AC-02). In the product profile the catalogue is set per environment by the operator.
  (The blueprint's database-backed catalogue managed in the console was not built; the catalogue remains operator
  configuration.)
- Organisation: the existing versioned **AI policy** (`/api/v1/ai/policy`, console "AI settings") enables AI and each
  capability, orders the models per capability (routing), allows providers, sets residency, and sets token and USD
  budgets with reservations.
- **Organisation-held keys** (V028, `/api/v1/ai/providers`, console "Settings › AI providers"): an administrator sets,
  rotates or revokes the organisation's own key for a hosted provider. The key is sealed with AES-256-GCM (`SecretBox`,
  key `aicredential`, associated data = tenant and provider, so a copied ciphertext opens nowhere else), stored as an
  append-only event, never returned, logged or shown (only a fingerprint and the last four characters). For a call, the
  gateway decrypts the organisation's key for that call only, on the calling thread; otherwise the platform key is
  used. Off unless `continuum.ai.tenant-credentials=true` (off in the reviewer demonstration).
- **Connectivity test**: at most 16 output tokens, an approved catalogue model, through the organisation's key or the
  platform key; audited; local models are not contacted.
- **Usage**: model calls by provider and model over 30 days; budgets and degradation in the AI policy view.

## AI safety (unchanged and still enforced)

AI output is advisory and cited. The AI actor cannot change facts, findings, severity or state, approve, close or
claim remediation (policy DENY rules for every action, ArchUnit, `AiActorPolicyIT`). Inputs are pseudonymised and
redacted (names from the tenant directory included), raw payloads are never sent, content is delimited as untrusted,
outputs are schema-validated and every statement must cite the organisation's own records or be marked a hypothesis;
uncited statements are rejected. Prompt templates are versioned and hashed; provider, model, template and request
hashes are recorded for every call and referenced by decision records. Deterministic output is always labelled
"Deterministic test model" and never presented as a hosted model.

## What is available where

Nothing is hosted. The capabilities are six (`AiCapability`): consequence analysis, similar cases and scope suggestion
(automatic, when a finding is recorded), and the draft closing narrative, draft action descriptions (FR-I-12) and the
assurance-run explanation (AP-3), each only on a person's request. None can change any state.

- Demonstration sandboxes (local presenter stack; a Render Free showcase is prepared, not deployed): all six with the
  deterministic test model. No provider settings are exposed.
- Product (local isolated environments only; no hosting exists or has been approved): the same capabilities with any
  APPROVED model of a configured provider, through the platform key or the organisation's own key. No live provider
  has ever been called.

## Not done

- No live provider call (needs keys and an approved spend: external). P5-AC-02 (live evaluation) has not run.
- The blueprint's three new capabilities (investigation summary, evidence interpretation, next steps) were **not
  implemented** as such; the four Phase 5 capabilities remain, and two narrower ones were added later (draft action
  descriptions, assurance-run explanation).
- Per-provider request-rate limits beyond the existing budgets and circuit breakers were not added.
