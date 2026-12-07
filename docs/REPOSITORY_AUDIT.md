# CONTINUUM — Repository Audit (Assurance Phase 1)

| Field | Value |
|---|---|
| Document | REPOSITORY_AUDIT.md |
| Date | 2026-12-02 |
| Repository state audited | branch `main` = `origin/main` = `9da365d` (verified with `git status -sb` and `git ls-remote`) |
| Method | Read-only inspection of source, migrations, configuration, CI files and documents; targeted `grep`/`sed` over `src/`, `console/`, `ops/`, `.github/`, `docs/`. **No code, schema, configuration or dependency was changed.** |
| Labels | **Verified** = read in the repository during this audit. **Recorded** = taken from an executed, dated record (identified). **Not verified** = stated as such |

This audit describes what exists. It does not assume that a document's claim is true; where a document and the code disagree, the code is reported.

## 1. Inventory

| Area | What exists (verified) | Where |
|---|---|---|
| Stack | Java 21, Spring Boot 4.1.2, PostgreSQL 16 (Flyway), Next.js 16 / React 19 / TypeScript; Docker Compose and Caddy for the reviewer demo | `pom.xml`, `console/package.json`, `ops/demo/`, ADR-010 |
| Modules (one deployable) | `platform` (tenancy, actor, authz, audit, outbox, secret, security, ai, identity, error, web), `memory`, `integration`, `intelligence`, `investigation`, `enrichment`, `trust`, `demo`; 44 ArchUnit rules enforce boundaries | `src/main/java/com/continuum/`, `src/test/java/com/continuum/ArchitectureTest.java` |
| Database | 28 forward-only Flyway migrations (V001–V028), 8 schemas (`platform`, `memory`, `integration`, `intelligence`, `investigation`, `enrichment`, `trust`, `identity`), forced row-level security on every tenant table, append-only triggers, least-privilege roles (`continuum_app`, `_worker`, `_payload`, `_provisioner`, `_identity`, `_eraser`, owner) | `src/main/resources/db/migration/`, `ops/db/00-roles.sql`, `DatabaseSecurityVerifier` |
| Memory | Bitemporal facts (`valid_period` and `recorded_at`), insert-only supersession, four bases (OBSERVED, DERIVED, ASSERTED, INFERRED) with precedence, per-fact evidence links, conclusion dependencies and stale flags, entity resolution with human decisions, lawful erasure | V006–V010, V013, `memory/` |
| Ingestion | Connector contract v1 (CloudEvents-style envelope, HMAC webhooks, source systems, raw payload encryption), event catalogue, normalisation to facts; **synthetic** HRIS and IdP connectors only | `integration/`, `docs/CONNECTOR_CONTRACT_V1.md`, `integration/connector/synthetic/` |
| Rules and findings | Declarative non-Turing-complete rule language (ADR-015), 5 built-in rules (`R-ACCESS-001`, `R-ACCESS-002`, `R-CONTROL-001`, `R-IDENTITY-001`, `R-VENDOR-001`), per-input freshness policy, versioned findings with evidence and supporting facts, dry-run and replay | `intelligence/`, `src/main/resources/intelligence/rules/`, V014–V019 |
| Investigation | Persistent investigations, actions, claims (basis ASSERTED, never a fact), approvals with separation of duties, read-back verification with independence rules, outcomes, export with content hashes | `investigation/`, V022 |
| AI enrichment | Four advisory capabilities, provider abstraction (Gemini, Groq, Ollama, OpenAI, Anthropic, deterministic stub), pseudonymisation, citation and schema validation, budgets, organisation-held keys; AI actor cannot mutate state | `enrichment/`, `platform/ai/`, V023, V024, V028 |
| Trust | ECDSA P-256 signatures over canonical JSON for evidence, claims, verification results, approvals, outcomes, AI output, feedback; key rotation and revocation; replayable decision records | `trust/`, V027 |
| Identity | CONTINUUM accounts (Argon2id), TOTP MFA, OIDC sign-in, organisations, invitations, six product roles, suspension and role revocation without deleting history | `platform/identity/`, V025, V026 |
| Console | 16 workspace areas, public landing page, self-service demo sandboxes, product sign-in (isolated environments only) | `console/src/app/` |
| CI/CD | `ci.yml` (backend, console, images, scan, browser tests of demo and product stacks), `deploy.yml` (reviewer-demo deployment through OIDC and SSM), host scripts | `.github/workflows/`, `ops/deploy/`, `ops/aws/` |

## 2. Verified functionality

"Executed" below means executed during the earlier product-evolution engagement (2026-11-18) on the code now at `9da365d`; **none of it was re-run in this phase** (Phase 1 changes documents only).

| Capability | Evidence | Status |
|---|---|---|
| Tenant isolation (RLS, role privileges, cross-tenant API cases for every mapped endpoint) | `TenantIsolationIT`, `TenantIsolationApiIT`, `DatabaseSecurityIT`, startup and readiness verifier | Recorded: passed |
| Bitemporal facts, supersession, point-in-time queries | Memory integration tests, `PredicateReadEquivalenceIT` | Recorded: passed (Phase 2 conditionally accepted; P2-AC-05 PARTIAL, see §4) |
| Deterministic rules, findings, replay | `SignatureScenarioIT`, `ReplayIT`, `BuiltInRulesIT` | Recorded: passed (Phase 3 accepted with waiver of P3-AC-09) |
| Investigation and independent verification | `SignatureInvestigationE2EIT`, `VerificationIndependenceIT`, `InvestigationControlsIT` | Recorded: passed (Phase 4 accepted with waiver of P4-AC-09) |
| AI enrichment safety (no mutation, citation validation, budgets) | `EnrichmentPipelineIT`, `AiActorPolicyIT`, provider contract tests with mock servers | Recorded: passed. **No live provider call has ever been made** |
| Signatures, tamper detection, key rotation, decision-record replay | `TrustIT`, `TrustCryptoTest` | Recorded: passed |
| Identity, MFA, OIDC (local test provider), roles, suspension | `IdentityIT`, `OidcIT`, `console/e2e/20-product.spec.ts` | Recorded: passed |
| Migration upgrade V024→V028 with data | `MigrationUpgradeIT` | Recorded: passed |
| Totals | 252 unit and architecture tests (0 failed); 340 integration tests (339 passed in the one full run; one timing-sensitive webhook rate-limit test, `WebhookIngestionIT.aSourceThatSendsTooManyRequestsIsRateLimited`, failed in that run and in one isolated re-run, and passed on the unchanged earlier baseline and in two later re-runs; its cause was not isolated, so treat it as an unresolved flaky test); console 22 unit tests; SpotBugs 0 | Recorded |
| **GitHub Actions on this code** | — | **Not verified**: the repository is private and no authenticated GitHub client exists on the development machine |

## 3. Findings against the new product direction

Classification: **I** implemented and verified · **P** partial · **D** documented only · **M** missing · **C** conflicts or is contradicted by code.

| # | Finding | Class | Evidence |
|---|---|---|---|
| F1 | **Evidence content is not preserved.** `memory.evidence.storage_status` is constrained to `'REFERENCE_ONLY'` and `hash_verified` is never true; only metadata, a *declared* hash and a source reference are stored. `SYSTEM_ARCHITECTURE.md` §4.5 describes an encrypted object store with verified hashes: that component does not exist | **C** (document vs code) | `V007__evidence_metadata.sql` lines 5 and 21; `docs/SYSTEM_ARCHITECTURE.md` §4.5 and the diagram node `OBJ` |
| F2 | **There is no concept of an imported AI-generated control assessment.** The word "assessment" in code is the finding state (`OPEN_ASSESSED`, `STALE_PENDING_REASSESSMENT`, `CONDITION_NOT_CURRENTLY_OBSERVED`); `ASSESSMENT` exists only as an entity type with an `assessed_by` relationship and no ingestion path | **M** | `V014__intelligence.sql` line 98; `V006__entities_and_predicates.sql` lines 84–117 |
| F3 | **No population model, no population validation, no reconciliation.** `grep` finds no "population" in `src/main`; "reconcil" appears once (a demo service name). `R-ACCESS-001/002` evaluate one entity and its neighbours; they do not compare two populations | **M** | `grep -ri population src/main`; `DemoScenario.java` line 527 |
| F4 | **No deterministic control-test registry.** No `ControlTest` concept; the rule language is entity-centric (facts and related entities). Whether it can express set-level tests is **not verified** (see ADR-025 proposal) | **M** / requires investigation | `intelligence/domain/Rule*.java`, `docs/RULE_AUTHORING_GUIDE.md` |
| F5 | **Evidence freshness exists per rule input only** (`PT24H`, `P7D` policies produce "possibly out of date" statements). There is no freshness model for imported evidence or for the assessment as a whole | **P** | `docs/PHASE3_BUILT_IN_RULES.md` |
| F6 | **Evidence versions are not modelled.** Evidence rows are insert-only with only erasure columns updatable; a re-exported population is a new evidence row with no link to the earlier version | **P** | `V007` grants (`UPDATE (title, …, erased_at, …)` to the eraser only) |
| F7 | Persistent memory, bitemporal facts, provenance basis, stale-conclusion flags | **I** | §2 |
| F8 | Change detection and reassessment triggers: facts changing re-evaluate rules and flag dependent conclusions; **no link from a change to a previously evaluated assessment exists, because assessments are not stored** | **P** | `memory.conclusion_dependency`, `StalenessHandler` |
| F9 | Investigation lifecycle with requested / claimed / independently verified distinction | **I** | `Lifecycle.java`, `VerificationService` |
| F10 | Human review exists for approvals, outcomes and AI feedback; **there is no accept / reject / qualify disposition on a finding or assessment**; `OutcomeKind` is `RESOLVED_VERIFIED, RISK_ACCEPTED, FALSE_POSITIVE, DUPLICATE, SUPERSEDED, NOT_APPLICABLE` | **P** | `Lifecycle.java`, V022, V027 |
| F11 | Replayable decision records for AI reviews, approvals and outcomes (signed; replay re-runs deterministic rules, never the model) | **I** (types limited to three) | V027, `trust/` |
| F12 | AI is advisory, cited and unable to mutate state; AI-generated *input* from other systems is not yet a concept and would be untrusted by default | **I** / extends | `enrichment/`, `PHASE5_AI_SECURITY_MODEL.md` |
| F13 | HR / identity reconciliation primitives exist: entity resolution between source records and entities, with match review by people | **P** | `memory/resolution/`, `memory.entity_match*`, `R-IDENTITY-001` |
| F14 | **The Prompt-2 additions (identity V025–V026, trust V027, AI credentials V028) are absent from `SYSTEM_ARCHITECTURE.md`, `DOMAIN_MODEL.md`, `ARCHITECTURE_DECISIONS.md`, `SECURITY_AND_TRUST.md` and `PHASE_ROADMAP.md`** (grep for `continuum_identity`, `trust.signature`, `V025` returns nothing in them). They are documented only in their own documents | implemented, not documented in the core set | `grep` over those files |
| F15 | **Legacy phase numbering collides with the new programme.** `PHASE_ROADMAP.md` defines Phases 1–5 (all implemented, Phase 5 not accepted); the new brief defines Phases 1–4 differently | **C** (naming) | `docs/PHASE_ROADMAP.md`; see `IMPLEMENTATION_ROADMAP.md` §1 |

## 4. Risks and technical debt

| # | Risk | Severity | Source |
|---|---|---|---|
| R1 | Assurance requires retained source evidence; the evidence store is reference-only by constraint (F1). Without a decision on evidence storage, "preserve original evidence" cannot be met | **High** (blocks the first workflow) | F1 |
| R2 | Phase 5 is **not accepted**: P5-AC-01 (CI) never read, P5-AC-02 (live AI evaluation) and P5-AC-08 (human rating) never run; no live model has been called | High for any AI-dependent claim | `docs/PHASE5_ACCEPTANCE_REPORT.md` |
| R3 | Phase 2 acceptance is conditional: P2-AC-05 (100,000 events/day rate) was never generated; usability criteria P3-AC-09 and P4-AC-09 were waived, so no user has been observed using the product | Medium | acceptance reports |
| R4 | Automated deployment has never run: AWS role, SSM document and GitHub variables are not configured; CI results are unread | Medium (operational) | `docs/CICD_ARCHITECTURE.md` |
| R5 | The audit hash chain is not externally anchored (truncation or complete rewrite by a database superuser is not detectable); signatures protect individual records, not the absence of records | Medium; relevant to "preserve enough information to reconstruct" | ADR-006, `CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md` |
| R6 | Only synthetic connectors exist; the connector contract has never met a real HRIS or IdP export. Field mapping, volume and data-quality behaviour of real populations are untested | High for Phase 2 realism | `integration/connector/synthetic/` |
| R7 | The reviewer demo keeps sandboxes in one process's memory (capacity 200 per process, ends on restart) and the authenticated product is not hosted | Low for foundation work | `docs/DEPLOYMENT_BASELINE_AUDIT.md` |
| R8 | Documentation drift: core documents describe intended designs (object store, anchoring, GraphQL deferred) next to implemented ones without always saying which is which | Medium | F1, F14 |
| R9 | Test totals above are from one machine and one engagement; they are not a CI record | Low | §2 |

## 5. Reuse, refactor, retire

| Disposition | Items |
|---|---|
| **Reuse as is** | Tenancy and RLS; actor, policy-as-data authorisation and separation of duties; audit chain; transactional outbox and worker lanes; bitemporal fact store and supersession; entity resolution; connector contract, webhooks and raw payload encryption; rule engine for entity-centric checks; findings, replay; investigation and verification; trust signatures and decision records; identity and roles; AI provider layer and its safety controls |
| **Extend** | Evidence (retain content, verify hashes, version links) — F1, F6; decision-record types (add assurance review) — F10, F11; event catalogue and connector contract (population exports); staleness handling (link changes to stored assessments) — F8; console (assurance screens) |
| **Refactor** | Documentation: reconcile F1, F14, F15 and mark intended-versus-implemented in core documents. No code refactor is required by the new direction as far as inspected |
| **Retire / reposition** | The "signature use case" framing (leaver detection as the north star) is superseded as the *first customer-facing workflow* by privileged access assurance; the leaver scenario, rules and synthetic data are **kept** as test material and as a source of deterministic checks. Nothing is deleted |

## 6. What was not examined

`console` component internals beyond routes and the e2e suite; every benchmark under `docs/benchmarks/`; `ops/usability` and `ops/console` scripts; the contents of `docs/evaluation/`. They are not needed for the Phase 1 decisions and were not read.
