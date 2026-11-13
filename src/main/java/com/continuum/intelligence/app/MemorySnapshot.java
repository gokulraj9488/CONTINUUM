package com.continuum.intelligence.app;

import com.continuum.integration.app.EventProvenanceService;
import com.continuum.intelligence.domain.Snapshot;
import com.continuum.memory.app.MemoryQueryService;
import com.continuum.memory.domain.ResolvedEntry;
import com.continuum.memory.resolution.EntityResolutionService;
import com.continuum.platform.actor.CommandContext;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A {@link Snapshot} backed by memory at one explicit valid time and known time. Reads are cached
 * for the life of one evaluation (the valid and known times are fixed for the snapshot, and it
 * lives inside one tenant transaction), so every clause sees the same state. It lives inside the
 * caller's tenant transaction.
 */
final class MemorySnapshot implements Snapshot {

  private final MemoryQueryService queries;
  private final EntityResolutionService resolution;
  private final EventProvenanceService provenance;
  private final CommandContext ctx;
  private final Instant validAt;
  private final Instant knownAt;
  private final Map<String, List<ResolvedEntry>> cache = new HashMap<>();
  private final Map<UUID, Integer> reviews = new HashMap<>();

  MemorySnapshot(
      MemoryQueryService queries,
      EntityResolutionService resolution,
      EventProvenanceService provenance,
      CommandContext ctx,
      Instant validAt,
      Instant knownAt) {
    this.queries = queries;
    this.resolution = resolution;
    this.provenance = provenance;
    this.ctx = ctx;
    this.validAt = validAt;
    this.knownAt = knownAt;
  }

  @Override
  public List<ResolvedEntry> entries(UUID entityId, boolean incoming) {
    return cache.computeIfAbsent(
        entityId + "|" + incoming,
        k -> queries.queryWithinCommand(ctx, entityId, validAt, knownAt, incoming).entries());
  }

  @Override
  public List<ResolvedEntry> entries(UUID entityId, boolean incoming, String predicate) {
    return cache.computeIfAbsent(
        entityId + "|" + incoming + "|" + predicate,
        k ->
            queries
                .queryWithinCommand(ctx, entityId, validAt, knownAt, incoming, predicate)
                .entries());
  }

  @Override
  public int pendingReviews(UUID entityId) {
    return reviews.computeIfAbsent(entityId, id -> resolution.pendingReviewCount(id, knownAt));
  }

  @Override
  public String sourceHealth(String sourceKey) {
    return provenance.sourceHealth(sourceKey, knownAt);
  }

  Instant validAt() {
    return validAt;
  }

  Instant knownAt() {
    return knownAt;
  }
}
