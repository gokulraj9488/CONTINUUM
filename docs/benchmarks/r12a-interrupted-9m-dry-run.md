# R12-A: the interrupted 9M run (INTERRUPTED — INFRASTRUCTURE FAILURE)

| Field | Value |
|---|---|
| Run | R12-A (label `ac04-9m`), the first run of the P3-AC-04 full-volume dry-run on the optimised code |
| Code | commit `3fc540d` (benchmarked tree), `FullVolumeDryRunIT`, 9,000,000 events, 90 days, 360 slices of 6 h, 24 at a time |
| Classification | **INTERRUPTED — INFRASTRUCTURE FAILURE.** It is neither a pass nor a product failure. No product defect was identified, no assertion was evaluated and nothing about P3-AC-04 is concluded from this run |
| History load | **Completed and valid** (see below). It is tracked separately from the dry-run and was reused by R12-B |
| Evidence | [r12a-interrupted-9m-dry-run/](r12a-interrupted-9m-dry-run/) (`SHA256SUMS.txt` lists every file; the sums are of the original files, before Git normalised line endings, so a checked-out text file may hash differently). The same applies to the `r12b` and `r12c` directories. The logs are tracked although `*.log` is ignored (force-added) |

## 1. History load (completed, 10:32 to 13:10 IST)

| | |
|---|---|
| Load time | 9,491.3 s (2 h 38 min), load-only PostgreSQL settings, reset afterwards, `CHECKPOINT` and `ANALYZE` 13.8 s |
| Stored | 14,073,562 facts (1.564 per event), 1,326,275 entities, 662,500 persons, 5,273,846 supersessions, 468,365 terminations; database 9.16 GB |

## 2. The dry-run and its interruption

| Time (IST) | Event |
|---|---|
| 13:11:31 | Dry-run started (R-ACCESS-001 version 2, [2026-08-03, 2026-11-01), 360 slices of 6 h, 24 at a time) |
| 13:17 / 13:24 / 13:30 / 13:35 | 20 / 40 / 60 / **80 of 360** slices; **896,739 evaluations** logged at the last point; 635 to 708 evaluations a second |
| 13:40:55 | Every client connection to PostgreSQL failed at the same instant (`SQLSTATE 08006`, "An I/O error occurred while sending to the backend"). PostgreSQL logged 24 "unexpected EOF on client connection with an open transaction" at 08:10:56 UTC. From then every slice failed with `CannotCreateTransactionException` (110 "Could not record FAILED audit record" lines) |
| 14:19:18 | The Docker engine had not answered `docker ps`, `docker version` or `docker inspect` since about 13:40. I shut the WSL VM down (`wsl --shutdown`) to restart Docker. **This stopped the PostgreSQL container, which the container record shows had been running until then** (finished 08:49:49 UTC, exit 255) |
| 14:19:30 | The Maven run ended: `A dry-run slice failed: TransactionSystemException` (`BUILD FAILURE`, 13,684 s) |

The last good measurement is 80 of 360 slices. Slice progress was held only in the benchmark process (not checkpointed), so those slices cannot be resumed and were evaluated again from slice 1 in R12-B.

## 3. Cause

The database server did not fail: it was running, healthy and idle when the connections dropped. The path between the benchmark JVM and the container (Docker Desktop's backend and
port mapping) stopped responding at 13:40:55 and the Docker engine API hung with it. The reason is **not established**. The host has 7.4 GB of RAM, about 0.7 GB of it free, with the Docker VM holding 3.5 GB, the benchmark JVM a 1.9 GB heap and Windows
compressing about 1.8 GB; memory pressure is a suspect and is not proven (the Windows event log recorded nothing at that time). It is an environment failure, not a CONTINUUM failure.

**A mistake of mine is part of the record.** Restarting WSL stopped a container that was still running, uncleanly. I did not need to do that before checking whether only the connection layer had failed. It did no lasting harm (section 4) because
the dry-run writes nothing live, but it is why the container exited with code 255.

## 4. Recovery of the history (before anything was changed)

1. The original container `peaceful_grothendieck` and its anonymous data volume survived. The volume (12.1 GB, 1,746 files, 227 WAL files, `postmaster.pid` present) was copied while mounted **read-only** into the volume `continuum-9m-original-backup`: 1,746 files and byte counts equal apart from directory entries, `pg_control` identical.
2. The original container was started. PostgreSQL ran crash recovery (redo from 3/1EE6990 to 3/21C3AF0, about 3 MB of WAL, then an end-of-recovery checkpoint) and accepted connections in 5 seconds.
3. Contents checked against the load record (all equal): 14,073,562 facts, 1,326,275 entities, 662,500 persons, 5,273,846 supersessions, one tenant, 6 rule versions, zero live findings, zero finding versions, zero outbox rows; the database was 9.18 GB (the 9.16 GB load figure plus the
   interrupted run's stored dry-run records: one run row, 17,346 evaluation rows and 99 audit records, all under its own run id, which do not affect the new run's queries and are counted in its "before" figures).
4. Structural integrity: `amcheck.bt_index_check` (parent/child and ordering, without the heap cross-check) over all 92 B-tree indexes of the four schemas took 70.6 s and reported nothing. A heap-cross-checking pass was started and stopped after three minutes in favour of the faster check; it reported nothing in that time and **is not claimed as done**.
   The extension was dropped afterwards. The container runs with `fsync=off` (the Testcontainers default), which is why this check was worth doing; the strongest check is below.
5. Then the new run asserted, before any evaluation, that the stored facts, entities and supersessions equal the counts the generator re-derives from its seed: 14,073,562, 1,326,275 and 5,273,846.

The container was set to `restart: unless-stopped`.

## 5. What was not lost

The 2 h 38 min history, its evidence and the interrupted run's logs. What was lost: the in-memory progress of 80 slices (about 25 minutes of evaluation).
