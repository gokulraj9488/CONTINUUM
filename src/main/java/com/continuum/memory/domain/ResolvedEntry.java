package com.continuum.memory.domain;

import java.util.List;
import java.util.UUID;

/**
 * The resolved state of one key (predicate, plus the related object for MANY-cardinality
 * relationships).
 *
 * <ul>
 *   <li>RESOLVED: the highest-ranked effective facts agree. {@code effective} is the latest of
 *       them; {@code corroborating} are other facts with the same value; {@code contested} are
 *       lower-ranked facts that disagree and were preserved but do not win.
 *   <li>DISPUTED: the highest-ranked effective facts disagree (equal rank, different sources or
 *       values). {@code effective} is null and {@code competing} lists them all. Nothing is
 *       discarded.
 * </ul>
 */
public record ResolvedEntry(
    String predicate,
    UUID objectEntityId,
    Status status,
    FactView effective,
    List<FactView> competing,
    List<FactView> corroborating,
    List<FactView> contested) {

  public enum Status {
    RESOLVED,
    DISPUTED
  }
}
