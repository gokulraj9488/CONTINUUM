package com.continuum.integration.connector;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The connector contract, version 1 (SYSTEM_ARCHITECTURE section 6.1).
 *
 * <ul>
 *   <li>{@code events}: pull with a cursor, or push through the ingestion endpoints. Every event
 *       carries a dedup key.
 *   <li>{@code readback}: the current state of one source record, with the time it was observed.
 *   <li>{@code health}: status, last success and lag, which feed freshness statements.
 *   <li>{@code mapping}: declarative and versioned, held by the integration module, not here.
 * </ul>
 *
 * There is deliberately no write-back method. Connectors are read-only (decision D-5): nothing in
 * this contract can change an external system.
 */
public interface Connector {

  String CONTRACT_VERSION = "1";

  enum Capability {
    EVENTS,
    READBACK,
    HEALTH,
    MAPPING
  }

  /** A batch of canonical envelopes (JSON text) and the cursor to continue from. */
  record PollResult(List<String> envelopes, String nextCursor) {}

  /** The observed state of one source record. */
  record ReadbackResult(Instant observedAt, Map<String, Object> attributes) {}

  /** HEALTHY, DEGRADED or DOWN, with when the source last worked and how far behind it is. */
  record HealthStatus(String status, Instant lastSuccess, Integer lagSeconds, String detail) {}

  String sourceKey();

  String connectorVersion();

  Set<Capability> capabilities();

  PollResult poll(String cursor, int max);

  Optional<ReadbackResult> readBack(String entityType, String externalRef);

  HealthStatus probe();

  /** Source records whose state should be refreshed by read-back on each cycle. */
  default List<String> readbackRefs() {
    return List.of();
  }

  /** The entity type read-back refreshes. */
  default String readbackEntityType() {
    return "IDENTITY_ACCOUNT";
  }
}
