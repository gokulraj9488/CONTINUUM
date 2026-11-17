package com.continuum.enrichment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.enrichment.app.EnrichmentService;
import com.continuum.integration.connector.synthetic.SyntheticHris;
import com.continuum.integration.connector.synthetic.SyntheticIdp;
import com.continuum.investigation.app.ActionService;
import com.continuum.investigation.app.InvestigationExportService;
import com.continuum.investigation.app.InvestigationService;
import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.app.InvestigationViews.NotificationView;
import com.continuum.investigation.app.InvestigationViews.RequirementView;
import com.continuum.investigation.app.OutcomeService;
import com.continuum.investigation.app.VerificationService;
import com.continuum.memory.domain.Basis;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.audit.AuditRecordView;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.testsupport.IndependentCitationCheck;
import com.continuum.testsupport.TenantFixture;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * P5-AC-01: all twelve signature-use-case criteria (PRODUCT_REQUIREMENTS section 7) in ONE run, in
 * order, on real PostgreSQL with the synthetic HRIS and identity provider and the deterministic
 * stub model. AC-03 (consequence analysis) is the criterion Phase 5 adds; AC-10 and AC-12 now
 * include the enrichment steps.
 */
class SignatureUseCaseIT extends EnrichmentScenario {

  @Autowired InvestigationService investigations;
  @Autowired ActionService actions;
  @Autowired VerificationService verification;
  @Autowired OutcomeService outcomes;
  @Autowired InvestigationExportService exports;

  @Test
  void theSignatureUseCaseRunsEndToEndWithAiEnrichment() {
    // ---------------------------------------------------------------- set-up through the real
    // paths
    TenantFixture t = newTenant();
    CommandContext admin = admin(t);
    clock.set(START);
    setPolicy(admin, policy(true, "stub-a", "stub-b"));
    rules.installBuiltIns(admin);
    Src hrisSource = registerSource(t, "hris", "HRIS");
    registerSource(t, "idp", "IDP");
    SyntheticHris hris = new SyntheticHris("hris");
    SyntheticIdp idp = new SyntheticIdp("idp");
    hris.useClock(clock);
    idp.useClock(clock);
    connectors.register(t.id(), hris);
    connectors.register(t.id(), idp);
    hris.hire("E1", NAME_CANARY, EMAIL_CANARY, START);
    idp.createAccount("acct-1", "zebra.canary", "E1", true, false, START);
    idp.grant("acct-1", "erp", START);
    connectors.pollNow(t.id(), "hris");
    connectors.pollNow(t.id(), "idp");
    drain();
    CommandContext analyst = analyst(t, "analyst-1");
    CommandContext iamAdmin = humanWithRole(t, "iam-admin-1", "action_owner");
    CommandContext auditor = humanWithRole(t, "auditor-1", "auditor_readonly");
    CommandContext integrationAdmin = humanWithRole(t, "int-admin-1", "integration_admin");
    UUID control = entity(analyst, "CONTROL");
    UUID risk = entity(analyst, "RISK");
    UUID policy = entity(analyst, "POLICY");
    UUID obligation = entity(analyst, "OBLIGATION");
    var people = findPeople(admin);
    UUID person = people.getKey();
    UUID account = people.getValue();
    UUID asset = entry(current(admin, account), "grants_access_to").objectEntityId();
    facts.record(
        analyst, relationship(control, "protects", asset, START, null, Basis.ASSERTED, null));
    facts.record(
        analyst, relationship(control, "mitigates", risk, START, null, Basis.ASSERTED, null));
    facts.record(
        analyst, relationship(control, "implements", policy, START, null, Basis.ASSERTED, null));
    facts.record(
        analyst, relationship(policy, "satisfies", obligation, START, null, Basis.ASSERTED, null));
    drain();

    // ---------------------------------------------------------------- AC-01: the termination event
    clock.set(END);
    hris.terminate("E1", END);
    List<String> emitted = hris.emitted();
    var accepted = send(hrisSource, emitted.get(emitted.size() - 1));
    assertThat(accepted.status()).isBetween(200, 202);
    UUID termination = eventIdOf(accepted);
    drainAll();
    List<UUID> eventFacts = integration.status(admin, termination).factIds();
    assertThat(eventFacts).isNotEmpty();
    var personFact = queries.factDetail(admin, eventFacts.get(0)).fact();
    assertThat(personFact.subjectEntityId()).isEqualTo(person);
    assertThat(personFact.basis()).isEqualTo(Basis.OBSERVED);
    assertThat(personFact.sourceSystemKey()).isEqualTo("hris");
    assertThat(integration.readRaw(integrationAdmin, termination))
        .contains("person.employment.terminated");
    assertThatThrownBy(() -> integration.readRaw(analyst, termination))
        .isInstanceOf(AuthorisationDeniedException.class);

    // ---------------------------------------------------------------- AC-02: the finding
    var found = findings.list(admin, person, "R-ACCESS-001", 10);
    assertThat(found).hasSize(1);
    UUID findingId = found.get(0).findingId();
    var version = findings.get(admin, findingId).versions().get(0);
    assertThat(version.recordedAt()).isEqualTo(END);
    JsonNode detail = version.detail();
    assertThat(detail.path("affectedEntities").toString())
        .contains(person.toString(), account.toString());
    assertThat(detail.path("bindings").path("controls").toString()).contains(control.toString());
    assertThat(detail.path("bindings").path("obligations").toString())
        .contains(obligation.toString());
    assertThat(detail.path("bindings").path("risks").toString()).contains(risk.toString());
    assertThat(detail.path("freshness")).isNotEmpty();
    String severity = version.severity();

    // ---------------------------------------------------------------- AC-03: AI consequence
    // analysis
    var consequence = status(list(analyst, findingId), "CONSEQUENCE_ANALYSIS");
    assertThat(consequence.latestRequest().state()).isEqualTo("COMPLETED");
    var enrichment = consequence.latestEnrichment();
    var trace = enrichments.trace(analyst, enrichment.enrichmentId());
    Set<String> aliases = new HashSet<>();
    trace.aliasMap().propertyNames().forEach(aliases::add);
    // Not vacuous: there are statements, at least one is a cited claim, and the alias map is real.
    assertThat(enrichment.content().path("statements").size()).isPositive();
    assertThat(enrichment.content().path("statements").toString()).contains("\"CLAIM\"");
    assertThat(aliases).isNotEmpty();
    for (JsonNode s : enrichment.content().path("statements")) {
      assertThat(IndependentCitationCheck.compliant("CONSEQUENCE_ANALYSIS", s, aliases)).isTrue();
    }
    UUID ai = aiActor(t);
    List<AuditRecordView> log = auditRecords(admin);
    long findingSequence =
        log.stream()
            .filter(r -> r.details() != null && r.details().contains(findingId.toString()))
            .filter(r -> !r.commandType().startsWith("enrichment."))
            .mapToLong(AuditRecordView::sequence)
            .min()
            .orElseThrow();
    assertThat(
            log.stream()
                .filter(r -> r.commandType().startsWith("enrichment."))
                .allMatch(r -> r.actorId().equals(ai) && r.sequence() > findingSequence))
        .isTrue();
    assertThat(findings.get(admin, findingId).versions()).hasSize(1);
    assertThat(findings.get(admin, findingId).versions().get(0).severity()).isEqualTo(severity);

    // ---------------------------------------------------------------- AC-04: the investigation
    clock.set(END.plus(Duration.ofHours(1)));
    InvestigationView created =
        investigations.create(
            analyst,
            new InvestigationService.CreateCommand(
                findingId, null, analyst.actor().id(), null, "HR to IdP sync delay", null));
    UUID id = created.investigationId();
    assertThat(created.ownerId()).isEqualTo(analyst.actor().id());
    assertThat(created.scopeEntityIds()).contains(person, account);
    investigations.start(analyst, id);
    ActionView action =
        actions.request(
            analyst,
            id,
            new ActionService.RequestActionCommand(
                "Disable the account",
                iamAdmin.actor().id(),
                "The account is disabled in the identity provider",
                null,
                "MEDIUM"));
    RequirementView requirement =
        verification.define(
            analyst,
            id,
            new VerificationService.DefineCommand(
                action.actionId(),
                JSON.valueToTree(
                    Map.of(
                        "entityId",
                        account.toString(),
                        "sourceKey",
                        "idp",
                        "sourceRef",
                        "acct-1",
                        "attribute",
                        "enabled",
                        "expected",
                        false,
                        "maxAgeSeconds",
                        3600)),
                "CONNECTOR_READBACK",
                "SOURCE_NOT_CLAIMANT",
                null,
                null,
                true));
    assertThat(requirement.independenceRule()).isEqualTo("SOURCE_NOT_CLAIMANT");

    // ---------------------------------------------------------------- AC-05: claimed, not observed
    clock.set(END.plus(Duration.ofHours(2)));
    actions.start(iamAdmin, action.actionId());
    actions.claim(
        iamAdmin, action.actionId(), new ActionService.ClaimCommand("I disabled it", List.of()));
    assertThat(enabled(admin, account)).isTrue();

    // ---------------------------------------------------------------- AC-06: verification fails
    drainAll();
    InvestigationView afterFailure = investigations.get(analyst, id, null);
    assertThat(afterFailure.state()).isEqualTo("AWAITING_ACTION");
    assertThat(afterFailure.requirements().get(0).latestResult()).isEqualTo("FAILED");
    assertThat(investigations.myNotifications(iamAdmin, 10))
        .extracting(NotificationView::kind)
        .contains("ACTION_REOPENED");

    // ---------------------------------------------------------------- AC-08 (first half): refused
    assertThatThrownBy(
            () ->
                outcomes.close(
                    analyst,
                    id,
                    new OutcomeService.CloseCommand("RESOLVED_VERIFIED", "Early", null)))
        .isInstanceOf(ConflictException.class);

    // ---------------------------------------------------------------- AC-07: verified after
    // disable
    Instant midpoint = END.plus(Duration.ofHours(3));
    clock.set(END.plus(Duration.ofHours(4)));
    idp.disable("acct-1", clock.instant());
    clock.set(END.plus(Duration.ofHours(4)).plus(Duration.ofMinutes(5)));
    actions.claim(
        iamAdmin, action.actionId(), new ActionService.ClaimCommand("Disabled now", List.of()));
    drainAll();
    InvestigationView verified = investigations.get(analyst, id, null);
    assertThat(verified.state()).isEqualTo("VERIFIED");
    assertThat(verified.requirements().get(0).results().get(1).evidence().get("factId").asString())
        .isNotBlank();
    assertThat(enabled(admin, account)).isFalse();

    // ---------------------------------------------------------------- AC-08 (second half): closed
    clock.set(END.plus(Duration.ofHours(5)));
    InvestigationView closed =
        outcomes.close(
            analyst,
            id,
            new OutcomeService.CloseCommand("RESOLVED_VERIFIED", "Disabled and verified", null));
    assertThat(closed.state()).isEqualTo("CLOSED");

    // ---------------------------------------------------------------- AC-09: history
    assertThat(investigations.get(analyst, id, midpoint).state()).isEqualTo("AWAITING_ACTION");
    assertThat(
            JSON.readTree(
                    entry(asOf(admin, account, midpoint, midpoint), "enabled")
                        .effective()
                        .valueJson())
                .asBoolean())
        .isTrue();
    assertThat(enabled(admin, account)).isFalse();

    // ---------------------------------------------------------------- AC-10: every step
    // attributable
    List<AuditRecordView> full = auditRecords(admin);
    // Every transition of AC-01 to AC-09 has its own audited command.
    assertThat(full.stream().map(AuditRecordView::commandType))
        .contains(
            "integration.event.ingest",
            "integration.event.normalise",
            "investigation.create",
            "investigation.start",
            "investigation.action.request",
            "investigation.verification.define",
            "investigation.action.start",
            "investigation.action.claim",
            "investigation.verification.run.system",
            "investigation.close",
            "enrichment.finding.trigger",
            "enrichment.invoke.prepare",
            "enrichment.invoke.complete");
    // Both claims, both read-backs (the failed one and the verified one) and the refused early
    // closure are each recorded.
    assertThat(full.stream().filter(r -> r.commandType().equals("investigation.action.claim")))
        .hasSize(2);
    assertThat(
            full.stream()
                .filter(r -> r.commandType().equals("investigation.verification.run.system")))
        .hasSizeGreaterThanOrEqualTo(2);
    assertThat(
            full.stream()
                .filter(r -> r.commandType().equals("investigation.close"))
                .map(AuditRecordView::outcome))
        .contains(AuditOutcome.REJECTED, AuditOutcome.SUCCESS);
    // Each is attributable to a person or a named system process.
    assertThat(full).allSatisfy(r -> assertThat(r.actorId()).isNotNull());
    assertThat(full)
        .allSatisfy(r -> assertThat(r.actorType()).isIn(ActorType.HUMAN, ActorType.SYSTEM));
    assertThat(
            full.stream()
                .filter(r -> r.commandType().startsWith("enrichment.invoke"))
                .map(AuditRecordView::actorType))
        .containsOnly(ActorType.SYSTEM);
    assertThat(audit.verify(admin).valid()).isTrue();

    // ---------------------------------------------------------------- AC-11: a second termination
    clock.set(END.plus(Duration.ofHours(6)));
    hris.terminate("E1", clock.instant());
    List<String> again = hris.emitted();
    assertThat(send(hrisSource, again.get(again.size() - 1)).status()).isBetween(200, 202);
    drainAll();
    assertThat(findings.list(admin, person, "R-ACCESS-001", 10)).hasSize(1);
    InvestigationView reopenedAttempt =
        investigations.create(
            analyst,
            new InvestigationService.CreateCommand(
                findingId, null, analyst.actor().id(), null, "Duplicate report", null));
    assertThat(reopenedAttempt.alreadyExisted()).isTrue();
    assertThat(investigations.list(analyst, null, 50)).hasSize(1);

    // ---------------------------------------------------------------- AC-12: read-only and
    // isolated
    assertThat(investigations.get(auditor, id, null).state()).isEqualTo("CLOSED");
    assertThat(exports.export(auditor, id).has("contentHash")).isTrue();
    assertThat(enrichments.get(auditor, enrichment.enrichmentId()).content()).isNotNull();
    assertThat(enrichments.trace(auditor, enrichment.enrichmentId()).rawOutputVisible()).isTrue();
    assertThatThrownBy(() -> investigations.start(auditor, id))
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThatThrownBy(
            () ->
                enrichments.feedback(
                    auditor,
                    enrichment.enrichmentId(),
                    new EnrichmentService.FeedbackCommand(null, "USEFUL_CORRECT", null)))
        .isInstanceOf(AuthorisationDeniedException.class);
    TenantFixture other = newTenant();
    CommandContext stranger = analyst(other, "analyst-other");
    assertThatThrownBy(() -> investigations.get(stranger, id, null))
        .isInstanceOf(NotFoundException.class);
    assertThatThrownBy(() -> enrichments.get(stranger, enrichment.enrichmentId()))
        .isInstanceOf(NotFoundException.class);
    assertThat(enrichments.list(stranger, "FINDING", findingId).capabilities())
        .allMatch(c -> c.latestRequest() == null && c.latestEnrichment() == null);
  }

  private boolean enabled(CommandContext admin, UUID account) {
    return JSON.readTree(entry(current(admin, account), "enabled").effective().valueJson())
        .asBoolean();
  }

  private Map.Entry<UUID, UUID> findPeople(CommandContext admin) {
    UUID person =
        transactions.executeReadOnly(
            admin.tenantId(),
            () ->
                jdbc.sql("SELECT id FROM memory.entity WHERE entity_type = 'PERSON' LIMIT 1")
                    .query(UUID.class)
                    .single());
    return Map.entry(person, entry(current(admin, person), "holds").objectEntityId());
  }
}
