package com.continuum.intelligence;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.intelligence.app.RuleService;
import com.continuum.memory.domain.Basis;
import com.continuum.platform.actor.CommandContext;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** The other built-in rules, each exercised through the real pipeline. */
class BuiltInRulesIT extends IntegrationFlowTest {

  private static final Instant START = Instant.parse("2026-03-01T09:00:00Z");

  @Autowired RuleService rules;

  private JsonNode findings(TenantFixture t, String ruleKey) {
    return JSON.readTree(
        new TestApi(port)
            .get(t.tokenFor(t.adminSubject()), "/api/v1/intelligence/findings?ruleKey=" + ruleKey)
            .body());
  }

  private String assessment(JsonNode finding) {
    return finding.get("assessment").asString();
  }

  @Test
  void
      aPrivilegedAccountWithoutAHolderAndAPendingIdentityReviewBothClearWhenAPersonConfirmsTheMatch() {
    TenantFixture t = newTenant();
    CommandContext admin = admin(t);
    CommandContext analyst = analyst(t, "analyst-r");
    rules.installBuiltIns(admin);
    Src hris = registerSource(t, "hris", "HRIS");
    Src idp = registerSource(t, "idp", "IDP");
    send(
        hris,
        envelope(
            hris,
            "person.employment.started",
            "p1",
            START,
            of("personRef", "E1", "effectiveAt", START.toString(), "email", "root@example.test")));
    send(
        idp,
        envelope(
            idp,
            "identity.account.created",
            "a1",
            START,
            of(
                "accountRef",
                "acct-root",
                "accountIdentifier",
                "root",
                "effectiveAt",
                START.toString(),
                "enabled",
                true,
                "privileged",
                true,
                "email",
                "root@example.test")));
    drain();

    JsonNode noHolder = findings(t, "R-ACCESS-002");
    JsonNode review = findings(t, "R-IDENTITY-001");
    assertThat(noHolder).hasSize(1);
    assertThat(assessment(noHolder.get(0))).isEqualTo("OPEN_ASSESSED");
    assertThat(noHolder.get(0).get("findingType").asString())
        .isEqualTo("PRIVILEGED_ACCOUNT_WITHOUT_HOLDER");
    assertThat(review).hasSize(1);
    assertThat(review.get(0).get("severity").asString()).isEqualTo("LOW");
    JsonNode detail =
        JSON.readTree(
                new TestApi(port)
                    .get(
                        t.tokenFor(t.adminSubject()),
                        "/api/v1/intelligence/findings/"
                            + review.get(0).get("findingId").asString())
                    .body())
            .get("versions")
            .get(0)
            .get("detail");
    assertThat(detail.get("unknowns").toString()).contains("IDENTITY_UNCONFIRMED");

    var pending = matches.pending(analyst, 10);
    assertThat(pending).hasSize(1);
    matches.decide(analyst, pending.get(0).matchId(), "CONFIRMED", "verified with HR");
    drain();

    assertThat(assessment(findings(t, "R-ACCESS-002").get(0)))
        .isEqualTo("CONDITION_NOT_CURRENTLY_OBSERVED");
    assertThat(assessment(findings(t, "R-IDENTITY-001").get(0)))
        .isEqualTo("CONDITION_NOT_CURRENTLY_OBSERVED");
  }

  @Test
  void aRejectedMatchClearsTheReviewButTheAccountStillHasNoHolder() {
    TenantFixture t = newTenant();
    CommandContext admin = admin(t);
    CommandContext analyst = analyst(t, "analyst-r2");
    rules.installBuiltIns(admin);
    Src hris = registerSource(t, "hris", "HRIS");
    Src idp = registerSource(t, "idp", "IDP");
    send(
        hris,
        envelope(
            hris,
            "person.employment.started",
            "p1",
            START,
            of("personRef", "E2", "effectiveAt", START.toString(), "email", "x@example.test")));
    send(
        idp,
        envelope(
            idp,
            "identity.account.created",
            "a1",
            START,
            of(
                "accountRef",
                "acct-x",
                "accountIdentifier",
                "x",
                "effectiveAt",
                START.toString(),
                "enabled",
                true,
                "privileged",
                true,
                "email",
                "x@example.test")));
    drain();
    var pending = matches.pending(analyst, 10);
    matches.decide(analyst, pending.get(0).matchId(), "REJECTED", "different person");
    drain();
    assertThat(assessment(findings(t, "R-IDENTITY-001").get(0)))
        .isEqualTo("CONDITION_NOT_CURRENTLY_OBSERVED");
    assertThat(assessment(findings(t, "R-ACCESS-002").get(0)))
        .as("rejecting a match does not give the account a holder")
        .isEqualTo("OPEN_ASSESSED");
  }

  @Test
  void aControlWhoseOwnerLeavesProducesAFindingLinkedToItsRiskAndPolicy() {
    TenantFixture t = newTenant();
    CommandContext admin = admin(t);
    CommandContext analyst = analyst(t, "analyst-c");
    rules.installBuiltIns(admin);
    Src hris = registerSource(t, "hris", "HRIS");
    UUID started =
        eventIdOf(
            send(
                hris,
                envelope(
                    hris,
                    "person.employment.started",
                    "p1",
                    START,
                    of("personRef", "E3", "effectiveAt", START.toString()))));
    drain();
    UUID owner = subjectOf(admin, integration.status(admin, started).factIds().get(0));
    UUID control = entity(analyst, "CONTROL");
    UUID risk = entity(analyst, "RISK");
    facts.record(
        analyst, relationship(control, "mitigates", risk, START, null, Basis.ASSERTED, null));
    facts.record(
        analyst, relationship(control, "control_owner", owner, START, null, Basis.ASSERTED, null));
    drain();
    assertThat(findings(t, "R-CONTROL-001")).as("the owner is still employed").isEmpty();

    Instant end = Instant.parse("2026-03-10T17:00:00Z");
    send(
        hris,
        envelope(
            hris,
            "person.employment.terminated",
            "t1",
            end,
            of("personRef", "E3", "effectiveAt", end.toString())));
    drain();
    JsonNode list = findings(t, "R-CONTROL-001");
    assertThat(list).hasSize(1);
    assertThat(list.get(0).get("rootEntityId").asString()).isEqualTo(control.toString());
    assertThat(list.get(0).get("findingType").asString()).isEqualTo("CONTROL_OWNER_LEFT");
    JsonNode detail =
        JSON.readTree(
                new TestApi(port)
                    .get(
                        t.tokenFor(t.adminSubject()),
                        "/api/v1/intelligence/findings/" + list.get(0).get("findingId").asString())
                    .body())
            .get("versions")
            .get(0)
            .get("detail");
    assertThat(detail.get("bindings").get("risks").toString()).contains(risk.toString());
  }

  @Test
  void aContractThatEndsLaterIsEvaluatedAgainWhenItEndsWithoutAnyNewEvent() {
    TenantFixture t = newTenant();
    CommandContext admin = admin(t);
    CommandContext analyst = analyst(t, "analyst-v");
    clock.set(Instant.parse("2026-03-20T09:00:00Z"));
    rules.installBuiltIns(admin);
    Src idp = registerSource(t, "idp", "IDP");
    send(
        idp,
        envelope(
            idp,
            "identity.account.created",
            "a1",
            START,
            of(
                "accountRef",
                "acct-v",
                "accountIdentifier",
                "v",
                "effectiveAt",
                START.toString(),
                "enabled",
                true)));
    UUID grant =
        eventIdOf(
            send(
                idp,
                envelope(
                    idp,
                    "identity.account.entitlement_changed",
                    "g1",
                    START,
                    of(
                        "accountRef",
                        "acct-v",
                        "assetRef",
                        "crm",
                        "granted",
                        true,
                        "effectiveAt",
                        START.toString()))));
    drain();
    var grantFacts = integration.status(admin, grant).factIds();
    UUID asset =
        queries.factDetail(admin, grantFacts.get(grantFacts.size() - 1)).fact().objectEntityId();

    UUID vendor = entity(analyst, "VENDOR");
    facts.record(
        analyst, relationship(asset, "provided_by", vendor, START, null, Basis.ASSERTED, null));
    asserted(analyst, vendor, "contract_end", "2026-04-01", START, null);
    drain();
    assertThat(findings(t, "R-VENDOR-001")).as("the contract has not ended yet").isEmpty();
    assertThat(
            superuser()
                .sql(
                    "select count(*) from platform.outbox where tenant_id = :t and event_type = 'intelligence.evaluation.due' and status = 'PENDING'")
                .param("t", t.id())
                .query(Long.class)
                .single())
        .as(
            "delayed evaluation was scheduled for the end date (more than one trigger may schedule it; they are idempotent)")
        .isGreaterThanOrEqualTo(1L);

    clock.set(Instant.parse("2026-04-02T09:00:00Z"));
    drain();
    JsonNode list = findings(t, "R-VENDOR-001");
    assertThat(list).hasSize(1);
    assertThat(list.get(0).get("findingType").asString())
        .isEqualTo("VENDOR_CONTRACT_ENDED_ACTIVE_INTEGRATION");
    assertThat(clock.instant()).isAfter(START.plus(Duration.ofDays(30)));
  }

  @Test
  void rulesAreVersionedAndActivationIsAnAuditedActWithAnEffectiveDate() {
    TenantFixture t = newTenant();
    CommandContext admin = admin(t);
    var installed = rules.installBuiltIns(admin);
    assertThat(installed).hasSize(5);
    assertThat(rules.installBuiltIns(admin).stream().map(r -> r.version()).distinct())
        .containsExactly(1);

    JsonNode doc = rules.get(admin, "R-ACCESS-002", 1).document();
    JsonNode changed =
        JSON.readTree(doc.toString().replace("\"base\":\"HIGH\"", "\"base\":\"MEDIUM\""));
    var v2 = rules.createVersion(admin, changed);
    assertThat(v2.version()).isEqualTo(2);
    assertThat(v2.state()).as("a new version is inactive until activated").isEqualTo("INACTIVE");
    assertThat(rules.get(admin, "R-ACCESS-002", 1).state()).isEqualTo("ACTIVE");
    rules.activate(admin, "R-ACCESS-002", 2, null);
    assertThat(rules.get(admin, "R-ACCESS-002", 2).state()).isEqualTo("ACTIVE");
    assertThat(rules.get(admin, "R-ACCESS-002", 1).state())
        .as("activating one version replaces the other")
        .isEqualTo("INACTIVE");
    rules.deactivate(admin, "R-ACCESS-002");
    assertThat(rules.get(admin, "R-ACCESS-002", 2).state()).isEqualTo("INACTIVE");
    assertThat(auditRecords(admin).stream().map(a -> a.commandType()))
        .contains(
            "intelligence.rule.create_version",
            "intelligence.rule.activate",
            "intelligence.rule.deactivate");
  }
}
