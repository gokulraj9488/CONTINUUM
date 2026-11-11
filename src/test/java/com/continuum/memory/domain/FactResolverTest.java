package com.continuum.memory.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.actor.ActorType;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Classification (effective / superseded / learned later) and conflict-preserving resolution. */
class FactResolverTest {

  private static final UUID SUBJECT = UUID.randomUUID();
  private static final Instant K = Instant.parse("2026-03-10T12:00:00Z");

  private static int counter;

  private static FactView fact(
      String predicate,
      String valueJson,
      Basis basis,
      Instant recordedAt,
      Instant supersededAtKnown) {
    return view(predicate, valueJson, basis, recordedAt, supersededAtKnown, Cardinality.ONE, null);
  }

  private static FactView view(
      String predicate,
      String valueJson,
      Basis basis,
      Instant recordedAt,
      Instant supersededAtKnown,
      Cardinality cardinality,
      UUID object) {
    boolean rel = object != null;
    return new FactView(
        new UUID(0, ++counter),
        rel ? FactKind.RELATIONSHIP : FactKind.ATTRIBUTE,
        SUBJECT,
        "IDENTITY_ACCOUNT",
        predicate,
        object,
        rel ? "ASSET" : null,
        valueJson,
        Instant.parse("2026-01-01T00:00:00Z"),
        null,
        recordedAt,
        basis,
        Confidence.CERTAIN,
        TimePrecision.INSTANT,
        "src",
        null,
        UUID.randomUUID(),
        ActorType.SYSTEM,
        "v1:r1",
        UUID.randomUUID(),
        false,
        cardinality,
        supersededAtKnown,
        null);
  }

  private static Instant before(int minutes) {
    return K.minusSeconds(60L * minutes);
  }

  @Test
  void aSingleEffectiveFactResolves() {
    var res =
        FactResolver.resolve(List.of(fact("enabled", "true", Basis.OBSERVED, before(10), null)), K);
    assertThat(res.entries()).hasSize(1);
    assertThat(res.entries().get(0).status()).isEqualTo(ResolvedEntry.Status.RESOLVED);
    assertThat(res.entries().get(0).effective().valueJson()).isEqualTo("true");
  }

  @Test
  void factsRecordedAfterTheKnownTimeAreLearnedLaterNotEffective() {
    var late = fact("enabled", "false", Basis.OBSERVED, K.plusSeconds(60), null);
    var res = FactResolver.resolve(List.of(late), K);
    assertThat(res.entries()).isEmpty();
    assertThat(res.learnedLater()).containsExactly(late);
  }

  @Test
  void factsAlreadySupersededAtTheKnownTimeAreHistoricalNotEffective() {
    var old = fact("enabled", "true", Basis.OBSERVED, before(30), before(5));
    var cur = fact("enabled", "false", Basis.OBSERVED, before(5), null);
    var res = FactResolver.resolve(List.of(old, cur), K);
    assertThat(res.superseded()).containsExactly(old);
    assertThat(res.entries().get(0).effective()).isEqualTo(cur);
  }

  @Test
  void aFactSupersededOnlyAfterTheKnownTimeIsStillEffectiveThen() {
    var f = fact("enabled", "true", Basis.OBSERVED, before(30), null);
    var res = FactResolver.resolve(List.of(f), K);
    assertThat(res.entries().get(0).effective()).isEqualTo(f);
  }

  @Test
  void aLowerRankedDisagreeingFactIsContestedNotWinning() {
    var observed = fact("enabled", "true", Basis.OBSERVED, before(20), null);
    var claim = fact("enabled", "false", Basis.ASSERTED, before(5), null);
    var res = FactResolver.resolve(List.of(observed, claim), K);
    ResolvedEntry e = res.entries().get(0);
    assertThat(e.status()).isEqualTo(ResolvedEntry.Status.RESOLVED);
    assertThat(e.effective()).as("a claim never beats an observation").isEqualTo(observed);
    assertThat(e.contested()).containsExactly(claim);
  }

  @Test
  void aLowerRankedAgreeingFactIsCorroborationNotContest() {
    var observed = fact("enabled", "true", Basis.OBSERVED, before(20), null);
    var claim = fact("enabled", "true", Basis.ASSERTED, before(5), null);
    ResolvedEntry e = FactResolver.resolve(List.of(observed, claim), K).entries().get(0);
    assertThat(e.contested()).isEmpty();
    assertThat(e.corroborating()).containsExactly(claim);
  }

  @Test
  void equalRankFactsThatDisagreeAreDisputedAndNothingIsDiscarded() {
    var a = fact("enabled", "true", Basis.OBSERVED, before(20), null);
    var b = fact("enabled", "false", Basis.OBSERVED, before(10), null);
    var lowerClaim = fact("enabled", "true", Basis.ASSERTED, before(5), null);
    ResolvedEntry e = FactResolver.resolve(List.of(a, b, lowerClaim), K).entries().get(0);
    assertThat(e.status()).isEqualTo(ResolvedEntry.Status.DISPUTED);
    assertThat(e.effective()).isNull();
    assertThat(e.competing()).containsExactly(a, b);
    assertThat(e.contested()).containsExactly(lowerClaim);
  }

  @Test
  void equalRankFactsThatAgreeResolveToTheLatestAndCorroborate() {
    var a = fact("enabled", "true", Basis.OBSERVED, before(20), null);
    var b = fact("enabled", "true", Basis.OBSERVED, before(10), null);
    ResolvedEntry e = FactResolver.resolve(List.of(a, b), K).entries().get(0);
    assertThat(e.status()).isEqualTo(ResolvedEntry.Status.RESOLVED);
    assertThat(e.effective()).isEqualTo(b);
    assertThat(e.corroborating()).containsExactly(a);
  }

  @Test
  void manyCardinalityRelationshipsResolveIndependentlyPerRelatedObject() {
    UUID asset1 = UUID.randomUUID();
    UUID asset2 = UUID.randomUUID();
    var r1 =
        view("grants_access_to", null, Basis.OBSERVED, before(10), null, Cardinality.MANY, asset1);
    var r2 =
        view("grants_access_to", null, Basis.OBSERVED, before(9), null, Cardinality.MANY, asset2);
    var res = FactResolver.resolve(List.of(r1, r2), K);
    assertThat(res.entries()).hasSize(2);
    assertThat(res.entries()).allMatch(e -> e.status() == ResolvedEntry.Status.RESOLVED);
  }

  @Test
  void oneCardinalityRelationshipsToDifferentObjectsAreInConflict() {
    UUID unit1 = UUID.randomUUID();
    UUID unit2 = UUID.randomUUID();
    var r1 = view("member_of", null, Basis.OBSERVED, before(10), null, Cardinality.ONE, unit1);
    var r2 = view("member_of", null, Basis.OBSERVED, before(9), null, Cardinality.ONE, unit2);
    var res = FactResolver.resolve(List.of(r1, r2), K);
    assertThat(res.entries()).hasSize(1);
    assertThat(res.entries().get(0).status()).isEqualTo(ResolvedEntry.Status.DISPUTED);
  }

  @Test
  void resolutionIsDeterministicRegardlessOfInputOrder() {
    var a = fact("enabled", "true", Basis.OBSERVED, before(20), null);
    var b = fact("enabled", "false", Basis.OBSERVED, before(10), null);
    var c = fact("privileged", "true", Basis.OBSERVED, before(10), null);
    assertThat(FactResolver.resolve(List.of(a, b, c), K))
        .isEqualTo(FactResolver.resolve(List.of(c, b, a), K));
  }
}
