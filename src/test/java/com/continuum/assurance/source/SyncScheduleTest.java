package com.continuum.assurance.source;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.assurance.source.SyncSchedule.State;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class SyncScheduleTest {

  private static final Instant NOW = Instant.parse("2026-12-15T12:00:00Z");

  @Test
  void offOrUnconfiguredIsNeverDue() {
    assertThat(SyncSchedule.decide(null, null, true, null, 0, NOW).state()).isEqualTo(State.OFF);
    assertThat(SyncSchedule.decide(0, NOW, true, null, 0, NOW).state()).isEqualTo(State.OFF);
    assertThat(SyncSchedule.decide(6, NOW, false, null, 0, NOW).state())
        .isEqualTo(State.NOT_CONFIGURED);
  }

  @Test
  void neverFetchedIsDueAtOnce() {
    assertThat(SyncSchedule.decide(6, NOW, true, null, 0, NOW).state()).isEqualTo(State.DUE);
  }

  @Test
  void aSuccessWaitsForTheInterval() {
    Instant last = NOW.minus(Duration.ofHours(5));
    var waiting = SyncSchedule.decide(6, NOW.minus(Duration.ofDays(1)), true, last, 0, NOW);
    assertThat(waiting.state()).isEqualTo(State.WAITING);
    assertThat(waiting.nextDueAt()).isEqualTo(last.plus(Duration.ofHours(6)));
    var due =
        SyncSchedule.decide(
            6, NOW.minus(Duration.ofDays(1)), true, NOW.minus(Duration.ofHours(6)), 0, NOW);
    assertThat(due.state()).isEqualTo(State.DUE);
  }

  @Test
  void aFailureIsRetriedSoonerWithBackOffButNeverLaterThanTheInterval() {
    Instant setAt = NOW.minus(Duration.ofDays(2));
    // 1 failure: 15 minutes
    assertThat(
            SyncSchedule.decide(24, setAt, true, NOW.minus(Duration.ofMinutes(14)), 1, NOW).state())
        .isEqualTo(State.WAITING);
    assertThat(
            SyncSchedule.decide(24, setAt, true, NOW.minus(Duration.ofMinutes(16)), 1, NOW).state())
        .isEqualTo(State.DUE);
    // 3 failures: 60 minutes
    assertThat(
            SyncSchedule.decide(24, setAt, true, NOW.minus(Duration.ofMinutes(59)), 3, NOW).state())
        .isEqualTo(State.WAITING);
    // back-off is capped by a short interval (1 hour interval, 4 failures would be 120 minutes)
    assertThat(
            SyncSchedule.decide(1, setAt, true, NOW.minus(Duration.ofMinutes(61)), 4, NOW).state())
        .isEqualTo(State.DUE);
  }

  @Test
  void repeatedFailuresPauseUntilTheScheduleIsSavedAgainOrSomeoneSucceeds() {
    Instant setAt = NOW.minus(Duration.ofDays(2));
    Instant last = NOW.minus(Duration.ofDays(1));
    assertThat(SyncSchedule.decide(6, setAt, true, last, 5, NOW).state()).isEqualTo(State.PAUSED);
    // Saving the schedule again (after the last failure) resumes it.
    assertThat(SyncSchedule.decide(6, NOW.minus(Duration.ofHours(1)), true, last, 5, NOW).state())
        .isNotEqualTo(State.PAUSED);
    // A manual success resets the count.
    assertThat(SyncSchedule.decide(6, setAt, true, last, 0, NOW).state()).isEqualTo(State.DUE);
  }
}
