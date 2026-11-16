package com.continuum.enrichment.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Deterministic similar-case scoring (section 7.3). No model and no embedding is involved:
 *
 * <pre>
 * score = 40 * [same finding type]
 *       + 20 * jaccard(affected entity kinds)
 *       + 20 * jaccard(bound controls, obligations and risks)
 *       + 10 * [same severity]
 *       + 10 * recency (1 today, falling linearly to 0 at 365 days)
 * </pre>
 *
 * Affected entity kinds are the rule bindings that matched entities (for example accounts, assets,
 * controls). Severity stands in for the privileged-account flag of the specification: the access
 * rules escalate severity exactly when a bound account is privileged, and severity is stored with
 * every finding version. The top 5 with a score of at least 40 are kept; ties are broken by
 * recorded time (newest first), then id. Every case lists the features that matched.
 */
public final class SimilarityScorer {

  public static final int MIN_SCORE = 40;
  public static final int TOP = 5;
  public static final Duration WINDOW = Duration.ofDays(365);

  public record Features(
      UUID findingId,
      String findingType,
      Set<String> affectedKinds,
      Set<UUID> grcEntities,
      String severity,
      Instant recordedAt) {}

  public record Scored(
      UUID findingId, int score, List<String> matchedFeatures, Instant recordedAt) {}

  private SimilarityScorer() {}

  public static Scored score(Features subject, Features candidate, Instant now) {
    double s = 0;
    List<String> matched = new ArrayList<>();
    if (subject.findingType() != null && subject.findingType().equals(candidate.findingType())) {
      s += 40;
      matched.add("SAME_FINDING_TYPE");
    }
    double kinds = jaccard(subject.affectedKinds(), candidate.affectedKinds());
    if (kinds > 0) {
      s += 20 * kinds;
      matched.add("AFFECTED_KINDS_OVERLAP");
    }
    double grc = jaccard(subject.grcEntities(), candidate.grcEntities());
    if (grc > 0) {
      s += 20 * grc;
      matched.add("CONTROLS_OBLIGATIONS_RISKS_OVERLAP");
    }
    if (subject.severity() != null && subject.severity().equals(candidate.severity())) {
      s += 10;
      matched.add("SAME_SEVERITY");
    }
    double ageDays = Math.max(0, Duration.between(candidate.recordedAt(), now).toHours() / 24.0);
    double recency = Math.max(0, 1 - ageDays / 365.0);
    if (recency > 0) {
      s += 10 * recency;
      if (recency >= 0.5) {
        matched.add("RECENT");
      }
    }
    return new Scored(
        candidate.findingId(), (int) Math.round(s), List.copyOf(matched), candidate.recordedAt());
  }

  public static List<Scored> top(Features subject, List<Features> candidates, Instant now) {
    return candidates.stream()
        .filter(c -> !c.findingId().equals(subject.findingId()))
        .filter(c -> !c.recordedAt().isBefore(now.minus(WINDOW)))
        .map(c -> score(subject, c, now))
        .filter(s -> s.score() >= MIN_SCORE)
        .sorted(
            Comparator.comparingInt(Scored::score)
                .reversed()
                .thenComparing(Scored::recordedAt, Comparator.reverseOrder())
                .thenComparing(s -> s.findingId().toString()))
        .limit(TOP)
        .toList();
  }

  static <T> double jaccard(Set<T> a, Set<T> b) {
    if (a.isEmpty() && b.isEmpty()) {
      return 0;
    }
    Set<T> inter = new HashSet<>(a);
    inter.retainAll(b);
    Set<T> union = new HashSet<>(a);
    union.addAll(b);
    return (double) inter.size() / union.size();
  }
}
