# CONTINUUM — Phase 3 Built-in Rules

| Field | Value |
|---|---|
| Document | PHASE3_BUILT_IN_RULES.md |
| Source | Generated from the rule documents in `src/main/resources/intelligence/rules/` (the files the application installs), so it matches what runs |
| Language | [RULE_AUTHORING_GUIDE.md](RULE_AUTHORING_GUIDE.md) |

Five deterministic rules ship with Phase 3. Each is a declarative document (no code): the same facts at the same times give the same result and the same result hash (NFR-12). A finding states linkage, never causation, and says what is unknown.

| Rule | Finds | Root |
|---|---|---|
| `R-ACCESS-001` | Terminated person with an enabled identity account | PERSON |
| `R-ACCESS-002` | Privileged enabled account with no holder | IDENTITY_ACCOUNT |
| `R-CONTROL-001` | Control owner has left the organisation | CONTROL |
| `R-IDENTITY-001` | An identity match needs human review | IDENTITY_ACCOUNT |
| `R-VENDOR-001` | Vendor contract ended while an integration is still active | VENDOR |

## R-ACCESS-001: Terminated person with an enabled identity account

**Re-checked when:** `employment_status` (root: self); `holds` (root: self); `enabled` (root: via `holds` (in)).

**Conditions (all must hold, in order):**

1. fact: `root` `employment_status` eq "TERMINATED"
2. related: from `root` follow `holds` (out)
3. fact: `accounts` `enabled` eq true (unknown if missing)

**Finding:** type `ACCESS_NOT_REVOKED`, severity HIGH (escalates: `privileged` = True on `enabledAccounts` to CRITICAL); about `root`, `enabledAccounts`.

**Freshness policy:** `enabled` PT24H, `employment_status` P7D. An input observed longer ago than this is stated as possibly out of date.

**Linked entities reported (linkage, not causation):** `assets` = `grants_access_to` (out) from `enabledAccounts` (unknown `NO_ASSET_LINKED` if none); `controls` = `protects` (in) from `assets` (unknown `NO_CONTROL_LINKED` if none); `risks` = `mitigates` (out) from `controls` (unknown `NO_RISK_LINKED` if none); `policies` = `implements` (out) from `controls`; `obligations` = `satisfies` (out) from `policies` (unknown `NO_OBLIGATION_LINKED` if none).

**Tested by:** `SignatureScenarioIT` (finding with evidence, duplicates, freshness, recurrence, unknowns), `ConnectorIT` (read-back, source health), `ReplayIT`, `PredicateReadEquivalenceIT`, `FullVolumeDryRunIT` (benchmark).

## R-ACCESS-002: Privileged enabled account with no holder

**Re-checked when:** `privileged` (root: self); `enabled` (root: self); `holds` (root: object).

**Conditions (all must hold, in order):**

1. fact: `root` `privileged` eq true
2. fact: `root` `enabled` eq true (unknown if missing)
3. related: from `root` follow `holds` (in), quantifier none

**Finding:** type `PRIVILEGED_ACCOUNT_WITHOUT_HOLDER`, severity HIGH; about `root`.

**Freshness policy:** `enabled` PT24H. An input observed longer ago than this is stated as possibly out of date.

**Linked entities reported (linkage, not causation):** `assets` = `grants_access_to` (out) from `root` (unknown `NO_ASSET_LINKED` if none); `controls` = `protects` (in) from `assets` (unknown `NO_CONTROL_LINKED` if none); `risks` = `mitigates` (out) from `controls`.

**Tested by:** `BuiltInRulesIT.aPrivilegedAccountWithoutAHolderAndAPendingIdentityReviewBothClearWhenAPersonConfirmsTheMatch` and `aRejectedMatchClearsTheReviewButTheAccountStillHasNoHolder`.

## R-CONTROL-001: Control owner has left the organisation

**Re-checked when:** `control_owner` (root: self); `employment_status` (root: via `control_owner` (in)).

**Conditions (all must hold, in order):**

1. related: from `root` follow `control_owner` (out)
2. fact: `owners` `employment_status` eq "TERMINATED"

**Finding:** type `CONTROL_OWNER_LEFT`, severity MEDIUM; about `root`, `leavers`.

**Freshness policy:** `employment_status` P7D. An input observed longer ago than this is stated as possibly out of date.

**Linked entities reported (linkage, not causation):** `risks` = `mitigates` (out) from `root` (unknown `NO_RISK_LINKED` if none); `policies` = `implements` (out) from `root`; `obligations` = `satisfies` (out) from `policies`.

**Tested by:** `BuiltInRulesIT.aControlWhoseOwnerLeavesProducesAFindingLinkedToItsRiskAndPolicy`.

## R-IDENTITY-001: An identity match needs human review

**Re-checked when:** `account_identifier` (root: self); `@match-decision` (root: self); `holds` (root: object).

**Conditions (all must hold, in order):**

1. function: `entity_resolution_review_required` v1

**Finding:** type `IDENTITY_MATCH_REVIEW_REQUIRED`, severity LOW; about `root`.

**Tested by:** the same two `BuiltInRulesIT` tests (a proposed identity match produces a finding that clears when the match is decided, or stays when it is rejected and the account still has no holder).

## R-VENDOR-001: Vendor contract ended while an integration is still active

**Re-checked when:** `contract_end` (root: self); `provided_by` (root: object).

**Conditions (all must hold, in order):**

1. fact: `root` `contract_end` before "EVALUATION_TIME"
2. related: from `root` follow `provided_by` (in)
3. related: from `assets` follow `grants_access_to` (in)
4. fact: `accounts` `enabled` eq true

**Finding:** type `VENDOR_CONTRACT_ENDED_ACTIVE_INTEGRATION`, severity HIGH; about `root`, `assets`.

**Freshness policy:** `contract_end` P90D. An input observed longer ago than this is stated as possibly out of date.

**Linked entities reported (linkage, not causation):** `controls` = `protects` (in) from `assets` (unknown `NO_CONTROL_LINKED` if none); `risks` = `mitigates` (out) from `controls`.

**Tested by:** `BuiltInRulesIT.aContractThatEndsLaterIsEvaluatedAgainWhenItEndsWithoutAnyNewEvent` (a time-based rule: evaluated again at the due time with no new event).

## What these rules do not do

They do not change any external system, read raw event payloads, infer intent, or decide that an incident occurred; a finding is an evidence-linked statement of what was observed and what is unknown, for a person to review.
