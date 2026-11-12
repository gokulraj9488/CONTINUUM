package com.continuum.memory;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.memory.resolution.MatchClassifier;
import com.continuum.memory.resolution.MatchClassifier.Candidate;
import com.continuum.memory.resolution.MatchClassifier.Classification;
import com.continuum.memory.resolution.MatchClassifier.Rule;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MatchClassifierTest {

  private final UUID a = UUID.fromString("00000000-0000-0000-0000-00000000000a");
  private final UUID b = UUID.fromString("00000000-0000-0000-0000-00000000000b");

  @Test
  void noCandidateIsNone() {
    var m = MatchClassifier.classify(List.of());
    assertThat(m.classification()).isEqualTo(Classification.NONE);
    assertThat(m.mayLinkAutomatically()).isFalse();
  }

  @Test
  void aUniqueSourceIssuedIdentifierIsExactAndTheOnlyOutcomeThatLinksAutomatically() {
    var m = MatchClassifier.classify(List.of(new Candidate(a, Rule.EMPLOYEE_ID)));
    assertThat(m.classification()).isEqualTo(Classification.EXACT);
    assertThat(m.mayLinkAutomatically()).isTrue();
    assertThat(m.entityId()).isEqualTo(a);
  }

  @Test
  void aUniqueEmailIsStrongAndAUniqueNameIsWeakAndNeitherLinks() {
    var strong = MatchClassifier.classify(List.of(new Candidate(a, Rule.EMAIL)));
    assertThat(strong.classification()).isEqualTo(Classification.STRONG);
    assertThat(strong.mayLinkAutomatically()).isFalse();
    var weak = MatchClassifier.classify(List.of(new Candidate(a, Rule.NAME)));
    assertThat(weak.classification()).isEqualTo(Classification.WEAK);
    assertThat(weak.mayLinkAutomatically()).isFalse();
  }

  @Test
  void twoCandidatesAtTheBestScoreAreAmbiguousEvenForAnExactRule() {
    var m =
        MatchClassifier.classify(
            List.of(new Candidate(a, Rule.EMPLOYEE_ID), new Candidate(b, Rule.EMPLOYEE_ID)));
    assertThat(m.classification()).isEqualTo(Classification.AMBIGUOUS);
    assertThat(m.entityId()).isNull();
    assertThat(m.candidates()).containsExactly(a, b);
    assertThat(m.mayLinkAutomatically()).isFalse();
  }

  @Test
  void aStrongerRuleOutranksWeakerCandidatesSoALowConfidenceMatchNeverOverridesAHighOne() {
    var m =
        MatchClassifier.classify(
            List.of(
                new Candidate(b, Rule.NAME),
                new Candidate(a, Rule.EMPLOYEE_ID),
                new Candidate(b, Rule.EMAIL)));
    assertThat(m.classification()).isEqualTo(Classification.EXACT);
    assertThat(m.entityId()).isEqualTo(a);
  }

  @Test
  void theSameEntityFoundByTwoRulesIsStillOneCandidate() {
    var m =
        MatchClassifier.classify(
            List.of(new Candidate(a, Rule.EMAIL), new Candidate(a, Rule.NAME)));
    assertThat(m.classification()).isEqualTo(Classification.STRONG);
    assertThat(m.candidates()).containsExactly(a);
  }

  @Test
  void theResultDoesNotDependOnTheOrderOfCandidates() {
    List<Candidate> input =
        new ArrayList<>(
            List.of(
                new Candidate(b, Rule.EMAIL),
                new Candidate(a, Rule.EMAIL),
                new Candidate(a, Rule.NAME)));
    var first = MatchClassifier.classify(input);
    for (int i = 0; i < 10; i++) {
      Collections.shuffle(input, new Random(i));
      assertThat(MatchClassifier.classify(input)).isEqualTo(first);
    }
  }
}
