package com.continuum.platform.outbox;

/**
 * Observation points between the steps of a {@link TwoPhaseOutboxHandler}, used by tests to
 * simulate a process crash at an exact point (a checkpoint that throws an {@link Error} leaves the
 * event claimed and unacknowledged, exactly as a crash would). Production registers no
 * implementation, so every checkpoint is a no-op.
 */
public interface OutboxCheckpoints {

  /** The prepare transaction committed; the external call has not started. */
  default void afterPrepareCommitted(OutboxEvent event) {}

  /** The external call returned; the completion transaction has not started. */
  default void afterCallReturned(OutboxEvent event) {}

  /** The completion transaction committed; the event has not been acknowledged. */
  default void afterCompleteCommitted(OutboxEvent event) {}

  OutboxCheckpoints NONE = new OutboxCheckpoints() {};
}
