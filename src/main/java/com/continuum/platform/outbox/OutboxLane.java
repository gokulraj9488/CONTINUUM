package com.continuum.platform.outbox;

/**
 * Which worker lane delivers a handler's events (P5-AC-04, ADR-023).
 *
 * <ul>
 *   <li>{@link #CORE}: deterministic processing (normalisation, facts, rule evaluation, findings,
 *       investigations). Never waits on a remote service.
 *   <li>{@link #EXTERNAL}: work whose duration depends on a remote service (AI model providers,
 *       webhook endpoints). It is claimed and run by its own threads, with its own concurrency
 *       limit and a per-tenant share, so a slow or failing remote service can delay only other
 *       external work, never the core lane.
 * </ul>
 *
 * Ordering per partition key is preserved within a lane. Handlers in different lanes must not share
 * partition keys; the worker refuses to start otherwise only where it can tell (event types are
 * unique per handler), so this is a design rule checked by review and by {@code
 * OutboxLaneIsolationIT}.
 */
public enum OutboxLane {
  CORE,
  EXTERNAL
}
