# CONTINUUM — Phase 3 Acceptance Record

| Field | Value |
|---|---|
| Document | PHASE3_ACCEPTANCE_RECORD.md |
| Phase | 3: Continuous Change Intelligence |
| Status | **NOT ACCEPTED.** Every fact that engineering can establish is filled in below with its evidence, and the product owner's decisions of 2026-11-13 are recorded. The cells marked **OUTSTANDING** are the only things left, and each needs a person: a real participant (section 3), or the product owner's final approval (section 7) |
| Rule | No cell marked OUTSTANDING is filled on anyone's behalf. A decision is recorded only with the product owner's words and date; the usability result only from a real session, copied unchanged, PASS or not |
| Companion documents | [PHASE3_ACCEPTANCE_REPORT.md](PHASE3_ACCEPTANCE_REPORT.md) (criterion evidence), [PHASE3_DECISIONS_FOR_APPROVAL.md](PHASE3_DECISIONS_FOR_APPROVAL.md), [PHASE3_DECISION_REGISTER.md](PHASE3_DECISION_REGISTER.md), [usability/P3_AC_09_RUNSHEET.md](usability/P3_AC_09_RUNSHEET.md), [CONNECTOR_CONTRACT_V1.md](CONNECTOR_CONTRACT_V1.md) |

## 1. The code that is proposed for merge, and that it is the code that was tested

| Item | Fact (checked 2026-11-13) |
|---|---|
| Branch proposed for merge | `phase3-completion`, worktree `ContinuumB`. **Not merged** |
| `main` | `47055c5`. It is an ancestor of `phase3-completion`, so the merge is a fast-forward (`git merge --ff-only`): no merge commit, no rewrite |
| Commit on which the final `mvn -B clean verify` ran | `352c54b` (committed 2026-11-13 19:17:46 +05:30; build finished 19:29; the application jar in `target/` was built 19:18 from it) |
| Commits after the build | `dc4787a` and the commit that added this record, the decisions page, the run sheet and the contract freeze record. **Documentation only** |
| Proof that nothing but documentation changed | `git diff --name-only 352c54b <branch head>` lists no path outside `docs/`, `README.md` and `CHANGELOG.md`; `git diff --quiet 352c54b <branch head> -- src pom.xml ops` reports the trees identical. Repeat the two commands at merge time |
| Commit graph | `main` 47055c5 ← test-support commit (benchmark re-attach). `phase3-completion`: 4ee13fb (V020, V021), 5a8bb6b (contract, register, usability tooling), 3d8af26 (audit), 352c54b (merge of `main` into the branch), then documentation commits. No force-push, reset or rewrite was used; the interrupted benchmark evidence is preserved in `docs/benchmarks/` |
| Build evidence | `mvn -B clean verify` once, on an idle machine, no source change after it: **BUILD SUCCESS, 11 min 41 s. 426 tests = 178 unit and architecture + 248 integration, 0 failures, 0 errors, 0 skipped** (recounted from the surefire and failsafe reports on 2026-11-13: 178 + 248, all passing). SpotBugs 0 bugs. Spotless clean (225 files). 24 ArchUnit rules passing. See [PHASE3_TEST_REPORT.md](PHASE3_TEST_REPORT.md) section 2 |
| Scale evidence | 9,000,000-event dry-run, run R12-C: every assertion passed, 360 of 360 slices. Two earlier runs (R12-A, R12-B) were interrupted by an infrastructure failure and are preserved as such. Not repeated. See the acceptance report P3-AC-04 and [benchmarks/](benchmarks/r12c-9m-dry-run-complete/) |

## 2. Acceptance criteria

| ID | Status | Basis |
|---|---|---|
| P3-AC-01 | COMPLETE | Acceptance report section 1 |
| P3-AC-02 | COMPLETE with stated limits (one hour, 10 tenants, one machine) | Acceptance report |
| P3-AC-03 | COMPLETE | Acceptance report |
| P3-AC-04 | COMPLETE (run R12-C; two earlier interrupted runs are infrastructure failures, not failures of the criterion) | Acceptance report, test report 6.12 |
| P3-AC-05 | COMPLETE | Acceptance report |
| P3-AC-06 | COMPLETE | Acceptance report |
| P3-AC-07 | COMPLETE | Acceptance report |
| P3-AC-08 | COMPLETE, enforced by the database; residual: both database pools in one JVM | Acceptance report |
| **P3-AC-09** | **OUTSTANDING. NOT VERIFIED** until section 3 holds a real session that passed all six criteria | Section 3 |

## 3. P3-AC-09: usability session result (OUTSTANDING)

Filled from the facilitator's completed sheet ([PHASE3_USABILITY_SESSION.md](PHASE3_USABILITY_SESSION.md) section 8) and `outcome.txt`, copied unchanged. Empty because no session has been held. Nothing is simulated.

| Item | Entry |
|---|---|
| Session held (date) | OUTSTANDING |
| Participant role (no name, no employer); has not seen the system, source or design documents | OUTSTANDING |
| Software commit and machine | OUTSTANDING |
| T0, finish, elapsed (must be under 60 minutes) | OUTSTANDING |
| Help given (every question and exact reply; only "please use the guide" is allowed) | OUTSTANDING |
| Validation errors and how each was resolved | OUTSTANDING |
| `outcome.txt` | OUTSTANDING (pasted unedited) |
| Success criteria 1 to 6 met | OUTSTANDING |
| **Outcome** | **OUTSTANDING** (PASS, FAIL or INCOMPLETE; only PASS changes P3-AC-09) |
| Changes to the guide that follow | OUTSTANDING |
| Limit of the evidence | One participant is evidence for one participant, not for every non-engineer |

## 4. Decisions (RECORDED, product owner, 2026-11-13, quoted verbatim)

Options and recommendations were in [PHASE3_DECISIONS_FOR_APPROVAL.md](PHASE3_DECISIONS_FOR_APPROVAL.md). The product owner's message of 2026-11-13 in the Phase 3 closure conversation:

> CC-1: Freeze v1 as written, with the stated limitations recorded.
> CC-2: Defer causationid.
> ADR-019: Accept.
> D-7: Accept the ADR set. ADR-007 and ADR-008 are accepted as direction only, with implementation deferred to Phase 5.

| ID | Decision | Recorded in |
|---|---|---|
| CC-1 | Freeze connector contract v1 as written, limitations recorded | Register; [CONNECTOR_CONTRACT_V1.md](CONNECTOR_CONTRACT_V1.md) section 11 |
| CC-2 | Defer `causationid` (not in v1; additive later) | Register; contract section 11 |
| ADR-019 | Accepted | Register; [ARCHITECTURE_DECISIONS.md](ARCHITECTURE_DECISIONS.md) |
| D-7 | ADR set accepted; ADR-007 and ADR-008 as direction only, implementation in Phase 5 | Register (per-ADR matrix); ARCHITECTURE_DECISIONS.md; MASTER_PRODUCT_SPEC.md |
| SR-19 closure (minor) | Not addressed by the product owner; closed by engineering, acceptance of the closure pending, blocks nothing | Register |

## 5. Connector contract v1 freeze (DONE as a decision; tag pending the merge)

| Step | State |
|---|---|
| CC-1 and CC-2 recorded | DONE (section 4) |
| Freeze record, section 11 of the contract (decisions, recorded limitations, frozen source files, compatibility rule) | DONE |
| Source files unchanged since the tested commit `352c54b` | Verified (`git diff 352c54b <head> -- src` empty) |
| Tag `connector-contract-v1` on the merge commit | OUTSTANDING, placed at the merge (section 7) |

## 6. Recommendation rule

The single recommendation **READY FOR PHASE 3 ACCEPTANCE** is given only when: section 3 holds a real, unedited session with outcome PASS; section 4 holds the product owner's own words for CC-1, CC-2, ADR-019 and D-7 (it does); the contract freeze record is completed with those answers (it is); and section 1 still holds (the tested code is the code to be merged; a re-run of the build is required if any code changed). If the session is a FAIL or INCOMPLETE, or any decision is "no", the recommendation is **NOT READY — SPECIFIC BLOCKERS REMAIN** with the exact blocker. As of this record: **NOT READY. Outstanding: section 3 (a real participant passing P3-AC-09), section 7 (the product owner's final approval), and the freeze tag at the merge.**

## 7. Approval and the actions it authorises (OUTSTANDING)

| Item | Entry |
|---|---|
| Product owner's approval of Phase 3 (their words) | OUTSTANDING |
| Date | OUTSTANDING |

Standing instruction from the product owner (2026-11-13): do not merge yet; wait for the real P3-AC-09 session and its evidence; once it passes, prepare the READY recommendation and request the explicit final approval; after approval, fast-forward merge `phase3-completion` into `main`, verify the result, and begin Phase 4 from the existing specification without expanding scope.

Only after this approval, in this order (nothing before):

1. From the `main` worktree: `git merge --ff-only phase3-completion` (verify section 1 first: the two `git diff` checks), then verify the result: `main` equals the branch head, the working tree is clean and `git diff 352c54b main -- src pom.xml ops` is empty.
2. Tag: `git tag -a connector-contract-v1 -m "Connector contract v1 frozen"` and `git tag -a phase3-accepted -m "Phase 3 accepted"` on the merge commit.
3. Update the status lines in the acceptance report, roadmap, README, changelog and the decision register to "accepted", citing the approval, in one documentation commit.
4. Begin Phase 4 from the existing Phase 4 specification ([PHASE_ROADMAP.md](PHASE_ROADMAP.md), [MASTER_PRODUCT_SPEC.md](MASTER_PRODUCT_SPEC.md)). Phase 4 has **not** been started.
