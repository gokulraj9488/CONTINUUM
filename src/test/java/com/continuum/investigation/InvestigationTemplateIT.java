package com.continuum.investigation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.investigation.app.InvestigationService;
import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.app.InvestigationViews.EventView;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.app.InvestigationViews.RequirementView;
import com.continuum.investigation.app.TemplateService;
import com.continuum.investigation.app.TemplateService.ApplyCommand;
import com.continuum.investigation.app.TemplateService.TemplateAction;
import com.continuum.investigation.app.TemplateService.TemplateCommand;
import com.continuum.investigation.app.TemplateService.TemplateRequirement;
import com.continuum.investigation.app.TemplateService.TemplateView;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.ValidationException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * FR-I-14: investigation templates. A template states the standard hypothesis, actions and
 * verification requirements for a recurring finding type. Applying it is one audited command that
 * creates ordinary actions and requirements through the same rules as doing so by hand: a
 * high-impact action still needs an approver, the independence rules still hold, the account must
 * be in the investigation's scope, and nothing is verified or closed by applying a template.
 */
class InvestigationTemplateIT extends InvestigationScenario {

  @Autowired TemplateService templates;

  private static final TemplateAction DISABLE =
      new TemplateAction(
          "disable",
          "Disable the leaver's account",
          "The identity provider reports the account disabled",
          "MEDIUM",
          2);

  private JsonNode readback() {
    return JSON.valueToTree(
        Map.of(
            "sourceKey", "idp", "attribute", "enabled", "expected", false, "maxAgeSeconds", 3600));
  }

  private TemplateRequirement readbackOf(String actionKey) {
    return new TemplateRequirement(
        actionKey, "CONNECTOR_READBACK", "SOURCE_NOT_CLAIMANT", readback(), null, null, true);
  }

  private TemplateCommand leaverTemplate() {
    return new TemplateCommand(
        "Leaver with active access",
        "Standard response when a leaver still has an enabled account",
        "R-ACCESS-001",
        "The leaver's account was not disabled at departure",
        List.of(DISABLE),
        List.of(readbackOf("disable")),
        null,
        null);
  }

  /** An investigation in progress with no hypothesis yet. */
  private UUID investigatingWithoutHypothesis(World w) {
    InvestigationView v =
        investigations.create(
            w.analyst(),
            new InvestigationService.CreateCommand(
                w.findingId(), null, w.analyst().actor().id(), null, null, null));
    return investigations.start(w.analyst(), v.investigationId()).investigationId();
  }

  private List<EventView> events(World w, UUID id, String kind) {
    return investigations.timeline(w.analyst(), id, null).stream()
        .filter(e -> e.kind().equals(kind))
        .toList();
  }

  private ApplyCommand applyFor(World w, UUID templateId) {
    return new ApplyCommand(templateId, null, w.iamAdmin().actor().id(), w.account(), "acct-1");
  }

  @Test
  void anAppliedTemplateCreatesOrdinaryActionsAndRequirementsThatAreVerifiedAsUsual() {
    World w = seed();
    at(END.plus(Duration.ofHours(1)));
    TemplateView t = templates.create(w.analyst(), leaverTemplate());
    assertThat(t.version()).isEqualTo(1);
    assertThat(templates.list(w.analyst(), "R-ACCESS-001", false, 10))
        .extracting(TemplateView::templateId)
        .containsExactly(t.templateId());

    UUID id = investigatingWithoutHypothesis(w);
    InvestigationView applied = templates.apply(w.analyst(), id, applyFor(w, t.templateId()));

    assertThat(applied.state()).isEqualTo("AWAITING_ACTION");
    assertThat(applied.hypothesis())
        .isEqualTo("The leaver's account was not disabled at departure");
    assertThat(applied.actions()).hasSize(1);
    ActionView action = applied.actions().get(0);
    assertThat(action.assigneeId()).isEqualTo(w.iamAdmin().actor().id());
    assertThat(action.impactClass()).isEqualTo("MEDIUM");
    assertThat(action.dueAt()).isEqualTo(clock.instant().plus(Duration.ofDays(2)));
    assertThat(action.requestedBy()).isEqualTo(w.analyst().actor().id());
    assertThat(applied.requirements()).hasSize(1);
    RequirementView req = applied.requirements().get(0);
    assertThat(req.actionId()).isEqualTo(action.actionId());
    assertThat(req.predicate().path("entityId").asString()).isEqualTo(w.account().toString());
    assertThat(req.predicate().path("sourceRef").asString()).isEqualTo("acct-1");
    assertThat(req.latestResult()).as("applying a template verifies nothing").isNull();

    // The timeline says which template version was applied; one audit record for the command.
    List<EventView> appliedEvents = events(w, id, "TEMPLATE_APPLIED");
    assertThat(appliedEvents).hasSize(1);
    assertThat(appliedEvents.get(0).payload().path("templateVersion").asInt()).isEqualTo(1);
    assertThat(
            auditRecords(w.admin()).stream()
                .filter(r -> r.commandType().equals("investigation.template.apply"))
                .count())
        .isEqualTo(1);

    // From here the investigation runs exactly as if the analyst had typed it in.
    actions.start(w.iamAdmin(), action.actionId());
    at(END.plus(Duration.ofHours(2)));
    w.idp().disable("acct-1", clock.instant());
    at(END.plus(Duration.ofHours(2)).plus(Duration.ofMinutes(5)));
    claim(w, action.actionId());
    drain();
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("VERIFIED");

    // A later version does not change what was applied; version 1 stays readable.
    TemplateCommand v2 =
        new TemplateCommand(
            "Leaver with active access",
            "Version 2",
            "R-ACCESS-001",
            null,
            List.of(DISABLE),
            List.of(),
            null,
            1);
    assertThat(templates.revise(w.analyst(), t.templateId(), v2).version()).isEqualTo(2);
    assertThat(templates.get(w.analyst(), t.templateId(), 1).requirements()).hasSize(1);
    assertThat(templates.get(w.analyst(), t.templateId(), null).requirements()).isEmpty();
    assertThat(events(w, id, "TEMPLATE_APPLIED").get(0).payload().path("templateVersion").asInt())
        .isEqualTo(1);
    // Revising from a stale version is refused.
    assertThatThrownBy(() -> templates.revise(w.analyst(), t.templateId(), v2))
        .isInstanceOf(ConflictException.class);
    assertThat(audit.verify(w.admin()).valid()).isTrue();
  }

  @Test
  void aHighImpactActionFromATemplateStillNeedsAnApprover() {
    World w = seed();
    TemplateView t =
        templates.create(
            w.analyst(),
            new TemplateCommand(
                "Leaver with privileged access",
                null,
                null,
                null,
                List.of(
                    new TemplateAction(
                        "rotate", "Rotate shared credentials", "Credentials rotated", "HIGH", null),
                    DISABLE),
                List.of(readbackOf("disable")),
                null,
                null));
    UUID id = investigating(w).investigationId();
    InvestigationView applied = templates.apply(w.analyst(), id, applyFor(w, t.templateId()));
    assertThat(applied.state()).isEqualTo("AWAITING_APPROVAL");
    assertThat(applied.hypothesis())
        .as("an existing hypothesis is not replaced")
        .isEqualTo("HR to IdP sync delay");
    assertThat(applied.actions()).hasSize(2);
    ActionView high =
        applied.actions().stream()
            .filter(a -> a.impactClass().equals("HIGH"))
            .findFirst()
            .orElseThrow();
    assertThat(high.approvalRequestId()).isNotNull();
    assertThat(high.state()).isEqualTo("REQUESTED");
  }

  @Test
  void aTemplateCannotLoosenTheRulesOrCarryAnAccount() {
    World w = seed();
    record Case(TemplateCommand cmd, String code) {}
    List<Case> cases =
        List.of(
            new Case(
                new TemplateCommand(
                    "Two approvals",
                    null,
                    null,
                    null,
                    List.of(
                        new TemplateAction("a", "a", "a", "HIGH", null),
                        new TemplateAction("b", "b", "b", "CRITICAL", null)),
                    List.of(),
                    null,
                    null),
                "TEMPLATE_HIGH_IMPACT_LIMIT"),
            new Case(
                new TemplateCommand(
                    "No independence for a medium action",
                    null,
                    null,
                    null,
                    List.of(DISABLE),
                    List.of(
                        new TemplateRequirement(
                            "disable",
                            "INDEPENDENT_ATTESTATION",
                            "NONE",
                            JSON.valueToTree(Map.of("statement", "x")),
                            null,
                            null,
                            true)),
                    null,
                    null),
                "INDEPENDENCE_NONE_ONLY_FOR_LOW_IMPACT"),
            new Case(
                new TemplateCommand(
                    "Names an account",
                    null,
                    null,
                    null,
                    List.of(DISABLE),
                    List.of(
                        new TemplateRequirement(
                            "disable",
                            "CONNECTOR_READBACK",
                            null,
                            JSON.valueToTree(
                                Map.of(
                                    "sourceKey",
                                    "idp",
                                    "sourceRef",
                                    "acct-1",
                                    "attribute",
                                    "enabled",
                                    "expected",
                                    false)),
                            null,
                            null,
                            true)),
                    null,
                    null),
                "TEMPLATE_PREDICATE_HAS_IDENTIFIER"),
            new Case(
                new TemplateCommand(
                    "Periodic attestation",
                    null,
                    null,
                    null,
                    List.of(DISABLE),
                    List.of(
                        new TemplateRequirement(
                            "disable",
                            "INDEPENDENT_ATTESTATION",
                            null,
                            JSON.valueToTree(Map.of("statement", "x")),
                            JSON.valueToTree(
                                Map.of(
                                    "kind", "periodic", "intervalSeconds", 3600, "occurrences", 2)),
                            null,
                            true)),
                    null,
                    null),
                "PERIODIC_NEEDS_READBACK"),
            new Case(
                new TemplateCommand(
                    "Fixed date",
                    null,
                    null,
                    null,
                    List.of(DISABLE),
                    List.of(
                        new TemplateRequirement(
                            "disable",
                            "CONNECTOR_READBACK",
                            "SOURCE_NOT_CLAIMANT",
                            readback(),
                            JSON.valueToTree(
                                Map.of("kind", "scheduled", "at", "2026-12-31T00:00:00Z")),
                            null,
                            true)),
                    null,
                    null),
                "TEMPLATE_TIMING_SCHEDULED"),
            new Case(
                new TemplateCommand(
                    "Unknown action",
                    null,
                    null,
                    null,
                    List.of(DISABLE),
                    List.of(readbackOf("nope")),
                    null,
                    null),
                "TEMPLATE_REQUIREMENT_ACTION_INVALID"),
            new Case(
                new TemplateCommand(
                    "Duplicate keys",
                    null,
                    null,
                    null,
                    List.of(DISABLE, DISABLE),
                    List.of(),
                    null,
                    null),
                "TEMPLATE_ACTION_KEY_INVALID"),
            new Case(
                new TemplateCommand(
                    "No actions", null, null, null, List.of(), List.of(), null, null),
                "TEMPLATE_ACTIONS_INVALID"));
    for (Case c : cases) {
      assertThatThrownBy(() -> templates.create(w.analyst(), c.cmd()))
          .as(c.code())
          .isInstanceOf(ValidationException.class)
          .extracting(e -> ((ValidationException) e).code())
          .isEqualTo(c.code());
    }
    assertThat(templates.list(w.analyst(), null, true, 50)).isEmpty();
  }

  @Test
  void applyingChecksTheAccountTheStateAndRetirementAndARefusalCreatesNothing() {
    World w = seed();
    TemplateView t = templates.create(w.analyst(), leaverTemplate());
    UUID id = investigatingWithoutHypothesis(w);

    assertThatThrownBy(
            () ->
                templates.apply(
                    w.analyst(),
                    id,
                    new ApplyCommand(t.templateId(), null, w.iamAdmin().actor().id(), null, null)))
        .isInstanceOf(ValidationException.class)
        .extracting(e -> ((ValidationException) e).code())
        .isEqualTo("TEMPLATE_ACCOUNT_REQUIRED");
    assertThatThrownBy(
            () ->
                templates.apply(
                    w.analyst(),
                    id,
                    new ApplyCommand(
                        t.templateId(),
                        null,
                        w.iamAdmin().actor().id(),
                        UUID.randomUUID(),
                        "acct-1")))
        .isInstanceOf(ValidationException.class)
        .extracting(e -> ((ValidationException) e).code())
        .isEqualTo("TEMPLATE_ENTITY_NOT_IN_SCOPE");
    // People who may read templates but not request actions cannot apply one.
    assertThatThrownBy(() -> templates.apply(w.auditor(), id, applyFor(w, t.templateId())))
        .isInstanceOf(AuthorisationDeniedException.class);
    // Nothing was created by any refused application.
    InvestigationView untouched = investigations.get(w.analyst(), id, null);
    assertThat(untouched.actions()).isEmpty();
    assertThat(untouched.requirements()).isEmpty();
    assertThat(untouched.hypothesis()).isNull();
    assertThat(events(w, id, "TEMPLATE_APPLIED")).isEmpty();

    // A retired template cannot be applied, and is hidden from the default list.
    TemplateCommand retire =
        new TemplateCommand(
            "Leaver with active access",
            null,
            "R-ACCESS-001",
            null,
            List.of(DISABLE),
            List.of(),
            true,
            1);
    assertThat(templates.revise(w.analyst(), t.templateId(), retire).retired()).isTrue();
    assertThat(templates.list(w.analyst(), null, false, 10)).isEmpty();
    assertThat(templates.list(w.analyst(), null, true, 10)).hasSize(1);
    assertThatThrownBy(() -> templates.apply(w.analyst(), id, applyFor(w, t.templateId())))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("TEMPLATE_RETIRED");
  }

  @Test
  void readingAndWritingTemplatesFollowsTheRoles() {
    World w = seed();
    TemplateView t = templates.create(w.admin(), leaverTemplate());
    assertThat(templates.get(w.auditor(), t.templateId(), null).name())
        .isEqualTo("Leaver with active access");
    assertThatThrownBy(() -> templates.create(w.auditor(), leaverTemplate()))
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThatThrownBy(() -> templates.list(w.iamAdmin(), null, false, 10))
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThatThrownBy(() -> templates.create(w.verifier(), leaverTemplate()))
        .isInstanceOf(AuthorisationDeniedException.class);
  }
}
