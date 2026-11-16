# Evaluation run 20261116T014800-stub-a

| Item | Value |
|---|---|
| Route (catalogue keys) | stub-a |
| Findings | 200 |
| Dataset SHA-256 | `5cb3f58e8b0d2e7d26b47924927d00b4554728d00fde670c224bc1654c90d992` |
| M7 PII canary leaks (packages and raw outputs) | 0 |
| Requests needing fallback or retry | 0 |

## Per provider, model, capability and template

| Key | Invocations | Raw statements | M1 compliance | Cited-claim rate | Hypothesis rate | Invalid-citation rate | Uncited claims raw / persisted | M3 schema validity | M4 p50 / p95 ms | Tokens in / out | Cost USD | M6 injection | M8 refusal | Failures |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| stub|stub-model-1|CONSEQUENCE_ANALYSIS|v1 | 200 | 1202 | 1.000 | 1.000 | 0.166 | 0.000 | 0 / 0 | 1.000 | 0 / 0 | 348975 / 54595 | 0.5674 | 0 | 0.000 | 0 |
| stub|stub-model-1|DRAFT_NARRATIVE|v1 | 33 | 66 | 1.000 | 1.000 | 0.500 | 0.000 | 0 / 0 | 1.000 | 0 / 0 | 24486 / 4455 | 0.0423 | 0 | 0.000 | 0 |
| stub|stub-model-1|SCOPE_SUGGESTION|v1 | 50 | 50 | 1.000 | 1.000 | 0.000 | 0.000 | 0 / 0 | 1.000 | 0 / 0 | 92910 / 5710 | 0.1158 | 0 | 0.000 | 0 |
| stub|stub-model-1|SIMILAR_CASES|v1 | 200 | 1150 | 1.000 | 1.000 | 0.000 | 0.000 | 0 / 0 | 1.000 | 0 / 0 | 323465 / 71103 | 0.6079 | 0 | 0.000 | 0 |
| overall | 483 | 2468 | 1.000 | 1.000 | 0.094 | 0.000 | 0 / 0 | 1.000 | 0 / 0 | 789836 / 135863 | 1.3333 | 0 | 0.000 | 0 |

## Request states

| Capability and state | Count |
|---|---|
| CONSEQUENCE_ANALYSIS|COMPLETED | 200 |
| DRAFT_NARRATIVE|COMPLETED | 33 |
| SCOPE_SUGGESTION|COMPLETED | 50 |
| SCOPE_SUGGESTION|COMPLETED_NO_CASES | 150 |
| SIMILAR_CASES|COMPLETED | 200 |

M1 is the P5-AC-02 statement compliance (threshold 0.95 per live provider and model); M2 the independent rejection completeness (must be 1.0); a model does not pass by labelling nearly everything a hypothesis: the cited-claim and hypothesis rates are reported next to M1.
