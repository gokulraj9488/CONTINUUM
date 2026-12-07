# CONTINUUM — AP-3 Discovery and Design (for approval)

| Field | Value |
|---|---|
| Document | AP_3_DISCOVERY_AND_DESIGN.md |
| Date | 2026-12-07 |
| Status | **DESIGN ONLY. No AP-3 implementation has been made.** Awaiting product-owner approval of §12 |
| Baseline | Local commit `4837306`, tag `ap2-checkpoint` on `phase-1-foundation` (AP-2 work, 76 files). Not pushed |
| Inputs read | IMPLEMENTATION_ROADMAP, MASTER_PRODUCT_SPEC (header and index), PRODUCT_REQUIREMENTS (connector and journey parts), DOMAIN_MODEL (§1–§3, investigation parts), ARCHITECTURE_DECISIONS (ADR-025..029), CONNECTOR_CONTRACT_V1 (header), AP_2 reports; code: `assurance`, `investigation`, `enrichment`, `integration` modules and migrations V022, V029, V030 |

**Reading limits, stated plainly.** I read the documents above selectively, not every line of PHASE_ROADMAP, SECURITY_AND_TRUST, SYSTEM_ARCHITECTURE and PRODUCT_VISION; where this design relies on them it is through the roadmap and ADR text only. Items marked *to verify* must be checked in code at the start of the relevant milestone.

## 1. Current architecture assessment

CONTINUUM is a Spring Boot modular monolith on one PostgreSQL (forced RLS, `TenantTransactions`, outbox events, append-only/audit tables, bitemporal memory facts, SECURITY DEFINER functions for privileged paths). Relevant modules:

| Module | State | AP-3 relevance |
|---|---|---|
| `memory` | Bitemporal facts, provenance, point-in-time reads | Source of "organisational change" facts |
| `integration` | Connector contract v1 (frozen): `poll`, `readBack`, `probe`, read-only by decision D-5; canonical envelope; raw-payload isolation; synthetic connectors only | Live connector boundary |
| `intelligence` | Rule-derived findings (R-ACCESS-001…), versions, flagged conclusions | Existing finding model |
| `investigation` (legacy, accepted) | Full lifecycle: investigation, versions, findings link, actions, claims, approvals, verification requirements/results, outcomes, events, export | Reused as is for AP-3 investigations |
| `enrichment` | AI gateway (deterministic stub only, no live model ever called), citation validation, `StalenessService` (finding-version / cited-fact / investigation change) | Bounded AI assistance |
| `assurance` (AP-2) | Evidence store + hashes, HR/identity snapshots, immutable assessments, registry tests PA-01..06, verdict, signed human review, replay, subject vault + erasure | Foundation to extend |
| `trust` | Signing and verification | Reused for decisions |

**Gaps relevant to AP-3 (verified by reading the code and schema):**

1. The assurance pipeline is hard-wired to one family: `AssessmentParser` rejects any `controlFamily` other than `PRIVILEGED_ACCESS_REVIEW`; `TestRegistry.standard()` returns only `PrivilegedAccessTests`; `assurance.snapshot.kind` is CHECK-limited to `('HR','IDENTITY')`; `assurance.assurance_run` has no family column; `assessed_account` is privileged-access specific. The registry generalises the *test* mechanism, not parsing, claims or inputs.
2. Assurance findings are not connected to investigations. `investigation.investigation_finding.finding_id` links the legacy (intelligence) finding; `assurance.finding` is a separate table.
3. No staleness or reassessment for assurance results (roadmap packages 2.8 and 3.1 are open). Enrichment staleness exists, but only for enrichments.
4. No single reconstruction export of a whole assessment (3.3).
5. Only synthetic connectors exist, and contract v1 is event/read-back oriented: it has no notion of delivering a **population snapshot**, which is what assurance consumes.
6. AI has never run against a live model (Phase 5 acceptance open, Q7 undecided). AP-3 AI must therefore ship on the stub path.

## 2. AP-2 foundation reuse map

| AP-3 need | Reused | New |
|---|---|---|
| Second control family | Evidence ingest + hashing, `PopulationService` (parsing, validation, issues), `AssuranceEngine` run/pinning/result hash, verdict table, `ReviewService` (signed, separation of duties), replay, subject vault/erasure, retention/legal hold, console run/finding/review screens, `TestRegistry` | Family descriptor, new parser/claims/tests, one new snapshot kind, migration |
| Investigations | Entire `investigation` module (lifecycle, verification, outcome, events, export) | Link from assurance finding to investigation; assurance section in export |
| Staleness | Outbox events, `StalenessService` pattern, existing "flagged conclusion → new finding version" mechanism | Run dependency record, staleness evaluation, reassessment with diff |
| Live connector | Connector contract, raw payload isolation, `PopulationService`, evidence hashing, secrets (`SecretProvider`), RLS | A snapshot capability (additive), one connector, scheduler |
| AI assistance | `enrichment` gateway, citation validation, AI-actor DENY rules, stub provider | An "explain assurance run" enrichment kind |

## 3. Second control family — recommendation: **User Access Recertification** (`USER_ACCESS_RECERTIFICATION`)

**What the control is.** Periodically, an accountable reviewer certifies or revokes each user's access to a system; revocations must then actually happen. An AI or a GRC tool commonly asserts "the Q4 user access review is complete, all access recertified, all revocations done."

**Why this one (decision criteria: coverage added, reuse, no duplication, customer value):**

- *Not a duplicate.* PAR (AP-2) tests a *privileged population against HR*. Recertification tests a *reviewer process*: completeness of decisions, independence of reviewers, execution of revocations, timeliness. Different claims, different evidence (reviewer decisions), different failure modes.
- *Highest reuse, lowest new risk.* It reuses the HR and identity snapshots already ingested, the leaver-versus-access logic already proven, and the same verdict/review/replay path. Only one new input kind is needed (reviewer decisions).
- *Strong customer value.* User access reviews are among the most commonly failed and most commonly AI-"completed" evidence items in audits (SOX ITGC, ISO 27001 A.5.18/A.8.2, SOC 2 CC6). I am stating this from general GRC practice, not from a design-partner interview; no partner has validated it (Q-roadmap risk "no observed users" still stands).
- *Proves the registry generalises* (roadmap 3.5) without a new data domain.
- *Exercises the AP-3 themes:* an organisational change (a termination after the review) makes a previously SUPPORTED conclusion stale; a revoked-but-still-enabled account is a finding that opens an investigation with independent verification.

Alternatives considered and rejected for now: *Joiner-mover-leaver timeliness* (needs disable timestamps the identity snapshot lacks; partly duplicates PA-03); *MFA coverage* (new data domain, no reconciliation story); *Change management* (needs a ticketing source, larger scope); *Backup/restore evidence* (little cross-source reconciliation, weak fit to the memory model).

### 3.1 Evidence requirements

| Input | Form | Notes |
|---|---|---|
| Assessment | JSON, `controlFamily: USER_ACCESS_RECERTIFICATION`, campaign `{ref, system, startDate, dueDate}`, claims, evidence refs | Same immutability, size limits, ASSERTED status |
| Review decisions | New snapshot kind `REVIEW_DECISION`: CSV `campaign_ref,provider,account_id,reviewer_ref,decision,decided_at,source_record_id`, decision ∈ `CERTIFY, REVOKE, MODIFY` | Identifiers tokenised through the subject vault (V030 mechanism) |
| HR snapshot | existing | reviewer and holder employment status |
| Identity snapshot | existing | current account status, to check revocations |
| Evidence | existing (sign-off report etc.) | hash verified before use |

### 3.2 Claim types and deterministic tests (version 1)

| Claim | Meaning |
|---|---|
| `ALL_ACCOUNTS_REVIEWED` | every in-scope account has a decision |
| `NO_LEAVER_CERTIFIED` | no terminated person's access was certified |
| `REVOCATIONS_EXECUTED` | every REVOKE decision resulted in a disabled/removed account |
| `REVIEWERS_INDEPENDENT` | no reviewer certified their own access; reviewers were active employees |
| `COMPLETED_ON_TIME` | all decisions by the campaign due date |

| Test | Checks | Result classes |
|---|---|---|
| AR-01 Evidence integrity | referenced evidence verifies | INCONCLUSIVE if it does not |
| AR-02 Input validity and freshness | decisions, HR, identity snapshots valid, in-scope population and `asOf` ≥ campaign end | INCONCLUSIVE when stale or invalid |
| AR-03 Completeness | every in-scope enabled account has exactly one current decision; counts reconcile with the asserted count | missing decisions → CONFIRMED DISCREPANCY |
| AR-04 Revocation execution | each REVOKE: account now disabled/absent in the identity snapshot | still enabled → CONFIRMED CONTROL FAILURE |
| AR-05 Reviewer independence | reviewer ≠ account holder; reviewer present and ACTIVE in HR at decision time | self-review or leaver reviewer → CONFIRMED CONTROL FAILURE |
| AR-06 Leaver certified | CERTIFY on an account whose holder was TERMINATED before `decided_at` | CONFIRMED DISCREPANCY |
| AR-07 Timeliness | `decided_at` ≤ `dueDate` | late → QUALIFIED observation (not a failure) |

Verdict logic is **the existing table unchanged**: confirmed discrepancy/control failure → UNSUPPORTED; inconclusive test or indeterminate claim → INCONCLUSIVE; any other finding → QUALIFIED; else SUPPORTED. All tests are pure functions of pinned inputs (no clock, network, AI); replay and result hash work as in AP-2.

### 3.3 Acceptance criteria (AP3-FAM)

- FAM-1 A planted-defect fixture per test produces exactly the expected class and no other finding.
- FAM-2 A clean fixture is SUPPORTED; stale or tampered inputs are INCONCLUSIVE, never SUPPORTED.
- FAM-3 Replay is EQUIVALENT with pinned test versions; changing a test version leaves old runs reproducible.
- FAM-4 Identifiers appear only as subject tokens in derived tables; erasure scan (as `ErasureIT`) passes for the new tables.
- FAM-5 Cross-tenant and authorisation tests for every new endpoint; AI actor DENY.
- FAM-6 The AP-2 family's tests and results are unchanged (regression, same result hashes).

## 4. Investigation capability — domain model changes

The legacy `investigation` module already provides lifecycle, owner, hypothesis, scope, actions, approvals, independent verification, outcomes, and a timeline. **It is reused, not rebuilt.** AP-3 adds the connection to assurance and conclusion staleness.

| Change | Design |
|---|---|
| Assurance finding → investigation | New `assurance.finding_investigation_link (tenant_id, run_id, finding_no, investigation_id, linked_by, linked_at)` (append-only, RLS). An investigation is created through the existing `InvestigationService` as a *manually raised concern* whose scope is the subject tokens and whose hypothesis cites the assurance finding. Dependency direction: `assurance` → `investigation` application service (never the reverse); an ArchUnit rule enforces it |
| Traceability chain | Organisational change (memory fact, e.g. termination) → population snapshot → evidence (hash) → assurance finding → investigation → verification result → outcome → signed human review. A read model assembles it with ids and hashes at every hop |
| Closure | Existing rule: independent verification required for "resolved_verified". For an assurance-originated investigation the verification requirement is "re-run of the assurance test on a fresh snapshot is clean" (method `assurance_rerun`, source not the claimant) |
| History and provenance | Existing `investigation_event` timeline plus the assurance link events; an export section lists assurance runs, versions, test versions, input hashes, reviews and signature status (roadmap 3.2, 3.3) |

## 5. Conclusion staleness (roadmap 2.8, 3.1)

**Problem.** A SUPPORTED run, or a closed investigation, stays displayed as true after the world changed.

**Design.**

- *Dependency record:* `assurance.run_dependency (run_id, kind, ref, hash)` listing the snapshot ids and hashes, evidence ids and hashes, and test versions a run used (derived from existing pinned data; created at run time for new runs, backfilled by a migration for existing ones).
- *Staleness reasons* (deterministic, computed when read, like `StalenessService`; no AI): `NEWER_SNAPSHOT` (a snapshot of the same kind/source with later `asOf` exists), `EVIDENCE_CHANGED` (integrity failure, purge, hold), `NEWER_TEST_VERSION` (registry has a later version of a test the run used), `ORG_CHANGE` (an HR memory fact for a subject in the run changed after the run's `asOf`, found through the outbox event handler that marks the run `reassessment_needed`).
- *Reassessment:* a human (or a configurable deterministic trigger) starts a new run on the new inputs; the system stores a **diff** (verdict change, findings added/removed, reasons). The old run and its signed review are never modified; the review shows "superseded by run X".
- *Investigation:* when a linked run becomes stale or its verdict changes, the investigation's conclusion is **flagged** through the existing flagged-conclusion mechanism, preserving the prior closure; reopening stays a human decision.

**Acceptance (AP3-STALE):** each reason has a test; a new snapshot makes the old run stale and reassessment reports the verdict diff; staleness never alters stored results or signatures; a flagged investigation keeps its history; cross-tenant isolation of the handler.

## 6. Live connector — recommendation and boundary

**Recommendation: Microsoft Entra ID (read-only, Microsoft Graph), identity source only, in the first connector.** HR stays on file/CSV import in AP-3.

| Criterion | Entra ID | Okta | Workday/HRIS | File drop (S3/SFTP) |
|---|---|---|---|---|
| Product need (privileged + enabled state) | direct (users, `accountEnabled`, directory role assignments) | direct | indirect | indirect |
| Customer value | very common IdP | common | high but sensitive | universal but manual |
| Privacy risk | personal data, but minimal fields | same | **highest** (employment, termination) | depends on export |
| Data availability | well documented API, read-only app permissions | good | tenant-specific, slow to set up | trivial |
| Integration complexity | moderate (OAuth client credentials, paging, throttling) | moderate | high | low |

HR data is the most sensitive and its real use is **not approved** (AP-2 security review §2.5); keeping it on import avoids processing real HR data live. A generic file-drop connector is the safest fallback if no Entra tenant is available for testing; this is decision D2.

**Boundary and ingestion contract (to be written as an ADR before code):**

- Read-only by construction: the connector class has no write method; credentials hold only read permissions (`User.Read.All`, `RoleManagement.Read.Directory`); no external action, no agent access.
- It produces a **snapshot** by calling the existing `PopulationService.importSnapshot` path as a system actor, so the result gets the same evidence storage, hashing, validation, tokenisation, retention and audit. Source provenance recorded: `sourceSystem=entra-id`, connector version, tenant/directory id, `asOf` = completion time of the fetch, request ids, content hash.
- Contract change is **additive**: a new `SnapshotSource` capability next to the frozen v1 interface (v1 is not edited); this is decision D3.
- Tenant boundary: one connector configuration per CONTINUUM tenant; credentials from the existing `SecretProvider`, never logged; fail closed when the key or secret is missing.
- Failure handling: partial or throttled fetch produces **no snapshot** (never a silent partial population); health status and lag feed freshness; a failed fetch is visible and audited.
- Testing without extra infrastructure: a local HTTP stub inside the test JVM replays recorded Graph responses (paging, throttling, errors). A live tenant is needed only for a final manual check (not claimable otherwise).

## 7. AI assistance (bounded, optional, off by default)

- **In scope:** plain-language *explanation* and *summary* of a finished run and of an investigation timeline, through the existing `enrichment` gateway: every statement cites finding/evidence ids or is labelled hypothesis (existing validation); output is advisory and stored separately; AI-actor DENY on every assurance write action stays; enrichments are marked stale by the same staleness rules.
- **Provider:** stub only, because no live model has been evaluated (Phase 5 acceptance, Q7). Live-provider use remains a separate recorded decision.
- **Not in scope without a further decision (roadmap 3.4):** narrative-claim extraction. If approved later, extracted claims would be proposals requiring human confirmation and an evaluation harness (3.6).
- **Never:** AI choosing tests, inputs, results, verdicts, or dispositions. An architecture test asserts the assurance engine package has no dependency on `enrichment`.

## 8. API and database changes (proposed; all forward-only, no applied migration edited)

| Migration | Content |
|---|---|
| V031 | Alter `assurance.snapshot.kind` CHECK to include `REVIEW_DECISION`; add `family` to `assurance.assurance_run` and `assessment_version` (backfill `PRIVILEGED_ACCESS_REVIEW`); `assurance.review_decision_record`; `assurance.run_dependency`; forced RLS and grants for each, extension of the subject-vault tokenisation to decision rows |
| V032 | `assurance.finding_investigation_link`; `assurance.run_reassessment` (run, superseded-by, diff JSON, reason); staleness flag columns or table |
| V033 | Connector configuration and fetch log (`integration`/`assurance` schema as the design ADR decides), forced RLS; no secret stored in the database |
| Policy | New actions (for example `assurance.investigate`, `assurance.reassess`, `integration.snapshot.configure`), template rules, explicit `ai_system` DENY; total rule count updated in `ProvisioningIT` |

Endpoints (each covered by the 100%-coverage cross-tenant test and the OpenAPI snapshot): `POST /assurance/runs/{id}/findings/{no}/investigations`, `GET /assurance/runs/{id}/staleness`, `POST /assurance/runs/{id}/reassess`, `GET /assurance/runs/{id}/reassessments`, `GET /assurance/assessments/{id}/export` (reconstruction), connector configure/status/fetch-now, and an explanation enrichment endpoint under the existing enrichment API.

## 9. Security and privacy risks

| Risk | Control |
|---|---|
| New tables leak identifiers | Same tokenisation and raw-scan erasure test applied to every new table (FAM-4) |
| Connector credential exposure or over-broad permission | Read-only scopes, `SecretProvider`, never logged, documented minimal permission list, fail closed |
| Partial or poisoned snapshot treated as the population | All-or-nothing import; validation and ingestion issues as in AP-2; hash and provenance recorded |
| SSRF or open-redirect through connector configuration | Fixed Graph endpoints, no user-supplied URLs, egress allow-list in configuration |
| Reassessment overwrites history | New run only; old run, review and signature immutable; diff stored separately |
| Staleness handler cross-tenant leak | Runs in tenant transactions via the outbox with tenant context; cross-tenant test |
| AI invents evidence or influences verdict | Citation validation, stub only, architecture test on dependencies, DENY rules, labelled advisory |
| Investigation closure by the claimant | Existing independence rule; `assurance_rerun` verification must come from a fresh snapshot |
| Real personal data enters | Stays blocked until the data controller accepts the §2.5 limits; synthetic only |
| Throttling or fetch load | Bounded page size, backoff, single scheduled fetch per tenant, no extra containers |

## 10. Implementation milestones (each ends with focused tests, then docs; heavy suites run sequentially)

| # | Milestone | Exit evidence |
|---|---|---|
| M0 | ADRs 031–034 (family descriptor, snapshot capability, assurance↔investigation link, reassessment) accepted; this design approved | Product-owner approval |
| M1 | Family abstraction: descriptor interface, parser/claims/inputs behind it, V031 family column; **AP-2 behaviour unchanged** | AP-2 `AssuranceIT`, `ErasureIT`, replay hashes identical; ArchUnit |
| M2 | Recertification family: parser, decisions import, AR-01..07, planted-defect fixtures, console support (family selector, decision upload) | FAM-1..6 |
| M3 | Investigation linkage + assurance rerun verification + export section | Link, closure, cross-tenant, ArchUnit direction rule |
| M4 | Staleness, reassessment, diff, flagged conclusions | AP3-STALE tests |
| M5 | Entra connector behind the snapshot capability, stub-server tests, health, audit | Connector tests incl. failure and tenant tests |
| M6 | Bounded AI explanation (stub), staleness of explanations | AI control tests |
| M7 | Synthetic end-to-end demo scenario, console screens, Playwright spec, documentation update, AP-3 reports | Scenario test, full sequential regression |

Order rationale: M1 before M2 protects AP-2; M3–M4 before the connector so freshness and traceability exist before data arrives automatically; AI last.

## 11. Test strategy

Unit tests per control test and parser (planted defects); Testcontainers integration for each migration (fresh and V030→latest upgrade); RLS and tenant-isolation test for every endpoint and table; authorisation and AI-DENY enumeration; erasure scan across new tables; replay and result-hash regression for AP-2; ArchUnit rules (assurance engine has no `enrichment` dependency; `investigation` does not depend on `assurance`; connector has no write path); Playwright for the new family and the investigation link; connector tests against an in-JVM HTTP stub. Run focused tests per milestone; one full sequential `mvn verify` per milestone close. Not claimed until executed.

## 12. Decisions requested from the product owner

| # | Decision | Recommendation |
|---|---|---|
| D1 | Second control family | User Access Recertification (§3) |
| D2 | First live connector | Entra ID identity connector (§6); fallback generic file-drop if no test tenant exists |
| D3 | Add a snapshot capability additively beside frozen contract v1 | Yes (new interface, v1 untouched) |
| D4 | AI scope | Explanation and summary on the stub only; extraction (3.4) deferred; live provider a separate decision |
| D5 | Reassessment trigger | Human-started with a visible "reassessment needed" flag in AP-3; automatic re-run left for later |
| D6 | Reuse legacy `investigation` module unchanged, adding only the link | Yes |
| D7 | Real HR data | Remains out of bounds in AP-3 |

## 13. Known limits that stay after AP-3 (not hidden)

CI unverified (no remote run), no independent security review, no load testing, restart persistence not tested in the product profile, no design-partner validation, Entra connector verified only against a stub unless a test tenant is provided.
