package com.continuum.intelligence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.intelligence.domain.Rule;
import com.continuum.intelligence.domain.RuleParser;
import com.continuum.platform.error.ValidationException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** The rule language is closed: anything outside the vocabulary is refused before it is stored. */
class RuleParserTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private final RuleParser parser = new RuleParser(Set.of("entity_resolution_review_required:1"));

  static String builtIn(String key) {
    try (InputStream in =
        RuleParserTest.class.getResourceAsStream("/intelligence/rules/" + key + ".json")) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static final String MINIMAL =
      """
      {"ruleKey":"R-TEST-1","rootType":"PERSON",
       "triggers":[{"predicate":"employment_status","root":"self"}],
       "conditions":[{"op":"fact","entity":"root","predicate":"employment_status","test":{"eq":"TERMINATED"}}],
       "output":{"findingType":"TEST_FINDING","severity":{"base":"LOW"}}}
      """;

  private Rule parse(String doc) {
    return parser.parse(JSON.readTree(doc));
  }

  private void rejects(String doc, String fragment) {
    assertThatThrownBy(() -> parse(doc))
        .isInstanceOf(ValidationException.class)
        .hasFieldOrPropertyWithValue("code", "RULE_INVALID")
        .hasMessageContaining(fragment);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"R-ACCESS-001", "R-ACCESS-002", "R-CONTROL-001", "R-VENDOR-001", "R-IDENTITY-001"})
  void everyBuiltInRuleIsValid(String key) {
    Rule rule = parse(builtIn(key));
    assertThat(rule.ruleKey()).isEqualTo(key);
    assertThat(rule.triggers()).isNotEmpty();
    assertThat(rule.conditions()).isNotEmpty();
  }

  @Test
  void aMinimalRuleParses() {
    assertThat(parse(MINIMAL).output().findingType()).isEqualTo("TEST_FINDING");
  }

  @Test
  void unknownOperationsAndPropertiesAreRefused() {
    rejects(MINIMAL.replace("\"op\":\"fact\"", "\"op\":\"exec\""), "unknown operation");
    rejects(MINIMAL.replace("\"rootType\"", "\"script\":\"x\",\"rootType\""), "unknown property");
    rejects(
        MINIMAL.replace(
            "\"test\":{\"eq\":\"TERMINATED\"}", "\"test\":{\"eq\":\"A\",\"neq\":\"B\"}"),
        "exactly one");
    rejects(MINIMAL.replace("{\"eq\":\"TERMINATED\"}", "{\"matches\":\".*\"}"), "exactly one");
  }

  @Test
  void namesMustBeDefinedBeforeTheyAreUsed() {
    rejects(MINIMAL.replace("\"entity\":\"root\"", "\"entity\":\"ghost\""), "not defined");
    rejects(
        MINIMAL.replace(
            "\"conditions\":[",
            "\"conditions\":[{\"op\":\"related\",\"bind\":\"root\",\"from\":\"root\",\"predicate\":\"holds\",\"direction\":\"out\"},"),
        "already defined");
  }

  @Test
  void onlyRegisteredFunctionsMayBeCalled() {
    rejects(
        MINIMAL.replace(
            "\"conditions\":[",
            "\"conditions\":[{\"op\":\"function\",\"name\":\"evil\",\"version\":\"1\"},"),
        "unknown rule function");
    assertThat(
            parse(
                MINIMAL.replace(
                    "\"conditions\":[",
                    "\"conditions\":[{\"op\":\"function\",\"name\":\"entity_resolution_review_required\",\"version\":\"1\"},")))
        .isNotNull();
  }

  @Test
  void valuesAreBoundedAndTyped() {
    rejects(MINIMAL.replace("\"base\":\"LOW\"", "\"base\":\"SEVERE\""), "severity");
    rejects(
        MINIMAL.replace("\"rootType\":\"PERSON\"", "\"rootType\":\"person\""), "invalid format");
    rejects(
        MINIMAL.replace("\"ruleKey\":\"R-TEST-1\"", "\"ruleKey\":\"bad key\""), "invalid format");
    rejects(
        MINIMAL.replace("\"output\"", "\"freshness\":{\"enabled\":\"tomorrow\"},\"output\""),
        "ISO-8601");
    rejects(
        MINIMAL.replace(
            "\"output\"",
            "\"effective\":{\"from\":\"2026-02-01T00:00:00Z\",\"to\":\"2026-01-01T00:00:00Z\"},\"output\""),
        "after the start");
    rejects(
        MINIMAL.replace(
            "\"triggers\":[{\"predicate\":\"employment_status\",\"root\":\"self\"}]",
            "\"triggers\":[]"),
        "1 to 10");
  }

  @Test
  void aRuleCannotLoopOrGrowWithoutBound() {
    String clause =
        "{\"op\":\"fact\",\"entity\":\"root\",\"predicate\":\"employment_status\",\"test\":{\"exists\":true}}";
    String tooMany =
        String.join(",", java.util.Collections.nCopies(RuleParser.MAX_CLAUSES + 1, clause));
    String doc =
        "{\"ruleKey\":\"R-TEST-2\",\"rootType\":\"PERSON\","
            + "\"triggers\":[{\"predicate\":\"employment_status\",\"root\":\"self\"}],"
            + "\"conditions\":["
            + tooMany
            + "],"
            + "\"output\":{\"findingType\":\"TEST_FINDING\",\"severity\":{\"base\":\"LOW\"}}}";
    rejects(doc, "items");
  }

  @Test
  void relatedClausesNeedABindingUnlessTheyAssertAbsence() {
    rejects(
        MINIMAL.replace(
            "\"conditions\":[",
            "\"conditions\":[{\"op\":\"related\",\"from\":\"root\",\"predicate\":\"holds\",\"direction\":\"out\"},"),
        "bind is required");
    assertThat(
            parse(
                MINIMAL.replace(
                    "\"conditions\":[",
                    "\"conditions\":[{\"op\":\"related\",\"from\":\"root\",\"predicate\":\"holds\",\"direction\":\"in\",\"quantifier\":\"none\"},")))
        .isNotNull();
  }

  @Test
  void escalationsAndConsequenceStepsMustReferenceDefinedNames() {
    rejects(
        MINIMAL.replace(
            "\"severity\":{\"base\":\"LOW\"}",
            "\"severity\":{\"base\":\"LOW\",\"escalate\":[{\"entity\":\"ghost\",\"predicate\":\"privileged\",\"eq\":true,\"to\":\"HIGH\"}]}"),
        "not defined");
    rejects(
        MINIMAL.replace(
            "\"severity\":{\"base\":\"LOW\"}",
            "\"severity\":{\"base\":\"LOW\"},\"consequence\":[{\"name\":\"x\",\"from\":\"ghost\",\"predicate\":\"mitigates\",\"direction\":\"out\"}]"),
        "not defined");
    List<String> ok =
        List.of(
            "\"consequence\":[{\"name\":\"risks\",\"from\":\"root\",\"predicate\":\"mitigates\",\"direction\":\"out\"}]");
    assertThat(
            parse(
                MINIMAL.replace(
                    "\"severity\":{\"base\":\"LOW\"}",
                    "\"severity\":{\"base\":\"LOW\"}," + ok.get(0))))
        .isNotNull();
  }

  @Test
  void everyCompleteRuleInTheAuthoringGuideIsValid() throws IOException {
    String guide =
        java.nio.file.Files.readString(
            java.nio.file.Path.of("docs", "RULE_AUTHORING_GUIDE.md"), StandardCharsets.UTF_8);
    java.util.regex.Matcher m =
        java.util.regex.Pattern.compile("```json\\n(.*?)\\n```", java.util.regex.Pattern.DOTALL)
            .matcher(guide);
    int checked = 0;
    while (m.find()) {
      if (m.group(1).contains("\"ruleKey\"")) {
        assertThat(parse(m.group(1)).ruleKey()).isNotBlank();
        checked++;
      }
    }
    assertThat(checked).as("the guide contains a complete example rule").isGreaterThanOrEqualTo(1);
  }
}
