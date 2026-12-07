package com.continuum.assurance.app;

import com.continuum.assurance.domain.AssuranceModel;
import com.continuum.assurance.domain.AssuranceModel.AssessedAccount;
import com.continuum.assurance.domain.AssuranceModel.Claim;
import com.continuum.platform.error.ValidationException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Strict reader of the structured assessment submission (schema version 1).
 *
 * <p>Nothing is defaulted: a missing field, a field of the wrong type or an unknown field is an
 * error, never an implied "no exceptions" or "zero accounts". The assessment is a set of claims
 * made by its producer; this class never marks any of them as verified.
 */
final class AssessmentParser {

  static final int MAX_CLAIMS = 500;
  static final int MAX_ACCOUNTS = 20_000;
  static final int MAX_REFS = 100;

  private static final Set<String> TOP =
      Set.of(
          "schemaVersion",
          "controlFamily",
          "sourceSystem",
          "sourceRef",
          "controlRef",
          "asOf",
          "conclusion",
          "producedBy",
          "declaredPrivilegedAccountCount",
          "claims",
          "reviewedAccounts",
          "evidenceRefs");
  private static final Pattern SOURCE = Pattern.compile("^[a-z0-9][a-z0-9._:-]{0,127}$");
  private static final Pattern KEY = Pattern.compile("^[A-Za-z0-9_.-]{1,64}$");
  private static final Pattern REF = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:/ -]{0,199}$");

  record Parsed(
      String sourceSystem,
      String sourceRef,
      String controlRef,
      Instant asOf,
      String conclusion,
      String producedByKind,
      String producedByName,
      int declaredCount,
      List<Claim> claims,
      List<AssessedAccount> accounts,
      List<String> evidenceRefs) {}

  private AssessmentParser() {}

  static Parsed parse(JsonMapper mapper, String json) {
    JsonNode root;
    try {
      root = mapper.readTree(json);
    } catch (JacksonException e) {
      throw bad("ASSESSMENT_NOT_JSON", "The submission is not valid JSON");
    }
    if (root == null || !root.isObject()) {
      throw bad("ASSESSMENT_NOT_OBJECT", "The submission must be a JSON object");
    }
    for (String name : root.propertyNames()) {
      if (!TOP.contains(name)) {
        throw bad("ASSESSMENT_UNKNOWN_FIELD", "Unknown field: " + name);
      }
    }
    if (!"1".equals(text(root, "schemaVersion", 1, 10))) {
      throw bad("ASSESSMENT_SCHEMA_UNSUPPORTED", "schemaVersion must be \"1\"");
    }
    if (!"PRIVILEGED_ACCESS_REVIEW".equals(text(root, "controlFamily", 1, 100))) {
      throw bad("ASSESSMENT_CONTROL_UNSUPPORTED", "controlFamily must be PRIVILEGED_ACCESS_REVIEW");
    }
    String source = text(root, "sourceSystem", 1, 128);
    if (!SOURCE.matcher(source).matches()) {
      throw bad("ASSESSMENT_SOURCE_INVALID", "sourceSystem is malformed");
    }
    String sourceRef = text(root, "sourceRef", 1, 200);
    String controlRef = text(root, "controlRef", 1, 200);
    Instant asOf;
    try {
      asOf = Instant.parse(text(root, "asOf", 1, 40));
    } catch (DateTimeParseException e) {
      throw bad(
          "ASSESSMENT_FIELD_INVALID",
          "asOf must be an ISO-8601 instant, e.g. 2026-09-30T00:00:00Z");
    }
    String conclusion = text(root, "conclusion", 1, 20);
    if (!Set.of("PASSED", "FAILED", "EXCEPTIONS").contains(conclusion)) {
      throw bad("ASSESSMENT_FIELD_INVALID", "conclusion must be PASSED, FAILED or EXCEPTIONS");
    }
    JsonNode by = require(root, "producedBy");
    if (!by.isObject()) {
      throw bad("ASSESSMENT_FIELD_INVALID", "producedBy must be an object");
    }
    for (String name : by.propertyNames()) {
      if (!name.equals("kind") && !name.equals("name")) {
        throw bad("ASSESSMENT_UNKNOWN_FIELD", "Unknown field: producedBy." + name);
      }
    }
    String kind = text(by, "kind", 1, 10);
    if (!Set.of("HUMAN", "AI", "TOOL").contains(kind)) {
      throw bad("ASSESSMENT_FIELD_INVALID", "producedBy.kind must be HUMAN, AI or TOOL");
    }
    String byName = text(by, "name", 1, 200);
    int declared =
        nonNegativeInt(
            require(root, "declaredPrivilegedAccountCount"), "declaredPrivilegedAccountCount");

    List<Claim> claims = claims(require(root, "claims"));
    List<AssessedAccount> accounts = accounts(require(root, "reviewedAccounts"));
    List<String> refs = refs(require(root, "evidenceRefs"));
    return new Parsed(
        source,
        sourceRef,
        controlRef,
        asOf,
        conclusion,
        kind,
        byName,
        declared,
        claims,
        accounts,
        refs);
  }

  private static List<Claim> claims(JsonNode n) {
    if (!n.isArray() || n.isEmpty() || n.size() > MAX_CLAIMS) {
      throw bad(
          "ASSESSMENT_FIELD_INVALID", "claims must be an array of 1 to " + MAX_CLAIMS + " claims");
    }
    List<Claim> out = new ArrayList<>();
    Set<String> keys = new HashSet<>();
    for (JsonNode c : n) {
      if (!c.isObject()) {
        throw bad("ASSESSMENT_FIELD_INVALID", "Each claim must be an object");
      }
      for (String name : c.propertyNames()) {
        if (!Set.of("key", "type", "statement", "value").contains(name)) {
          throw bad("ASSESSMENT_UNKNOWN_FIELD", "Unknown field: claims[]." + name);
        }
      }
      String key = text(c, "key", 1, 64);
      if (!KEY.matcher(key).matches()) {
        throw bad("ASSESSMENT_FIELD_INVALID", "claim key is malformed");
      }
      if (!keys.add(key)) {
        throw bad("ASSESSMENT_DUPLICATE", "Duplicate claim key: " + key);
      }
      String type = text(c, "type", 1, 60);
      if (!AssuranceModel.CLAIM_TYPES.contains(type)) {
        throw bad("ASSESSMENT_FIELD_INVALID", "Unknown claim type: " + type);
      }
      String statement = text(c, "statement", 1, 2000);
      Long value = null;
      if (c.has("value") && !c.get("value").isNull()) {
        value = (long) nonNegativeInt(c.get("value"), "claim value");
      }
      out.add(new Claim(key, type, statement, value));
    }
    out.sort(Comparator.comparing(Claim::key));
    return out;
  }

  private static List<AssessedAccount> accounts(JsonNode n) {
    if (!n.isArray() || n.size() > MAX_ACCOUNTS) {
      throw bad(
          "ASSESSMENT_FIELD_INVALID",
          "reviewedAccounts must be an array of at most " + MAX_ACCOUNTS);
    }
    List<AssessedAccount> out = new ArrayList<>();
    Set<String> keys = new HashSet<>();
    for (JsonNode a : n) {
      if (!a.isObject()) {
        throw bad("ASSESSMENT_FIELD_INVALID", "Each reviewed account must be an object");
      }
      for (String name : a.propertyNames()) {
        if (!Set.of("provider", "accountId", "outcome").contains(name)) {
          throw bad("ASSESSMENT_UNKNOWN_FIELD", "Unknown field: reviewedAccounts[]." + name);
        }
      }
      String provider = text(a, "provider", 1, 200);
      String account = text(a, "accountId", 1, 200);
      String outcome = null;
      if (a.has("outcome") && !a.get("outcome").isNull()) {
        outcome = text(a, "outcome", 1, 100);
      }
      AssessedAccount acc = new AssessedAccount(provider, account, outcome);
      if (!keys.add(acc.key())) {
        throw bad("ASSESSMENT_DUPLICATE", "Account listed twice: " + provider + "/" + account);
      }
      out.add(acc);
    }
    out.sort(Comparator.comparing(AssessedAccount::key));
    return out;
  }

  private static List<String> refs(JsonNode n) {
    if (!n.isArray() || n.size() > MAX_REFS) {
      throw bad("ASSESSMENT_FIELD_INVALID", "evidenceRefs must be an array of at most " + MAX_REFS);
    }
    List<String> out = new ArrayList<>();
    for (JsonNode r : n) {
      if (!r.isTextual() || !REF.matcher(r.asString()).matches()) {
        throw bad(
            "ASSESSMENT_FIELD_INVALID", "evidenceRefs must be well-formed evidence references");
      }
      if (out.contains(r.asString())) {
        throw bad("ASSESSMENT_DUPLICATE", "Evidence reference listed twice: " + r.asString());
      }
      out.add(r.asString());
    }
    out.sort(null);
    return out;
  }

  // ---------------------------------------------------------------------------------- helpers

  private static JsonNode require(JsonNode o, String field) {
    JsonNode n = o.get(field);
    if (n == null || n.isNull()) {
      throw bad("ASSESSMENT_FIELD_MISSING", "Required field missing: " + field);
    }
    return n;
  }

  private static String text(JsonNode o, String field, int min, int max) {
    JsonNode n = require(o, field);
    if (!n.isTextual()) {
      throw bad("ASSESSMENT_FIELD_INVALID", field + " must be text");
    }
    String s = n.asString();
    if (s.length() < min || s.length() > max || s.isBlank()) {
      throw bad(
          "ASSESSMENT_FIELD_INVALID", field + " must be " + min + " to " + max + " characters");
    }
    return s;
  }

  private static int nonNegativeInt(JsonNode n, String what) {
    if (!n.isIntegralNumber() || !n.canConvertToInt() || n.intValue() < 0) {
      throw bad("ASSESSMENT_FIELD_INVALID", what + " must be a non-negative integer");
    }
    return n.intValue();
  }

  private static ValidationException bad(String code, String message) {
    return new ValidationException(code, message);
  }

  /** Content in a fixed key order, so the same assessment always serialises to the same bytes. */
  static Map<String, Object> canonicalContent(Parsed p, List<Map<String, Object>> evidence) {
    Map<String, Object> m = new java.util.TreeMap<>();
    m.put("schemaVersion", "1");
    m.put("controlFamily", "PRIVILEGED_ACCESS_REVIEW");
    m.put("sourceSystem", p.sourceSystem());
    m.put("sourceRef", p.sourceRef());
    m.put("controlRef", p.controlRef());
    m.put("asOf", p.asOf().toString());
    m.put("conclusion", p.conclusion());
    Map<String, Object> by = new java.util.TreeMap<>();
    by.put("kind", p.producedByKind());
    by.put("name", p.producedByName());
    m.put("producedBy", by);
    m.put("declaredPrivilegedAccountCount", p.declaredCount());
    List<Object> claims = new ArrayList<>();
    for (Claim c : p.claims()) {
      Map<String, Object> x = new java.util.TreeMap<>();
      x.put("key", c.key());
      x.put("type", c.type());
      x.put("statement", c.statement());
      x.put("basis", "ASSERTED");
      if (c.value() != null) {
        x.put("value", c.value());
      }
      claims.add(x);
    }
    m.put("claims", claims);
    List<Object> accounts = new ArrayList<>();
    for (AssessedAccount a : p.accounts()) {
      Map<String, Object> x = new java.util.TreeMap<>();
      x.put("provider", a.provider());
      x.put("accountId", a.accountId());
      if (a.reviewOutcome() != null) {
        x.put("outcome", a.reviewOutcome());
      }
      accounts.add(x);
    }
    m.put("reviewedAccounts", accounts);
    m.put("evidence", evidence);
    return new LinkedHashMap<>(m);
  }
}
