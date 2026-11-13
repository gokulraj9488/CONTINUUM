# CONTINUUM — Phase 3 decisions for the product owner

| Field | Value |
|---|---|
| Purpose | The four open decisions on one page, each with the exact question, a recommendation, the consequence and whether it blocks the connector-contract freeze. Detail and evidence stay in [PHASE3_DECISION_REGISTER.md](PHASE3_DECISION_REGISTER.md) |
| Status | **DECIDED 2026-11-13** (P3-AC-09 was later waived by the product owner on 2026-11-14, see [PHASE3_P3_AC_09_DISPOSITION.md](PHASE3_P3_AC_09_DISPOSITION.md)) (section "Outcome" below). The table is the original proposal and is kept unchanged |
| Rule | The columns are recommendations; the outcome is what the product owner said. A decision is recorded only when the product owner states it, with its source |
| How to answer | One line per decision, for example: "D-7 accept; ADR-019 accept; CC-1 freeze; CC-2 defer". Anything else (an exception, "no", a change) is recorded as said |

| ID | Exact decision required | Recommended | Consequence if you accept the recommendation | If you choose otherwise | Blocks the contract freeze? | Blocks Phase 3 acceptance? |
|---|---|---|---|---|---|---|
| **CC-1** | Freeze connector contract v1 **as written** in [CONNECTOR_CONTRACT_V1.md](CONNECTOR_CONTRACT_V1.md), including three points: HMAC with replay protection accepted in place of mutual TLS (SEC-23 allows either); closed envelope and payload schemas (an unknown attribute or field is refused); entitlement revocation recorded as a permanent mapping failure | **Freeze v1.** Record mutual TLS and entitlement revocation as known limits | Within v1 a connector written today keeps working. Additive changes (new optional attribute, new optional field, new event type, new minor schema version) are allowed without a new version; anything removing, renaming, re-meaning or newly requiring something is v2. No code change | Name the point to change. A change to behaviour is code, tests and a new full build; a doc-only wording change is not | **It is the freeze** | Yes (roadmap exit gate) |
| **CC-2** | Add a causation identifier to the envelope before the freeze? | **Defer.** Do not add now. Causation inside CONTINUUM is already represented by links (event to facts, finding to trigger) and findings state linkage, not causation | No code change, so the tested code is exactly the code merged. A later optional `causationid` is additive and does not change the contract version (the contract's own compatibility rule). Until then a connector that sends it is refused as `UNKNOWN_ATTRIBUTE`, which matters only once a real connector exists (none does) | Add it now: an optional `causationid` stored in the sealed envelope and a queryable column; this is a migration, code and tests, then a new full build (about 12 minutes) and a re-check of the evidence, and it changes the tested code. Doable, not minimal | **No.** Either answer allows the freeze; it is decided first only so the freeze record says which | No, once decided |
| **ADR-019** | Accept the findings, replay and assessment-vocabulary decision (replay re-evaluates recorded triggers over immutable memory; dry-run and replay change nothing live; the assessment vocabulary as implemented) | **Accept** | Closes the ADR as implemented; evidence `SignatureScenarioIT`, `ReplayIT`, `RuleEvaluatorTest`, P3-AC-01, 03, 05, 06 and the 9M dry-run | Name the exception. Anything that changes the vocabulary changes findings, so it is rework, not a doc edit | No | Yes |
| **D-7** | Accept ADRs 001 to 008, 012, 014 to 016 as a set (ADR-010 excluded; 009 and 015 already approved) | **Accept the set.** 002 (insert-only supersession), 006 (hash chain; external anchoring not built) and 014 (precedence per basis pair) as the revised or clarified versions already implemented; 007 and 008 as direction only (they are built in Phase 5) | Closes D-7. Phase 4 may build on these ADRs without reopening them. 007 and 008 are accepted as intent, so they are not "met" by Phase 3 | Name the ADRs excepted. An exception to an implemented ADR (001 to 006, 012, 014, 016) means a rework decision before Phase 3 can be accepted | No | Yes |
| SR-19 (minor) | Accept the closure of "policy rollout is audited" (V021 puts it in the hash chain; residual: the audit record exists after the outbox worker handles the event) | Accept | Closes SR-19 | Leave open with a reason | No | No (it is recorded for completeness) |

## Outcome (product owner, 2026-11-13, quoted)

| ID | Decision | Matches the recommendation? |
|---|---|---|
| CC-1 | "Freeze v1 as written, with the stated limitations recorded." | Yes |
| CC-2 | "Defer causationid." | Yes |
| ADR-019 | "Accept." | Yes |
| D-7 | "Accept the ADR set. ADR-007 and ADR-008 are accepted as direction only, with implementation deferred to Phase 5." | Yes |
| SR-19 (minor) | Not addressed. Stays as in the register: closed by engineering, acceptance of the closure pending. It blocks nothing | n/a |

Recorded in [PHASE3_DECISION_REGISTER.md](PHASE3_DECISION_REGISTER.md), [CONNECTOR_CONTRACT_V1.md](CONNECTOR_CONTRACT_V1.md) section 11, [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md) and [PHASE3_ACCEPTANCE_RECORD.md](PHASE3_ACCEPTANCE_RECORD.md) section 4.

## What the freeze consisted of (done; tagged at the release)

[CONNECTOR_CONTRACT_V1.md](CONNECTOR_CONTRACT_V1.md) section 11 now holds the decisions, the recorded limitations and the frozen source files. The merge commit is tagged `connector-contract-v1` at the merge (not yet done).

## Order that minimises work

1. Answer the four lines above (a minute).
2. Run the one participant session ([usability/P3_AC_09_RUNSHEET.md](usability/P3_AC_09_RUNSHEET.md)). It is the only item that takes real time.
3. If the session is a PASS, engineering records everything in [PHASE3_ACCEPTANCE_RECORD.md](PHASE3_ACCEPTANCE_RECORD.md) and gives the single READY or NOT READY recommendation. Your approval is the last line of that record.
