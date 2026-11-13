# CONTINUUM — Follow-up Engineering Task: Durable Dry-run Checkpointing

| Field | Value |
|---|---|
| Document | PHASE3_FUTURE_DRYRUN_CHECKPOINTING_TASK.md |
| Status | **Recorded, not started.** It is deliberately not part of the P3-AC-04 benchmark: an untested redesign must not be folded into the run that is meant to prove the criterion |
| Raised by | The interrupted 9M run (section 6.12 of the test report; [benchmarks/r12a-interrupted-9m-dry-run.md](benchmarks/r12a-interrupted-9m-dry-run.md)) |
| Priority | Pilot readiness (category 3). Not a Phase 3 acceptance blocker |

## Why

A sliced dry-run is a set of independent, audited commands (one per time slice). Each slice's evaluations are stored under the run, but **which slices
completed is held only in the memory of the calling process**. When the process or its database connection is lost, the run is lost with it:
the interrupted 9M run completed at least 80 of 360 slices (896,739 evaluations logged) and had to start again from slice 1, because nothing recorded that the
first slices were finished. A dry-run at the agreed volume takes hours, so a restart from nothing is an expensive failure mode.

## Scope of the task

1. A durable run record: a run has a status (`RUNNING`, `PAUSED`, `FAILED`, `COMPLETE`), the planned slice list (start, end, slice length) and one row per slice with its own status, evaluation count and result hash.
2. A slice is marked complete **in the same transaction** that stores its evaluations, so a slice is either fully recorded or not at all. No slice may be counted twice.
3. Resume: a new command takes an existing run and evaluates only the slices that are not complete. The final report is assembled from the stored slice results and must be **identical** to an uninterrupted run (same evaluations, outcomes, result hashes and report hash).
4. Failure handling: a slice that fails is retried a bounded number of times with backoff; a connection loss pauses the run instead of failing every slice. Pause, resume and cancel are audited commands.
5. Determinism and zero live mutation are unchanged and must be asserted again on a resumed run (a run interrupted at an arbitrary slice and resumed equals the uninterrupted run).
6. Rule version, window, slice length and the database state the run reads (for example a high-water mark of recorded time) are part of the run record, so a resume refuses to continue against a changed input.

## Acceptance for this task

* Tests with a real PostgreSQL: interrupt at slice N (kill the worker mid-slice), resume, and compare with an uninterrupted run; an injected failure inside a slice leaves no partial slice; two resumers cannot evaluate the same slice twice.
* No change to the evaluation read path or to rule semantics.
* A benchmark showing the overhead of the checkpoint rows at 1M events is small relative to the evaluation time.

## Not in scope

Distributing a run across several application instances, and changing how rules are evaluated.
