package com.continuum.enrichment;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.enrichment.app.EnrichmentService;
import com.continuum.enrichment.app.EnrichmentStates;
import com.continuum.investigation.app.InvestigationService;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.platform.ai.provider.StubModelProvider.Fault;
import com.continuum.platform.command.CommandRunner;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * AP-3 M3/M6 boundary: the existing, bounded AI gateway can draft a narrative for an investigation
 * that was opened from an assurance finding, exactly as for any other investigation. Every
 * statement is labelled and cited; a provider failure leaves the investigation as it was; and the
 * AI path changes nothing (state, owner, outcomes). It has no way to reach assurance results,
 * verdicts or reviews: the architecture test {@code enrichmentHasNoPathToAssurance} forbids it.
 */
class AssuranceAiBoundaryIT extends EnrichmentScenario {

  @Autowired InvestigationService investigations;
  @Autowired CommandRunner runner;

  private UUID assuranceCase(World w) {
    return runner.execute(
        w.analyst(),
        "test.assurance.open",
        scope ->
            investigations.openFromSourceWithinCommand(
                w.analyst(),
                scope,
                new InvestigationService.SourceCommand(
                    "Synthetic: missing reviewer decision",
                    null,
                    "Synthetic hypothesis: the reviewer skipped one account",
                    "HIGH",
                    Map.of(
                        "source", "ASSURANCE_FINDING",
                        "runId", UUID.randomUUID().toString(),
                        "findingNo", 1,
                        "testId", "AR-03",
                        "findingType", "MISSING_DECISION"))));
  }

  @Test
  void aSourceOpenedInvestigationGetsALabelledCitedDraftAndNothingChanges() {
    World w = seed(true, "stub-a");
    UUID inv = assuranceCase(w);
    InvestigationView before = investigations.get(w.analyst(), inv, null);
    stubA().script(Fault.NONE);
    enrichments.request(
        w.analyst(), new EnrichmentService.RequestCommand("INVESTIGATION", inv, "DRAFT_NARRATIVE"));
    drainAll();
    var status =
        enrichments.list(w.analyst(), "INVESTIGATION", inv).capabilities().stream()
            .filter(c -> "DRAFT_NARRATIVE".equals(c.capability()))
            .findFirst()
            .orElseThrow();
    assertThat(status.latestRequest().state()).isEqualTo(EnrichmentStates.COMPLETED);
    JsonNode content = status.latestEnrichment().content();
    assertThat(content.path("statements").size()).isPositive();
    for (JsonNode s : content.path("statements")) {
      String kind = s.path("kind").asString();
      assertThat(kind).isIn("CLAIM", "HYPOTHESIS");
      if (kind.equals("CLAIM")) {
        assertThat(s.path("citations").size()).as(s.toString()).isPositive();
      }
    }
    // The investigation is exactly as it was: no state change, no owner change, no outcome.
    InvestigationView after = investigations.get(w.analyst(), inv, null);
    assertThat(after.state()).isEqualTo(before.state());
    assertThat(after.ownerId()).isEqualTo(before.ownerId());
    assertThat(after.outcomes()).isEqualTo(before.outcomes());
    assertThat(after.detailsVersion()).isEqualTo(before.detailsVersion());
  }

  @Test
  void aProviderFailureProducesNoEnrichmentAndLeavesTheInvestigationUntouched() {
    World w = seed(true, "stub-a");
    UUID inv = assuranceCase(w);
    InvestigationView before = investigations.get(w.analyst(), inv, null);
    stubA().script(Fault.SERVER_ERROR);
    enrichments.request(
        w.analyst(), new EnrichmentService.RequestCommand("INVESTIGATION", inv, "DRAFT_NARRATIVE"));
    drainAll();
    var status =
        enrichments.list(w.analyst(), "INVESTIGATION", inv).capabilities().stream()
            .filter(c -> "DRAFT_NARRATIVE".equals(c.capability()))
            .findFirst()
            .orElseThrow();
    assertThat(status.latestEnrichment()).isNull();
    assertThat(investigations.get(w.analyst(), inv, null).state()).isEqualTo(before.state());
    // Let every delayed retry run out here, so none leaks into another test through the shared
    // outbox and clock.
    advanceAndDrain(java.time.Duration.ofHours(1), java.time.Duration.ofMinutes(1));
    assertThat(investigations.get(w.analyst(), inv, null).state()).isEqualTo(before.state());
  }
}
