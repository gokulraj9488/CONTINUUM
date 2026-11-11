package com.continuum.testsupport;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * A clock tests can pin and advance, so transaction-time behaviour (what was known when) is exact and
 * repeatable. By default it follows the system clock.
 */
public final class MutableClock extends Clock {

  private volatile Instant pinned;

  /** Pin the clock to an instant. */
  public void set(Instant instant) {
    this.pinned = instant;
  }

  public void advance(Duration d) {
    this.pinned = instant().plus(d);
  }

  /** Follow the system clock again. */
  public void useSystemTime() {
    this.pinned = null;
  }

  @Override
  public ZoneId getZone() {
    return ZoneOffset.UTC;
  }

  @Override
  public Clock withZone(ZoneId zone) {
    return this;
  }

  @Override
  public Instant instant() {
    Instant p = pinned;
    return p != null ? p : Instant.now();
  }
}
