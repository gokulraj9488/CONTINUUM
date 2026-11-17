package com.continuum.enrichment;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.enrichment.app.EnrichmentService;
import com.continuum.enrichment.app.EnrichmentStates;
import com.continuum.investigation.app.InvestigationService;
import com.continuum.platform.ai.provider.StubModelProvider.Fault;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Draft-narrative integrity (post-audit fix): a narrative must contain at least one valid, cited
 * claim; an all-hypothesis or uncited draft is rejected and never offered as a closing summary;
 * statement kinds and citations survive storage and retrieval. The conversion into the close dialog
 * keeps the labels (console unit test {@code narrative-draft.test.ts} and browser test
 * 07-ai-enrichment).
 */
class DraftNarrativeIntegrityIT extends EnrichmentScenario {

  private UUID investigation(World w) {
    var inv =
        investigations.create(
            w.analyst(),
            new InvestigationService.CreateCommand(
                w.findingId(), null, w.analyst().actor().id(), null, "Leaver access", null));
    drainAll();
    return inv.investigationId();
  }

  @org.springframework.beans.factory.annotation.Autowired
  private InvestigationService investigations;

  private EnrichmentService.CapabilityStatus requestNarrative(World w, UUID inv, Fault fault) {
    stubA().script(fault);
    enrichments.request(
        w.analyst(), new EnrichmentService.RequestCommand("INVESTIGATION", inv, "DRAFT_NARRATIVE"));
    drainAll();
    return status(enrichments.list(w.analyst(), "INVESTIGATION", inv), "DRAFT_NARRATIVE");
  }

  private static List<String> kinds(JsonNode content) {
    List<String> out = new ArrayList<>();
    content.path("statements").forEach(s -> out.add(s.path("kind").asString()));
    return out;
  }

  @Test
  void aNarrativeWithValidClaimsAndHypothesesIsKeptWithEveryLabelAndCitation() {
    World w = seed(true, "stub-a");
    UUID inv = investigation(w);
    var done = requestNarrative(w, inv, Fault.NONE);
    assertThat(done.latestRequest().state()).isEqualTo(EnrichmentStates.COMPLETED);
    var e = done.latestEnrichment();
    assertThat(kinds(e.content())).contains("CLAIM", "HYPOTHESIS");
    for (JsonNode s : e.content().path("statements")) {
      if (s.path("kind").asString().equals("CLAIM")) {
        assertThat(s.path("citations").size()).as(s.toString()).isPositive();
      }
    }
    // Retrieval returns exactly what was stored, kinds included.
    var again = enrichments.get(w.analyst(), e.enrichmentId());
    assertThat(again.content().path("statements")).isEqualTo(e.content().path("statements"));
    assertThat(again.content().path("sections")).isEqualTo(e.content().path("sections"));
  }

  @Test
  void aNarrativeMadeOnlyOfHypothesesIsRejectedAndNothingIsOfferedAsADraft() {
    World w = seed(true, "stub-a");
    UUID inv = investigation(w);
    var r = requestNarrative(w, inv, Fault.ALL_HYPOTHESES);
    assertThat(r.latestRequest().state()).isEqualTo(EnrichmentStates.REJECTED);
    assertThat(r.latestEnrichment()).isNull();
  }

  @Test
  void aNarrativeWhoseClaimsAllLackValidCitationsIsRejected() {
    World w = seed(true, "stub-a");
    UUID inv = investigation(w);
    var r = requestNarrative(w, inv, Fault.ONLY_INVALID_CLAIMS);
    assertThat(r.latestRequest().state()).isEqualTo(EnrichmentStates.REJECTED);
    assertThat(r.latestEnrichment()).isNull();
    var foreign = requestNarrative(w, inv, Fault.FOREIGN_CITATION);
    // A statement citing something outside the package never survives, whatever happens to the
    // rest.
    if (foreign.latestEnrichment() != null) {
      assertThat(foreign.latestEnrichment().statementsRejected()).isPositive();
    } else {
      assertThat(foreign.latestRequest().state()).isEqualTo(EnrichmentStates.REJECTED);
    }
  }

  @Test
  void anEmptyOrMalformedNarrativeProducesNoEnrichment() {
    World w = seed(true, "stub-a");
    UUID inv = investigation(w);
    for (Fault f : List.of(Fault.SCHEMA_INVALID, Fault.MALFORMED_JSON)) {
      var r = requestNarrative(w, inv, f);
      assertThat(r.latestRequest().state())
          .as(f.name())
          .isNotIn(EnrichmentStates.COMPLETED, EnrichmentStates.QUEUED, EnrichmentStates.RUNNING);
      assertThat(r.latestEnrichment()).as(f.name()).isNull();
    }
  }
}
