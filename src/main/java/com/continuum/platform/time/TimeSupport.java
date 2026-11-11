package com.continuum.platform.time;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;

/**
 * PostgreSQL stores timestamps with microsecond precision. Every instant that is hashed or
 * persisted is truncated to microseconds first, so that values read back from the database equal
 * the values that were hashed.
 */
public final class TimeSupport {

  private TimeSupport() {}

  public static Instant now(Clock clock) {
    return truncate(clock.instant());
  }

  public static Instant truncate(Instant instant) {
    return instant == null ? null : instant.truncatedTo(ChronoUnit.MICROS);
  }

  public static OffsetDateTime toDb(Instant instant) {
    return instant == null ? null : OffsetDateTime.ofInstant(truncate(instant), ZoneOffset.UTC);
  }

  public static Instant fromDb(OffsetDateTime value) {
    return value == null ? null : value.toInstant();
  }

  /** Microseconds since the epoch, used in canonical hash input. */
  public static long epochMicros(Instant instant) {
    Instant t = truncate(instant);
    return Math.addExact(Math.multiplyExact(t.getEpochSecond(), 1_000_000L), t.getNano() / 1_000L);
  }
}
