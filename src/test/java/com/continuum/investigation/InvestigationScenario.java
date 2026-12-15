package com.continuum.investigation;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.integration.app.ConnectorService;
import com.continuum.integration.connector.synthetic.SyntheticHris;
import com.continuum.integration.connector.synthetic.SyntheticIdp;
import com.continuum.intelligence.app.FindingQueryService;
import com.continuum.intelligence.app.RuleService;
import com.continuum.investigation.app.ActionService;
import com.continuum.investigation.app.ApprovalService;
import com.continuum.investigation.app.InvestigationExportService;
import com.continuum.investigation.app.InvestigationService;
import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.app.InvestigationViews.RequirementView;
import com.continuum.investigation.app.OutcomeService;
import com.continuum.investigation.app.VerificationService;
import com.continuum.platform.actor.CommandContext;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * Shared set-up for the Phase 4 integration tests: a tenant with the synthetic HRIS and identity
 * provider, the built-in rules, a terminated person whose account is still enabled (so a finding
 * exists), and a person for every role the lifecycle involves. Everything is created through the
 * real paths (connector contract, ingestion, outbox, rules); nothing is inserted by hand.
 */
abstract class InvestigationScenario extends IntegrationFlowTest {

  protected static final Instant START = Instant.parse("2026-03-01T09:00:00Z");
  protected static final Instant END = Instant.parse("2026-03-10T17:00:00Z");

  @Autowired protected ConnectorService connectors;
  @Autowired protected RuleService rules;
  @Autowired protected FindingQueryService findings;
  @Autowired protected InvestigationService investigations;
  @Autowired protected ActionService actions;
  @Autowired protected ApprovalService approvals;
  @Autowired protected VerificationService verification;
  @Autowired protected OutcomeService outcomes;
  @Autowired protected InvestigationExportService exports;

  protected record World(
      TenantFixture tenant,
      SyntheticHris hris,
      SyntheticIdp idp,
      CommandContext admin,
      CommandContext analyst,
      CommandContext owner,
      CommandContext iamAdmin,
      CommandContext verifier,
      CommandContext approver,
      CommandContext riskAcceptor,
      CommandContext auditor,
      UUID person,
      UUID account,
      UUID findingId) {}

  /** Runs after the tenant exists and before the rules are installed (Phase 5: the AI policy). */
  protected void beforeRules(TenantFixture tenant, CommandContext admin) {}

  protected World seed() {
    TenantFixture t = newTenant();
    CommandContext admin = admin(t);
    clock.set(START); // rules are effective from the moment they are installed
    beforeRules(t, admin);
    rules.installBuiltIns(admin);
    registerSource(t, "hris", "HRIS");
    registerSource(t, "idp", "IDP");
    SyntheticHris hris = new SyntheticHris("hris");
    SyntheticIdp idp = new SyntheticIdp("idp");
    hris.useClock(clock);
    idp.useClock(clock);
    connectors.register(t.id(), hris);
    connectors.register(t.id(), idp);

    clock.set(START);
    hris.hire("E1", "Dana Example", "dana@example.test", START);
    idp.createAccount("acct-1", "dana", "E1", true, false, START);
    clock.set(END);
    hris.terminate("E1", END);
    assertThat(connectors.pollNow(t.id(), "hris").accepted()).isEqualTo(2);
    assertThat(connectors.pollNow(t.id(), "idp").accepted()).isEqualTo(1);
    drain();

    CommandContext analyst = analyst(t, "analyst-1");
    CommandContext owner = humanWithRole(t, "owner-1", "analyst");
    CommandContext iamAdmin = humanWithRole(t, "iam-admin-1", "action_owner");
    CommandContext verifier = humanWithRole(t, "verifier-1", "verifier");
    CommandContext approver = humanWithRole(t, "approver-1", "approver");
    CommandContext riskAcceptor = humanWithRole(t, "risk-acceptor-1", "risk_acceptor");
    CommandContext auditor = humanWithRole(t, "auditor-1", "auditor_readonly");

    var found = findings.list(admin, null, "R-ACCESS-001", 10);
    assertThat(found).hasSize(1);
    UUID finding = found.get(0).findingId();
    UUID person = found.get(0).rootEntityId();
    UUID account =
        findings.get(admin, finding).versions().get(0).affectedEntityIds().stream()
            .filter(id -> !id.equals(person))
            .findFirst()
            .orElseThrow();
    return new World(
        t,
        hris,
        idp,
        admin,
        analyst,
        owner,
        iamAdmin,
        verifier,
        approver,
        riskAcceptor,
        auditor,
        person,
        account,
        finding);
  }

  protected InvestigationView open(World w) {
    return investigations.create(
        w.analyst(),
        new InvestigationService.CreateCommand(
            w.findingId(), null, w.analyst().actor().id(), null, "HR to IdP sync delay", null));
  }

  protected InvestigationView investigating(World w) {
    InvestigationView v = open(w);
    return investigations.start(w.analyst(), v.investigationId());
  }

  /** A read-back requirement: the account must be disabled, per the identity provider. */
  protected RequirementView readbackRequirement(World w, UUID investigationId, UUID actionId) {
    return readbackRequirementWithRule(w, investigationId, actionId, "SOURCE_NOT_CLAIMANT");
  }

  protected RequirementView readbackRequirementWithRule(
      World w, UUID investigationId, UUID actionId, String independenceRule) {
    JsonNode predicate =
        JSON.valueToTree(
            Map.of(
                "entityId",
                w.account().toString(),
                "sourceKey",
                "idp",
                "sourceRef",
                "acct-1",
                "attribute",
                "enabled",
                "expected",
                false,
                "maxAgeSeconds",
                3600));
    return verification.define(
        w.analyst(),
        investigationId,
        new VerificationService.DefineCommand(
            actionId, predicate, "CONNECTOR_READBACK", independenceRule, null, null, true));
  }

  protected ActionView requestAction(World w, UUID investigationId, String impact) {
    return actions.request(
        w.analyst(),
        investigationId,
        new ActionService.RequestActionCommand(
            "Disable the account",
            w.iamAdmin().actor().id(),
            "The account is disabled in the identity provider",
            null,
            impact));
  }

  protected ActionView claim(World w, UUID actionId) {
    return actions.claim(
        w.iamAdmin(),
        actionId,
        new ActionService.ClaimCommand("I disabled the account", List.of()));
  }

  protected Object enabledNow(World w) {
    return JSON.readTree(entry(current(w.admin(), w.account()), "enabled").effective().valueJson());
  }

  protected boolean accountEnabledInMemory(World w) {
    return JSON.readTree(entry(current(w.admin(), w.account()), "enabled").effective().valueJson())
        .asBoolean();
  }

  protected void at(Instant when) {
    clock.set(when);
  }

  protected void after(Duration d) {
    clock.advance(d);
  }
}
