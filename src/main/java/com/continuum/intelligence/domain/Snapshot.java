package com.continuum.intelligence.domain;

import com.continuum.memory.domain.ResolvedEntry;
import java.util.List;
import java.util.UUID;

/**
 * What a rule may read: memory resolved at one explicit valid time and known time, and nothing
 * else. There is deliberately no way to reach a raw event payload from here (SEC-24, P3-AC-08).
 */
public interface Snapshot {

  /**
   * Resolved facts about an entity. {@code incoming} selects relationships in which the entity is
   * the object. Implementations return a stable order.
   */
  List<ResolvedEntry> entries(UUID entityId, boolean incoming);

  /**
   * The resolved entries of one predicate. The default filters {@link #entries(UUID, boolean)}; an
   * implementation backed by storage may restrict the read itself. Both give identical results.
   */
  default List<ResolvedEntry> entries(UUID entityId, boolean incoming, String predicate) {
    return entries(entityId, incoming).stream()
        .filter(e -> e.predicate().equals(predicate))
        .toList();
  }

  /** Proposed identity matches about this entity that still await a human decision. */
  int pendingReviews(UUID entityId);

  /**
   * The last known health of a source system at the snapshot's known time: HEALTHY, DEGRADED, DOWN
   * or UNKNOWN. Status only; nothing from the source itself.
   */
  default String sourceHealth(String sourceKey) {
    return "UNKNOWN";
  }
}
