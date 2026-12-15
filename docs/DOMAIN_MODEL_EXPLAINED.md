# CONTINUUM domain model, explained

Audience: engineers new to the codebase, and a technical reviewer who wants to know what the
product actually models. This is a plain-language walk through the domain as the code implements
it. The formal vocabulary and invariants are in [DOMAIN_MODEL.md](DOMAIN_MODEL.md); where that
document and the code disagree, this one follows the code and says so (section 10).

Status: locally verified product. No CI run has been observed, it is not hosted, and there has
been no independent security review. Nothing here claims production readiness.

Related: [FINAL_SYSTEM_ARCHITECTURE.md](FINAL_SYSTEM_ARCHITECTURE.md) (how it is built),
[DATA_MODEL_AND_FLOWS.md](DATA_MODEL_AND_FLOWS.md) (tables and flows),
[ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md) (ADRs).

## 1. The one-paragraph version

CONTINUUM keeps a time-aware memory of what a tenant's systems say is true (entities, facts,
relationships). Rules read that memory and raise findings. A finding can be turned into an
investigation: someone proposes actions, a second person approves risky ones, someone claims the
work is done, and the claim is only believed once an independent check confirms it. Separately,
an assurance module tests whether a control (for example a privileged access review) is
supported by sealed evidence, produces a verdict, and records a signed human decision on it.
Everything that changes state goes through one audited command path, and the important records
are signed. AI can explain and draft, but has no path to change any of this.

## 2. Entities and facts

### 2.1 Entities

An entity is a thing the tenant cares about: a person, a system, an obligation, a control. Rows
live in `memory.entity` and each has an entity type (`memory.entity_type`). The set of allowed
predicates (the verbs, such as `satisfies` or an attribute name) is a global catalogue,
`memory.predicate_def`, read through `PredicateCatalogueService`. Entities themselves carry
little; almost everything interesting is a fact about an entity.

### 2.2 Facts

A fact is one statement: subject entity, predicate, value (or object entity), a validity
interval, and where it came from. The `memory.fact` table is immutable: there is no UPDATE or
DELETE grant for the application roles, and a trigger rejects mutation. Two clocks are kept:

| Clock | Column | Meaning |
|---|---|---|
| Valid time | `valid_period` (a half-open `tstzrange`, finite lower bound) | When the statement is true in the world |
| Transaction time | `recorded_at` | When CONTINUUM learned it |

Keeping both lets the memory answer four kinds of question (the query modes in
`MemoryQueryService`):

| Mode | Question |
|---|---|
| `CURRENT` | What is true now, as far as we know now? |
| `WORLD_AT` | What was true at time T, as we know it now? |
| `KNEW_AT` | What did we believe at time T (ignoring later corrections)? |
| `AS_OF` | What was true at time T, as we knew it at time U? |

### 2.3 Basis: how much to trust a fact

Each fact has a basis with a rank, enforced by a check constraint (`Basis.java`):

| Basis | Rank | Typical origin |
|---|---|---|
| `OBSERVED` | 4 | A connector read the value directly from the source system |
| `DERIVED` | 3 | Computed from other facts |
| `ASSERTED` | 2 | A person or file said so (manual entry, GRC import, a claim of completion) |
| `INFERRED` | 1 | Guessed, for example by enrichment logic |

The ordering matters when two facts disagree (next section). The practical rule to remember:
a claim that work was done is `ASSERTED`; only a connector read-back produces `OBSERVED`
evidence that it was.

### 2.4 Supersession, never deletion

New information never overwrites old. When a new fact overlaps an existing one for the same
subject and predicate, `PrecedenceRule` and `FactResolver` decide:

- A higher-rank basis supersedes a lower one (`fact_supersession` reason `HIGHER_RANK`).
- The same source restating the same relationship supersedes its own earlier fact
  (`SAME_SOURCE_RELATIONSHIP`). For `ASSERTED` facts the "source" is `manual:<actorId>`
  (`SourceRelationship`).
- A lower-rank newcomer does not displace a higher-rank fact; a row in `fact_conflict` records
  it (`NEW_LOWER_RANK`).
- Equal rank from different sources is a conflict that cannot be auto-resolved
  (`EQUAL_RANK_DIFFERENT_SOURCE`); the resolved view reports the fact as `DISPUTED`.

The superseded fact stays, with an overlap range in `memory.fact_supersession`. That is what
makes `KNEW_AT` and `AS_OF` answerable.

### 2.5 Erasure, the one exception

The only way content leaves the memory is subject erasure for personal data
(`ErasureService`, SQL function `memory.erase_subject`, owned by the NOLOGIN role
`continuum_eraser`). It does not delete rows. It clears the personal content columns
(`value`, `source_record_ref`, `content_hash`, and on evidence the title, description and
source reference), sets `erased_at` and the `erasure_request_id`, and keeps the row, its
interval and its place in the history. Guard triggers (`fact_update_guard`,
`evidence_update_guard`) allow only that column set and only from the eraser. Assurance has its
own erasure path for sealed evidence (section 8).

## 3. Relationships

Relationships are not a separate store and there is no graph database (ADR-003 in
[ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md)). A relationship is a fact whose object
is another entity: typed (the predicate), directional (subject to object), and temporal (it has a
validity interval, so "A satisfied B until March" is expressible). Everything in section 2
applies to them, including basis, supersession and conflicts.

The GRC import (section 9.4) is the main place relationships are created in bulk, with the
predicates `satisfies`, `implements` and `mitigates`.

## 4. Conclusions and staleness

A conclusion is something derived from facts: a rule result or a finding. The memory records
which facts a conclusion depended on (`memory.conclusion_dependency`). When a later fact
supersedes one of those facts, `StalenessHandler` writes a `memory.conclusion_stale_flag` and
publishes `memory.conclusion.flagged`. The conclusion is not deleted or silently recomputed; it
is marked as needing reassessment. For a finding this becomes the assessment
`STALE_PENDING_REASSESSMENT` (see 5.2).

## 5. Findings and rules

### 5.1 Rules

A rule is versioned data (`intelligence.rule_version`, activated per tenant through
`rule_activation`). `RuleEvaluator` runs rules against the facts when a fact is recorded
(`EvaluationService.onFactRecorded`) or on demand, and records the run and each evaluation. The
built-in rules are described in [PHASE3_BUILT_IN_RULES.md](PHASE3_BUILT_IN_RULES.md) and
authoring is in [RULE_AUTHORING_GUIDE.md](RULE_AUTHORING_GUIDE.md).

### 5.2 Findings

A finding is a rule's statement that a condition holds for some entity. `intelligence.finding`
is the stable identity; `intelligence.finding_version` is an append-only history. The
`assessment` on a version is one of:

| Assessment | Meaning |
|---|---|
| `OPEN_ASSESSED` | The rule's condition currently holds |
| `STALE_PENDING_REASSESSMENT` | Facts it depended on changed; not yet re-evaluated |
| `CONDITION_NOT_CURRENTLY_OBSERVED` | The rule ran again and no longer sees the condition |

Note what is absent: there is no "accepted", "rejected" or "merged" finding state. Closing an
investigation as a false positive records an outcome on the investigation and does not alter
the finding (see section 10).

Applying results goes through `FindingService.apply`, which publishes
`intelligence.finding.recorded` and `intelligence.finding.changed`.

## 6. Investigations

An investigation is the controlled response to one or more findings. Its job is to make "we
fixed it" something that has to be proved.

### 6.1 States

`InvestigationStateMachine` defines the legal edges between these states:

```
PROPOSED -> OPEN -> INVESTIGATING -> AWAITING_APPROVAL -> AWAITING_ACTION
         -> ACTION_CLAIMED -> AWAITING_VERIFICATION -> VERIFIED -> CLOSED
```

Not every path visits every state (low-impact work skips approval), and an investigation can be
reopened to `OPEN`: by an authorised person with a reason, or by rule when a risk acceptance expires, when the
periodic re-verification in 6.7 fails, or when the condition recurs after a "resolved, verified" closure (a
contradicting event). The closure record is never changed. The state history is in
`investigation.investigation_state` and `investigation_event`; the investigation row itself
(`investigation_version`) is append-only.

Creation is idempotent per finding: a second create for the same finding returns the existing
one (recognised as `DUPLICATE`).

### 6.2 Outcomes

Closing records exactly one outcome (`investigation.outcome`):
`RESOLVED_VERIFIED`, `RISK_ACCEPTED`, `FALSE_POSITIVE`, `DUPLICATE`, `SUPERSEDED`,
`NOT_APPLICABLE`. `InvestigationStateMachine.closureViolation` is the guard: for example,
`RESOLVED_VERIFIED` requires state `VERIFIED`, no open actions, at least one required
verification requirement, and every required one verified since the last reopen.
`RISK_ACCEPTED` requires state `AWAITING_APPROVAL`, an approval by the risk acceptor, an expiry
and a justification, and is subject to SEC-52 below. The other four kinds require state
`INVESTIGATING`, no open actions and a reason. Outcomes are signed records.

### 6.3 Actions

An action is a unit of remediation (`investigation.action` plus an `action_state` history). Each
has an impact level. HIGH and CRITICAL actions need an approval before they can be worked.
Actions are requested, approved if needed, then claimed by their assignee.

### 6.4 Approvals and separation of duties

`ApprovalService` handles `approval_request` and `approval`. An approval is bound to a package
hash of what was requested; if the action changes after the request, the decision is refused
with `PACKAGE_CHANGED`. Three separation rules are enforced in code and cited by these identifiers in the
`ApprovalService` and `VerificationService` comments and refusal messages:

| Rule | Meaning |
|---|---|
| SEC-50 | The person who claimed an action cannot verify it |
| SEC-51 | The person who requested an approval cannot grant it |
| SEC-52 | The investigation owner cannot record a risk acceptance for it |

Approval decisions are signed records and also produce a decision record in the trust schema
(see "Replayable decision records" in
[CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md](CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md)).

### 6.5 Claims: "I did it" is not a fact

When the assignee says the work is done, `ActionService.claim` records a claim
(`investigation.claim`). A claim is `ASSERTED`, and it never creates a memory fact. It moves
the action to `ACTION_CLAIMED` and then the investigation to `AWAITING_VERIFICATION`, and
publishes `investigation.verification_due`. A claim requires that the action is covered by a
verification requirement, so work cannot be claimed that nobody has said how to check.

### 6.6 Verification requirements and independence

A verification requirement says how a claim will be checked. Methods:

| Method | What it is |
|---|---|
| `CONNECTOR_READBACK` | The system reads the value back from the source through a connector; the result is recorded as an `OBSERVED` fact written by the source actor |
| `INDEPENDENT_ATTESTATION` | A person other than the claimant attests |
| `DOCUMENT_EVIDENCE` | Evidence is registered and cited |
| `EXTERNAL_ATTESTATION` | A party outside the tenant attests |

Independence rules say who may do the verifying:

| Rule | Behaviour |
|---|---|
| `SOURCE_NOT_CLAIMANT` (default) | The verifier must not be the claimant |
| `SOURCE_IS_SYSTEM_OF_RECORD` | Read-back only: the source system itself is the checker |
| `NONE` | Allowed for LOW impact only |
| `TWO_PERSON` | Attestation methods only. The first VERIFIED attestation is recorded as `INCONCLUSIVE` with reason `AWAITING_SECOND_PERSON` and changes nothing. A second, different person who is not a claimant must also attest VERIFIED. That result cites the first (`firstAttestationResultId`) and counts. The first person cannot be the second. A claim made after the first attestation needs two fresh ones. A FAILED attestation counts at once. The claimant's own evidence is refused, as under `SOURCE_NOT_CLAIMANT` |

A method preference also applies: when a connector read-back is possible, choosing an
attestation instead needs an approved `EXCEPTION`. Results (`verification_result`) are
`VERIFIED`, `FAILED` or `INCONCLUSIVE`. Read-back goes through
`ConnectorService.readBackWithinCommand`, the one entry point the investigation module is
allowed to use on the integration side.

### 6.7 Periodic re-verification

A requirement can carry timing kind `periodic` instead of `immediate`: re-check every
`intervalSeconds` (60 seconds to 366 days) for up to `occurrences` times (1 to 24), read-back
only. When an investigation closes as `RESOLVED_VERIFIED`, `schedulePeriodic` arranges the
checks. Each due check arrives as an `investigation.reverification_due` outbox event, handled
by `reverify()`:

- `VERIFIED`: the next occurrence is scheduled, or `REVERIFICATION_COMPLETED` is recorded after
  the last one.
- `FAILED`: the investigation is moved back to `OPEN` by rule (`REOPENED_BY_RULE`,
  `PERIODIC_REVERIFICATION_FAILED`) and the owner is notified.
- `INCONCLUSIVE`: retried up to the requirement's retry policy, then escalated.
- If the investigation is no longer closed, or a later outcome exists, the handler does nothing.

A requirement can also carry timing kind `scheduled` with an instant `at` (later than now, at most 366 days ahead), for any method. A read-back is then run by itself at `at`, or when the action is claimed if that is later (`investigation.verification_due` outbox event, `VERIFICATION_DUE_AT` recorded). Running it early or attesting early is refused with `VERIFICATION_NOT_DUE`. Templates cannot carry a fixed date (`TEMPLATE_TIMING_SCHEDULED`). `ScheduledVerificationIT` covers this.

### 6.8 Templates

An investigation template (V037, `investigation.template`, `TemplateService`) is a reusable set
of actions and verification requirements. Templates are versioned and insert-only; revising one
adds a version. Limits: at most 20 actions and 20 requirements, at most one high-impact action,
and no `entityId` or `sourceRef` inside a template (those are bound when applied). Applying
requires the investigation to be `INVESTIGATING` or `AWAITING_ACTION`, takes an
`expectedVersion` for an optimistic check, and is one audited command
(`investigation.template.apply`). Applying a template only creates action requests and
requirements; approvals and separation of duties still apply to them.

### 6.9 Export

An investigation can be exported as JSON (authoritative) or PDF (PDFBox). The PDF is returned
as base64 inside JSON together with its sha256, and it states the record's `contentHash` so a
reader can tie it back to the JSON. The PDF is a rendering, not a separate record.

## 7. Assurance

The assurance module answers a different question from findings: "is this control supported by
the evidence we hold?" The two control families implemented are `PRIVILEGED_ACCESS_REVIEW` and
`USER_ACCESS_RECERTIFICATION`.

### 7.1 Evidence

Assurance evidence is stored, not just referenced. `EvidenceService` seals the content with
AES-256-GCM (`SecretBox`) and records the sha256 of the original bytes (`assurance.evidence_item`
plus `evidence_content`). The application role can write sealed content but cannot read it;
reads go through a separate connection, re-verify the hash, and are audited (flow (f) in
[DATA_MODEL_AND_FLOWS.md](DATA_MODEL_AND_FLOWS.md)). Evidence versions are immutable: a
corrected upload is a new item. A read reports `VERIFIED`, `TAMPERED`, `UNREADABLE` or `PURGED`.
Retention policies and legal holds apply; `assurance.purge_evidence` is the only deletion path
and refuses held items.

### 7.2 Populations

A snapshot (`assurance.snapshot`) is a point-in-time import of the population under test: HR
records, identity records, or review decisions. Snapshots can be imported from files or pulled
from an Entra source (V034). Ingestion problems are recorded, not dropped.

### 7.3 Assessments are claims

A submitted assessment (`AssessmentService.submit`) is a statement by a person that a control
operates. Each assessment version is immutable and its claims are `ASSERTED`; deduplication is
by content hash. The assessment is an input to be tested, never an answer.

### 7.4 Runs and verdicts

`RunService.start` executes `AssuranceEngine`, a pure decision table over the assessment, the
snapshots and the evidence. It produces test results and claim results, then a verdict:

| Verdict | Meaning (in descending precedence) |
|---|---|
| `UNSUPPORTED` | The evidence contradicts or does not back the claim |
| `INCONCLUSIVE` | Not enough information to decide |
| `QUALIFIED` | Supported with stated exceptions |
| `SUPPORTED` | Supported |

The run stores a result hash. Because the engine is deterministic and has no AI input, the same
inputs give the same hash.

### 7.5 Signed human decisions

A review (`ReviewService.record`, `assurance.review`) is a person's decision on a run:
`ACCEPT`, `REJECT` or `QUALIFY`. A database trigger (`review_guard`) enforces that the
submitter of the assessment cannot review it, and that later reviews supersede earlier ones in
a chain. Reviews are signed (trigger to outbox to `SignatureHandler`). Unlike approvals and
outcomes, a review does not create a `trust.decision_record`.

### 7.6 Replay

`RunService.replay` re-runs the engine over the stored inputs and compares the result hash:
`EQUIVALENT`, `DIFFERENT` or `UNAVAILABLE` (an input was purged or became unreadable). A
different result is evidence that something changed or that stored inputs were altered.

### 7.7 Currency and reassessment

`RunCurrency` tells whether a past run still reflects reality. It is computed at read time and
never stored. State is `CURRENT` or `STALE`, with reasons from `NEWER_SNAPSHOT`,
`EVIDENCE_CHANGED`, `NEWER_TEST_VERSION`, `ORG_CHANGE`. Whether a stale run can be re-run is a
separate flag, `reassessable`. `ReassessmentService` creates a new run linked to the old one
(`assurance.run_reassessment`); the old run and its review are untouched.

### 7.8 Assurance and investigations

A failed or unsupported result can be linked to an investigation
(`assurance.finding_investigation_link`). The dependency is one-way: assurance calls
investigation services; investigation knows nothing about assurance (enforced by
`ArchitectureTest`).

## 8. Evidence, in both places

There are two things called evidence and they are different:

| | `memory.evidence` | `assurance.evidence_item` |
|---|---|---|
| Holds | Title, source reference and either a declared hash only (`REFERENCE_ONLY`) or the sealed content (`RETAINED`, V038) | The sealed content and its sha256 |
| Hash | Reference: as declared, `hash_verified` false. Retained: computed on write, `hash_verified` true, re-verified on every read | Computed on write and re-verified on every read |
| Storage | `REFERENCE_ONLY`, or `RETAINED` sealed with AES-256-GCM in `memory.evidence_content` | AES-256-GCM sealed, separate table |
| Used by | Facts (`fact_evidence`), GRC import, claims | Assessments, runs, reviews |

Both are immutable and signed (`memory.evidence` and `assurance.evidence_item` are among the
signable record types).

## 9. Cross-cutting concepts

### 9.1 Actors and roles

An actor is a person or system acting in a tenant (`platform.actor`), with roles
(`actor_role`, revocation recorded as `actor_role_event`) and grants. Source systems act as
their own actors when they write facts. The AI uses a fixed actor `system:continuum-ai` with
role `ai_system`, and policy denies it every mutation that matters.

### 9.2 Commands and audit

Every state change is a command through `CommandRunner.execute`: authorised, run in one tenant
transaction, and recorded in a hash-chained audit record. Denied and failed attempts are
recorded too. See section 3 of [FINAL_SYSTEM_ARCHITECTURE.md](FINAL_SYSTEM_ARCHITECTURE.md).

### 9.3 Signed records

Twelve record types are signed with ES256 (listed in section 9 of the architecture document).
Signing is asynchronous: a trigger queues a request and a worker signs it, so a record can
briefly exist unsigned. `POST /api/v1/trust/verify` checks a signature.

### 9.4 GRC import

`GrcImportService` loads obligations, policies, controls and risks from a CSV or JSON file into
the memory (`POST /api/v1/memory/imports`). Types are `OBLIGATION`, `POLICY`, `CONTROL`, `RISK`;
relationships are `satisfies`, `implements`, `mitigates`. Limits: 500 records and 512K
characters. Entity ids are deterministic (`UUID.nameUUIDFromBytes`), so re-importing the same
file changes nothing. Every fact is `ASSERTED` by the importing actor with an idempotency key.
The file is registered as a `memory.evidence` DOCUMENT with source `file-import` and its
SHA-256, and its bytes are retained (sealed) as for any `RETAINED` evidence. Rows removed from a later file are not retracted. A
dry run reports what would happen without writing. Personal-data predicates are not accepted.

### 9.5 AI enrichment

Enrichment (`enrichment` module, `ModelGateway`) produces consequence analysis, similar cases,
scope suggestions, draft narratives and assurance-run explanations. An enrichment is a signed
record that a person can accept or reject (`enrichment.feedback`). It has no path to create
facts, approve, verify or review; `ArchitectureTest` enforces that at the code level and policy
rules enforce it at the data level. Details: [AI_PROVIDER_ARCHITECTURE.md](AI_PROVIDER_ARCHITECTURE.md).

## 10. Where DOMAIN_MODEL.md and the code differ

Found while reading the code for this document. The code is the reference.

| Topic | DOMAIN_MODEL.md says | Code does |
|---|---|---|
| Independence rules | Lists `two_person` | Matches since FR-I-06 completion: `TWO_PERSON` applies to attestation methods. The first VERIFIED attestation waits for a second, different person; a read-back cannot use it |
| Verification timing | `scheduled` (at T) and `periodic` (N days for M days) | Matches since FR-I-05 completion: `immediate`, `scheduled` (at T, up to 366 days ahead, any method) and `periodic` (interval 60 s to 366 days, 1 to 24 occurrences, read-back only) |
| Finding states | `open`, `accepted`, `rejected`, `merged`; false positive marks the finding rejected | No such state. Assessment values are `OPEN_ASSESSED`, `STALE_PENDING_REASSESSMENT`, `CONDITION_NOT_CURRENTLY_OBSERVED`; a false-positive close does not touch the finding |
| Evidence "stored with content hash" | Glossary wording | True for assurance evidence and for `RETAINED` memory evidence (V038). A `REFERENCE_ONLY` memory evidence item has a declared hash that is never verified, and is labelled so |
| Run currency states | AP-3 addendum lists CURRENT, STALE, INCONCLUSIVE, UNSUPPORTED | `RunCurrency.State` is CURRENT or STALE. INCONCLUSIVE and UNSUPPORTED are verdicts, not currency |

The GRC import cites the stored file as evidence; since V038 the file's bytes are retained and
its SHA-256 is computed by CONTINUUM.

## 11. What the model does not do

- It does not delete history except by the erasure functions in section 2.5 and the evidence
  purge in 7.1.
- It does not treat a claim, an assessment or an AI output as fact.
- It has no graph database and no cross-tenant queries; every tenant table is filtered by row
  level security.
- It does not decide on its own that a control is effective: a verdict is an input to a signed
  human review.
- Limits and open risks are listed in [PRODUCT_LIMITATIONS.md](PRODUCT_LIMITATIONS.md) and
  [AP_4_RESIDUAL_RISK_ACCEPTANCE.md](AP_4_RESIDUAL_RISK_ACCEPTANCE.md).
