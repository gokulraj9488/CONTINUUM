package com.continuum.platform.ai.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.ai.AiProperties;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** Section 5.6: open after repeated failures, half-open after the open period, one probe. */
class CircuitBreakersTest {

  private final CircuitBreakers circuits =
      new CircuitBreakers(
          new AiProperties.Circuit(5, 20, 0.5, Duration.ofMinutes(2), Duration.ofSeconds(60)));
  private final Instant t0 = Instant.parse("2026-11-15T10:00:00Z");

  @Test
  void opensAfterFiveConsecutiveTransientFailuresThenAdmitsOneProbe() {
    for (int i = 0; i < 4; i++) {
      assertThat(circuits.tryAcquire("p", t0)).isTrue();
      circuits.failure("p", t0, false);
    }
    assertThat(circuits.state("p", t0)).isEqualTo(CircuitBreakers.State.CLOSED);
    circuits.failure("p", t0, false);
    assertThat(circuits.tryAcquire("p", t0.plusSeconds(59))).isFalse();
    assertThat(circuits.tryAcquire("p", t0.plusSeconds(61))).isTrue();
    assertThat(circuits.tryAcquire("p", t0.plusSeconds(62))).isFalse();
    circuits.success("p", t0.plusSeconds(63));
    assertThat(circuits.state("p", t0.plusSeconds(63))).isEqualTo(CircuitBreakers.State.CLOSED);
  }

  @Test
  void aPermanentFailureOpensAtOnceAndAFailedProbeReopens() {
    circuits.failure("q", t0, true);
    assertThat(circuits.tryAcquire("q", t0.plusSeconds(1))).isFalse();
    assertThat(circuits.tryAcquire("q", t0.plusSeconds(61))).isTrue();
    circuits.failure("q", t0.plusSeconds(61), false);
    assertThat(circuits.tryAcquire("q", t0.plusSeconds(62))).isFalse();
  }

  @Test
  void opensOnTheFailureRateOfRecentCalls() {
    // Alternating success and failure is a 50% failure rate: below half a window of calls (10) the
    // circuit stays closed; at 10 calls the rate opens it.
    for (int i = 0; i < 4; i++) {
      circuits.success("r", t0.plusSeconds(i));
      circuits.failure("r", t0.plusSeconds(i), false);
      assertThat(circuits.state("r", t0.plusSeconds(i))).isNotEqualTo(CircuitBreakers.State.OPEN);
    }
    circuits.success("r", t0.plusSeconds(4));
    circuits.failure("r", t0.plusSeconds(4), false);
    assertThat(circuits.state("r", t0.plusSeconds(5))).isEqualTo(CircuitBreakers.State.OPEN);
  }
}
