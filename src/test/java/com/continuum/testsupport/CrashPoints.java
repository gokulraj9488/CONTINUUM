package com.continuum.testsupport;

import com.continuum.platform.outbox.OutboxCheckpoints;
import com.continuum.platform.outbox.OutboxEvent;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Simulates the death of the process at an exact point between the steps of a two-phase outbox
 * handler: an armed point throws {@link Crash} (an Error, which nothing in the worker handles), so
 * the event stays claimed and unacknowledged and nothing after the point runs, exactly as a crash.
 * A point fires once and disarms itself.
 */
public final class CrashPoints implements OutboxCheckpoints {

  public enum Point {
    AFTER_PREPARE_COMMITTED,
    AFTER_CALL_RETURNED,
    AFTER_COMPLETE_COMMITTED
  }

  public static final class Crash extends Error {
    private static final long serialVersionUID = 1L;

    public Crash(Point p) {
      super("simulated crash " + p, null, false, false);
    }
  }

  /** An ordinary delivery failure (not a crash): the worker records it and retries the event. */
  public static final class DeliveryFailure extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public DeliveryFailure(Point p) {
      super("simulated delivery failure " + p, null, false, false);
    }
  }

  private final AtomicReference<Point> armed = new AtomicReference<>();
  private final AtomicReference<Point> failing = new AtomicReference<>();
  private volatile String eventType;
  private volatile String failingType;

  /**
   * Fails every delivery of {@code eventType} at {@code point} with a {@link DeliveryFailure} until
   * disarmed, so the worker retries the event and finally parks it as DEAD.
   */
  public void failEveryDelivery(Point point, String eventType) {
    this.failingType = eventType;
    failing.set(point);
  }

  /** Crashes once at {@code point} for the next event of {@code eventType}. */
  public void arm(Point point, String eventType) {
    this.eventType = eventType;
    armed.set(point);
  }

  public void disarm() {
    armed.set(null);
    failing.set(null);
  }

  private void maybe(Point p, OutboxEvent event) {
    if (event.eventType().equals(eventType) && armed.compareAndSet(p, null)) {
      throw new Crash(p);
    }
    if (event.eventType().equals(failingType) && failing.get() == p) {
      throw new DeliveryFailure(p);
    }
  }

  @Override
  public void afterPrepareCommitted(OutboxEvent event) {
    maybe(Point.AFTER_PREPARE_COMMITTED, event);
  }

  @Override
  public void afterCallReturned(OutboxEvent event) {
    maybe(Point.AFTER_CALL_RETURNED, event);
  }

  @Override
  public void afterCompleteCommitted(OutboxEvent event) {
    maybe(Point.AFTER_COMPLETE_COMMITTED, event);
  }
}
