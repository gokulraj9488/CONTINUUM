package com.continuum.memory.domain;

import com.continuum.platform.error.ValidationException;
import com.continuum.platform.time.TimeSupport;
import java.time.Instant;

/** A half-open valid-time interval [from, to). {@code to == null} means open-ended (still true). */
public record ValidPeriod(Instant from, Instant to) {

  private static final Instant MIN = Instant.parse("1900-01-01T00:00:00Z");
  private static final Instant MAX = Instant.parse("2200-01-01T00:00:00Z");

  public ValidPeriod {
    if (from == null) {
      throw new ValidationException("VALID_FROM_REQUIRED", "validFrom is required");
    }
    from = TimeSupport.truncate(from);
    to = TimeSupport.truncate(to);
    if (from.isBefore(MIN)
        || from.isAfter(MAX)
        || (to != null && (to.isBefore(MIN) || to.isAfter(MAX)))) {
      throw new ValidationException(
          "VALID_TIME_OUT_OF_RANGE", "Valid time must be between 1900 and 2200");
    }
    if (to != null && !to.isAfter(from)) {
      throw new ValidationException("VALID_PERIOD_INVALID", "validTo must be after validFrom");
    }
  }

  public boolean contains(Instant t) {
    return !t.isBefore(from) && (to == null || t.isBefore(to));
  }

  /** PostgreSQL range literal for a half-open timestamptz range. */
  public String toRangeLiteral() {
    return "[" + from + "," + (to == null ? "" : to.toString()) + ")";
  }

  public static String rangeLiteral(Instant from, Instant to) {
    return new ValidPeriod(from, to).toRangeLiteral();
  }
}
