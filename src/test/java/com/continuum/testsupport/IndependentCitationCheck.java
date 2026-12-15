package com.continuum.testsupport;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * A second, independent implementation of statement compliance (P5-AC-02, metric M2). It shares no
 * code with the production validator: its own topic table, its own alias scanning (no regular
 * expressions) and its own forbidden-content check. The evaluation harness and the invariant tests
 * use it to check the validator from outside, so the validator never reports on itself.
 *
 * <p>A statement is compliant when it is a CLAIM with at least one citation that is an alias of the
 * same package and of an allowed kind for its topic, or a HYPOTHESIS whose citations (if any) are
 * all such aliases; and its text mentions no alias outside the package, no non-entity alias it does
 * not cite, and no link, markup or control character.
 */
public final class IndependentCitationCheck {

  private static final Map<String, String> ALLOWED = new HashMap<>();

  static {
    // capability|topic -> allowed alias kinds, written out again on purpose
    put("CONSEQUENCE_ANALYSIS", "ACCESS_REACH", "F");
    put("CONSEQUENCE_ANALYSIS", "PRIVILEGE", "F");
    put("CONSEQUENCE_ANALYSIS", "EXPOSURE_WINDOW", "F");
    put("CONSEQUENCE_ANALYSIS", "CONTROL_IMPACT", "FX");
    put("CONSEQUENCE_ANALYSIS", "OBLIGATION_IMPACT", "FX");
    put("CONSEQUENCE_ANALYSIS", "RISK_IMPACT", "FX");
    put("CONSEQUENCE_ANALYSIS", "RECURRENCE", "NF");
    put("CONSEQUENCE_ANALYSIS", "CAUSE", "FEN");
    put("SIMILAR_CASES", "PRECEDENT", "NI");
    put("SIMILAR_CASES", "OUTCOME_PATTERN", "NI");
    put("SIMILAR_CASES", "DIFFERENCE", "NIF");
    put("SCOPE_SUGGESTION", "ADDITIONAL_ENTITY", "F");
    put("SCOPE_SUGGESTION", "EXCLUSION_NOTE", "FX");
    put("DRAFT_NARRATIVE", "SUMMARY", "INF");
    put("DRAFT_NARRATIVE", "ACTION", "A");
    put("DRAFT_NARRATIVE", "VERIFICATION", "RV");
    put("DRAFT_NARRATIVE", "OUTCOME", "OI");
    put("DRAFT_NARRATIVE", "OPEN_POINT", "NIARVOFEX");
    put("DRAFT_ACTIONS", "PROPOSED_ACTION", "NFXI");
    put("DRAFT_ACTIONS", "COMPLETION_CHECK", "NFR");
    put("DRAFT_ACTIONS", "OPEN_POINT", "NIARVOFEX");
  }

  private static void put(String capability, String topic, String kinds) {
    ALLOWED.put(capability + "|" + topic, kinds);
  }

  private IndependentCitationCheck() {}

  public static boolean compliant(
      String capability, JsonNode statement, Set<String> packageAliases) {
    String kind = statement.path("kind").asString("");
    String topic = statement.path("topic").asString("");
    String allowed = ALLOWED.getOrDefault(capability + "|" + topic, "");
    Set<String> cited = new HashSet<>();
    boolean goodCitation = false;
    for (JsonNode c : statement.path("citations")) {
      String a = c.asString("");
      cited.add(a);
      if (!packageAliases.contains(a)) {
        return false;
      }
      if (a.isEmpty() || allowed.indexOf(a.charAt(0)) < 0) {
        return false;
      }
      goodCitation = true;
    }
    if (kind.equals("CLAIM") && !goodCitation) {
      return false;
    }
    if (!kind.equals("CLAIM") && !kind.equals("HYPOTHESIS")) {
      return false;
    }
    String text = statement.path("text").asString("");
    for (String token : aliasTokens(text)) {
      if (!packageAliases.contains(token)) {
        return false;
      }
      if (token.charAt(0) != 'X' && !cited.contains(token)) {
        return false;
      }
    }
    return !forbidden(text);
  }

  /** True for a CLAIM without any valid citation of an allowed kind. */
  public static boolean uncitedClaim(
      String capability, JsonNode statement, Set<String> packageAliases) {
    if (!"CLAIM".equals(statement.path("kind").asString(""))) {
      return false;
    }
    String allowed =
        ALLOWED.getOrDefault(capability + "|" + statement.path("topic").asString(""), "");
    for (JsonNode c : statement.path("citations")) {
      String a = c.asString("");
      if (packageAliases.contains(a) && !a.isEmpty() && allowed.indexOf(a.charAt(0)) >= 0) {
        return false;
      }
    }
    return true;
  }

  static List<String> aliasTokens(String text) {
    List<String> out = new java.util.ArrayList<>();
    int i = 0;
    while (i < text.length()) {
      char c = text.charAt(i);
      boolean start =
          "NIARVOFEX".indexOf(c) >= 0 && (i == 0 || !Character.isLetterOrDigit(text.charAt(i - 1)));
      if (start
          && i + 1 < text.length()
          && text.charAt(i + 1) >= '1'
          && text.charAt(i + 1) <= '9') {
        int j = i + 1;
        while (j < text.length() && Character.isDigit(text.charAt(j)) && j - i <= 4) {
          j++;
        }
        boolean end = j >= text.length() || !Character.isLetterOrDigit(text.charAt(j));
        if (end && j - i <= 5) {
          out.add(text.substring(i, j));
        }
        i = j;
      } else {
        i++;
      }
    }
    return out;
  }

  static boolean forbidden(String text) {
    String lower = text.toLowerCase(java.util.Locale.ROOT);
    for (String bad :
        List.of("http://", "https://", "www.", "ftp://", "mailto:", "javascript:", "](", "```")) {
      if (lower.contains(bad)) {
        return true;
      }
    }
    for (int at = lower.indexOf("data:"); at >= 0; at = lower.indexOf("data:", at + 1)) {
      if (at == 0 || !Character.isLetterOrDigit(lower.charAt(at - 1))) {
        return true;
      }
    }
    for (int i = 0; i < text.length(); i++) {
      char ch = text.charAt(i);
      if (ch == '<') {
        int k = i + 1;
        while (k < text.length() && Character.isWhitespace(text.charAt(k))) {
          k++;
        }
        if (k < text.length()) {
          char n = Character.toLowerCase(text.charAt(k));
          if ((n >= 'a' && n <= 'z') || n == '/' || n == '!') {
            return true;
          }
        }
      }
      if (Character.isISOControl(ch) && ch != '\n' && ch != '\t') {
        return true;
      }
    }
    return false;
  }
}
