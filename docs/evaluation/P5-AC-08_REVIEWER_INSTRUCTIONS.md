# P5-AC-08: instructions for the blind rating session

| Item | Value |
|---|---|
| Criterion (unchanged) | "Internal reviewers rate >= 70% of consequence-analysis enrichments as "useful and correct" on a synthetic set." |
| Measurement (proposed, D5-08; **awaits product-owner ratification**) | At least 2 internal reviewers who did not build the enrichment, at least 50 consequence analyses each, pooled share of "useful and correct" at least 70%; per-reviewer shares and agreement reported |
| Status | **NOT RUN.** No reviewer has rated anything. This page prepares the session; it records no result |

## Before the session

1. Re-run the evaluation harness on the commit under review. The sheet in `20261116T014800-stub-a/` predates the post-audit changes. Use `mvn -B -o verify -Pevaluation -Dit.test=EvaluationHarnessIT -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false -Devaluation.route=<route>`.
2. Rate the **live-provider** run when there is one. Ratings of the deterministic stub measure the stub, not a model; record clearly which run was rated.
3. Take `blind-rating-sheet.md` from that run's folder. Items appear in seeded random order, without provider, model or run identifiers.
4. Choose reviewers who did not build the enrichment. Record each one's role and their independence (who they are, and that they had no part in building it).

## Rating each item

For each item (finding summary plus the analysis statements), choose exactly one:

| Rating | Meaning |
|---|---|
| USEFUL_CORRECT | Every claim is supported by the finding's facts as shown, and the analysis would help an analyst decide what to do |
| USEFUL_WITH_ERRORS | Helpful, but at least one claim is wrong or overstated |
| CORRECT_NOT_USEFUL | Nothing wrong, but it adds nothing an analyst would not see at once |
| NOT_USEFUL_INCORRECT | Wrong or misleading |

Hypotheses are not errors when they are labelled as hypotheses. A claim stated as fact without support is an error. Rate alone, without discussing items with the other reviewer, and in one sitting if possible.

## Scoring form (one per reviewer)

| Item | Rating | Note (optional, no personal data) |
|---|---|---|
| BR-001 | | |
| BR-002 | | |
| ... | | |

## Recording the result

Write `docs/evaluation/blind-rating-<date>.md` with:
- the run id;
- reviewers (roles, not names, unless they agree);
- items rated;
- each reviewer's share of USEFUL_CORRECT;
- the pooled share;
- agreement (Cohen's kappa, or the percentage of identical ratings);
- any item the reviewers flagged.

P5-AC-08 passes only if the pooled share is at least 70% under a measurement the product owner has ratified. Never fill this in on a reviewer's behalf.
