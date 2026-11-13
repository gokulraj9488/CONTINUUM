# CONTINUUM — Rule Authoring Guide

| Field | Value |
|---|---|
| Document | RULE_AUTHORING_GUIDE.md |
| Audience | A compliance, risk or operations specialist who is **not** an engineer, with a signed-in API client (for example Postman or a command line) and a token that allows `rule.author` and `rule.activate` |
| Purpose | Create, test and switch on a simple rule using this document alone |
| Status | Written for acceptance criterion P3-AC-09. **No usability session has been run; the criterion was waived by the product owner on 2026-11-14, so non-engineer usability is unverified.** See [PHASE3_USABILITY_SESSION.md](PHASE3_USABILITY_SESSION.md) |

A **rule** tells CONTINUUM what to watch for. When something changes in your organisation's memory (for example, a
person's employment status), CONTINUUM checks your rules. If a rule's conditions are met, CONTINUUM records a **finding**:
a statement of what it saw, which facts support it, and what it does not know. A finding is not an investigation and
CONTINUUM never changes anything in another system.

## 1. What a rule is made of

A rule is a small document with six parts. Nothing you write is ever run as code; CONTINUUM only checks the document
against a fixed list of allowed building blocks.

| Part | What it says | Example |
|---|---|---|
| `ruleKey` | A short name that stays the same across versions | `R-LEAVER-ACCESS` |
| `rootType` | The kind of thing a finding is about | `PERSON` |
| `triggers` | Which new facts make CONTINUUM check this rule | "when a person's `employment_status` is recorded" |
| `conditions` | What must be true, all of it, for the rule to match | "status is TERMINATED" and "holds an enabled account" |
| `output` | What the finding is called and how severe it is | `ACCESS_NOT_REVOKED`, severity `HIGH` |
| `freshness` (optional) | How old an observation may be before the finding says it may be out of date | `enabled`: 24 hours |

## 2. Entity types, facts and relationships you can use

Entity types: `PERSON`, `IDENTITY_ACCOUNT`, `ASSET`, `VENDOR`, `ORGANISATIONAL_UNIT`, `OBLIGATION`, `POLICY`, `CONTROL`,
`RISK`, `INCIDENT`, `ASSESSMENT`, `EVIDENCE`.

Facts (attributes) include: on a person `employment_status`, `employment_end`, `employment_type`; on an account `enabled`,
`privileged`, `last_login`; on a vendor `contract_end`, `risk_tier`; on an asset `criticality`.

Relationships include: person `holds` account; account `grants_access_to` asset; control `protects` asset; control
`mitigates` risk; control `implements` policy; policy `satisfies` obligation; control `control_owner` person; asset
`provided_by` vendor.

## 3. The building blocks of `conditions`

Every condition is an object with an `op`. Conditions are checked in order, and all must hold.

### `fact`: test a value

```json
{"op": "fact", "entity": "root", "predicate": "employment_status", "test": {"eq": "TERMINATED"}}
```

`entity` is `root` (the thing the finding is about) or the name of a set you created earlier. The test is exactly one of
`eq`, `neq`, `in` (a list of values), `exists`, `absent`, `before` or `after` (with the value `EVALUATION_TIME`, for dates).
Add `"quantifier": "any"` (default), `"all"` or `"none"` when the entity is a set. Add `"unknownIfMissing": true` when a
missing fact should make the result "unknown" instead of "no match". Add `"bind": "name"` to keep the entities that passed.

### `related`: follow a relationship

```json
{"op": "related", "bind": "accounts", "from": "root", "predicate": "holds", "direction": "out"}
```

`direction` is `out` (from the thing to what it points at) or `in` (the other way). The result is a set you can name with
`bind` and use in later conditions. With `"quantifier": "none"` the condition holds only when there are no such
relationships, and no `bind` is needed.

### `time`: wait for a period

```json
{"op": "time", "entity": "root", "predicate": "employment_status", "field": "validFrom", "elapsedAtLeast": "PT48H"}
```

True once the stated time has passed since the fact began. `PT48H` means 48 hours; `P7D` means 7 days. CONTINUUM
schedules the check for you; no new event is needed.

### `function`: a named check written by engineers

```json
{"op": "function", "name": "entity_resolution_review_required", "version": "1"}
```

You can only call functions that exist. Today there is one. Ask an engineer if you need another.

## 4. Naming the finding and its severity

```json
"output": {
  "findingType": "ACCESS_NOT_REVOKED",
  "severity": {"base": "HIGH",
               "escalate": [{"entity": "enabledAccounts", "predicate": "privileged", "eq": true, "to": "CRITICAL"}]},
  "affected": ["root", "enabledAccounts"],
  "consequence": [
    {"name": "assets", "from": "enabledAccounts", "predicate": "grants_access_to", "direction": "out",
     "unknownIfEmpty": "NO_ASSET_LINKED"}
  ]
}
```

`severity.base` is `LOW`, `MEDIUM`, `HIGH` or `CRITICAL`. `escalate` raises it when a condition is met. `affected` lists
the names whose members the finding is about. `consequence` follows more relationships to show what is **linked**, for
example which controls protect an asset. Linked is not the same as caused: a finding only says things are connected.
`unknownIfEmpty` makes the finding say so when nothing is found.

## 5. Worked example: a complete simple rule

"Tell me when a contractor's contract ends but they still hold an enabled account."

```json
{
  "ruleKey": "R-CONTRACTOR-ACCESS",
  "title": "Contractor has left but still holds an enabled account",
  "rootType": "PERSON",
  "triggers": [
    {"predicate": "employment_status", "root": "self"},
    {"predicate": "enabled", "root": {"via": "holds", "direction": "in"}}
  ],
  "conditions": [
    {"op": "fact", "entity": "root", "predicate": "employment_type", "test": {"eq": "CONTRACTOR"}},
    {"op": "fact", "entity": "root", "predicate": "employment_status", "test": {"eq": "TERMINATED"}},
    {"op": "related", "bind": "accounts", "from": "root", "predicate": "holds", "direction": "out"},
    {"op": "fact", "bind": "enabledAccounts", "entity": "accounts", "predicate": "enabled", "test": {"eq": true}}
  ],
  "output": {
    "findingType": "CONTRACTOR_ACCESS_NOT_REVOKED",
    "severity": {"base": "MEDIUM"},
    "affected": ["root", "enabledAccounts"]
  }
}
```

## 6. Step by step

1. **Write the document** in a file, for example `rule.json`.
2. **Create a version.** `POST /api/v1/intelligence/rules` with the document as the body. A version is created, numbered 1,
   and is **inactive**. If the document is not valid you receive a message that names the problem and where it is, for
   example `conditions[1].entity: 'accountz' is not defined before it is used`. Fix it and try again. Each success adds a
   new version; earlier versions are never changed.
3. **Test it without effect.** `POST /api/v1/intelligence/runs/dry-run` with `{"ruleKey": "R-CONTRACTOR-ACCESS",
   "version": 1, "from": "2026-01-01T00:00:00Z", "to": "2026-12-31T00:00:00Z"}` (dates are explained below). The report says how many times the rule was checked, how many
   findings it **would** have produced and examples. A dry-run creates nothing and changes nothing.
4. **Switch it on.** `POST /api/v1/intelligence/rules/R-CONTRACTOR-ACCESS/versions/1/activation`. From that moment new
   facts are checked. Activating a newer version replaces the older one.
5. **Look at findings.** `GET /api/v1/intelligence/findings?ruleKey=R-CONTRACTOR-ACCESS`, then
   `GET /api/v1/intelligence/findings/{id}` to see every version, the facts used, the relationships followed, what is
   unknown and how fresh the information is.
6. **Switch it off.** `POST /api/v1/intelligence/rules/R-CONTRACTOR-ACCESS/deactivation`. History is kept.

To change a rule, create a new version, dry-run it, and activate it.

### Writing dates and times

Dates and times are written like `2026-03-01T00:00:00Z` (year, month, day, `T`, hour, minute, second, and `Z` for UTC). A dry-run needs a `from` and a
`to` written that way. Choose a window that is wide enough to contain the events you care about (for example, the last two months); a window that
misses them gives a report of zero.

### Reading the dry-run report

| Field in the report | What it tells you |
|---|---|
| `evaluations` | How many times the rule was checked over the window |
| `outcomes` | How many of those checks `MATCH` (the rule applies), `NO_MATCH`, or were `INDETERMINATE` (something needed was not known) |
| `wouldCreateFindings` | How many findings switching the rule on **would** have produced |
| `alreadyHaveALiveFinding` | How many of those the system already reports (for example through another rule) |
| `sample` | Examples: which person (`rootEntityId`) and how severe |
| `unknownCounts` | What the system could not tell, for example that no asset is linked |
| `truncated` | `true` means the window was too big to check completely; use a smaller one |
| `liveFindingVersionsBefore` and `liveFindingVersionsAfter` | The same number: proof that the dry-run changed nothing |

## 7. Common problems

| You see | It means | Fix |
|---|---|---|
| `RULE_INVALID ... unknown operation` | `op` is not `fact`, `related`, `time` or `function` | Use one of the four |
| `... is not defined before it is used` | You used a name before creating it | Create the set with `related` or `fact` (with `bind`) first |
| `... unknown property 'xyz'` | A word that is not part of the language | Remove it; check spelling |
| `... exactly one of eq, neq, in ...` | A `test` has more or fewer than one test | Keep one |
| `... must be an ISO-8601 duration` | A time was not written like `PT24H` or `P7D` | Use that form |
| The rule is active but nothing appears | No new fact has triggered it yet, or the conditions are not met | Dry-run over a window that contains the facts you expect |

## 8. What a rule cannot do

It cannot run code, loop, read raw event data, change anything in another system, or call a function that does not exist.
That is deliberate: every result must be explainable and repeatable.
