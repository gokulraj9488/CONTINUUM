package com.continuum.intelligence;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.intelligence.app.RuleService;
import com.continuum.memory.domain.Basis;
import com.continuum.platform.actor.CommandContext;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi;
import com.continuum.testsupport.TestApi.Response;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * The signature scenario, end to end on real PostgreSQL through the real HTTP API and outbox: a
 * synthetic HRIS reports a termination, the synthetic identity provider's account is still enabled,
 * and a deterministic rule produces an evidence-linked finding that can be traced back to the
 * event, the facts, the relationships and the rule version. Nothing is disabled automatically.
 */
class SignatureScenarioIT extends IntegrationFlowTest {

  private static final Instant START = Instant.parse("2026-03-01T09:00:00Z");
  private static final Instant END = Instant.parse("2026-03-10T17:00:00Z");

  @Autowired RuleService rules;

  /** Everything the scenario needs, created through the real paths. */
  private record World(
      TenantFixture tenant,
      Src hris,
      Src idp,
      CommandContext admin,
      CommandContext analyst,
      UUID person,
      UUID account,
      UUID asset,
      UUID control,
      UUID risk,
      UUID obligation,
      String adminToken) {}

  private World seed() {
    TenantFixture t = newTenant();
    CommandContext admin = admin(t);
    CommandContext analyst = analyst(t, "analyst-x");
    Src hris = registerSource(t, "hris", "HRIS");
    Src idp = registerSource(t, "idp", "IDP");
    rules.installBuiltIns(admin);

    UUID hrEvent =
        eventIdOf(
            send(
                hris,
                envelope(
                    hris,
                    "person.employment.started",
                    "hr-start",
                    START,
                    of(
                        "personRef",
                        "E100",
                        "effectiveAt",
                        START.toString(),
                        "displayName",
                        "Dana Example",
                        "email",
                        "dana@example.test"))));
    UUID acctEvent =
        eventIdOf(
            send(
                idp,
                envelope(
                    idp,
                    "identity.account.created",
                    "idp-create",
                    START,
                    of(
                        "accountRef",
                        "acct-100",
                        "accountIdentifier",
                        "dana",
                        "effectiveAt",
                        START.toString(),
                        "enabled",
                        true,
                        "privileged",
                        false,
                        "employeeId",
                        "E100"))));
    UUID grantEvent =
        eventIdOf(
            send(
                idp,
                envelope(
                    idp,
                    "identity.account.entitlement_changed",
                    "idp-grant",
                    START,
                    of(
                        "accountRef",
                        "acct-100",
                        "assetRef",
                        "erp",
                        "granted",
                        true,
                        "effectiveAt",
                        START.toString()))));
    drain();

    UUID person = subjectOf(admin, integration.status(admin, hrEvent).factIds().get(0));
    UUID account = subjectOf(admin, integration.status(admin, acctEvent).factIds().get(0));
    UUID asset =
        queries
            .factDetail(
                admin,
                integration
                    .status(admin, grantEvent)
                    .factIds()
                    .get(integration.status(admin, grantEvent).factIds().size() - 1))
            .fact()
            .objectEntityId();

    // The customer's governance records, entered by a person (assertions, never observations).
    UUID control = entity(analyst, "CONTROL");
    UUID risk = entity(analyst, "RISK");
    UUID policy = entity(analyst, "POLICY");
    UUID obligation = entity(analyst, "OBLIGATION");
    facts.record(
        analyst, relationship(control, "protects", asset, START, null, Basis.ASSERTED, null));
    facts.record(
        analyst, relationship(control, "mitigates", risk, START, null, Basis.ASSERTED, null));
    facts.record(
        analyst, relationship(control, "implements", policy, START, null, Basis.ASSERTED, null));
    facts.record(
        analyst, relationship(policy, "satisfies", obligation, START, null, Basis.ASSERTED, null));
    drain();
    return new World(
        t,
        hris,
        idp,
        admin,
        analyst,
        person,
        account,
        asset,
        control,
        risk,
        obligation,
        t.tokenFor(t.adminSubject()));
  }

  private Response terminate(World w, String id, Instant effective) {
    return send(
        w.hris(),
        envelope(
            w.hris(),
            "person.employment.terminated",
            id,
            effective,
            of("personRef", "E100", "effectiveAt", effective.toString(), "reason", "resignation")));
  }

  private JsonNode findings(World w) {
    Response r =
        new TestApi(port)
            .get(
                w.adminToken(),
                "/api/v1/intelligence/findings?entityId=" + w.person() + "&ruleKey=R-ACCESS-001");
    assertThat(r.status()).isEqualTo(200);
    return JSON.readTree(r.body());
  }

  private JsonNode finding(World w, String id) {
    Response r = new TestApi(port).get(w.adminToken(), "/api/v1/intelligence/findings/" + id);
    assertThat(r.status()).isEqualTo(200);
    return JSON.readTree(r.body());
  }

  @Test
  void aTerminationWithAnEnabledAccountProducesAnEvidenceLinkedFindingThatCanBeTraced() {
    World w = seed();
    assertThat(findings(w)).as("no finding before the termination").isEmpty();

    UUID termination = eventIdOf(terminate(w, "hr-term", END));
    drain();

    JsonNode list = findings(w);
    assertThat(list).hasSize(1);
    String findingId = list.get(0).get("findingId").asString();
    assertThat(list.get(0).get("assessment").asString()).isEqualTo("OPEN_ASSESSED");
    assertThat(list.get(0).get("severity").asString()).isEqualTo("HIGH");

    JsonNode f = finding(w, findingId);
    JsonNode v = f.get("versions").get(0);
    JsonNode detail = v.get("detail");

    // AC-02: the rule, the person, the account, the control, an obligation, a risk, a freshness
    // statement.
    assertThat(v.get("ruleKey").asString()).isEqualTo("R-ACCESS-001");
    assertThat(v.get("ruleVersion").asInt()).isEqualTo(1);
    assertThat(detail.get("affectedEntities").toString())
        .contains(w.person().toString(), w.account().toString());
    assertThat(detail.get("bindings").get("controls").toString()).contains(w.control().toString());
    assertThat(detail.get("bindings").get("obligations").toString())
        .contains(w.obligation().toString());
    assertThat(detail.get("bindings").get("risks").toString()).contains(w.risk().toString());
    assertThat(detail.get("freshness")).isNotEmpty();
    assertThat(detail.get("freshness").toString()).contains("\"predicate\":\"enabled\"");

    // The finding names the event that triggered it, and the event's facts are among its inputs.
    assertThat(detail.get("triggeringEvent").get("eventId").asString())
        .isEqualTo(termination.toString());
    assertThat(detail.get("triggeringEvent").get("canonicalType").asString())
        .isEqualTo("person.employment.terminated");
    List<UUID> eventFacts = integration.status(w.admin(), termination).factIds();
    assertThat(v.get("supportingFactIds").toString()).contains(eventFacts.get(0).toString());

    // Linkage is reported as linkage, with the path and the reasoning visible.
    assertThat(detail.get("paths").toString())
        .contains("holds", "grants_access_to", "protects", "mitigates", "implements", "satisfies");
    assertThat(detail.get("linkageNote").asString())
        .contains("do not show that one caused another");
    assertThat(detail.get("reasoning")).isNotEmpty();
    assertThat(detail.get("unknowns")).isEmpty();

    // Every supporting fact is a real fact with provenance; the finding's conclusion is DERIVED and
    // depends on them.
    UUID conclusion = UUID.fromString(v.get("conclusionFactId").asString());
    var conclusionDetail = queries.factDetail(w.admin(), conclusion);
    assertThat(conclusionDetail.fact().basis()).isEqualTo(Basis.DERIVED);
    assertThat(conclusionDetail.dependsOn()).isNotEmpty();
    assertThat(conclusionDetail.dependsOn().stream().map(UUID::toString).toList())
        .containsAll(
            java.util.stream.StreamSupport.stream(v.get("supportingFactIds").spliterator(), false)
                .map(JsonNode::asString)
                .toList());

    // The stored evaluation can be read back with its explicit times and trace.
    Response eval =
        new TestApi(port)
            .get(
                w.adminToken(),
                "/api/v1/intelligence/evaluations/" + v.get("evaluationId").asString());
    assertThat(eval.status()).isEqualTo(200);
    JsonNode e = JSON.readTree(eval.body());
    assertThat(e.get("mode").asString()).isEqualTo("LIVE");
    assertThat(e.get("resultHash").asString()).hasSize(64);
    assertThat(e.get("validAt").asString()).isEqualTo(e.get("knownAt").asString());
    assertThat(e.get("trace")).isNotEmpty();

    // Nothing was changed in the identity provider's account: the observed state is still
    // "enabled".
    assertThat(entry(current(w.admin(), w.account()), "enabled").effective().valueJson())
        .contains("true");
  }

  @Test
  void duplicateEventsAndRepeatedTerminationsNeverCreateASecondFinding() {
    World w = seed();
    Response first = terminate(w, "hr-term", END);
    assertThat(first.status()).isEqualTo(202);
    drain();
    assertThat(terminate(w, "hr-term", END).status()).as("exact redelivery").isEqualTo(200);
    drain();
    // A different event reporting the same termination again.
    assertThat(terminate(w, "hr-term-again", END).status()).isEqualTo(202);
    drain();

    JsonNode list = findings(w);
    assertThat(list).as("one finding for one condition").hasSize(1);
    JsonNode f = finding(w, list.get(0).get("findingId").asString());
    // Re-observing the termination supersedes the earlier fact, so the finding's evidence is
    // refreshed
    // once (a second version with the same assessment); it is still the same finding.
    assertThat(f.get("versions")).hasSizeLessThanOrEqualTo(2);
    f.get("versions")
        .forEach(v -> assertThat(v.get("assessment").asString()).isEqualTo("OPEN_ASSESSED"));
    assertThat(f.get("triggers"))
        .as("the repeated event is linked to the same finding")
        .hasSizeGreaterThanOrEqualTo(2);
  }

  @Test
  void aStaleObservationAddsAFreshnessStatementAndANewVersion() {
    World w = seed();
    terminate(w, "hr-term", END);
    drain();
    JsonNode before = finding(w, findings(w).get(0).get("findingId").asString());
    assertThat(before.get("versions").get(0).get("detail").get("freshness").toString())
        .contains("\"stale\":false");

    clock.advance(Duration.ofDays(3));
    // The same termination is reported again by the source, three days later; the account was last
    // observed long ago.
    assertThat(
            send(
                    w.hris(),
                    envelope(
                        w.hris(),
                        "person.employment.terminated",
                        "hr-term-later",
                        END,
                        of("personRef", "E100", "effectiveAt", END.toString())))
                .status())
        .isEqualTo(202);
    drain();
    JsonNode after = finding(w, findings(w).get(0).get("findingId").asString());
    assertThat(after.get("versions")).hasSize(2);
    JsonNode latest = after.get("versions").get(1);
    assertThat(latest.get("assessment").asString()).isEqualTo("OPEN_ASSESSED");
    assertThat(latest.get("detail").get("freshness").toString()).contains("\"stale\":true");
    assertThat(latest.get("detail").get("freshness").toString())
        .contains("older than the rule's freshness policy");
    assertThat(latest.get("confidenceScore").asDouble())
        .isLessThan(before.get("versions").get(0).get("confidenceScore").asDouble());
  }

  @Test
  void
      whenTheAccountIsDisabledTheFindingRecordsThatTheConditionIsNoLongerObservedAndNeverCallsItResolved() {
    World w = seed();
    terminate(w, "hr-term", END);
    drain();
    String id = findings(w).get(0).get("findingId").asString();

    assertThat(
            send(
                    w.idp(),
                    envelope(
                        w.idp(),
                        "identity.account.state_changed",
                        "idp-disable",
                        END.plusSeconds(3600),
                        of(
                            "accountRef",
                            "acct-100",
                            "enabled",
                            false,
                            "effectiveAt",
                            END.plusSeconds(3600).toString())))
                .status())
        .isEqualTo(202);
    drain();

    JsonNode f = finding(w, id);
    JsonNode last = f.get("versions").get(f.get("versions").size() - 1);
    assertThat(last.get("assessment").asString()).isEqualTo("CONDITION_NOT_CURRENTLY_OBSERVED");
    String all = f.toString().toLowerCase();
    assertThat(all)
        .doesNotContain("resolved")
        .doesNotContain("verified")
        .doesNotContain("remediated");
    // History is preserved: the open version is still there.
    assertThat(f.get("versions").get(0).get("assessment").asString()).isEqualTo("OPEN_ASSESSED");

    // The staleness machinery of memory flagged the original conclusion when its input was
    // superseded.
    assertThat(
            superuser()
                .sql("select count(*) from memory.conclusion_stale_flag where tenant_id = :t")
                .param("t", w.tenant().id())
                .query(Long.class)
                .single())
        .isGreaterThan(0L);

    // If the condition recurs it is a NEW finding linked to its predecessor, not a reopened one.
    send(
        w.idp(),
        envelope(
            w.idp(),
            "identity.account.state_changed",
            "idp-enable",
            END.plusSeconds(7200),
            of(
                "accountRef",
                "acct-100",
                "enabled",
                true,
                "effectiveAt",
                END.plusSeconds(7200).toString())));
    drain();
    JsonNode list = findings(w);
    assertThat(list).hasSize(2);
    JsonNode newer = list.get(0);
    assertThat(newer.get("episode").asInt()).isEqualTo(2);
    assertThat(newer.get("predecessorId").asString()).isEqualTo(id);
    assertThat(newer.get("assessment").asString()).isEqualTo("OPEN_ASSESSED");
  }

  @Test
  void aTerminationWithNoGovernanceLinksStillProducesAFindingThatSaysWhatItDoesNotKnow() {
    TenantFixture t = newTenant();
    CommandContext admin = admin(t);
    rules.installBuiltIns(admin);
    Src hris = registerSource(t, "hris", "HRIS");
    Src idp = registerSource(t, "idp", "IDP");
    send(
        hris,
        envelope(
            hris,
            "person.employment.started",
            "s",
            START,
            of("personRef", "E200", "effectiveAt", START.toString())));
    send(
        idp,
        envelope(
            idp,
            "identity.account.created",
            "a",
            START,
            of(
                "accountRef",
                "acct-200",
                "accountIdentifier",
                "x",
                "effectiveAt",
                START.toString(),
                "enabled",
                true,
                "employeeId",
                "E200")));
    send(
        hris,
        envelope(
            hris,
            "person.employment.terminated",
            "t",
            END,
            of("personRef", "E200", "effectiveAt", END.toString())));
    drain();
    String token = t.tokenFor(t.adminSubject());
    JsonNode list =
        JSON.readTree(
            new TestApi(port)
                .get(token, "/api/v1/intelligence/findings?ruleKey=R-ACCESS-001")
                .body());
    assertThat(list).hasSize(1);
    JsonNode f =
        JSON.readTree(
            new TestApi(port)
                .get(
                    token,
                    "/api/v1/intelligence/findings/" + list.get(0).get("findingId").asString())
                .body());
    JsonNode detail = f.get("versions").get(0).get("detail");
    assertThat(detail.get("unknowns").toString()).contains("NO_ASSET_LINKED", "No asset reachable");
    assertThat(f.get("versions").get(0).get("confidenceClass").asString()).isIn("MEDIUM", "LOW");
  }

  @Test
  void aTerminationOfSomeoneWithoutAccountsOrAnActivePersonCreatesNothing() {
    TenantFixture t = newTenant();
    CommandContext admin = admin(t);
    rules.installBuiltIns(admin);
    Src hris = registerSource(t, "hris", "HRIS");
    send(
        hris,
        envelope(
            hris,
            "person.employment.terminated",
            "t",
            END,
            of("personRef", "E300", "effectiveAt", END.toString())));
    drain();
    JsonNode list =
        JSON.readTree(
            new TestApi(port)
                .get(t.tokenFor(t.adminSubject()), "/api/v1/intelligence/findings")
                .body());
    assertThat(list).isEmpty();
    assertThat(Map.of("note", "no account, no finding").size()).isEqualTo(1);
  }
}
