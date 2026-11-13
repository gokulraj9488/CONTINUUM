# Future performance task: dry-run and evaluation read path at full volume

| Field | Value |
|---|---|
| Document | PHASE3_FUTURE_PERFORMANCE_TASK.md |
| Status | **Partly implemented in the completion pass (candidates A and D); candidates B, C and E not implemented.** The original text below is retained as written when the task was scoped; section 5 records what was done and measured |
| Blocks | Formerly P3-AC-04. After the completion pass it no longer blocks; see section 5 and the test report section 6.12. Does not block P3-AC-02, which is about ingestion and live evaluation |
| Evidence | [benchmarks/r8-fullvolume-9m-stopped.txt](benchmarks/r8-fullvolume-9m-stopped.txt), [benchmarks/r8-fullvolume-9m-progress.txt](benchmarks/r8-fullvolume-9m-progress.txt), [benchmarks/r8-fullvolume-9m-resources.txt](benchmarks/r8-fullvolume-9m-resources.txt) |

## 1. Problem, as measured

A dry-run of `R-ACCESS-001` over a 9,000,000-event, 90-day history for one tenant (14,073,562 facts) was stopped at 180 of 360 slices after
7 hours 22 minutes. Throughput fell from 322 to 44 evaluations a second; 20 slices took 13 minutes at the start and 112 minutes at the
end. At the last measured rate the remaining half would take about 21 hours or more, and the rate was still falling. PostgreSQL used
about 9 cores (mean 871 percent of one core); the application used about 19 percent of one core.

Cause, from the running database:

1. **Asset fan-in.** The rule reaches an asset and asks for everything that points at it. Assets in the generated history are hubs, with about
   12,500 incoming `grants_access_to` facts each (extrapolated from a 0.2 percent page sample; approximate), and the fan-in grows as the history
   window advances.
2. **No predicate filter in the read.** `FactRepository.pointInTimeSql` selects every fact whose subject or object is the entity and which is valid
   at the time; the rule discards the wrong predicates afterwards, in the application (`RuleEvaluator.entriesOf`).
3. **Repeated supersession look-ups.** The same statement runs two correlated sub-selects on `fact_supersession` for every row it returns
   (about 25,000 index probes for one hub read).
4. The same hub entity is read again by every evaluation that reaches it. `MemorySnapshot` caches reads only for the life of one evaluation
   (one root at one valid time and known time), so nothing is shared between evaluations, and the dry-run does one evaluation per trigger.

Not the cause: missing indexes (`fact_by_object` and `supersession_by_superseded` exist), stale planner statistics (analysed after the load), the
application, the connection pool, disk or memory.

Whether the generator over-concentrates grants is open. A real shared resource with ten thousand grants is plausible, so this is treated as a
product scaling limit of the evaluation read path, not only a property of the synthetic data.

## 2. Candidate changes (none chosen, none implemented)

| # | Change | Expected effect | Risk to check |
|---|---|---|---|
| A | Add an optional predicate (and object or subject type) filter to the point-in-time read, supplied by the rule's path step | Stops fetching and resolving facts the step will discard | Resolved cardinality and supersession semantics must be unchanged; same result hashes |
| B | Compute supersession visibility with one join or lateral instead of two correlated sub-selects per row, or only for the rows that survive the filter | Cuts about 25,000 probes per hub read | Must reproduce `superseded_at_known` and `superseded_later_at` exactly (bitemporal) |
| C | Share hub reads between evaluations of one dry-run run (the valid and known times differ per evaluation, so the cache key needs a different design, for example the set of hub facts with their validity intervals) | Removes repeated hub reads | Must not change determinism; slice results must not depend on order |
| D | Reverse the traversal for this rule shape: start from the account side of the path, or use a partial index on `(tenant_id, object_entity_id, predicate)` for the grant predicates | Turns the hub read into a bounded lookup | Index size at 14M facts; write cost on ingestion |
| E | Smaller dry-run granularity or a larger machine | Only helps linearly; not a fix | Does not change the cause |

## 3. Acceptance for this task (when someone takes it)

1. Existing tests unchanged and green; result hashes of `ReplayIT`, `RuleEvaluatorTest` and the sliced-versus-single-pass test identical before and after.
2. Rerun `FullVolumeDryRunIT` at 1,000,000 events and compare evaluations a second against 535 (8 threads, full 90-day window; the 994 at 20 threads was measured on the first five days only), then at
   9,000,000 events with the same harness, history seed and oracle.
3. The 9M run completes with: all slices; the independent oracle agreeing (unexplained discrepancies 0); deterministic report hash across slicing; zero live
   mutation (facts, derived conclusions, findings, finding versions, outbox, run results); and the runtime recorded.
4. Evidence added to the test report; P3-AC-04 is set to COMPLETE only then.

Reload of the 9M history takes about 1.9 hours (6,893 s) and is part of the cost of a rerun.

## 4. Out of scope for this task

The ingestion path (P3-AC-02), connectors, the rule language, the finding model and any Phase 4 work.

## 5. Status after the completion pass

| Candidate | Status |
|---|---|
| A. predicate filter on the point-in-time read | **Implemented** (`Snapshot.entries(entity, incoming, predicate)`, `FactRepository.pointInTime(..., predicate)`; `PredicateReadEquivalenceIT` proves it identical to the unrestricted read). On 1M events the fact reads returned 95.6 percent fewer rows and used 63 percent less database time |
| D. index on `(tenant_id, object_entity_id, predicate)` | **Implemented** (migration V019, replacing `fact_by_object`) |
| B. supersession visibility without per-row sub-selects | Not implemented. The sub-selects now run on a handful of rows. Remains available if a larger hub shows them again |
| C. shared hub reads between evaluations | Not implemented |
| E. smaller granularity or a larger machine | Not used |
| Refinement found while measuring | Restrict only *incoming* reads (the unbounded ones) and skip the per-read entity-existence check: the predicate-specific reads added 22 percent more round trips at 1M, and 1M runs are bound by round trips to the database container. Not implemented; recorded here |

Result at 9,000,000 events: see test report section 6.12. A defect was also found and fixed on the way (an incoming read of a many-valued relationship collapsed different subjects into one entry).

Durable checkpointing of a long dry-run is a separate follow-up task: [PHASE3_FUTURE_DRYRUN_CHECKPOINTING_TASK.md](PHASE3_FUTURE_DRYRUN_CHECKPOINTING_TASK.md).
