package com.continuum.assurance.source;

import java.time.Duration;
import java.time.Instant;

/**
 * When a scheduled synchronisation of a source is due (AP3-R5c, ADR-032). Pure and deterministic:
 * the decision depends only on its inputs, so it is tested with a fixed clock.
 *
 * <ul>
 *   <li>Off (interval 0, or no schedule), or not configured: never due.
 *   <li>Never fetched: due at once.
 *   <li>After a success: due when the interval has passed since that fetch completed.
 *   <li>After a failure: retried sooner, with exponential back-off (15, 30, 60 minutes ...) but
 *       never later than the interval.
 *   <li>After {@link #MAX_CONSECUTIVE_FAILURES} failures in a row the schedule pauses; it resumes
 *       when someone succeeds by hand or saves the schedule again. It never retries in a tight
 *       loop, and a failure never produces a snapshot.
 * </ul>
 */
public final class SyncSchedule {

  public static final int MAX_CONSECUTIVE_FAILURES = 5;
  public static final Duration RETRY_BASE = Duration.ofMinutes(15);

  public enum State {
    OFF,
    NOT_CONFIGURED,
    DUE,
    WAITING,
    PAUSED
  }

  /** The decision and, when waiting, the time it becomes due. */
  public record Decision(State state, Instant nextDueAt) {}

  private SyncSchedule() {}

  /**
   * @param intervalHours the saved interval (0 = off), or null when none was ever saved
   * @param scheduleSetAt when the schedule was last saved
   * @param configured whether a directory is configured
   * @param lastFetchAt completion time of the most recent attempt, or null if none
   * @param consecutiveFailures failed attempts in a row, newest first
   */
  public static Decision decide(
      Integer intervalHours,
      Instant scheduleSetAt,
      boolean configured,
      Instant lastFetchAt,
      int consecutiveFailures,
      Instant now) {
    if (intervalHours == null || intervalHours <= 0) {
      return new Decision(State.OFF, null);
    }
    if (!configured) {
      return new Decision(State.NOT_CONFIGURED, null);
    }
    if (lastFetchAt == null) {
      return new Decision(State.DUE, now);
    }
    Duration interval = Duration.ofHours(intervalHours);
    if (consecutiveFailures >= MAX_CONSECUTIVE_FAILURES
        && scheduleSetAt != null
        && !lastFetchAt.isBefore(scheduleSetAt)) {
      return new Decision(State.PAUSED, null);
    }
    Duration delay = interval;
    if (consecutiveFailures > 0) {
      long factor = 1L << Math.min(consecutiveFailures - 1, 10);
      Duration backoff = RETRY_BASE.multipliedBy(factor);
      delay = backoff.compareTo(interval) < 0 ? backoff : interval;
    }
    Instant due = lastFetchAt.plus(delay);
    return now.isBefore(due) ? new Decision(State.WAITING, due) : new Decision(State.DUE, due);
  }
}
