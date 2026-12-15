package com.continuum.platform.ai.policy;

import com.continuum.platform.ai.AiCapability;
import com.continuum.platform.error.ValidationException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A tenant's AI policy (SEC-41), one immutable version. It can only narrow what the platform
 * configuration allows. Parsing is strict: unknown keys, missing keys and out-of-range values are
 * rejected, so a stored policy is always complete.
 *
 * <p>Phase 5 restrictions (product-owner decisions D5-11, D5-13 and the design review): real
 * personal values are never sent to a provider (only PSEUDONYMISE or REDACT exist), and free text
 * (evidence text, human-entered text) stays excluded unless the platform operator has explicitly
 * permitted its inclusion.
 */
public record AiPolicy(
    boolean enabled,
    List<String> allowedProviders,
    Map<AiCapability, List<String>> routes,
    Map<AiCapability, CapabilityPolicy> capabilities,
    Map<AiCapability, Integer> templateVersions,
    String residencyRegion,
    Map<PersonalDataCategory, PersonalDataCategory.Treatment> personalData,
    EvidenceText evidenceText,
    HumanText humanTextInContext,
    Budget budget,
    String contextRetentionClass) {

  public enum EvidenceText {
    EXCLUDE,
    TITLES_ONLY,
    INCLUDE
  }

  public enum HumanText {
    EXCLUDE,
    INCLUDE
  }

  public record CapabilityPolicy(boolean enabled, int priority) {}

  public record Budget(
      long monthlyTokenCap, BigDecimal monthlyCostCapUsd, int softThresholdPercent) {}

  private static final Pattern KEY = Pattern.compile("^[a-z0-9][a-z0-9.-]{0,62}$");
  private static final Pattern PROVIDER = Pattern.compile("^[a-z][a-z0-9-]{1,30}$");
  private static final Pattern REGION = Pattern.compile("^[a-z0-9-]{2,40}$");
  private static final Set<String> TOP_LEVEL =
      Set.of(
          "enabled",
          "allowedProviders",
          "routes",
          "capabilities",
          "templateVersions",
          "residency",
          "personalData",
          "evidenceText",
          "humanTextInContext",
          "budget",
          "contextRetentionClass");

  /** Version 0: the built-in default of every tenant. AI is disabled. */
  public static AiPolicy defaults() {
    Map<AiCapability, CapabilityPolicy> caps = new EnumMap<>(AiCapability.class);
    for (AiCapability c : AiCapability.values()) {
      caps.put(c, new CapabilityPolicy(true, c.priority()));
    }
    Map<PersonalDataCategory, PersonalDataCategory.Treatment> pd =
        new EnumMap<>(PersonalDataCategory.class);
    pd.put(PersonalDataCategory.PERSON_NAME, PersonalDataCategory.Treatment.PSEUDONYMISE);
    pd.put(PersonalDataCategory.EMAIL, PersonalDataCategory.Treatment.PSEUDONYMISE);
    pd.put(PersonalDataCategory.ACCOUNT_IDENTIFIER, PersonalDataCategory.Treatment.PSEUDONYMISE);
    pd.put(PersonalDataCategory.EMPLOYEE_ID, PersonalDataCategory.Treatment.PSEUDONYMISE);
    pd.put(PersonalDataCategory.PHONE, PersonalDataCategory.Treatment.REDACT);
    pd.put(PersonalDataCategory.NATIONAL_ID, PersonalDataCategory.Treatment.REDACT);
    pd.put(PersonalDataCategory.ADDRESS, PersonalDataCategory.Treatment.REDACT);
    pd.put(PersonalDataCategory.OTHER_PERSONAL, PersonalDataCategory.Treatment.REDACT);
    return new AiPolicy(
        false,
        List.of(),
        new EnumMap<>(AiCapability.class),
        caps,
        new EnumMap<>(AiCapability.class),
        null,
        pd,
        EvidenceText.EXCLUDE,
        HumanText.EXCLUDE,
        new Budget(2_000_000L, new BigDecimal("20.00"), 80),
        "STANDARD");
  }

  public boolean capabilityEnabled(AiCapability c) {
    CapabilityPolicy p = capabilities.get(c);
    return p != null && p.enabled();
  }

  public List<String> routeFor(AiCapability c) {
    return routes.getOrDefault(c, List.of());
  }

  public PersonalDataCategory.Treatment treatment(PersonalDataCategory c) {
    return personalData.getOrDefault(c, PersonalDataCategory.Treatment.REDACT);
  }

  // ------------------------------------------------------------------ JSON

  public ObjectNode toJson(JsonMapper json) {
    ObjectNode o = json.createObjectNode();
    o.put("enabled", enabled);
    ArrayNode ap = o.putArray("allowedProviders");
    allowedProviders.forEach(ap::add);
    ObjectNode r = o.putObject("routes");
    for (AiCapability c : AiCapability.values()) {
      if (routes.containsKey(c)) {
        ArrayNode a = r.putArray(c.name());
        routes.get(c).forEach(a::add);
      }
    }
    ObjectNode caps = o.putObject("capabilities");
    for (AiCapability c : AiCapability.values()) {
      CapabilityPolicy p = capabilities.get(c);
      ObjectNode cp = caps.putObject(c.name());
      cp.put("enabled", p.enabled());
      cp.put("priority", p.priority());
    }
    ObjectNode tv = o.putObject("templateVersions");
    templateVersions.forEach((c, v) -> tv.put(c.name(), v));
    ObjectNode res = o.putObject("residency");
    if (residencyRegion == null) {
      res.putNull("region");
    } else {
      res.put("region", residencyRegion);
    }
    ObjectNode pd = o.putObject("personalData");
    for (PersonalDataCategory c : PersonalDataCategory.values()) {
      pd.put(c.name(), treatment(c).name());
    }
    o.put("evidenceText", evidenceText.name());
    o.put("humanTextInContext", humanTextInContext.name());
    ObjectNode b = o.putObject("budget");
    b.put("monthlyTokenCap", budget.monthlyTokenCap());
    b.put("monthlyCostCapUsd", budget.monthlyCostCapUsd());
    b.put("softThresholdPercent", budget.softThresholdPercent());
    o.put("contextRetentionClass", contextRetentionClass);
    return o;
  }

  /**
   * Parses and validates a complete policy document. {@code knownProviders} and {@code
   * knownCatalogueKeys} come from the platform configuration; {@code freeTextPermitted} is the
   * operator switch that alone allows evidence or human text to be included.
   */
  public static AiPolicy parse(
      JsonNode o,
      Set<String> knownProviders,
      Set<String> knownCatalogueKeys,
      boolean freeTextPermitted) {
    if (o == null || !o.isObject()) {
      throw invalid("AI_POLICY_INVALID", "The AI policy must be a JSON object");
    }
    for (String name : o.propertyNames()) {
      if (!TOP_LEVEL.contains(name)) {
        throw invalid("AI_POLICY_UNKNOWN_KEY", "Unknown AI policy key: " + name);
      }
    }
    for (String required : TOP_LEVEL) {
      if (!o.has(required)) {
        throw invalid("AI_POLICY_KEY_MISSING", "Missing AI policy key: " + required);
      }
    }
    boolean enabled = bool(o.get("enabled"), "enabled");

    List<String> providers = new ArrayList<>();
    for (JsonNode p : array(o.get("allowedProviders"), "allowedProviders", 0, 8)) {
      String id = text(p, "allowedProviders[]");
      if (!PROVIDER.matcher(id).matches() || !knownProviders.contains(id)) {
        throw invalid("AI_POLICY_PROVIDER_UNKNOWN", "Unknown model provider: " + id);
      }
      if (providers.contains(id)) {
        throw invalid("AI_POLICY_DUPLICATE", "Duplicate provider: " + id);
      }
      providers.add(id);
    }

    Map<AiCapability, List<String>> routes = new EnumMap<>(AiCapability.class);
    JsonNode r = object(o.get("routes"), "routes");
    for (String name : r.propertyNames()) {
      AiCapability c = capability(name);
      List<String> keys = new ArrayList<>();
      for (JsonNode k : array(r.get(name), "routes." + name, 0, 4)) {
        String key = text(k, "routes." + name + "[]");
        if (!KEY.matcher(key).matches() || !knownCatalogueKeys.contains(key)) {
          throw invalid("AI_POLICY_MODEL_UNKNOWN", "Unknown model catalogue key: " + key);
        }
        if (keys.contains(key)) {
          throw invalid("AI_POLICY_DUPLICATE", "Duplicate route entry: " + key);
        }
        keys.add(key);
      }
      routes.put(c, List.copyOf(keys));
    }

    Map<AiCapability, CapabilityPolicy> caps = new EnumMap<>(AiCapability.class);
    JsonNode cn = object(o.get("capabilities"), "capabilities");
    for (String name : cn.propertyNames()) {
      AiCapability c = capability(name);
      JsonNode cp = object(cn.get(name), "capabilities." + name);
      for (String k : cp.propertyNames()) {
        if (!k.equals("enabled") && !k.equals("priority")) {
          throw invalid("AI_POLICY_UNKNOWN_KEY", "Unknown key in capabilities." + name + ": " + k);
        }
      }
      caps.put(
          c,
          new CapabilityPolicy(
              bool(cp.get("enabled"), "capabilities." + name + ".enabled"),
              integer(cp.get("priority"), "capabilities." + name + ".priority", 1, 4)));
    }
    for (AiCapability c : AiCapability.values()) {
      if (!caps.containsKey(c)) {
        if (c == AiCapability.ASSURANCE_EXPLANATION || c == AiCapability.DRAFT_ACTIONS) {
          // Added in AP-3 (assurance explanation) and for FR-I-12 (draft actions): a policy saved
          // earlier has no entry and keeps working, enabled by default (it still needs a route,
          // which an administrator must add).
          caps.put(c, new CapabilityPolicy(true, c.priority()));
          continue;
        }
        throw invalid("AI_POLICY_KEY_MISSING", "Missing capabilities." + c.name());
      }
    }

    Map<AiCapability, Integer> tv = new EnumMap<>(AiCapability.class);
    JsonNode tvn = object(o.get("templateVersions"), "templateVersions");
    for (String name : tvn.propertyNames()) {
      tv.put(capability(name), integer(tvn.get(name), "templateVersions." + name, 1, 999));
    }

    JsonNode res = object(o.get("residency"), "residency");
    for (String k : res.propertyNames()) {
      if (!k.equals("region")) {
        throw invalid("AI_POLICY_UNKNOWN_KEY", "Unknown key in residency: " + k);
      }
    }
    String region = null;
    if (res.has("region") && !res.get("region").isNull()) {
      region = text(res.get("region"), "residency.region");
      if (!REGION.matcher(region).matches()) {
        throw invalid("AI_POLICY_INVALID", "Invalid residency region");
      }
    }

    Map<PersonalDataCategory, PersonalDataCategory.Treatment> pd =
        new EnumMap<>(PersonalDataCategory.class);
    JsonNode pdn = object(o.get("personalData"), "personalData");
    for (String name : pdn.propertyNames()) {
      PersonalDataCategory c;
      try {
        c = PersonalDataCategory.valueOf(name);
      } catch (IllegalArgumentException e) {
        throw invalid("AI_POLICY_UNKNOWN_KEY", "Unknown personal-data category: " + name);
      }
      String t = text(pdn.get(name), "personalData." + name);
      try {
        pd.put(c, PersonalDataCategory.Treatment.valueOf(t));
      } catch (IllegalArgumentException e) {
        throw invalid(
            "AI_POLICY_PERSONAL_DATA",
            "Personal data can only be PSEUDONYMISE or REDACT; real values are never sent");
      }
    }
    for (PersonalDataCategory c : PersonalDataCategory.values()) {
      if (!pd.containsKey(c)) {
        throw invalid("AI_POLICY_KEY_MISSING", "Missing personalData." + c.name());
      }
    }

    EvidenceText et = enumValue(EvidenceText.class, o.get("evidenceText"), "evidenceText");
    HumanText ht = enumValue(HumanText.class, o.get("humanTextInContext"), "humanTextInContext");
    if (!freeTextPermitted && (et != EvidenceText.EXCLUDE || ht != HumanText.EXCLUDE)) {
      throw invalid(
          "AI_POLICY_FREE_TEXT_NOT_PERMITTED",
          "Evidence text and human-entered text stay excluded from AI context in this installation");
    }

    JsonNode bn = object(o.get("budget"), "budget");
    for (String k : bn.propertyNames()) {
      if (!Set.of("monthlyTokenCap", "monthlyCostCapUsd", "softThresholdPercent").contains(k)) {
        throw invalid("AI_POLICY_UNKNOWN_KEY", "Unknown key in budget: " + k);
      }
    }
    JsonNode cap = bn.get("monthlyTokenCap");
    if (cap == null
        || !cap.isIntegralNumber()
        || cap.asLong() < 0
        || cap.asLong() > 10_000_000_000L) {
      throw invalid("AI_POLICY_BUDGET", "budget.monthlyTokenCap must be 0 to 10,000,000,000");
    }
    JsonNode cost = bn.get("monthlyCostCapUsd");
    if (cost == null || !cost.isNumber()) {
      throw invalid("AI_POLICY_BUDGET", "budget.monthlyCostCapUsd must be a number");
    }
    BigDecimal costCap = cost.decimalValue();
    if (costCap.signum() < 0 || costCap.compareTo(new BigDecimal("1000000")) > 0) {
      throw invalid("AI_POLICY_BUDGET", "budget.monthlyCostCapUsd must be 0 to 1,000,000");
    }
    int soft = integer(bn.get("softThresholdPercent"), "budget.softThresholdPercent", 1, 100);

    String retention = text(o.get("contextRetentionClass"), "contextRetentionClass");
    if (!Set.of("STANDARD", "EXTENDED", "MINIMAL").contains(retention)) {
      throw invalid(
          "AI_POLICY_INVALID", "contextRetentionClass must be STANDARD, EXTENDED or MINIMAL");
    }
    return new AiPolicy(
        enabled,
        List.copyOf(providers),
        Collections.unmodifiableMap(routes),
        Collections.unmodifiableMap(caps),
        Collections.unmodifiableMap(tv),
        region,
        Collections.unmodifiableMap(pd),
        et,
        ht,
        new Budget(cap.asLong(), costCap, soft),
        retention);
  }

  /**
   * The keys that differ between two policies, at the level an auditor needs
   * ("routes.SIMILAR_CASES", "budget", "enabled"). Never values.
   */
  public static List<String> changedKeys(JsonNode before, JsonNode after) {
    TreeSet<String> out = new TreeSet<>();
    Set<String> names = new TreeSet<>();
    before.propertyNames().forEach(names::add);
    after.propertyNames().forEach(names::add);
    for (String name : names) {
      JsonNode a = before.get(name);
      JsonNode b = after.get(name);
      if (a != null && b != null && a.isObject() && b.isObject() && !name.equals("budget")) {
        Set<String> inner = new TreeSet<>();
        a.propertyNames().forEach(inner::add);
        b.propertyNames().forEach(inner::add);
        for (String n : inner) {
          if (!java.util.Objects.equals(a.get(n), b.get(n))) {
            out.add(name + "." + n);
          }
        }
      } else if (!java.util.Objects.equals(a, b)) {
        out.add(name);
      }
    }
    return new ArrayList<>(out);
  }

  // ------------------------------------------------------------------ parsing helpers

  private static ValidationException invalid(String code, String message) {
    return new ValidationException(code, message);
  }

  private static AiCapability capability(String name) {
    try {
      return AiCapability.valueOf(name);
    } catch (IllegalArgumentException e) {
      throw invalid("AI_POLICY_UNKNOWN_KEY", "Unknown capability: " + name);
    }
  }

  private static boolean bool(JsonNode n, String field) {
    if (n == null || !n.isBoolean()) {
      throw invalid("AI_POLICY_INVALID", field + " must be true or false");
    }
    return n.asBoolean();
  }

  private static String text(JsonNode n, String field) {
    if (n == null || !n.isString() || n.asString().isBlank() || n.asString().length() > 100) {
      throw invalid("AI_POLICY_INVALID", field + " must be a short string");
    }
    return n.asString();
  }

  private static int integer(JsonNode n, String field, int min, int max) {
    if (n == null || !n.isIntegralNumber() || n.asLong() < min || n.asLong() > max) {
      throw invalid("AI_POLICY_INVALID", field + " must be an integer from " + min + " to " + max);
    }
    return n.asInt();
  }

  private static JsonNode object(JsonNode n, String field) {
    if (n == null || !n.isObject()) {
      throw invalid("AI_POLICY_INVALID", field + " must be an object");
    }
    return n;
  }

  private static List<JsonNode> array(JsonNode n, String field, int min, int max) {
    if (n == null || !n.isArray() || n.size() < min || n.size() > max) {
      throw invalid(
          "AI_POLICY_INVALID", field + " must be an array of " + min + " to " + max + " items");
    }
    List<JsonNode> out = new ArrayList<>();
    n.forEach(out::add);
    return out;
  }

  private static <E extends Enum<E>> E enumValue(Class<E> type, JsonNode n, String field) {
    String t = text(n, field);
    try {
      return Enum.valueOf(type, t);
    } catch (IllegalArgumentException e) {
      throw invalid("AI_POLICY_INVALID", field + " has an unknown value");
    }
  }

  /** A readable summary for logs and audit: never values that could be personal. */
  public Map<String, Object> summary() {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("enabled", enabled);
    m.put("allowedProviders", allowedProviders);
    m.put("evidenceText", evidenceText.name());
    m.put("humanTextInContext", humanTextInContext.name());
    return m;
  }
}
