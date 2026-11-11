package com.continuum.memory.domain;

/**
 * Decides what a newly recorded fact does to an existing fact it overlaps in valid time (ADR-014).
 *
 * <ul>
 *   <li>Higher basis rank than the existing fact: it supersedes the overlap.
 *   <li>Equal rank AND the same source relationship (a newer report from the same source, or a
 *       later assertion by the same person): it supersedes the overlap.
 *   <li>Equal rank from a different source: it does NOT supersede. Both facts are preserved and a
 *       conflict is recorded.
 *   <li>Lower rank: it never supersedes. Both facts are preserved. A claim cannot displace an
 *       observation, and an inference cannot displace anything but another inference.
 * </ul>
 *
 * Pure and deterministic. The SQL write path calls this for every overlapping candidate.
 */
public final class PrecedenceRule {

  private PrecedenceRule() {}

  public enum Outcome {
    SUPERSEDE_HIGHER_RANK(true, "HIGHER_RANK"),
    SUPERSEDE_SAME_SOURCE(true, "SAME_SOURCE_RELATIONSHIP"),
    COEXIST_EQUAL_RANK_DIFFERENT_SOURCE(false, "EQUAL_RANK_DIFFERENT_SOURCE"),
    COEXIST_LOWER_RANK(false, "NEW_LOWER_RANK");

    private final boolean supersedes;
    private final String code;

    Outcome(boolean supersedes, String code) {
      this.supersedes = supersedes;
      this.code = code;
    }

    public boolean supersedes() {
      return supersedes;
    }

    /** The value stored in {@code fact_supersession.reason} or {@code fact_conflict.kind}. */
    public String code() {
      return code;
    }
  }

  public static Outcome decide(
      Basis newBasis, Basis existingBasis, boolean sameSourceRelationship) {
    if (newBasis.rank() > existingBasis.rank()) {
      return Outcome.SUPERSEDE_HIGHER_RANK;
    }
    if (newBasis.rank() == existingBasis.rank()) {
      return sameSourceRelationship
          ? Outcome.SUPERSEDE_SAME_SOURCE
          : Outcome.COEXIST_EQUAL_RANK_DIFFERENT_SOURCE;
    }
    return Outcome.COEXIST_LOWER_RANK;
  }
}
