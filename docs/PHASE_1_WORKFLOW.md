# CONTINUUM — First Product Workflow: Independent Assurance of Privileged Access Reviews

| Field | Value |
|---|---|
| Document | PHASE_1_WORKFLOW.md (programme phase **AP-1**, see ADR-029) |
| Date | 2026-12-02 |
| Status | **Specification only. Nothing in this document is implemented.** Terms are defined in [DOMAIN_MODEL.md](DOMAIN_MODEL.md) §11; design choices cite the proposed ADR-025 to ADR-028 |
| Implementation target | Assurance Phase 2 (AP-2); see [IMPLEMENTATION_ROADMAP.md](IMPLEMENTATION_ROADMAP.md) |

## 1. Scope

**In scope.** One control (privileged access review), one assessment per run, structured input, two independent sources (HR and identity), deterministic tests, a derived verdict, a human review, a reconstructable record.

**Out of scope for AP-2.** Narrative-only assessments (needs AI extraction, AP-3); several controls per assessment; real HRIS or IdP connectors; write-back to the source GRC platform; AI-generated explanations; framework mapping; any claim of regulatory compliance.

**Statement the product makes.** For each claim: "supported", "contradicted", "unsupported", "indeterminate" or "not testable" **by the evidence and tests recorded here**. It never says "compliant".

## 2. Inputs

### 2.1 Submitted assessment (event `assessment.submitted`, connector contract v1, additive event type)

| Field | Required | Rules |
|---|---|---|
| `assessmentRef` | yes | Source's stable identifier; with `sourceSystem`, identifies the assessment across versions |
| `controlRef` | yes | Resolves to an existing `CONTROL` entity or is rejected (`UNKNOWN_CONTROL`) |
| `asOf` | yes | ISO date-time the assessment says its population was taken (becomes valid time) |
| `periodStart`, `periodEnd` | no | If present, `asOf` must lie inside; period longer than policy is flagged |
| `producedBy` | yes | `kind` (`AI_SYSTEM`, `HUMAN`, `MIXED`), `name`, optional `modelId` and `version`. Recorded, never trusted |
| `claims[]` | yes, 1–200 | Each: `claimId`, `type` from the closed list in §2.2, `statement`, optional numeric `value`, optional `evidenceRefs[]` |
| `population` | yes | `declaredCount`, `definition` (for example "enabled accounts with privileged role in IdP X"), optional `recordsEvidenceRef` |
| `evidence[]` | yes | Each: `evidenceId`, `kind`, `title`, `sourceSystem`, `capturedAt`, `declaredSha256`, and **either** `content` (bounded, base64) **or** `reference` |
| `conclusion` | yes | `result` as stated by the source (for example "all passed"), free text `summary` (stored; never executed or interpreted in AP-2) |

Limits (to be fixed in design): maximum claims, evidence items and inline bytes per submission; a submission above them is rejected with `INPUT_TOO_LARGE`, never truncated.

### 2.2 Claim types (closed list in AP-2)

`POPULATION_COUNT` · `POPULATION_COMPLETE` · `ALL_ACCOUNTS_REVIEWED` · `NO_TERMINATED_HOLDERS` · `ALL_ACCOUNTS_MATCHED_TO_EMPLOYEES` · `EVIDENCE_IS_CURRENT` · `NO_ORPHAN_PRIVILEGED_ACCOUNTS` · `OTHER` (stored, reported `NOT_TESTABLE`).

### 2.3 Independent sources

| Source | Content | Arrives as | Requirement |
|---|---|---|---|
| Identity | Privileged account population: account id, enabled flag, privileged role, holder reference, last login, as-of time | `population.snapshot.submitted` (hash, row count, rows inline or evidence reference) from a registered source system; or existing IdP facts in memory | Complete for the stated scope; `asOf` stated |
| HR | Person, employment status, employment start and end dates, as-of time | The same, or existing HRIS facts | Same |

For a snapshot, CONTINUUM computes the content hash itself and compares it with the declared hash. Existing synthetic HRIS and IdP connectors serve as fixtures in AP-2.

## 3. Procedure

1. **Receive.** Authenticate the submitting source (HMAC, timestamp, replay protection); store the raw payload encrypted; acknowledge. Duplicate delivery returns the original receipt.
2. **Validate the input.** Schema, limits, closed claim types, control exists, `asOf` not in the future, references well-formed. Failure → `REJECTED_INPUT` with every reason (§6), nothing partial is stored as a version.
3. **Preserve evidence and provenance.** Store each evidence item (ADR-026), compute its hash, compare with `declaredSha256`, record source, capture time, sensitivity, retention class. A mismatch or unreachable reference is recorded as an `EvidenceLimitation`, not dropped. Register the assessment version, its claims (ASSERTED by the source's SYSTEM actor) and evidence links; sign the records (existing trust mechanism).
4. **Validate the account population.** Resolve the population records to the assessed claim set; check count against `declaredCount` and against the evidence; check duplicates and malformed identifiers (tests T1–T3).
5. **Reconcile identity against HR.** Using the independent snapshots (or memory facts) pinned to one (valid time, known time) pair, compare populations and resolve accounts to people through existing entity resolution (tests T4–T8). Unresolved or review-pending matches are discrepancies, never silently matched.
6. **Perform deterministic checks.** Run the control tests of §4 in a fixed order, each versioned and replayable, producing results with the records examined and evidence cited.
7. **Identify discrepancies and evidence limitations.** Classify each (DOMAIN_MODEL §11.3), cite records and evidence, and state limitations (stale, unverifiable, missing).
8. **Produce explainable findings.** One finding per claim outcome and per material discrepancy group, in linkage language, each listing the test, version, inputs (with hashes and as-of times) and evidence. Derive the verdict (DOMAIN_MODEL §11.4).
9. **Human review.** A reviewer with the reviewing role records `ACCEPT`, `REJECT` or `QUALIFY` on each finding or on the verdict, with reasons where required. A finding may open an investigation (existing path; closure needs independent verification).
10. **Preserve and reconstruct.** The decision, the run (valid and known time, test versions, input hashes, result hash), the evidence and the signatures are kept so the assessment can be reconstructed: replay re-checks fingerprints and signatures and re-runs the deterministic tests at the recorded versions and times (never a model).

## 4. Deterministic control tests (AP-2 catalogue)

Each test is a versioned document plus a named function; `thresholds` are tenant-configurable policy, with defaults stated here as **proposals**.

| ID | Test | Compares | Produces |
|---|---|---|---|
| T1 | Count consistency | claimed count, declared count, rows in evidence | `POPULATION_COUNT_MISMATCH`, `INTERNAL_INCONSISTENCY` |
| T2 | Duplicates and malformed records | the assessed population | `DUPLICATE_RECORD` |
| T3 | Evidence integrity | declared hash vs computed hash; retrievability | `EVIDENCE_UNVERIFIABLE` |
| T4 | Population completeness | independent privileged, enabled accounts as of `asOf` vs assessed population | `POPULATION_INCOMPLETE` |
| T5 | Unexpected members | assessed population vs independent source | `POPULATION_UNEXPECTED_MEMBER` |
| T6 | Terminated holders | HR employment end ≤ `asOf` vs account enabled as of `asOf` (reuses the logic of `R-ACCESS-001`) | `TERMINATED_HOLDER_ENABLED` |
| T7 | Unmatched accounts | identity accounts that do not resolve to an expected person; matches pending review | `UNMATCHED_ACCOUNT` |
| T8 | Orphan privileged accounts | privileged accounts with no holder (reuses `R-ACCESS-002`) | `ORPHAN_PRIVILEGED_ACCOUNT` |
| T9 | Freshness | each input's capture time vs `asOf` under the freshness policy (default proposal: identity ≤ 24 h, HR ≤ 7 days, as in the existing rules) | `EVIDENCE_STALE` |
| T10 | Claim coverage | every claim has a test, else `CLAIM_NOT_TESTABLE` | `CLAIM_NOT_TESTABLE` |

Claim-to-test mapping: `POPULATION_COUNT` → T1; `POPULATION_COMPLETE` → T4, T5; `ALL_ACCOUNTS_REVIEWED` → T1 (evidence of review records, if cited), otherwise `UNSUPPORTED`; `NO_TERMINATED_HOLDERS` → T6; `ALL_ACCOUNTS_MATCHED_TO_EMPLOYEES` → T7; `EVIDENCE_IS_CURRENT` → T9; `NO_ORPHAN_PRIVILEGED_ACCOUNTS` → T8; `OTHER` → T10.

## 5. Outputs

| Output | Content | Stored as |
|---|---|---|
| Receipt | Version id, state, reasons if rejected | API response, audit |
| Assurance run | Pinned valid and known time, tests and versions, input hashes, result hash, duration | Append-only `assurance` rows, signed |
| Findings | Claim outcomes and discrepancy groups with evidence and tests cited | Append-only rows |
| Verdict | `INDEPENDENTLY_SUPPORTED`, `NOT_SUPPORTED`, `SUPPORTED_WITH_QUALIFICATIONS` or `CANNOT_BE_DETERMINED` | Derived row |
| Review decisions | Disposition, reasons, reviewer, time | Signed decision records |
| Export | The whole assurance record as JSON with hashes (extends the investigation export pattern) | On request |

**Worked example (illustrative figures only).** An AI-generated review states 500 privileged accounts, all passed. Independent identity data as of the same date lists 508 privileged enabled accounts; 12 accounts belong to people with an employment end date before `asOf`; 8 accounts resolve to no person; the HR snapshot is 21 days old against a 7-day policy. Outcomes: `POPULATION_COMPLETE` contradicted (8 accounts missing, `POPULATION_INCOMPLETE`); `NO_TERMINATED_HOLDERS` contradicted (12); `ALL_ACCOUNTS_MATCHED_TO_EMPLOYEES` contradicted (8 unmatched); `EVIDENCE_IS_CURRENT` indeterminate (HR 21 days old). Verdict `NOT_SUPPORTED`. These numbers are an example, not a measurement.

## 6. State transitions and failure conditions

### 6.1 Assessment version states

| From | To | Trigger | Guard |
|---|---|---|---|
| — | `RECEIVED` | valid delivery | authenticated, not a replay |
| `RECEIVED` | `VALIDATED` | input checks pass | §2 rules |
| `RECEIVED` | `REJECTED_INPUT` | any check fails | reasons recorded |
| `VALIDATED` | `EVIDENCE_PENDING` | evidence stored but an independent snapshot is missing | — |
| `VALIDATED` or `EVIDENCE_PENDING` | `READY` | mandatory snapshots present for `asOf` within policy | — |
| `READY` | `TESTED` | run completes | all mandatory tests executed (a test that cannot run is a stated limitation) |
| `TESTED` | `UNDER_REVIEW` | verdict derived | at least one finding or a verdict awaiting review |
| `UNDER_REVIEW` | `REVIEWED` | every finding disposed | reviewer is human, not the submitting actor |
| `TESTED`, `UNDER_REVIEW`, `REVIEWED` | `STALE` | memory changed under a tested input | dependency recorded; a re-run is queued |
| any non-terminal | `SUPERSEDED` | version n+1 accepted | — |

No transition edits stored rows; each appends a state row and an audit record, as in the investigation module.

### 6.2 Failure conditions

| Code | Condition | Behaviour |
|---|---|---|
| `UNAUTHENTICATED`, `REPLAY` | Bad signature, stale timestamp, replayed delivery | Refused, audited, nothing stored |
| `SCHEMA_INVALID`, `INPUT_TOO_LARGE`, `UNKNOWN_CONTROL`, `UNKNOWN_CLAIM_TYPE`, `ASOF_IN_FUTURE` | Input defects | `REJECTED_INPUT`, all reasons listed |
| `EVIDENCE_HASH_MISMATCH`, `EVIDENCE_UNREACHABLE` | Evidence integrity | Stored as limitation; dependent tests report `INDETERMINATE`; verdict cannot be `INDEPENDENTLY_SUPPORTED` |
| `SNAPSHOT_MISSING`, `SNAPSHOT_STALE` | No independent population for `asOf` | State `EVIDENCE_PENDING`; after the policy window, run with `CANNOT_BE_DETERMINED` |
| `MATCH_PENDING` | Identity resolution awaiting human decision | Reported as `UNMATCHED_ACCOUNT` with the pending reference; no silent match |
| `TEST_ERROR` | A test function fails | Run marked failed with the error class; no partial verdict; alert |
| `CONFLICTING_VERSIONS` | Concurrent submissions of one `assessmentRef` | One wins by sequence; the other is a later version; never merged |
| `REVIEW_BY_SUBMITTER` | The submitting actor reviews | Refused by policy (separation of duties) |
| `TENANT_MISMATCH` | Reference to another tenant's record | Treated as not found; audited |

## 7. Domain entities used

New (proposed): SubmittedAssessment, AssessmentVersion, Claim, PopulationSnapshot, ControlTest, TestRun, TestResult, Discrepancy, EvidenceLimitation, AssuranceFinding, AssuranceVerdict, ReviewDisposition. Existing and reused: Control, Person, IdentityAccount, SourceSystem, Evidence, EntityMatch, Fact, Investigation, Actor, AuditRecord, signature and decision record.

## 8. Acceptance criteria (for AP-2, measurable)

Each criterion is to be evidenced by an automated test on synthetic data and recorded with its command and result. "Pass" is not claimed in this document.

| ID | Criterion |
|---|---|
| WA-01 | A valid submission yields version `READY` and stored claims and evidence; a second delivery of the same event returns the same receipt and creates nothing |
| WA-02 | Each input defect in §6.2 yields `REJECTED_INPUT` with every applicable reason, and stores no version |
| WA-03 | Evidence content is stored encrypted; its computed hash equals the declared hash for a good item; a corrupted item is reported `EVIDENCE_UNVERIFIABLE` and excluded from tests |
| WA-04 | For a fixture with known planted defects (count off by *n*, *a* terminated holders, *b* unmatched accounts, *c* missing accounts, stale HR), the run reports exactly those discrepancies, with the planted records, and no others (zero false positives and zero misses on the fixture) |
| WA-05 | A fixture with no planted defects and fresh sources yields `INDEPENDENTLY_SUPPORTED` |
| WA-06 | A run is reproducible: rerun with the same (valid time, known time) and test versions gives an identical result hash; changing a source fact after the run does not change that stored run |
| WA-07 | Replay of a stored run re-checks every signature and fingerprint, re-runs the tests at recorded versions and reports intact or altered; tampering with a stored result is detected |
| WA-08 | After a source fact relevant to a tested input changes, the affected assessment version becomes `STALE` and a re-run is queued; no past result is edited |
| WA-09 | A claim of an unknown kind is reported `NOT_TESTABLE`, never ignored |
| WA-10 | Review: `ACCEPT`, `REJECT` and `QUALIFY` are recorded as signed decision records with the reviewer; `REJECT` and `QUALIFY` without a reason are refused; the submitting actor cannot review; a disposition does not change the deterministic result |
| WA-11 | No AI model is invoked anywhere in AP-2 (asserted by an architecture test and by the absence of provider configuration in the test profile) |
| WA-12 | Tenant isolation: another tenant cannot read, verify, replay or learn the existence of any assessment, snapshot, test run or finding (cross-tenant case for every new endpoint) |
| WA-13 | Wording: no API response or screen string contains "compliant", "passed" or "approved by CONTINUUM" (string-level test) |
| WA-14 | Performance baseline recorded, not assumed: for a population of 10,000 accounts and 10,000 HR records, the run completes within a bound to be set from a measured benchmark on the target host |
