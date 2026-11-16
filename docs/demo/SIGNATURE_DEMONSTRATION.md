# CONTINUUM: signature demonstration

A deterministic transcript of the signature use case, produced by `DeterministicDemonstrationIT` on real PostgreSQL with a fixed clock and the synthetic HRIS and identity provider. AI enrichment runs on the deterministic in-process stub model (no provider is called, so the transcript is reproducible; a live-provider run is recorded separately and is not deterministic). Identifiers are replaced by stable aliases (`id-1`, `id-2`, ...); the same scenario run twice, in two tenants, gives this exact text.

## The scenario

1. The HR system reports that a person left (2026-03-10 17:00 UTC). Their identity-provider account is still enabled, so the rule `R-ACCESS-001` produces a finding.
2. An analyst opens an investigation from the finding, with an owner, a scope and a verification requirement: *the provider must report the account disabled* (read-back, not by the claimant).
3. The IAM administrator is asked to disable the account and **claims** to have done it. The provider still reports it enabled, so verification fails, the action reopens and the administrator is told.
4. The account is really disabled. The administrator claims again; verification now succeeds with an evidence snapshot, and only then can the investigation be closed as resolved.
5. After the finding was recorded, and without delaying it, the AI actor produced a consequence analysis: advisory, cited statements that a person reads and rates. It changed nothing.

## AI consequence analysis of the finding (AI-generated, advisory)

Provenance: provider `stub`, model `stub-model-1`, template `consequence-analysis` v1, context package `sha256:2e975bdfd6f1...`. Statements in the raw output: 4; kept after citation validation: 4; rejected: 0. Severity of the finding before and after: unchanged (the AI cannot change it).

| Id | Kind | Topic | Statement | Cites |
|---|---|---|---|---|
| S1 | CLAIM | ACCESS_REACH | ACCOUNT(X1) is recorded with enabled = true (F2). | F2 |
| S2 | CLAIM | PRIVILEGE | ACCOUNT(X1) is recorded with privileged = false (F3). | F3 |
| S3 | CLAIM | EXPOSURE_WINDOW | PERSON(X2) has employment status TERMINATED recorded from 2026-03-10T17:00:00Z (F4). | F4 |
| S4 | HYPOTHESIS | CAUSE | A leaver notification may not have reached the team that disables accounts. |  |

Unknowns stated by the model:
- No asset reachable by the affected account is recorded.
- No control that protects the reachable assets is recorded.
- No obligation satisfied through the linked controls is recorded.
- No risk mitigated by the linked controls is recorded.

## What memory said at each step

- Memory after the investigation is opened (account enabled in the identity provider): `enabled=true`
- Memory right after the first claim: the claim changed nothing: `enabled=true`
- Memory after verification read the provider back (still enabled): `enabled=true`
- Memory after the provider reports the account disabled: `enabled=false`

## Timeline of the investigation

| Time (UTC) | Who | Event | Detail |
|---|---|---|---|
| 2026-03-10T18:00:00Z | analyst | CREATED | {"findingId":"id-1"} |
| 2026-03-10T18:00:00Z | analyst | OWNER_ASSIGNED | {"ownerId":"id-2"} |
| 2026-03-10T18:00:00Z | analyst | STATE_CHANGED | {"to":"OPEN","from":"PROPOSED","reason":"owner assigned"} |
| 2026-03-10T18:00:00Z | analyst | STATE_CHANGED | {"to":"INVESTIGATING","from":"OPEN","reason":"analysis started"} |
| 2026-03-10T18:00:00Z | analyst | ACTION_REQUESTED | {"actionId":"id-3","impactClass":"MEDIUM"} |
| 2026-03-10T18:00:00Z | analyst | STATE_CHANGED | {"to":"AWAITING_ACTION","from":"INVESTIGATING","reason":"action requested"} |
| 2026-03-10T18:00:00Z | analyst | VERIFICATION_REQUIREMENT_DEFINED | {"method":"CONNECTOR_READBACK","required":true,"requirementId":"id-4"} |
| 2026-03-10T19:00:00Z | iam-admin | ACTION_CLAIMED | {"basis":"ASSERTED","claimId":"id-5","actionId":"id-3"} |
| 2026-03-10T19:00:00Z | iam-admin | STATE_CHANGED | {"to":"ACTION_CLAIMED","from":"AWAITING_ACTION","reason":"all actions claimed"} |
| 2026-03-10T19:00:00Z | iam-admin | STATE_CHANGED | {"to":"AWAITING_VERIFICATION","from":"ACTION_CLAIMED","reason":"verification scheduled"} |
| 2026-03-10T19:00:00Z | system-process | VERIFICATION_FAILED | {"method":"CONNECTOR_READBACK","attempt":1,"requirementId":"id-4"} |
| 2026-03-10T19:00:00Z | system-process | ACTION_REOPENED | {"actionId":"id-3"} |
| 2026-03-10T19:00:00Z | system-process | STATE_CHANGED | {"to":"AWAITING_ACTION","from":"AWAITING_VERIFICATION","reason":"verification failed; action reopened"} |
| 2026-03-10T21:05:00Z | iam-admin | ACTION_CLAIMED | {"basis":"ASSERTED","claimId":"id-6","actionId":"id-3"} |
| 2026-03-10T21:05:00Z | iam-admin | STATE_CHANGED | {"to":"ACTION_CLAIMED","from":"AWAITING_ACTION","reason":"all actions claimed"} |
| 2026-03-10T21:05:00Z | iam-admin | STATE_CHANGED | {"to":"AWAITING_VERIFICATION","from":"ACTION_CLAIMED","reason":"verification scheduled"} |
| 2026-03-10T21:05:00Z | system-process | VERIFICATION_VERIFIED | {"method":"CONNECTOR_READBACK","attempt":2,"requirementId":"id-4"} |
| 2026-03-10T21:05:00Z | system-process | STATE_CHANGED | {"to":"VERIFIED","from":"AWAITING_VERIFICATION","reason":"all required verifications verified"} |
| 2026-03-10T22:00:00Z | analyst | STATE_CHANGED | {"to":"CLOSED","from":"VERIFIED","reason":"Account disabled and verified","outcome":"RESOLVED_VERIFIED"} |
| 2026-03-10T22:00:00Z | analyst | OUTCOME_RECORDED | {"kind":"RESOLVED_VERIFIED","outcomeId":"id-7"} |

## Verification attempts

| Attempt | Time (UTC) | Source | Result | Observed | Reason |
|---|---|---|---|---|---|
| 1 | 2026-03-10T19:00:00Z | connector:idp | FAILED | enabled=true | PREDICATE_NOT_SATISFIED |
| 2 | 2026-03-10T21:05:00Z | connector:idp | VERIFIED | enabled=false |  |

## The closure

State: **CLOSED**, outcome **RESOLVED_VERIFIED**.

Closing as resolved before the second attempt was refused by the system and audited as `REJECTED` (see the audit trail).

## The audit trail of the investigation and enrichment commands

| Command | Outcome | Actor |
|---|---|---|
| enrichment.finding.trigger | SUCCESS | ai-system |
| enrichment.invoke.prepare | SUCCESS | ai-system |
| enrichment.invoke.complete | SUCCESS | ai-system |
| enrichment.invoke.prepare | SUCCESS | ai-system |
| enrichment.invoke.prepare | SUCCESS | ai-system |
| investigation.create | SUCCESS | analyst |
| investigation.start | SUCCESS | analyst |
| investigation.action.request | SUCCESS | analyst |
| investigation.verification.define | SUCCESS | analyst |
| investigation.action.claim | SUCCESS | iam-admin |
| investigation.verification.run.system | SUCCESS | system-process |
| enrichment.finding.trigger | SUCCESS | ai-system |
| investigation.close | REJECTED | analyst |
| investigation.action.claim | SUCCESS | iam-admin |
| investigation.verification.run.system | SUCCESS | system-process |
| enrichment.finding.trigger | SUCCESS | ai-system |
| investigation.close | SUCCESS | analyst |

The audit hash chain validates: **true**.
