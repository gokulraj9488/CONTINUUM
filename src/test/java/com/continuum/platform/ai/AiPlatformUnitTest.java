package com.continuum.platform.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.platform.ai.policy.AiPolicy;
import com.continuum.platform.error.ValidationException;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The tenant AI policy document: strict, complete, and unable to send real personal values. */
class AiPlatformUnitTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Set<String> PROVIDERS = Set.of("stub", "gemini", "groq");
  private static final Set<String> KEYS = Set.of("stub-a", "gemini-flash-a");

  @Test
  void theDefaultPolicyRoundTripsAndKeepsAiOffAndFreeTextExcluded() {
    AiPolicy d = AiPolicy.defaults();
    assertThat(d.enabled()).isFalse();
    assertThat(d.evidenceText()).isEqualTo(AiPolicy.EvidenceText.EXCLUDE);
    assertThat(d.humanTextInContext()).isEqualTo(AiPolicy.HumanText.EXCLUDE);
    AiPolicy back = AiPolicy.parse(d.toJson(JSON), PROVIDERS, KEYS, false);
    assertThat(back.toJson(JSON)).isEqualTo(d.toJson(JSON));
  }

  @Test
  void unknownKeysRealPersonalValuesAndFreeTextWithoutOperatorPermissionAreRefused() {
    ObjectNode p = AiPolicy.defaults().toJson(JSON);
    p.put("sendEverything", true);
    assertThatThrownBy(() -> AiPolicy.parse(p, PROVIDERS, KEYS, false))
        .isInstanceOfSatisfying(
            ValidationException.class,
            e -> assertThat(e.code()).isEqualTo("AI_POLICY_UNKNOWN_KEY"));
    ObjectNode realValues = AiPolicy.defaults().toJson(JSON);
    ((ObjectNode) realValues.path("personalData")).put("PERSON_NAME", "SEND");
    assertThatThrownBy(() -> AiPolicy.parse(realValues, PROVIDERS, KEYS, false))
        .isInstanceOfSatisfying(
            ValidationException.class,
            e -> assertThat(e.code()).isEqualTo("AI_POLICY_PERSONAL_DATA"));
    ObjectNode evidence = AiPolicy.defaults().toJson(JSON);
    evidence.put("evidenceText", "INCLUDE");
    assertThatThrownBy(() -> AiPolicy.parse(evidence, PROVIDERS, KEYS, false))
        .isInstanceOfSatisfying(
            ValidationException.class,
            e -> assertThat(e.code()).isEqualTo("AI_POLICY_FREE_TEXT_NOT_PERMITTED"));
    assertThat(AiPolicy.parse(evidence, PROVIDERS, KEYS, true).evidenceText())
        .isEqualTo(AiPolicy.EvidenceText.INCLUDE);
    ObjectNode route = AiPolicy.defaults().toJson(JSON);
    ((ObjectNode) route.path("routes")).putArray("CONSEQUENCE_ANALYSIS").add("unknown-model");
    assertThatThrownBy(() -> AiPolicy.parse(route, PROVIDERS, KEYS, false))
        .isInstanceOfSatisfying(
            ValidationException.class,
            e -> assertThat(e.code()).isEqualTo("AI_POLICY_MODEL_UNKNOWN"));
  }

  @Test
  void changedKeysNameWhatChangedButNeverValues() {
    ObjectNode before = AiPolicy.defaults().toJson(JSON);
    ObjectNode after = before.deepCopy();
    after.put("enabled", true);
    ((ObjectNode) after.path("routes")).putArray("SIMILAR_CASES").add("stub-a");
    ((ObjectNode) after.path("budget")).put("monthlyTokenCap", 5);
    assertThat(AiPolicy.changedKeys(before, after))
        .containsExactly("budget", "enabled", "routes.SIMILAR_CASES");
  }
}
