package com.continuum.memory.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.memory.domain.PrecedenceRule.Outcome;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * P2-AC-03: precedence is enforced for every pair of bases, for the same source relationship and
 * for a different one. Expected outcomes are written out from the approved rule (ADR-014), not
 * computed with the code under test.
 */
class PrecedenceRuleTest {

  /** new basis, existing basis, same source relationship, expected outcome. */
  static Stream<Arguments> allPairs() {
    return Stream.of(
        // OBSERVED new
        row(Basis.OBSERVED, Basis.OBSERVED, true, Outcome.SUPERSEDE_SAME_SOURCE),
        row(Basis.OBSERVED, Basis.OBSERVED, false, Outcome.COEXIST_EQUAL_RANK_DIFFERENT_SOURCE),
        row(Basis.OBSERVED, Basis.DERIVED, true, Outcome.SUPERSEDE_HIGHER_RANK),
        row(Basis.OBSERVED, Basis.DERIVED, false, Outcome.SUPERSEDE_HIGHER_RANK),
        row(Basis.OBSERVED, Basis.ASSERTED, true, Outcome.SUPERSEDE_HIGHER_RANK),
        row(Basis.OBSERVED, Basis.ASSERTED, false, Outcome.SUPERSEDE_HIGHER_RANK),
        row(Basis.OBSERVED, Basis.INFERRED, true, Outcome.SUPERSEDE_HIGHER_RANK),
        row(Basis.OBSERVED, Basis.INFERRED, false, Outcome.SUPERSEDE_HIGHER_RANK),
        // DERIVED new
        row(Basis.DERIVED, Basis.OBSERVED, true, Outcome.COEXIST_LOWER_RANK),
        row(Basis.DERIVED, Basis.OBSERVED, false, Outcome.COEXIST_LOWER_RANK),
        row(Basis.DERIVED, Basis.DERIVED, true, Outcome.SUPERSEDE_SAME_SOURCE),
        row(Basis.DERIVED, Basis.DERIVED, false, Outcome.COEXIST_EQUAL_RANK_DIFFERENT_SOURCE),
        row(Basis.DERIVED, Basis.ASSERTED, true, Outcome.SUPERSEDE_HIGHER_RANK),
        row(Basis.DERIVED, Basis.ASSERTED, false, Outcome.SUPERSEDE_HIGHER_RANK),
        row(Basis.DERIVED, Basis.INFERRED, true, Outcome.SUPERSEDE_HIGHER_RANK),
        row(Basis.DERIVED, Basis.INFERRED, false, Outcome.SUPERSEDE_HIGHER_RANK),
        // ASSERTED new
        row(Basis.ASSERTED, Basis.OBSERVED, true, Outcome.COEXIST_LOWER_RANK),
        row(Basis.ASSERTED, Basis.OBSERVED, false, Outcome.COEXIST_LOWER_RANK),
        row(Basis.ASSERTED, Basis.DERIVED, true, Outcome.COEXIST_LOWER_RANK),
        row(Basis.ASSERTED, Basis.DERIVED, false, Outcome.COEXIST_LOWER_RANK),
        row(Basis.ASSERTED, Basis.ASSERTED, true, Outcome.SUPERSEDE_SAME_SOURCE),
        row(Basis.ASSERTED, Basis.ASSERTED, false, Outcome.COEXIST_EQUAL_RANK_DIFFERENT_SOURCE),
        row(Basis.ASSERTED, Basis.INFERRED, true, Outcome.SUPERSEDE_HIGHER_RANK),
        row(Basis.ASSERTED, Basis.INFERRED, false, Outcome.SUPERSEDE_HIGHER_RANK),
        // INFERRED new
        row(Basis.INFERRED, Basis.OBSERVED, true, Outcome.COEXIST_LOWER_RANK),
        row(Basis.INFERRED, Basis.OBSERVED, false, Outcome.COEXIST_LOWER_RANK),
        row(Basis.INFERRED, Basis.DERIVED, true, Outcome.COEXIST_LOWER_RANK),
        row(Basis.INFERRED, Basis.DERIVED, false, Outcome.COEXIST_LOWER_RANK),
        row(Basis.INFERRED, Basis.ASSERTED, true, Outcome.COEXIST_LOWER_RANK),
        row(Basis.INFERRED, Basis.ASSERTED, false, Outcome.COEXIST_LOWER_RANK),
        row(Basis.INFERRED, Basis.INFERRED, true, Outcome.SUPERSEDE_SAME_SOURCE),
        row(Basis.INFERRED, Basis.INFERRED, false, Outcome.COEXIST_EQUAL_RANK_DIFFERENT_SOURCE));
  }

  private static Arguments row(Basis n, Basis e, boolean same, Outcome expected) {
    return Arguments.of(n, e, same, expected);
  }

  @ParameterizedTest(name = "new {0} over existing {1}, same source {2} -> {3}")
  @MethodSource("allPairs")
  void everyBasisPairMatchesTheApprovedRule(Basis n, Basis e, boolean same, Outcome expected) {
    assertThat(PrecedenceRule.decide(n, e, same)).isEqualTo(expected);
  }

  @Test
  void theTableCoversAllThirtyTwoCombinations() {
    assertThat(allPairs().count()).isEqualTo(4 * 4 * 2);
  }

  @Test
  void aClaimNeverSupersedesAnObservation() {
    for (boolean same : new boolean[] {true, false}) {
      assertThat(PrecedenceRule.decide(Basis.ASSERTED, Basis.OBSERVED, same).supersedes())
          .isFalse();
    }
  }

  @Test
  void anInferenceSupersedesNothingButAnotherInferenceFromTheSameSource() {
    for (Basis existing : Basis.values()) {
      for (boolean same : new boolean[] {true, false}) {
        boolean supersedes = PrecedenceRule.decide(Basis.INFERRED, existing, same).supersedes();
        assertThat(supersedes).isEqualTo(existing == Basis.INFERRED && same);
      }
    }
  }

  @Test
  void equalRankFromADifferentSourceIsNeverAutomaticallySuperseded() {
    for (Basis b : Basis.values()) {
      assertThat(PrecedenceRule.decide(b, b, false).supersedes()).isFalse();
    }
  }

  @Test
  void ranksAreObservedDerivedAssertedInferred() {
    assertThat(Basis.OBSERVED.rank()).isGreaterThan(Basis.DERIVED.rank());
    assertThat(Basis.DERIVED.rank()).isGreaterThan(Basis.ASSERTED.rank());
    assertThat(Basis.ASSERTED.rank()).isGreaterThan(Basis.INFERRED.rank());
  }
}
