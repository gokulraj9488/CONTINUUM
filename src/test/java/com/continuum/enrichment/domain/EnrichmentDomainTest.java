package com.continuum.enrichment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.ai.policy.PersonalDataCategory;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Aliases, similar-case scoring, untrusted-text scrubbing and canonical hashing. */
class EnrichmentDomainTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Instant NOW = Instant.parse("2026-11-15T12:00:00Z");

  @Test
  void aliasesAreDeterministicPerKindAndRoundTripWithoutLoss() {
    AliasMap m = new AliasMap();
    UUID a = UUID.randomUUID();
    UUID b = UUID.randomUUID();
    assertThat(m.alias(AliasKind.X, a)).isEqualTo("X1");
    assertThat(m.alias(AliasKind.F, b, null, a, "enabled")).isEqualTo("F1");
    assertThat(m.alias(AliasKind.X, b)).isEqualTo("X2");
    assertThat(m.alias(AliasKind.X, a)).isEqualTo("X1");
    AliasMap back = AliasMap.fromJson(m.toJson(JSON));
    assertThat(back.get("F1").orElseThrow().predicate()).isEqualTo("enabled");
    assertThat(back.get("F1").orElseThrow().entityId()).isEqualTo(a);
    assertThat(back.alias(AliasKind.X, UUID.randomUUID())).isEqualTo("X3");
    assertThat(AliasMap.ALIAS.matcher("X10000").matches()).isFalse();
    assertThat(AliasMap.ALIAS.matcher("S1").matches()).isFalse();
  }

  @Test
  void similarCasesAreScoredDeterministicallyWithMatchedFeatures() {
    UUID control = UUID.randomUUID();
    var subject =
        new SimilarityScorer.Features(
            UUID.randomUUID(),
            "ACCESS_NOT_REVOKED",
            Set.of("accounts", "controls"),
            Set.of(control),
            "HIGH",
            NOW);
    var same =
        new SimilarityScorer.Features(
            UUID.randomUUID(),
            "ACCESS_NOT_REVOKED",
            Set.of("accounts", "controls"),
            Set.of(control),
            "HIGH",
            NOW.minusSeconds(86_400));
    var differentType =
        new SimilarityScorer.Features(
            UUID.randomUUID(),
            "OTHER",
            Set.of("accounts"),
            Set.of(),
            "LOW",
            NOW.minusSeconds(86_400));
    var old =
        new SimilarityScorer.Features(
            UUID.randomUUID(),
            "ACCESS_NOT_REVOKED",
            Set.of("accounts", "controls"),
            Set.of(control),
            "HIGH",
            NOW.minusSeconds(400L * 86_400));
    var scored = SimilarityScorer.score(subject, same, NOW);
    assertThat(scored.score()).isBetween(99, 100);
    assertThat(scored.matchedFeatures())
        .contains(
            "SAME_FINDING_TYPE", "CONTROLS_OBLIGATIONS_RISKS_OVERLAP", "SAME_SEVERITY", "RECENT");
    List<SimilarityScorer.Scored> top =
        SimilarityScorer.top(subject, List.of(differentType, old, same), NOW);
    assertThat(top)
        .extracting(SimilarityScorer.Scored::findingId)
        .containsExactly(same.findingId());
  }

  @Test
  void untrustedTextIsScrubbedOfKnownAndPatternedPersonalValuesAndCapped() {
    TextScrubber s = new TextScrubber();
    s.know("Zebra Canary-7731", "PERSON(X1)");
    String out =
        s.scrub(
            "Laptop of Zebra Canary-7731, mail zebra7731@canary.test, call +44 20 7946 0958, NI QQ 12 34 56 C,"
                + " ssn 123-45-6789, id 1f0e9d3c-0000-4000-8000-123456789abc on 2026-03-10\u0007");
    assertThat(out)
        .contains(
            "PERSON(X1)",
            "[REDACTED:EMAIL]",
            "[REDACTED:PHONE]",
            "[REDACTED:NATIONAL_ID]",
            "[REDACTED:IDENTIFIER]",
            "2026-03-10")
        .doesNotContain("Zebra", "zebra7731", "7946", "123-45-6789", "1f0e9d3c", "\u0007");
    assertThat(s.counts())
        .containsKeys(
            "KNOWN_PERSONAL_VALUE", "EMAIL", "PHONE", "NATIONAL_ID", "INTERNAL_IDENTIFIER");
    assertThat(s.scrub("y".repeat(900))).hasSize(TextScrubber.MAX_UNTRUSTED_CHARS);
  }

  @Test
  void personalPredicatesAreMappedAndUnmappedOnesFailClosed() {
    assertThat(PersonalDataRules.category("PERSON", "display_name"))
        .contains(PersonalDataCategory.PERSON_NAME);
    assertThat(PersonalDataRules.categoryOrFailClosed("PERSON", "shoe_size"))
        .isEqualTo(PersonalDataCategory.OTHER_PERSONAL);
    assertThat(PersonalDataRules.token(PersonalDataCategory.PERSON_NAME, "X1"))
        .isEqualTo("PERSON(X1)");
    assertThat(PersonalDataRules.token(PersonalDataCategory.PHONE, "X1"))
        .isEqualTo("[REDACTED:PHONE]");
  }

  @Test
  void theCanonicalHashIgnoresKeyOrder() {
    var a = JSON.readTree("{\"b\":1,\"a\":{\"y\":2,\"x\":[3,{\"q\":1,\"p\":2}]}}");
    var b = JSON.readTree("{\"a\":{\"x\":[3,{\"p\":2,\"q\":1}],\"y\":2},\"b\":1}");
    assertThat(Canonical.sha256(Canonical.canonical(JSON, a)))
        .isEqualTo(Canonical.sha256(Canonical.canonical(JSON, b)));
  }
}
