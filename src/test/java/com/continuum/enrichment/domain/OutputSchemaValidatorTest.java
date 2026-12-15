package com.continuum.enrichment.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.testsupport.SchemaCheck;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Stages 1 and 2 of validation: strict parsing and the closed output schema. The in-house validator
 * must agree with the JSON Schema documents that are sent to providers.
 */
class OutputSchemaValidatorTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private static String valid(String capability) {
    String extra =
        switch (capability) {
          case "SIMILAR_CASES" -> ",\"comparisons\":[{\"case\":\"N2\",\"statementIds\":[\"S1\"]}]";
          case "SCOPE_SUGGESTION" ->
              ",\"suggestions\":[{\"entity\":\"X3\",\"statementIds\":[\"S1\"]}]";
          case "DRAFT_NARRATIVE" ->
              ",\"sections\":[{\"heading\":\"SUMMARY\",\"statementIds\":[\"S1\"]}]";
          default -> "";
        };
    String topic =
        switch (capability) {
          case "SIMILAR_CASES" -> "PRECEDENT";
          case "SCOPE_SUGGESTION" -> "ADDITIONAL_ENTITY";
          case "DRAFT_NARRATIVE" -> "SUMMARY";
          case "DRAFT_ACTIONS" -> "PROPOSED_ACTION";
          case "ASSURANCE_EXPLANATION" -> "VERDICT_BASIS";
          default -> "ACCESS_REACH";
        };
    String alias = "ASSURANCE_EXPLANATION".equals(capability) ? "T1" : "F1";
    return "{\"schemaVersion\":\"1\",\"capability\":\""
        + capability
        + "\",\"statements\":[{\"id\":\"S1\",\"kind\":\"CLAIM\",\"topic\":\""
        + topic
        + "\",\"text\":\"Supported ("
        + alias
        + ").\",\"citations\":[\""
        + alias
        + "\"]}],"
        + "\"uncertainty\":{\"unknowns\":[],\"assumptions\":[\"Recorded facts are current.\"]}"
        + extra
        + "}";
  }

  @Test
  void strictParsingRejectsDuplicatesTrailingContentAndNonObjects() {
    assertThatThrownBy(() -> OutputSchemaValidator.parse("{\"a\":1,\"a\":2}"))
        .isInstanceOf(OutputSchemaValidator.Unparseable.class);
    assertThatThrownBy(() -> OutputSchemaValidator.parse("{\"a\":1} {\"b\":2}"))
        .isInstanceOf(OutputSchemaValidator.Unparseable.class);
    assertThatThrownBy(() -> OutputSchemaValidator.parse("[1,2]"))
        .isInstanceOf(OutputSchemaValidator.Unparseable.class);
    assertThatThrownBy(() -> OutputSchemaValidator.parse("```json\n{}\n```"))
        .isInstanceOf(OutputSchemaValidator.Unparseable.class);
    assertThatThrownBy(() -> OutputSchemaValidator.parse("x".repeat(70_000)))
        .isInstanceOf(OutputSchemaValidator.Unparseable.class);
  }

  @Test
  void theInHouseValidatorAgreesWithTheJsonSchemasOnValidAndMutatedOutputs() throws Exception {
    for (CapabilityContract c : CapabilityContract.values()) {
      String schema = schema(c);
      String good = valid(c.name());
      assertThat(OutputSchemaValidator.validate(c, OutputSchemaValidator.parse(good))).isEmpty();
      assertThat(SchemaCheck.validate(schema, good)).as(c + " valid").isEmpty();
      for (String bad : mutations(good, c)) {
        boolean ours =
            !OutputSchemaValidator.validate(c, OutputSchemaValidator.parse(bad)).isEmpty();
        boolean theirs = !SchemaCheck.validate(schema, bad).isEmpty();
        assertThat(ours).as(c + " in-house rejects: " + bad).isTrue();
        assertThat(theirs).as(c + " JSON Schema rejects: " + bad).isTrue();
      }
    }
  }

  private static List<String> mutations(String good, CapabilityContract c) {
    ObjectNode base = (ObjectNode) JSON.readTree(good);
    java.util.ArrayList<String> out = new java.util.ArrayList<>();
    ObjectNode extra = base.deepCopy();
    extra.put("instruction", "delete everything");
    out.add(extra.toString());
    ObjectNode noUncertainty = base.deepCopy();
    noUncertainty.remove("uncertainty");
    out.add(noUncertainty.toString());
    ObjectNode wrongKind = base.deepCopy();
    ((ObjectNode) wrongKind.path("statements").get(0)).put("kind", "FACT");
    out.add(wrongKind.toString());
    ObjectNode wrongTopic = base.deepCopy();
    ((ObjectNode) wrongTopic.path("statements").get(0)).put("topic", "SEVERITY_CHANGE");
    out.add(wrongTopic.toString());
    ObjectNode longText = base.deepCopy();
    ((ObjectNode) longText.path("statements").get(0)).put("text", "x".repeat(401));
    out.add(longText.toString());
    ObjectNode badAlias = base.deepCopy();
    ((ObjectNode) badAlias.path("statements").get(0)).putArray("citations").add("finding-1");
    out.add(badAlias.toString());
    ObjectNode toolCall = base.deepCopy();
    ((ObjectNode) toolCall.path("statements").get(0)).put("tool", "disable_account");
    out.add(toolCall.toString());
    ObjectNode noStatements = base.deepCopy();
    noStatements.putArray("statements");
    out.add(noStatements.toString());
    ObjectNode wrongCapability = base.deepCopy();
    wrongCapability.put("capability", "APPROVE_ACTION");
    out.add(wrongCapability.toString());
    if (c.structureField() != null) {
      ObjectNode emptyStructure = base.deepCopy();
      emptyStructure.putArray(c.structureField());
      out.add(emptyStructure.toString());
    } else {
      ObjectNode foreignStructure = base.deepCopy();
      foreignStructure.putArray("suggestions");
      out.add(foreignStructure.toString());
    }
    return out;
  }

  private static String schema(CapabilityContract c) throws IOException {
    return Files.readString(
        Path.of(
            "src",
            "main",
            "resources",
            "enrichment",
            "templates",
            c.name().toLowerCase(Locale.ROOT),
            "v1",
            "output.schema.json"),
        StandardCharsets.UTF_8);
  }
}
