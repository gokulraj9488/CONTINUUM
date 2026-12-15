package com.continuum.enrichment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.enrichment.app.EnrichmentService;
import com.continuum.investigation.app.InvestigationService;
import com.continuum.platform.audit.AuditRecordView;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.testsupport.IndependentCitationCheck;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * The enrichment pipeline end to end on real PostgreSQL with the deterministic stub: automatic
 * enrichment of a recorded finding by the AI actor, the explainability trace (FR-E-01), human
 * feedback (FR-E-03), the draft narrative on request, and AI off by default.
 */
class EnrichmentPipelineIT extends EnrichmentScenario {

  @Autowired InvestigationService investigations;

  private static Set<String> aliases(JsonNode aliasMap) {
    Set<String> out = new HashSet<>();
    aliasMap.propertyNames().forEach(out::add);
    return out;
  }

  @Test
  void aRecordedFindingIsEnrichedByTheAiActorWithOnlyCitedOrHypothesisStatements() {
    World w = seed(true);
    var list = list(w.analyst(), w.findingId());
    assertThat(list.ai().globallyEnabled()).isTrue();
    assertThat(list.ai().tenantEnabled()).isTrue();

    var consequence = status(list, "CONSEQUENCE_ANALYSIS");
    assertThat(consequence.latestRequest().state()).isEqualTo("COMPLETED");
    var e = consequence.latestEnrichment();
    assertThat(e.label()).isEqualTo("AI-generated, advisory");
    assertThat(e.provenance().provider()).isEqualTo("stub");
    assertThat(e.provenance().model()).isEqualTo("stub-model-1");
    assertThat(e.provenance().templateVersion()).isEqualTo(1);
    assertThat(e.staleness().stale()).isFalse();
    assertThat(e.content().path("statements").size()).isGreaterThan(1);
    assertThat(e.content().path("uncertainty").has("unknowns")).isTrue();

    var trace = enrichments.trace(w.analyst(), e.enrichmentId());
    Set<String> packageAliases = aliases(trace.aliasMap());
    for (JsonNode s : e.content().path("statements")) {
      assertThat(IndependentCitationCheck.compliant("CONSEQUENCE_ANALYSIS", s, packageAliases))
          .as(s.toString())
          .isTrue();
    }

    var scope = status(list, "SCOPE_SUGGESTION");
    assertThat(scope.latestRequest().state()).isEqualTo("COMPLETED");
    assertThat(scope.latestEnrichment().content().path("suggestions").size()).isGreaterThan(0);
    assertThat(status(list, "SIMILAR_CASES").latestRequest().state())
        .isEqualTo("COMPLETED_NO_CASES");

    // Every AI step is a separate command of the named AI actor, after the finding's own command.
    UUID ai = aiActor(w.tenant());
    List<AuditRecordView> records = auditRecords(w.admin());
    List<AuditRecordView> aiSteps =
        records.stream().filter(r -> r.commandType().startsWith("enrichment.")).toList();
    assertThat(aiSteps).isNotEmpty().allMatch(r -> r.actorId().equals(ai));
    assertThat(records.stream().map(AuditRecordView::commandType))
        .contains(
            "enrichment.finding.trigger",
            "enrichment.invoke.prepare",
            "enrichment.invoke.complete");
    long findingCommand =
        records.stream()
            .filter(r -> r.details() != null && r.details().contains(w.findingId().toString()))
            .filter(r -> !r.commandType().startsWith("enrichment."))
            .mapToLong(AuditRecordView::sequence)
            .min()
            .orElseThrow();
    assertThat(aiSteps.get(0).sequence()).isGreaterThan(findingCommand);
    assertThat(audit.verify(w.admin()).valid()).isTrue();
  }

  @Test
  void theTraceShowsWhatWasSentAndHowItWasRoutedValidatedAndPaidForRawOutputOnlyForAuditors() {
    World w = seed(true);
    var e = status(list(w.analyst(), w.findingId()), "CONSEQUENCE_ANALYSIS").latestEnrichment();
    var t = enrichments.trace(w.analyst(), e.enrichmentId());
    assertThat(t.packageSha256()).matches("^[0-9a-f]{64}$");
    assertThat(t.modelView().path("packageSchema").asString()).isEqualTo("enrichment.context/1");
    assertThat(t.modelView().path("asOf").path("mode").asString()).isEqualTo("KNEW_AT");
    assertThat(t.redactionReport().path("personalData").path("PERSON_NAME").asInt()).isPositive();
    assertThat(t.redactionReport().path("rawPayloads").asString()).isEqualTo("NEVER_INCLUDED");
    assertThat(t.invocations()).hasSize(1);
    var inv = t.invocations().get(0);
    assertThat(inv.outcome()).isEqualTo("ACCEPTED");
    assertThat(inv.outcomeCertainty()).isEqualTo("KNOWN");
    assertThat(inv.provider()).isEqualTo("stub");
    assertThat(inv.templateVersion()).isEqualTo(1);
    assertThat(inv.templateSha256()).matches("^[0-9a-f]{64}$");
    assertThat(inv.renderedRequestSha256()).matches("^[0-9a-f]{64}$");
    assertThat(inv.routing().path("candidates").get(0).path("decision").asString())
        .isEqualTo("ROUTED");
    assertThat(inv.validationReport().path("outcome").asString()).isEqualTo("ACCEPTED");
    assertThat(inv.inputTokens()).isPositive();
    assertThat(inv.usageBasis()).isEqualTo("REPORTED");
    assertThat(inv.costUsd()).isPositive();
    assertThat(t.rawOutputVisible()).isFalse();
    assertThat(inv.rawOutput()).isNull();

    var asAuditor = enrichments.trace(w.auditor(), e.enrichmentId());
    assertThat(asAuditor.rawOutputVisible()).isTrue();
    assertThat(asAuditor.invocations().get(0).rawOutput()).contains("\"statements\"");
  }

  @Test
  void ratingsAndCorrectionsAreHumanAssertedAuditedByHashAndAuditorsCannotGiveThem() {
    World w = seed(true);
    var e = status(list(w.analyst(), w.findingId()), "CONSEQUENCE_ANALYSIS").latestEnrichment();
    enrichments.feedback(
        w.analyst(),
        e.enrichmentId(),
        new EnrichmentService.FeedbackCommand(
            "S1", "USEFUL_WITH_ERRORS", "S1 overstates the exposure."));
    assertThat(enrichments.get(w.analyst(), e.enrichmentId()).feedback())
        .singleElement()
        .satisfies(f -> assertThat(f.rating()).isEqualTo("USEFUL_WITH_ERRORS"));
    assertThatThrownBy(
            () ->
                enrichments.feedback(
                    w.auditor(),
                    e.enrichmentId(),
                    new EnrichmentService.FeedbackCommand(null, "USEFUL_CORRECT", null)))
        .isInstanceOf(AuthorisationDeniedException.class);
    AuditRecordView recorded =
        auditRecords(w.admin()).stream()
            .filter(r -> r.commandType().equals("enrichment.feedback"))
            .filter(r -> r.outcome().name().equals("SUCCESS"))
            .findFirst()
            .orElseThrow();
    assertThat(recorded.details()).contains("correctionSha256").doesNotContain("overstates");
  }

  @Test
  void aDraftNarrativeIsMadeOnlyWhenAPersonAsksAndCitesTheInvestigationRecord() {
    World w = seed(true);
    var inv =
        investigations.create(
            w.analyst(),
            new InvestigationService.CreateCommand(
                w.findingId(), null, w.analyst().actor().id(), null, "Leaver access", null));
    drainAll();
    var before = enrichments.list(w.analyst(), "INVESTIGATION", inv.investigationId());
    assertThat(status(before, "DRAFT_NARRATIVE").latestRequest()).isNull();

    var request =
        enrichments.request(
            w.analyst(),
            new EnrichmentService.RequestCommand(
                "INVESTIGATION", inv.investigationId(), "DRAFT_NARRATIVE"));
    assertThat(request.state()).isEqualTo("QUEUED");
    assertThat(request.origin()).isEqualTo("HUMAN");
    drainAll();
    var done =
        status(
            enrichments.list(w.analyst(), "INVESTIGATION", inv.investigationId()),
            "DRAFT_NARRATIVE");
    assertThat(done.latestRequest().state()).isEqualTo("COMPLETED");
    assertThat(done.latestEnrichment().content().path("sections").size()).isPositive();
    assertThat(
            done.latestEnrichment()
                .content()
                .path("statements")
                .get(0)
                .path("citations")
                .toString())
        .contains("I1");
  }

  /**
   * FR-I-12: drafted action descriptions, made only on a person's request, labelled as AI drafts,
   * each proposed action citing the finding that makes it necessary, and no action created.
   */
  @Test
  void draftActionDescriptionsAreMadeOnRequestCiteTheFindingAndCreateNoAction() {
    World w = seed(true);
    var inv =
        investigations.create(
            w.analyst(),
            new InvestigationService.CreateCommand(
                w.findingId(), null, w.analyst().actor().id(), null, "Leaver access", null));
    drainAll();
    var before = investigations.get(w.analyst(), inv.investigationId(), null);
    assertThat(
            status(
                    enrichments.list(w.analyst(), "INVESTIGATION", inv.investigationId()),
                    "DRAFT_ACTIONS")
                .latestRequest())
        .as("never made automatically")
        .isNull();
    assertThatThrownBy(
            () ->
                enrichments.request(
                    w.analyst(),
                    new EnrichmentService.RequestCommand(
                        "FINDING", w.findingId(), "DRAFT_ACTIONS")))
        .isInstanceOf(com.continuum.platform.error.ValidationException.class);

    var request =
        enrichments.request(
            w.analyst(),
            new EnrichmentService.RequestCommand(
                "INVESTIGATION", inv.investigationId(), "DRAFT_ACTIONS"));
    assertThat(request.origin()).isEqualTo("HUMAN");
    drainAll();
    var done =
        status(
            enrichments.list(w.analyst(), "INVESTIGATION", inv.investigationId()), "DRAFT_ACTIONS");
    assertThat(done.latestRequest().state()).isEqualTo("COMPLETED");
    var e = done.latestEnrichment();
    assertThat(e.label()).isEqualTo("AI-generated, advisory");
    var trace = enrichments.trace(w.analyst(), e.enrichmentId());
    Set<String> packageAliases = aliases(trace.aliasMap());
    assertThat(e.content().path("statements"))
        .anySatisfy(
            s -> {
              assertThat(s.path("topic").asString()).isEqualTo("PROPOSED_ACTION");
              assertThat(s.path("kind").asString()).isEqualTo("CLAIM");
              assertThat(s.path("citations").toString()).contains("N1");
            });
    for (JsonNode s : e.content().path("statements")) {
      assertThat(IndependentCitationCheck.compliant("DRAFT_ACTIONS", s, packageAliases))
          .as(s.toString())
          .isTrue();
    }
    // A draft is not an action: the investigation, its state and its actions are untouched.
    var after = investigations.get(w.analyst(), inv.investigationId(), null);
    assertThat(after.state()).isEqualTo(before.state());
    assertThat(after.detailsVersion()).isEqualTo(before.detailsVersion());
    assertThat(after.actions()).isEqualTo(before.actions());
  }

  @Test
  void anEnrichmentIsOutdatedWhenACitedFactChangesValueNotWhenItIsMerelyReObserved() {
    World w = seed(true);
    var before =
        status(list(w.analyst(), w.findingId()), "CONSEQUENCE_ANALYSIS").latestEnrichment();
    assertThat(before.staleness().stale()).isFalse();
    assertThat(before.content().path("resolved").toString()).contains("\"predicate\":\"enabled\"");
    var idpSource = source(w.tenant(), "svc-idp-again", "idp");

    // The identity provider reports the account enabled again: a new observed fact with the same
    // value supersedes the cited one, but nothing changed in meaning.
    clock.advance(java.time.Duration.ofMinutes(10));
    observed(idpSource, w.account(), "enabled", true, clock.instant(), null, "idp");
    drainAll();
    var same = enrichments.get(w.analyst(), before.enrichmentId());
    assertThat(same.staleness().reasons()).doesNotContain("CITED_FACT_SUPERSEDED");
    // ... and the finding's new version did not make the AI run again (once per episode).
    assertThat(
            status(list(w.analyst(), w.findingId()), "CONSEQUENCE_ANALYSIS")
                .latestRequest()
                .requestId())
        .isEqualTo(before.requestId());

    // The account is now observed disabled: the cited fact no longer says what the statement says.
    clock.advance(java.time.Duration.ofMinutes(10));
    observed(idpSource, w.account(), "enabled", false, clock.instant(), null, "idp");
    drainAll();
    var changed = enrichments.get(w.analyst(), before.enrichmentId());
    assertThat(changed.staleness().stale()).isTrue();
    assertThat(changed.staleness().reasons()).contains("CITED_FACT_SUPERSEDED");
  }

  @Test
  void withTheTenantPolicyOffNothingIsSentAndTheApiSaysSo() {
    World w = seed(false);
    var list = list(w.analyst(), w.findingId());
    assertThat(list.ai().tenantEnabled()).isFalse();
    assertThat(list.capabilities()).allMatch(c -> c.latestRequest() == null);
    assertThat(stubA().callCount() + stubB.callCount()).isZero();
  }
}
