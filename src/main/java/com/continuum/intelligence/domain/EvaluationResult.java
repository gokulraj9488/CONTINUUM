package com.continuum.intelligence.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The outcome of evaluating one rule version for one root entity at one explicit time. Everything a
 * reader needs to explain it is here: which facts were cited, which relationships were followed,
 * what was unknown, how fresh the inputs were, and a hash of the business content so that two
 * evaluations can be compared exactly. The hash covers no generated identifier or storage time.
 */
public record EvaluationResult(
    String ruleKey,
    Outcome outcome,
    UUID rootEntityId,
    String severity,
    double confidence,
    String confidenceClass,
    Map<String, List<UUID>> bindings,
    List<UUID> citedFactIds,
    List<PathStep> paths,
    List<Unknown> unknowns,
    List<Freshness> freshness,
    List<String> trace,
    Instant dueAt,
    List<UUID> affected,
    String findingType,
    String resultHash) {

  public enum Outcome {
    MATCH,
    NO_MATCH,
    INDETERMINATE
  }

  /**
   * One followed relationship. Linkage only: it says two things are connected, not that one caused
   * the other.
   */
  public record PathStep(
      String name, UUID from, String predicate, String direction, UUID to, UUID factId) {}

  public record Unknown(String code, UUID entityId, String predicate) {}

  public record Freshness(
      UUID entityId,
      String predicate,
      UUID factId,
      Instant observedAt,
      long ageSeconds,
      long maxAgeSeconds,
      boolean stale) {}
}
