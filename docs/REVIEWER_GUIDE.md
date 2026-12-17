# Reviewer guide

For external technical reviewers. Written 2026-12-17. Read this first: where an older document disagrees about hosting
or CI, this page is current.

**Status:** CONTINUUM is an acceptance build with synthetic data. It is **not production-ready** and has had no
independent security review or penetration test.

## 1. What it does, and what it does not do

Governance, risk and compliance (GRC) teams often rely on statements such as "access was removed" or "the review
passed". CONTINUUM remembers what each source said and when, tests such statements against evidence with fixed rules,
and keeps a claimed action separate from a verified one.

It does not replace a GRC system, write to other systems, or let AI make a decision. It is not connected to any real HR,
identity or ticketing system.

## 2. Architecture

A modular monolith: one Java 21 / Spring Boot API with its background worker, one PostgreSQL database and a Next.js
console that only calls the REST API. `ArchitectureTest` enforces the module rules in the build.

| Module | Owns |
|---|---|
| `platform` | Tenancy, identity, authorisation, audit chain, outbox |
| `integration` | Incoming events, encrypted raw payloads, connector contract |
| `memory` | Entities, bitemporal facts, provenance, erasure |
| `intelligence` | Versioned rules, findings, dry-run and replay |
| `investigation` | Investigations, requested and claimed actions, approvals, verification, outcomes |
| `assurance` | Testing an assessment against HR and identity evidence |
| `enrichment` | Advisory AI statements with citations |
| `trust` | Record signatures and decision records |

More: [FINAL_SYSTEM_ARCHITECTURE.md](FINAL_SYSTEM_ARCHITECTURE.md), [DOMAIN_MODEL_EXPLAINED.md](DOMAIN_MODEL_EXPLAINED.md),
[ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md).

## 3. The main scenario: an employee leaves

1. HR reports a termination. The identity provider still shows the account enabled.
2. Rule `R-ACCESS-001` creates a finding that links both source facts.
3. An analyst opens an investigation and **requests** that the account be disabled.
4. The administrator **claims** it is done. CONTINUUM reads the provider back: still enabled. Verification fails and the
   action reopens.
5. The account is really disabled and claimed again. Verification succeeds, and only then can the investigation close as
   resolved.

Read it in [demo/SIGNATURE_DEMONSTRATION.md](demo/SIGNATURE_DEMONSTRATION.md), a transcript the test suite regenerates
and compares. The tests are `SignatureInvestigationE2EIT` and `SignatureUseCaseIT`. The sources are synthetic
connectors. **This scenario cannot be run on the hosted site**, which has no connected source.

## 4. Ideas to check

| Idea | What it means here | Tests |
|---|---|---|
| Bitemporal memory | Each fact has the time it was true and the time it was recorded. "As it was" uses today's knowledge of a past moment. "As we knew it" uses only what was recorded by then. Corrections supersede facts; they never overwrite them | `BitemporalQueryIT`, `MemoryHistoryApiIT`, `ImmutabilityIT` |
| Provenance | A fact keeps its source, basis and evidence | `FactWriteIT` |
| Rules, not AI | Rules decide findings, severity and verdicts. AI adds cited, advisory text; its system actor is denied every state change | `EnrichmentNeverChangesStateIT`, `AiActorPolicyIT` |
| AI failure handling | Output that breaks the schema or cites nothing valid is rejected. Failures are retried, then fall back or stop, without delaying findings | `EnrichmentFailureHandlingIT`, `CitationRejectionCompletenessIT` |
| Claimed is not verified | The person who claims an action cannot verify it | `VerificationIndependenceIT`, `InvestigationControlsIT` |
| Replay | Stored rule evaluations and decision records can be checked again. Replay does not call an AI model again | `ReplayIT`, `TrustIT` |
| Tenant isolation | Row-level security in PostgreSQL, plus a cross-tenant case for every API endpoint | `TenantIsolationIT`, `TenantIsolationApiIT` |
| Audit integrity | A hash chain detects changed, deleted or reordered records | `AuditIT` |

Run everything with `mvn -B clean verify` (JDK 21 and Docker), or see the GitHub Actions results for the commit you are
reviewing.

## 5. The hosted acceptance site

It runs on Render Free with a Neon Free database. The owner gives each reviewer an invitation; accounts are not shared.

**You can try:** sign-in with an authenticator, roles, memory import and history, testing an assessment against HR and
identity files, investigations with a person's attestation, decision records, audit and exports. Sample files are in
[acceptance-samples](acceptance-samples).

**You cannot try:** change intelligence, automatic findings, connector read-back or outdated-conclusion warnings. They
need a connected source, so those pages are empty.

| Limit | What you will see |
|---|---|
| Sleep | Services stop after 15 idle minutes. The first visit can take several minutes, and a request may fail while the API starts. Background work stops during sleep |
| Size | 512 MB of memory for the API, one instance, no uptime promise |
| Data | Synthetic only. No automatic backups or alerts |
| Database | PostgreSQL 18 on the hosted site; the test suite runs on 16.4 |
| AI | Only the built-in test model. No live AI provider has ever been called |
| Switched off | Microsoft Entra ID, e-mail, password reset and self-registration |
| Version | The site does not report its commit, so it cannot prove which version is running |

## 6. Known weaknesses

- The hosted API uses the `product` profile without `prod`, so some production safeguards are inactive.
- The API has a public address protected by a shared gateway key, not a private network.
- The audit chain has no outside anchor. A complete rewrite, or removal of the latest records, would not be detected;
  `AuditIT` records both limits.
- From reading the code, an attestation does not check that its evidence is newer than the claim. Not yet reproduced.
- One GRC manager can approve an action and also attest its result.
- The content security policy allows inline scripts.
- AI quality has not been measured with a live model, and no outside person has rated it.
- There has been no load test, usability session or manual accessibility audit.

The full list is in [PRODUCT_LIMITATIONS.md](PRODUCT_LIMITATIONS.md) and
[AP_4_RESIDUAL_RISK_ACCEPTANCE.md](AP_4_RESIDUAL_RISK_ACCEPTANCE.md).
