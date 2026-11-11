package com.continuum.memory.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.platform.error.ValidationException;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class ValidPeriodTest {

  private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
  private static final Instant T1 = Instant.parse("2026-02-01T00:00:00Z");

  @Test
  void intervalIsHalfOpenIncludingStartExcludingEnd() {
    ValidPeriod p = new ValidPeriod(T0, T1);
    assertThat(p.contains(T0)).isTrue();
    assertThat(p.contains(T1.minusNanos(1_000))).isTrue();
    assertThat(p.contains(T1)).as("the end instant is excluded").isFalse();
    assertThat(p.contains(T0.minusNanos(1_000))).isFalse();
  }

  @Test
  void openEndedPeriodContainsEverythingFromItsStart() {
    ValidPeriod p = new ValidPeriod(T0, null);
    assertThat(p.contains(Instant.parse("2199-12-31T00:00:00Z"))).isTrue();
    assertThat(p.contains(T0.minusSeconds(1))).isFalse();
  }

  @Test
  void rangeLiteralIsHalfOpen() {
    assertThat(new ValidPeriod(T0, T1).toRangeLiteral())
        .isEqualTo("[2026-01-01T00:00:00Z,2026-02-01T00:00:00Z)");
    assertThat(new ValidPeriod(T0, null).toRangeLiteral()).isEqualTo("[2026-01-01T00:00:00Z,)");
  }

  @Test
  void zeroOrNegativeLengthIsRejected() {
    assertThatThrownBy(() -> new ValidPeriod(T0, T0)).isInstanceOf(ValidationException.class);
    assertThatThrownBy(() -> new ValidPeriod(T1, T0)).isInstanceOf(ValidationException.class);
  }

  @Test
  void missingStartAndOutOfRangeTimesAreRejected() {
    assertThatThrownBy(() -> new ValidPeriod(null, T1)).isInstanceOf(ValidationException.class);
    assertThatThrownBy(() -> new ValidPeriod(Instant.parse("1800-01-01T00:00:00Z"), null))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(() -> new ValidPeriod(T0, Instant.parse("2300-01-01T00:00:00Z")))
        .isInstanceOf(ValidationException.class);
  }

  @Test
  void instantsAreTruncatedToMicroseconds() {
    ValidPeriod p = new ValidPeriod(Instant.parse("2026-01-01T00:00:00.123456789Z"), null);
    assertThat(p.from()).isEqualTo(Instant.parse("2026-01-01T00:00:00.123456Z"));
  }
}
