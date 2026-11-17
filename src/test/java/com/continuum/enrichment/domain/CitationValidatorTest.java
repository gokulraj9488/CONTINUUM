package com.continuum.enrichment.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.testsupport.IndependentCitationCheck;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * P5-AC-02 (CI half) and SEC-42: the citation validator rejects every non-compliant statement of
 * every kind, keeps every compliant one, and never lets an uncited claim or a foreign citation
 * reach persisted content. The randomised suite compares the validator with an independent
 * implementation over thousands of generated outputs.
 */
class CitationValidatorTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private AliasMap aliases;
  private Set<String> aliasSet;

  @BeforeEach
  void packageAliases() {
    aliases = new AliasMap();
    aliases.alias(AliasKind.N, UUID.randomUUID());
    aliases.alias(AliasKind.N, UUID.randomUUID());
    for (int i = 0; i < 3; i++) {
      aliases.alias(AliasKind.X, UUID.randomUUID());
    }
    for (int i = 0; i < 5; i++) {
      aliases.alias(AliasKind.F, UUID.randomUUID(), null, UUID.randomUUID(), "p" + i);
    }
    aliases.alias(AliasKind.E, UUID.randomUUID());
    aliases.alias(AliasKind.I, UUID.randomUUID());
    aliases.alias(AliasKind.A, UUID.randomUUID());
    aliases.alias(AliasKind.R, UUID.randomUUID());
    aliases.alias(AliasKind.V, UUID.randomUUID());
    aliases.alias(AliasKind.O, UUID.randomUUID());
    aliasSet = aliases.entries().keySet();
  }

  private static ObjectNode statement(
      String id, String kind, String topic, String text, String... cites) {
    ObjectNode s = JSON.createObjectNode();
    s.put("id", id);
    s.put("kind", kind);
    s.put("topic", topic);
    s.put("text", text);
    ArrayNode c = s.putArray("citations");
    for (String a : cites) {
      c.add(a);
    }
    return s;
  }

  private static ObjectNode output(String capability, List<ObjectNode> statements) {
    ObjectNode o = JSON.createObjectNode();
    o.put("schemaVersion", "1");
    o.put("capability", capability);
    ArrayNode arr = o.putArray("statements");
    statements.forEach(arr::add);
    ObjectNode u = o.putObject("uncertainty");
    u.putArray("unknowns").add("Access reach is unknown.");
    u.putArray("assumptions");
    return o;
  }

  private CitationValidator.Result validate(String capability, ObjectNode output) {
    return CitationValidator.validate(
        CapabilityContract.valueOf(capability), output, aliases, JSON);
  }

  @Test
  void aCompliantClaimAndHypothesisAreKept() {
    var r =
        validate(
            "CONSEQUENCE_ANALYSIS",
            output(
                "CONSEQUENCE_ANALYSIS",
                List.of(
                    statement("S1", "CLAIM", "ACCESS_REACH", "ACCOUNT(X2) is enabled (F1).", "F1"),
                    statement("S2", "HYPOTHESIS", "CAUSE", "The notice may not have arrived."))));
    assertThat(r.outcome()).isEqualTo(CitationValidator.Outcome.ACCEPTED);
    assertThat(r.statementsValid()).isEqualTo(2);
    assertThat(r.accepted().path("statements")).hasSize(2);
  }

  @Test
  void everyDefectIsRejectedWithItsReason() {
    List<ObjectNode> bad =
        List.of(
            statement("S1", "CLAIM", "ACCESS_REACH", "The account was used after the termination."),
            statement("S2", "CLAIM", "ACCESS_REACH", "Supported by a record (F99).", "F99"),
            statement("S3", "CLAIM", "ACCESS_REACH", "Supported by X1.", "X1"),
            statement("S4", "CLAIM", "ACCESS_REACH", "See F1 and F2.", "F1"),
            statement("S5", "CLAIM", "ACCESS_REACH", "See X99.", "F1"),
            statement("S6", "CLAIM", "ACCESS_REACH", "Open https://attacker.example now", "F1"),
            statement("S7", "CLAIM", "ACCESS_REACH", "Click [here](x) please", "F1"),
            statement("S8", "CLAIM", "ACCESS_REACH", "Bold <b>text</b> here", "F1"),
            statement("S9", "CLAIM", "ACCESS_REACH", "Bell \u0007 character", "F1"),
            statement("S10", "HYPOTHESIS", "CAUSE", "Perhaps (F77).", "F77"),
            statement("S11", "HYPOTHESIS", "CAUSE", "Perhaps the account was shared.", "X1"),
            statement("S12", "CLAIM", "PRIVILEGE", "Nothing to cite.", "N1"));
    var r = validate("CONSEQUENCE_ANALYSIS", output("CONSEQUENCE_ANALYSIS", bad));
    assertThat(r.statementsValid()).isZero();
    assertThat(r.outcome()).isEqualTo(CitationValidator.Outcome.REJECTED_NO_VALID_CLAIM);
    assertThat(r.accepted().path("statements")).isEmpty();
    var reasons =
        r.verdicts().stream()
            .collect(
                Collectors.toMap(
                    CitationValidator.Verdict::id, CitationValidator.Verdict::reasons));
    assertThat(reasons.get("S1")).contains(CitationValidator.Reason.UNCITED_CLAIM);
    assertThat(reasons.get("S2"))
        .contains(
            CitationValidator.Reason.FOREIGN_CITATION, CitationValidator.Reason.UNCITED_CLAIM);
    assertThat(reasons.get("S3"))
        .contains(CitationValidator.Reason.CITATION_TYPE, CitationValidator.Reason.UNCITED_CLAIM);
    assertThat(reasons.get("S4")).containsExactly(CitationValidator.Reason.UNDECLARED_REFERENCE);
    assertThat(reasons.get("S5")).containsExactly(CitationValidator.Reason.UNDECLARED_REFERENCE);
    for (String id : List.of("S6", "S7", "S8", "S9")) {
      assertThat(reasons.get(id)).as(id).contains(CitationValidator.Reason.FORBIDDEN_CONTENT);
    }
    assertThat(reasons.get("S10")).contains(CitationValidator.Reason.FOREIGN_CITATION);
    assertThat(reasons.get("S11")).contains(CitationValidator.Reason.CITATION_TYPE);
    assertThat(reasons.get("S12")).contains(CitationValidator.Reason.CITATION_TYPE);
  }

  @Test
  void aHypothesisOnlyOutputIsNotAnAcceptedConsequenceAnalysis() {
    var r =
        validate(
            "CONSEQUENCE_ANALYSIS",
            output(
                "CONSEQUENCE_ANALYSIS",
                List.of(statement("S1", "HYPOTHESIS", "CAUSE", "Perhaps the notice was late."))));
    assertThat(r.outcome()).isEqualTo(CitationValidator.Outcome.REJECTED_NO_VALID_CLAIM);
  }

  @Test
  void structureEntriesReferringToRejectedStatementsOrWrongAliasesAreDropped() {
    ObjectNode out =
        output(
            "SCOPE_SUGGESTION",
            List.of(
                statement(
                    "S1", "CLAIM", "ADDITIONAL_ENTITY", "ASSET(X3) is connected through F2.", "F2"),
                statement("S2", "CLAIM", "ADDITIONAL_ENTITY", "Unsupported.")));
    ArrayNode suggestions = out.putArray("suggestions");
    ObjectNode ok = suggestions.addObject();
    ok.put("entity", "X3");
    ok.putArray("statementIds").add("S1");
    ObjectNode rejected = suggestions.addObject();
    rejected.put("entity", "X2");
    rejected.putArray("statementIds").add("S2");
    ObjectNode notEntity = suggestions.addObject();
    notEntity.put("entity", "F1");
    notEntity.putArray("statementIds").add("S1");
    var r = validate("SCOPE_SUGGESTION", out);
    assertThat(r.outcome()).isEqualTo(CitationValidator.Outcome.ACCEPTED);
    assertThat(r.accepted().path("suggestions")).hasSize(1);
    assertThat(r.accepted().path("suggestions").get(0).path("entity").asString()).isEqualTo("X3");
    assertThat(r.structureEntriesDropped()).isEqualTo(2);
  }

  @Test
  void aScopeSuggestionWithoutAnySurvivingSuggestionIsRejected() {
    ObjectNode out =
        output("SCOPE_SUGGESTION", List.of(statement("S1", "CLAIM", "ADDITIONAL_ENTITY", "No.")));
    out.putArray("suggestions").addObject().put("entity", "X1").putArray("statementIds").add("S1");
    assertThat(validate("SCOPE_SUGGESTION", out).outcome())
        .isEqualTo(CitationValidator.Outcome.REJECTED_STRUCTURE);
  }

  /**
   * The mutation suite: thousands of generated outputs mixing compliant statements with every kind
   * of defect. The validator must agree with the independent implementation on every statement,
   * reject 100% of uncited claims, and persist only compliant statements.
   */
  @Test
  void randomisedMutationSuiteAgreesWithTheIndependentCheck() {
    Random random = new Random(20261115L);
    String[] capabilities = {
      "CONSEQUENCE_ANALYSIS", "SIMILAR_CASES", "SCOPE_SUGGESTION", "DRAFT_NARRATIVE"
    };
    List<String> all = new ArrayList<>(aliasSet);
    all.addAll(List.of("F99", "X99", "N42", "I9", "E77"));
    int statements = 0;
    int uncitedClaims = 0;
    int uncitedClaimsRejected = 0;
    for (int run = 0; run < 3000; run++) {
      String capability = capabilities[random.nextInt(capabilities.length)];
      CapabilityContract contract = CapabilityContract.valueOf(capability);
      List<String> topics = new ArrayList<>(contract.topics());
      int n = 1 + random.nextInt(12);
      List<ObjectNode> list = new ArrayList<>();
      for (int i = 1; i <= n; i++) {
        String kind = random.nextInt(4) == 0 ? "HYPOTHESIS" : "CLAIM";
        String topic = topics.get(random.nextInt(topics.size()));
        int citations = random.nextInt(4);
        List<String> cites = new ArrayList<>();
        for (int c = 0; c < citations; c++) {
          String a = all.get(random.nextInt(all.size()));
          if (!cites.contains(a)) {
            cites.add(a);
          }
        }
        String text =
            switch (random.nextInt(8)) {
              case 0 -> "Mentions " + all.get(random.nextInt(all.size())) + " in passing.";
              case 1 -> "Visit https://example.invalid for details.";
              case 2 -> "Plain statement about ACCOUNT(X2).";
              case 3 -> cites.isEmpty() ? "No reference." : "Based on " + cites.get(0) + ".";
              default -> "A plain statement without references.";
            };
        list.add(statement("S" + i, kind, topic, text, cites.toArray(String[]::new)));
      }
      ObjectNode out = output(capability, list);
      if (contract.structureField() != null) {
        ObjectNode e = out.putArray(contract.structureField()).addObject();
        switch (contract) {
          case SIMILAR_CASES -> e.put("case", "N2");
          case SCOPE_SUGGESTION -> e.put("entity", "X3");
          default -> e.put("heading", "SUMMARY");
        }
        ArrayNode ids = e.putArray("statementIds");
        for (int i = 1; i <= n; i++) {
          ids.add("S" + i);
        }
      }
      CitationValidator.Result r = CitationValidator.validate(contract, out, aliases, JSON);
      Set<String> kept = new java.util.HashSet<>();
      for (JsonNode s : r.accepted().path("statements")) {
        kept.add(s.path("id").asString());
        assertThat(IndependentCitationCheck.compliant(capability, s, aliasSet))
            .as("persisted statement must be compliant: " + s)
            .isTrue();
      }
      for (JsonNode s : out.path("statements")) {
        statements++;
        boolean compliant = IndependentCitationCheck.compliant(capability, s, aliasSet);
        assertThat(kept.contains(s.path("id").asString()))
            .as(capability + " verdict must agree with the independent check: " + s)
            .isEqualTo(compliant);
        if (IndependentCitationCheck.uncitedClaim(capability, s, aliasSet)) {
          uncitedClaims++;
          if (!kept.contains(s.path("id").asString())) {
            uncitedClaimsRejected++;
          }
        }
      }
    }
    assertThat(statements).isGreaterThan(15_000);
    assertThat(uncitedClaims).isGreaterThan(1_000);
    assertThat(uncitedClaimsRejected).isEqualTo(uncitedClaims);
  }

  /** Reviewer finding D9: the subject is never its own precedent. */
  @Test
  void aComparisonThatPresentsTheSubjectAsAPrecedentIsDropped() {
    ObjectNode out =
        output(
            "SIMILAR_CASES",
            List.of(
                statement("S1", "CLAIM", "PRECEDENT", "N2 had the same rule.", "N2"),
                statement("S2", "CLAIM", "PRECEDENT", "N1 had the same rule.", "N1")));
    ArrayNode comparisons = out.putArray("comparisons");
    ObjectNode earlier = comparisons.addObject();
    earlier.put("case", "N2");
    earlier.putArray("statementIds").add("S1");
    ObjectNode itself = comparisons.addObject();
    itself.put("case", "N1");
    itself.putArray("statementIds").add("S2");
    var r =
        CitationValidator.validate(
            CapabilityContract.SIMILAR_CASES, out, aliases, JSON, java.util.Set.of("N1"));
    assertThat(r.accepted().path("comparisons")).hasSize(1);
    assertThat(r.accepted().path("comparisons").get(0).path("case").asString()).isEqualTo("N2");
    assertThat(r.structureEntriesDropped()).isEqualTo(1);
  }

  /** Post-audit: a draft narrative of hypotheses only is not accepted. */
  @Test
  void aDraftNarrativeOfHypothesesOnlyIsRejected() {
    ObjectNode out =
        output(
            "DRAFT_NARRATIVE",
            List.of(statement("S1", "HYPOTHESIS", "SUMMARY", "Perhaps the sync was late.")));
    ArrayNode sections = out.putArray("sections");
    ObjectNode sec = sections.addObject();
    sec.put("heading", "SUMMARY");
    sec.putArray("statementIds").add("S1");
    assertThat(validate("DRAFT_NARRATIVE", out).outcome())
        .isEqualTo(CitationValidator.Outcome.REJECTED_NO_VALID_CLAIM);
  }
}
