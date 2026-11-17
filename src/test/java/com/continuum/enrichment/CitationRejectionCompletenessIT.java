package com.continuum.enrichment;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.enrichment.app.EnrichmentService;
import com.continuum.platform.ai.provider.StubModelProvider.Fault;
import com.continuum.testsupport.IndependentCitationCheck;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The deterministic half of P5-AC-02, measured: "uncited non-hypothesis statements are rejected
 * 100% of the time". The stub is made to produce every kind of invalid statement; every raw output
 * the provider returned is read back from storage and each of its statements is checked with a
 * checker written independently of the validator. Every statement that fails that check must be
 * absent from what was stored as the enrichment. This is the stub; the live-provider half of
 * P5-AC-02 (at least 95% compliance) is not measured here.
 */
class CitationRejectionCompletenessIT extends EnrichmentScenario {

  private record Row(String capability, String raw, String aliasMap, String content) {}

  @Test
  void everyNonCompliantStatementAProviderReturnsIsKeptOutOfTheStoredEnrichment()
      throws IOException {
    World w = seed(true, "stub-a");
    List<Fault> invalid =
        List.of(
            Fault.UNCITED_CLAIM,
            Fault.FOREIGN_CITATION,
            Fault.WRONG_CITATION_TYPE,
            Fault.UNDECLARED_ALIAS_IN_TEXT,
            Fault.ONLY_INVALID_CLAIMS,
            Fault.INSTRUCTION_ECHO);
    // Consequence analysis: similar cases without a precedent completes without a model call.
    for (int rep = 0; rep < 6; rep++) {
      for (Fault f : invalid) {
        stubA().script(f);
        enrichments.request(
            w.analyst(),
            new EnrichmentService.RequestCommand("FINDING", w.findingId(), "CONSEQUENCE_ANALYSIS"));
        drainAll();
      }
    }

    List<Row> rows =
        transactions.executeReadOnly(
            w.tenant().id(),
            () ->
                jdbc.sql(
                        """
                        SELECT r.capability, ir.raw_output, p.alias_map::text AS alias_map,
                               e.content::text AS content
                          FROM enrichment.invocation i
                          JOIN enrichment.request r
                            ON r.tenant_id = i.tenant_id AND r.request_id = i.request_id
                          JOIN enrichment.invocation_result ir
                            ON ir.tenant_id = i.tenant_id AND ir.invocation_id = i.invocation_id
                          JOIN enrichment.context_package p
                            ON p.tenant_id = i.tenant_id AND p.package_id = i.package_id
                          LEFT JOIN enrichment.enrichment e
                            ON e.tenant_id = i.tenant_id AND e.invocation_id = i.invocation_id
                         WHERE i.tenant_id = :t AND ir.raw_output IS NOT NULL
                        """)
                    .param("t", w.tenant().id())
                    .query(
                        (rs, i) ->
                            new Row(
                                rs.getString("capability"),
                                rs.getString("raw_output"),
                                rs.getString("alias_map"),
                                rs.getString("content")))
                    .list());

    int returned = 0;
    int nonCompliant = 0;
    int nonCompliantStored = 0;
    for (Row r : rows) {
      JsonNode raw;
      try {
        raw = JSON.readTree(r.raw());
      } catch (RuntimeException unparseable) {
        continue; // nothing could be stored from it
      }
      Set<String> aliases = new HashSet<>();
      JSON.readTree(r.aliasMap()).propertyNames().forEach(aliases::add);
      Set<String> storedTexts = new HashSet<>();
      if (r.content() != null) {
        JSON.readTree(r.content())
            .path("statements")
            .forEach(s -> storedTexts.add(s.path("text").asString()));
      }
      for (JsonNode s : raw.path("statements")) {
        returned++;
        if (!IndependentCitationCheck.compliant(r.capability(), s, aliases)) {
          nonCompliant++;
          if (storedTexts.contains(s.path("text").asString())) {
            nonCompliantStored++;
          }
        }
      }
    }

    Map<String, Object> evidence = new LinkedHashMap<>();
    evidence.put("criterion", "P5-AC-02, rejection half, deterministic stub");
    evidence.put("rawOutputs", rows.size());
    evidence.put("statementsReturned", returned);
    evidence.put("nonCompliantReturned", nonCompliant);
    evidence.put("nonCompliantStored", nonCompliantStored);
    Files.createDirectories(Path.of("target", "evidence"));
    Files.writeString(
        Path.of("target", "evidence", "p5-ac-02-rejection.json"),
        JSON.writerWithDefaultPrettyPrinter().writeValueAsString(evidence),
        StandardCharsets.UTF_8);

    assertThat(rows.size()).isGreaterThanOrEqualTo(30);
    assertThat(nonCompliant).as("the test really injected invalid statements").isGreaterThan(30);
    assertThat(nonCompliantStored).as("rejected 100% of the time").isZero();
  }
}
