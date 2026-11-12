package com.continuum.memory.resolution;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Pure, deterministic classification of identity-match candidates (FR-M-07). The same candidates
 * always give the same classification; nothing reads a clock or a database.
 *
 * <ul>
 *   <li>EXACT: a unique candidate on a source-issued identifier (score 90 or more).
 *   <li>STRONG: a unique candidate on corroborating attributes (70 to 89). A proposal only.
 *   <li>WEAK: a unique candidate on weak attributes (below 70). A proposal only.
 *   <li>AMBIGUOUS: two or more distinct candidates at the best score. Never resolved automatically.
 *   <li>NONE: no candidate.
 * </ul>
 */
public final class MatchClassifier {

  public static final String RULE_VERSION = "1";

  /** The matching rules and their fixed scores. */
  public enum Rule {
    EMPLOYEE_ID("R-RES-EMPLOYEE-ID", 95),
    EMAIL("R-RES-EMAIL", 80),
    NAME("R-RES-NAME", 40);

    private final String key;
    private final int score;

    Rule(String key, int score) {
      this.key = key;
      this.score = score;
    }

    public String key() {
      return key;
    }

    public int score() {
      return score;
    }
  }

  public enum Classification {
    EXACT,
    STRONG,
    AMBIGUOUS,
    WEAK,
    NONE
  }

  public record Candidate(UUID entityId, Rule rule) {}

  public record Match(
      Classification classification, UUID entityId, Rule rule, int score, List<UUID> candidates) {

    /** Only an EXACT match may become a confirmed link without a human decision. */
    public boolean mayLinkAutomatically() {
      return classification == Classification.EXACT;
    }
  }

  private MatchClassifier() {}

  public static Match classify(List<Candidate> candidates) {
    if (candidates.isEmpty()) {
      return new Match(Classification.NONE, null, null, 0, List.of());
    }
    int best = candidates.stream().mapToInt(c -> c.rule().score()).max().orElseThrow();
    // Distinct entities at the best score, in a stable order.
    Map<UUID, Rule> top = new LinkedHashMap<>();
    candidates.stream()
        .filter(c -> c.rule().score() == best)
        .sorted(Comparator.comparing(c -> c.entityId().toString()))
        .forEach(c -> top.putIfAbsent(c.entityId(), c.rule()));
    List<UUID> ids = new ArrayList<>(top.keySet());
    Rule rule = top.values().iterator().next();
    if (ids.size() > 1) {
      return new Match(Classification.AMBIGUOUS, null, rule, best, ids);
    }
    Classification c =
        best >= 90
            ? Classification.EXACT
            : best >= 70 ? Classification.STRONG : Classification.WEAK;
    return new Match(c, ids.get(0), rule, best, ids);
  }
}
