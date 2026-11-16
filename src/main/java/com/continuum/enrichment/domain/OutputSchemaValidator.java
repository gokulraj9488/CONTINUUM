package com.continuum.enrichment.domain;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stages 1 and 2 of validation (section 10.1): a strict parse of the envelope and a strict check
 * against the capability's closed output schema. It implements exactly the constraints of the
 * template's {@code output.schema.json} (a test keeps the two in agreement); everything not allowed
 * is rejected, so there is no field that could carry an instruction, a tool call, a URL or a state
 * change.
 */
public final class OutputSchemaValidator {

  public static final int MAX_OUTPUT_BYTES = 65_536;
  private static final Pattern STATEMENT_ID = Pattern.compile("^S[1-9][0-9]?$");

  private static final JsonMapper STRICT =
      JsonMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .build();

  /** The raw output could not be read as one JSON object. */
  public static final class Unparseable extends Exception {
    private static final long serialVersionUID = 1L;
    private final String code;

    Unparseable(String code) {
      super(code, null, false, false);
      this.code = code;
    }

    public String code() {
      return code;
    }
  }

  private OutputSchemaValidator() {}

  public static JsonNode parse(String raw) throws Unparseable {
    if (raw == null || raw.isBlank()) {
      throw new Unparseable("EMPTY");
    }
    if (raw.getBytes(StandardCharsets.UTF_8).length > MAX_OUTPUT_BYTES) {
      throw new Unparseable("TOO_LARGE");
    }
    JsonNode root;
    try {
      root = STRICT.readTree(raw);
    } catch (JacksonException e) {
      throw new Unparseable("INVALID_JSON");
    }
    if (root == null || !root.isObject()) {
      throw new Unparseable("NOT_AN_OBJECT");
    }
    return root;
  }

  /** Returns the schema violations (empty when valid). Each is a short code with a path. */
  public static List<String> validate(CapabilityContract contract, JsonNode root) {
    List<String> errors = new ArrayList<>();
    Set<String> expected =
        new HashSet<>(Set.of("schemaVersion", "capability", "statements", "uncertainty"));
    if (contract.structureField() != null) {
      expected.add(contract.structureField());
    }
    for (String name : root.propertyNames()) {
      if (!expected.contains(name)) {
        errors.add("UNKNOWN_FIELD:" + name);
      }
    }
    for (String name : expected) {
      if (!root.has(name)) {
        errors.add("MISSING_FIELD:" + name);
      }
    }
    if (!errors.isEmpty()) {
      return errors;
    }
    if (!"1".equals(text(root.get("schemaVersion")))) {
      errors.add("SCHEMA_VERSION");
    }
    if (!contract.name().equals(text(root.get("capability")))) {
      errors.add("CAPABILITY_MISMATCH");
    }
    Set<String> ids = statements(contract, root.get("statements"), errors);
    uncertainty(root.get("uncertainty"), errors);
    if (contract.structureField() != null) {
      structure(contract, root.get(contract.structureField()), errors);
    }
    if (errors.isEmpty() && ids.isEmpty()) {
      errors.add("NO_STATEMENTS");
    }
    return errors;
  }

  private static Set<String> statements(
      CapabilityContract contract, JsonNode arr, List<String> errors) {
    Set<String> ids = new HashSet<>();
    if (!arr.isArray() || arr.size() < 1 || arr.size() > 12) {
      errors.add("STATEMENTS_COUNT");
      return ids;
    }
    int i = 0;
    for (JsonNode s : arr) {
      String p = "statements[" + i++ + "]";
      if (!exactly(s, Set.of("id", "kind", "topic", "text", "citations"))) {
        errors.add("STATEMENT_SHAPE:" + p);
        continue;
      }
      String id = text(s.get("id"));
      if (id == null || !STATEMENT_ID.matcher(id).matches() || !ids.add(id)) {
        errors.add("STATEMENT_ID:" + p);
      }
      String kind = text(s.get("kind"));
      if (!"CLAIM".equals(kind) && !"HYPOTHESIS".equals(kind)) {
        errors.add("STATEMENT_KIND:" + p);
      }
      String topic = text(s.get("topic"));
      if (topic == null || !contract.topics().contains(topic)) {
        errors.add("STATEMENT_TOPIC:" + p);
      }
      String t = text(s.get("text"));
      if (t == null || t.isEmpty() || t.length() > 400) {
        errors.add("STATEMENT_TEXT:" + p);
      }
      JsonNode c = s.get("citations");
      if (!c.isArray() || c.size() > 8) {
        errors.add("CITATIONS:" + p);
      } else {
        Set<String> seen = new HashSet<>();
        for (JsonNode a : c) {
          String alias = text(a);
          if (alias == null || !AliasMap.ALIAS.matcher(alias).matches() || !seen.add(alias)) {
            errors.add("CITATION_FORMAT:" + p);
          }
        }
      }
    }
    return ids;
  }

  private static void uncertainty(JsonNode u, List<String> errors) {
    if (!exactly(u, Set.of("unknowns", "assumptions"))) {
      errors.add("UNCERTAINTY_SHAPE");
      return;
    }
    for (String f : List.of("unknowns", "assumptions")) {
      JsonNode a = u.get(f);
      if (!a.isArray() || a.size() > 8) {
        errors.add("UNCERTAINTY_" + f.toUpperCase(java.util.Locale.ROOT));
        continue;
      }
      for (JsonNode e : a) {
        String t = text(e);
        if (t == null || t.isEmpty() || t.length() > 300) {
          errors.add("UNCERTAINTY_ITEM");
        }
      }
    }
  }

  private static void structure(CapabilityContract contract, JsonNode arr, List<String> errors) {
    int max = contract == CapabilityContract.DRAFT_NARRATIVE ? 4 : 5;
    if (!arr.isArray() || arr.size() < 1 || arr.size() > max) {
      errors.add("STRUCTURE_COUNT");
      return;
    }
    String key =
        switch (contract) {
          case SIMILAR_CASES -> "case";
          case SCOPE_SUGGESTION -> "entity";
          default -> "heading";
        };
    Set<String> headings = new HashSet<>();
    for (JsonNode e : arr) {
      if (!exactly(e, Set.of(key, "statementIds"))) {
        errors.add("STRUCTURE_SHAPE");
        continue;
      }
      String v = text(e.get(key));
      if (contract == CapabilityContract.DRAFT_NARRATIVE) {
        if (v == null || !CapabilityContract.SECTION_HEADINGS.contains(v) || !headings.add(v)) {
          errors.add("SECTION_HEADING");
        }
      } else if (v == null || !AliasMap.ALIAS.matcher(v).matches()) {
        errors.add("STRUCTURE_ALIAS");
      }
      JsonNode ids = e.get("statementIds");
      if (!ids.isArray() || ids.size() < 1 || ids.size() > 12) {
        errors.add("STRUCTURE_STATEMENT_IDS");
      } else {
        for (JsonNode id : ids) {
          String s = text(id);
          if (s == null || !STATEMENT_ID.matcher(s).matches()) {
            errors.add("STRUCTURE_STATEMENT_ID");
          }
        }
      }
    }
  }

  private static boolean exactly(JsonNode n, Set<String> fields) {
    if (n == null || !n.isObject() || n.size() != fields.size()) {
      return false;
    }
    for (String f : fields) {
      if (!n.has(f)) {
        return false;
      }
    }
    return true;
  }

  private static String text(JsonNode n) {
    return n != null && n.isString() ? n.asString() : null;
  }
}
