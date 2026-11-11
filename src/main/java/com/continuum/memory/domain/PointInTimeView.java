package com.continuum.memory.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The organisation's state for one entity as of a (valid time, known time) pair.
 *
 * <ul>
 *   <li>{@code entries}: what was valid at {@code validAt} and known and not superseded at {@code
 *       knownAt}, resolved per key; DISPUTED entries are unresolved conflicts and carry all
 *       competing facts.
 *   <li>{@code supersededFacts}: facts valid at {@code validAt} that had already been superseded at
 *       {@code knownAt}.
 *   <li>{@code learnedLaterFacts}: facts valid at {@code validAt} that were not recorded until
 *       after {@code knownAt} (what was learned later).
 * </ul>
 */
public record PointInTimeView(
    UUID entityId,
    String mode,
    Instant validAt,
    Instant knownAt,
    List<ResolvedEntry> entries,
    List<FactView> supersededFacts,
    List<FactView> learnedLaterFacts) {

  public long disputedCount() {
    return entries.stream().filter(e -> e.status() == ResolvedEntry.Status.DISPUTED).count();
  }
}
