package com.continuum.platform.identity;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.StringJoiner;
import java.util.function.LongSupplier;

/**
 * How long each step of one operation took, for the log. It holds step names and durations only,
 * never values, so a summary cannot carry personal data or a credential. The step being run is
 * included even when it fails, which is the case that matters most.
 */
final class StepTimings {

  private final LongSupplier nanos;
  private final long started;
  private final Map<String, Long> steps = new LinkedHashMap<>();
  private String current;
  private long currentStarted;

  StepTimings() {
    this(System::nanoTime);
  }

  StepTimings(LongSupplier nanos) {
    this.nanos = nanos;
    this.started = nanos.getAsLong();
  }

  /** Ends the running step, if any, and starts the named one. */
  void start(String step) {
    long now = nanos.getAsLong();
    end(now);
    current = step;
    currentStarted = now;
  }

  /** Ends the running step; returns the total so far in milliseconds. */
  long stop() {
    long now = nanos.getAsLong();
    end(now);
    return (now - started) / 1_000_000;
  }

  private void end(long now) {
    if (current != null) {
      steps.merge(current, (now - currentStarted) / 1_000_000, Long::sum);
      current = null;
    }
  }

  @Override
  public String toString() {
    StringJoiner s = new StringJoiner(" ");
    steps.forEach((step, ms) -> s.add(step + "Ms=" + ms));
    return s.toString();
  }
}
