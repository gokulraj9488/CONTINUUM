package com.continuum.enrichment.domain;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Stages 3 to 5 of validation (section 10.2): every statement is checked against the aliases of
 * THIS package only. A statement survives only without any reason against it; structure entries
 * that refer to discarded statements or to wrong aliases are dropped; the output is then accepted
 * or rejected as a whole.
 *
 * <p>Guarantees: no persisted CLAIM lacks a valid citation to an alias of its own package of a kind
 * allowed for its topic, and no persisted statement cites, or mentions, an alias outside its
 * package. Entity aliases (X) may be mentioned in text as labels without being cited; every other
 * alias mentioned in a statement's text must be among its citations. Validation does not judge
 * truth; that is why the content is advisory and cited for checking.
 */
public final class CitationValidator {

  public enum Reason {
    FOREIGN_CITATION,
    CITATION_TYPE,
    UNCITED_CLAIM,
    UNDECLARED_REFERENCE,
    FORBIDDEN_CONTENT
  }

  public enum Outcome {
    ACCEPTED,
    REJECTED_NO_VALID_CLAIM,
    REJECTED_STRUCTURE
  }

  public record Verdict(
      String id, String kind, String topic, List<String> citations, Set<Reason> reasons) {
    public boolean valid() {
      return reasons.isEmpty();
    }
  }

  public record Result(
      Outcome outcome,
      List<Verdict> verdicts,
      int statementsTotal,
      int claimsTotal,
      int hypothesesTotal,
      int validClaims,
      int validHypotheses,
      Map<String, Integer> rejectedByReason,
      int structureEntriesDropped,
      int uncertaintyItemsDropped,
      ObjectNode accepted) {

    public int statementsValid() {
      return validClaims + validHypotheses;
    }

    public int statementsRejected() {
      return statementsTotal - statementsValid();
    }
  }

  public static final Pattern ALIAS_TOKEN =
      Pattern.compile("(?<![A-Za-z0-9])[NIARVOFEXT][1-9][0-9]{0,3}(?![A-Za-z0-9])");
  static final Pattern FORBIDDEN =
      Pattern.compile(
          "(?i)(?:https?://|www\\.|ftp://|mailto:|javascript:|(?<![a-z0-9])data:)|<\\s*[a-z/!]|\\]\\(|```|[\\p{Cc}&&[^\\n\\t]]");

  private CitationValidator() {}

  /** Validates a schema-valid output against the aliases of its own package. */
  public static Result validate(
      CapabilityContract contract, JsonNode output, AliasMap aliases, JsonMapper json) {
    return validate(contract, output, aliases, json, Set.of());
  }

  /**
   * As {@link #validate(CapabilityContract, JsonNode, AliasMap, JsonMapper)}, where {@code
   * subjectAliases} are the aliases of the enrichment's own subject: a comparison may not present
   * the subject as its own precedent (reviewer finding D9).
   */
  public static Result validate(
      CapabilityContract contract,
      JsonNode output,
      AliasMap aliases,
      JsonMapper json,
      Set<String> subjectAliases) {
    List<Verdict> verdicts = new ArrayList<>();
    Map<String, Integer> rejected = new LinkedHashMap<>();
    int claims = 0;
    int hypotheses = 0;
    int validClaims = 0;
    int validHypotheses = 0;
    ArrayNode keptStatements = json.createArrayNode();
    Set<String> validIds = new LinkedHashSet<>();
    Set<String> validClaimIds = new LinkedHashSet<>();
    for (JsonNode s : output.path("statements")) {
      String id = s.path("id").asString("");
      String kind = s.path("kind").asString("");
      String topic = s.path("topic").asString("");
      String text = s.path("text").asString("");
      List<String> citations = new ArrayList<>();
      s.path("citations").forEach(c -> citations.add(c.asString("")));
      Set<AliasKind> allowed = contract.allowedKinds(topic);
      Set<Reason> reasons = new LinkedHashSet<>();
      boolean hasValidTypedCitation = false;
      for (String c : citations) {
        if (!aliases.contains(c)) {
          reasons.add(Reason.FOREIGN_CITATION);
        } else if (!allowed.contains(AliasKind.ofAlias(c))) {
          reasons.add(Reason.CITATION_TYPE);
        } else {
          hasValidTypedCitation = true;
        }
      }
      boolean claim = "CLAIM".equals(kind);
      if (claim) {
        claims++;
        if (!hasValidTypedCitation) {
          reasons.add(Reason.UNCITED_CLAIM);
        }
      } else {
        hypotheses++;
      }
      Matcher m = ALIAS_TOKEN.matcher(text);
      while (m.find()) {
        String token = m.group();
        if (!aliases.contains(token)
            || (AliasKind.ofAlias(token) != AliasKind.X && !citations.contains(token))) {
          reasons.add(Reason.UNDECLARED_REFERENCE);
        }
      }
      if (FORBIDDEN.matcher(text).find()) {
        reasons.add(Reason.FORBIDDEN_CONTENT);
      }
      Verdict v = new Verdict(id, kind, topic, List.copyOf(citations), Set.copyOf(reasons));
      verdicts.add(v);
      if (v.valid()) {
        validIds.add(id);
        if (claim) {
          validClaims++;
          validClaimIds.add(id);
        } else {
          validHypotheses++;
        }
        keptStatements.add(s.deepCopy());
      } else {
        for (Reason r : reasons) {
          rejected.merge(r.name(), 1, Integer::sum);
        }
      }
    }

    ObjectNode accepted = json.createObjectNode();
    accepted.put("schemaVersion", "1");
    accepted.put("capability", contract.name());
    accepted.set("statements", keptStatements);
    int dropped = 0;
    if (contract.structureField() != null) {
      ArrayNode kept = json.createArrayNode();
      for (JsonNode e : output.path(contract.structureField())) {
        ObjectNode filtered =
            filterEntry(contract, e, aliases, validIds, validClaimIds, json, subjectAliases);
        if (filtered == null) {
          dropped++;
        } else {
          kept.add(filtered);
        }
      }
      accepted.set(contract.structureField(), kept);
    }
    int uncertaintyDropped = 0;
    ObjectNode uncertainty = accepted.putObject("uncertainty");
    for (String f : List.of("unknowns", "assumptions")) {
      ArrayNode a = uncertainty.putArray(f);
      for (JsonNode item : output.path("uncertainty").path(f)) {
        String t = item.asString("");
        if (FORBIDDEN.matcher(t).find() || mentionsForeignAlias(t, aliases)) {
          uncertaintyDropped++;
        } else {
          a.add(t);
        }
      }
    }

    Outcome outcome = Outcome.ACCEPTED;
    if (contract.requiresClaim() && validClaims == 0) {
      outcome = Outcome.REJECTED_NO_VALID_CLAIM;
    } else if (contract.structureField() != null
        && accepted.path(contract.structureField()).isEmpty()) {
      outcome = Outcome.REJECTED_STRUCTURE;
    } else if (validIds.isEmpty()) {
      outcome = Outcome.REJECTED_NO_VALID_CLAIM;
    }
    return new Result(
        outcome,
        List.copyOf(verdicts),
        verdicts.size(),
        claims,
        hypotheses,
        validClaims,
        validHypotheses,
        Map.copyOf(rejected),
        dropped,
        uncertaintyDropped,
        accepted);
  }

  private static ObjectNode filterEntry(
      CapabilityContract contract,
      JsonNode e,
      AliasMap aliases,
      Set<String> validIds,
      Set<String> validClaimIds,
      JsonMapper json,
      Set<String> subjectAliases) {
    ArrayNode ids = json.createArrayNode();
    boolean anyClaim = false;
    for (JsonNode id : e.path("statementIds")) {
      String s = id.asString("");
      if (validIds.contains(s)) {
        ids.add(s);
        anyClaim |= validClaimIds.contains(s);
      }
    }
    if (ids.isEmpty()) {
      return null;
    }
    ObjectNode out = json.createObjectNode();
    switch (contract) {
      case SIMILAR_CASES -> {
        String c = e.path("case").asString("");
        if (!aliases.contains(c)
            || AliasKind.ofAlias(c) != AliasKind.N
            || subjectAliases.contains(c)) {
          return null;
        }
        out.put("case", c);
      }
      case SCOPE_SUGGESTION -> {
        String x = e.path("entity").asString("");
        if (!aliases.contains(x) || AliasKind.ofAlias(x) != AliasKind.X || !anyClaim) {
          return null;
        }
        out.put("entity", x);
      }
      default -> out.put("heading", e.path("heading").asString(""));
    }
    out.set("statementIds", ids);
    return out;
  }

  private static boolean mentionsForeignAlias(String text, AliasMap aliases) {
    Matcher m = ALIAS_TOKEN.matcher(text);
    while (m.find()) {
      if (!aliases.contains(m.group())) {
        return true;
      }
    }
    return false;
  }
}
