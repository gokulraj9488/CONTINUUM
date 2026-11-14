# Phase 5 implementation plan: AI enrichment and complete product demonstration

| Item | Value |
|---|---|
| Status | **SUPERSEDED (2026-11-15)** by [PHASE5_IMPLEMENTATION_SPEC.md](PHASE5_IMPLEMENTATION_SPEC.md). The product owner decided D-P5-1 (Java in-process; no Python, also not for the evaluation harness), D-P5-2 and D-P5-3 (hybrid: Gemini and Groq hosted, Ollama local candidate) and the scope (full roadmap scope). Remaining decisions are listed as D5-01 to D5-15 in the specification. Kept for history |
| Starting point | Tag `phase4-complete` (`764cd45`), branch `phase5-ai-intelligence` |
| Product-owner direction (2026-11-15) | "CONTINUUM AI Intelligence: grounded AI enrichment over persistent organisational memory and the investigation system." Potential scope: Python-based AI integration; RAG and context engineering; model provider abstraction and intelligent routing; grounded investigation explanations; investigation assistance; evaluation, guardrails and observability. Keep the Java backend and existing architecture |
| Binding specification | [PHASE_ROADMAP.md](PHASE_ROADMAP.md) Phase 5 (P5-AC-01 to 08); ADR-007 (provider abstraction, two providers and a stub), ADR-008 (fixed, auditable enrichment pipeline; no agent loops, no tool calling), ADR-010 (Java 21 / Spring Boot; AI in-process); SEC-41 (per-tenant AI policy), SEC-54 (AI actors cannot change state); FR-E-01 to 04 (reasoning trace, uncertainty, rating and correction, swappable provider); SYSTEM_ARCHITECTURE section 11 (explainability trace) |
| Out of scope (roadmap) | Autonomous multi-step AI, write-back, conversational interface |

## 1. What Phase 5 must deliver

Bounded, cited AI enrichment of findings and investigations, with reasoning traces and measured quality, and the complete synthetic demonstration (termination to verified outcome) including AI. The AI only adds labelled, cited statements; it never changes severity, state, approvals, verification or outcomes (P5-AC-03, SEC-54).

## 2. Decisions needed before implementation

| # | Decision | Why it is needed | Recommendation |
|---|---|---|---|
| D-P5-1 | **Where AI code runs: Java in-process (ADR-010, roadmap) or a Python service.** | The direction lists "Python-based AI integration" and also "keep the Java backend and existing architecture". ADR-010 and the roadmap put AI in-process in the Java monolith; a Python service would be a second runtime, a network boundary that tenant context, authorisation and audit must cross, and a new deployable, and would need an ADR amending ADR-010 | **Keep the product's AI path in Java** (provider adapters call the providers' HTTP APIs; no Python in the request or worker path). **Use Python for the offline evaluation harness** (P5-AC-02, P5-AC-08), which the roadmap already classes as engineering tooling, not product. This keeps the architecture and still shows Python, RAG and evaluation work. The alternative (a Python enrichment service) is possible but is an architecture change for you to approve explicitly |
| D-P5-2 | Which two commercial providers, and the stub | ADR-007 requires two adapters plus a deterministic stub; live runs need API keys and a budget | Anthropic Claude plus one other provider; the stub drives CI (P5-AC-01). Keys come from the environment only |
| D-P5-3 | Meaning of "intelligent routing" | ADR-007 allows provider selection per tenant and per capability | Policy routing only: per-tenant, per-capability provider choice with fallback to the second provider on outage and a kill switch. No learned router |
| D-P5-4 | Meaning of "RAG" | Retrieval must stay deterministic and auditable (ADR-008); embeddings and a vector index would be new infrastructure | **Structured retrieval from memory** (as-of facts, the finding's paths and unknowns, linked evidence metadata, similar past investigations by rule and entity type), packaged with IDs the model must cite. Vector search (for example pgvector) only if a measured gap appears, as a separate decision |
| D-P5-5 | Meaning of "investigation assistance" | The roadmap excludes a conversational interface and ADR-008 excludes tool loops | Fixed capabilities shown as labelled suggestions in the console: consequence analysis, scope suggestion, draft closing narrative, grounded explanation of why the finding exists. A person accepts, edits or rejects; nothing is applied automatically |
| D-P5-6 | Human raters for P5-AC-08 | "Internal reviewers rate ≥ 70% useful and correct" needs real people, the same dependency that blocked P3-AC-09 and P4-AC-09 | Name the reviewers now, or decide now how this criterion will be handled; never simulated |

## 3. Work packages (after the decisions)

| WP | Content | Criteria |
|---|---|---|
| 1 | New module `ai` (ArchUnit rules): `invoke(templateId, version, contextPackage, constraints)`, deterministic stub, two provider adapters, versioned prompt templates in the repository, per-tenant AI policy (SEC-41) with audited changes, kill switch | P5-AC-05 |
| 2 | Context packaging: structured retrieval from memory and the investigation record, data minimisation, PII redaction by tenant policy, no raw payloads | P5-AC-06 |
| 3 | Enrichment pipeline on the outbox (asynchronous; a finding is never blocked by a provider), the AI system actor with read-only permissions, no code path to any state-changing command | P5-AC-03, P5-AC-04 |
| 4 | Output validation: JSON schema, every statement cites an in-context ID or is labelled hypothesis, uncited non-hypothesis statements rejected, uncertainty statement (FR-E-02) | P5-AC-02 |
| 5 | Storage and API: insert-only enrichment records with reasoning trace (FR-E-01), ratings and corrections (FR-E-03), budgets with graceful degradation and a visible notice | P5-AC-07 |
| 6 | Console: enrichment panel with citations linked to facts and evidence, reasoning trace, rate and correct, budget notice, conclusion staleness | FR-E-01, FR-E-03 |
| 7 | Evaluation harness (Python if D-P5-1 is accepted as recommended): ≥ 200 synthetic findings, citation validity, hypothesis labelling, regression report; observability of latency, cost and refusals | P5-AC-02, P5-AC-04 |
| 8 | Complete demonstration including AI, deterministic with the stub; all twelve signature criteria in CI | P5-AC-01 |

Suggested first slice once authorised: WP1 with the stub and WP3 end to end for one capability (consequence analysis), proving P5-AC-03 and P5-AC-04 before any live provider is used.

## 4. Rules carried over

No business logic in the console; every AI write is a command with one audit record; nothing is simulated or reported as passed without an executed run; no scope expansion without the product owner's decision.
