package com.continuum.memory.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * Classifies facts relative to a known time and resolves the effective ones per key. Pure and
 * deterministic.
 *
 * <p>Classification of a fact that is valid at the requested valid time:
 *
 * <ul>
 *   <li>recorded after {@code knownAt}: LEARNED LATER (not known at that time);
 *   <li>otherwise superseded as of {@code knownAt}: SUPERSEDED;
 *   <li>otherwise EFFECTIVE.
 * </ul>
 *
 * Resolution never discards a fact. If the highest-ranked effective facts disagree, the key is
 * DISPUTED and all of them are returned; lower-ranked facts that disagree with a resolved winner
 * are reported as contested.
 */
public final class FactResolver {

  private FactResolver() {}

  public record Resolution(
      List<ResolvedEntry> entries, List<FactView> superseded, List<FactView> learnedLater) {}

  private static final Comparator<FactView> BY_RECORDED =
      Comparator.comparing(FactView::recordedAt).thenComparing(FactView::factId);

  /** Resolution of the facts about an entity as their subject (outgoing relationships). */
  public static Resolution resolve(List<FactView> facts, Instant knownAt) {
    return resolve(facts, knownAt, false);
  }

  /**
   * Resolution of the facts read for one entity. With {@code incoming} the entity is the OBJECT of
   * every fact, so a many-valued relationship is keyed by its subject: two different controls that
   * protect the same asset are two entries, not one entry whose winner hides the other.
   */
  public static Resolution resolve(List<FactView> facts, Instant knownAt, boolean incoming) {
    List<FactView> effective = new ArrayList<>();
    List<FactView> superseded = new ArrayList<>();
    List<FactView> learnedLater = new ArrayList<>();
    for (FactView f : facts) {
      if (f.recordedAt().isAfter(knownAt)) {
        learnedLater.add(f);
      } else if (f.supersededAtKnown() != null) {
        superseded.add(f);
      } else {
        effective.add(f);
      }
    }

    Map<String, List<FactView>> byKey = new LinkedHashMap<>();
    for (FactView f : effective) {
      byKey.computeIfAbsent(key(f, incoming), k -> new ArrayList<>()).add(f);
    }

    List<ResolvedEntry> entries = new ArrayList<>();
    for (List<FactView> group : byKey.values()) {
      entries.add(resolveKey(group));
    }
    entries.sort(
        Comparator.comparing(ResolvedEntry::predicate)
            .thenComparing(e -> Objects.toString(e.objectEntityId(), "")));
    superseded.sort(BY_RECORDED);
    learnedLater.sort(BY_RECORDED);
    return new Resolution(entries, superseded, learnedLater);
  }

  private static String key(FactView f, boolean incoming) {
    if (f.cardinality() == Cardinality.MANY && f.objectEntityId() != null) {
      return f.predicate() + "|" + (incoming ? f.subjectEntityId() : f.objectEntityId());
    }
    return f.predicate() + "|";
  }

  private static ResolvedEntry resolveKey(List<FactView> group) {
    FactView first = group.get(0);
    var objectId = first.cardinality() == Cardinality.MANY ? first.objectEntityId() : null;
    int topRank = group.stream().mapToInt(f -> f.basis().rank()).max().orElseThrow();
    List<FactView> top =
        group.stream().filter(f -> f.basis().rank() == topRank).sorted(BY_RECORDED).toList();
    List<FactView> lower =
        group.stream().filter(f -> f.basis().rank() < topRank).sorted(BY_RECORDED).toList();

    long distinctTopValues = top.stream().map(FactView::signature).distinct().count();
    if (distinctTopValues > 1) {
      return new ResolvedEntry(
          first.predicate(), objectId, ResolvedEntry.Status.DISPUTED, null, top, List.of(), lower);
    }

    FactView winner = top.get(top.size() - 1);
    String winnerSignature = winner.signature();
    List<FactView> corroborating =
        group.stream()
            .filter(
                f -> !f.factId().equals(winner.factId()) && f.signature().equals(winnerSignature))
            .sorted(BY_RECORDED)
            .collect(Collectors.toList());
    List<FactView> contested =
        lower.stream().filter(f -> !f.signature().equals(winnerSignature)).toList();
    return new ResolvedEntry(
        first.predicate(),
        objectId,
        ResolvedEntry.Status.RESOLVED,
        winner,
        List.of(),
        corroborating,
        contested);
  }
}
