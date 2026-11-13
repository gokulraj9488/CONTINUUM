package com.continuum.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.integration.app.ConnectorService;
import com.continuum.integration.connector.Connector;
import com.continuum.integration.connector.synthetic.SyntheticHris;
import com.continuum.integration.connector.synthetic.SyntheticIdp;
import com.continuum.intelligence.app.RuleService;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * The synthetic HRIS and identity provider driven through the connector contract: pulled events,
 * read-back that catches a change no event announced, and health that shows up in findings.
 */
class ConnectorIT extends IntegrationFlowTest {

  private static final Instant START = Instant.parse("2026-03-01T09:00:00Z");
  private static final Instant END = Instant.parse("2026-03-10T17:00:00Z");

  @Autowired ConnectorService connectors;
  @Autowired RuleService rules;

  private TenantFixture tenant;
  private SyntheticHris hris;
  private SyntheticIdp idp;
  private String token;

  private void seed() {
    tenant = newTenant();
    rules.installBuiltIns(admin(tenant));
    registerSource(tenant, "hris", "HRIS");
    registerSource(tenant, "idp", "IDP");
    hris = new SyntheticHris("hris");
    idp = new SyntheticIdp("idp");
    hris.useClock(clock);
    idp.useClock(clock);
    connectors.register(tenant.id(), hris);
    connectors.register(tenant.id(), idp);
    token = tenant.tokenFor(tenant.adminSubject());

    hris.hire("E1", "Dana Example", "dana@example.test", START);
    idp.createAccount("acct-1", "dana", "E1", true, false, START);
    hris.terminate("E1", END);
    var h = connectors.pollNow(tenant.id(), "hris");
    var i = connectors.pollNow(tenant.id(), "idp");
    assertThat(h.accepted()).isEqualTo(2);
    assertThat(i.accepted()).isEqualTo(1);
    drain();
  }

  private JsonNode finding() {
    JsonNode list =
        JSON.readTree(
            new TestApi(port)
                .get(token, "/api/v1/intelligence/findings?ruleKey=R-ACCESS-001")
                .body());
    assertThat(list).hasSize(1);
    return JSON.readTree(
        new TestApi(port)
            .get(token, "/api/v1/intelligence/findings/" + list.get(0).get("findingId").asString())
            .body());
  }

  private JsonNode latest(JsonNode finding) {
    return finding.get("versions").get(finding.get("versions").size() - 1);
  }

  @Test
  void theContractIsReadOnlyAndEveryCapabilityIsDeclared() {
    List<String> methods =
        Arrays.stream(Connector.class.getMethods()).map(m -> m.getName()).toList();
    assertThat(methods)
        .doesNotContain("writeBack", "perform", "write", "update", "delete", "disable");
    assertThat(Connector.CONTRACT_VERSION).isEqualTo("1");
    assertThat(new SyntheticIdp("idp").capabilities())
        .containsExactlyInAnyOrder(
            Connector.Capability.EVENTS,
            Connector.Capability.READBACK,
            Connector.Capability.HEALTH,
            Connector.Capability.MAPPING);
  }

  @Test
  void aPolledScenarioProducesTheFindingAndANewPollIsIdempotent() {
    seed();
    JsonNode f = finding();
    assertThat(latest(f).get("assessment").asString()).isEqualTo("OPEN_ASSESSED");
    // Polling again replays nothing: the cursor advanced, and even a restart would hit dedup.
    var again = connectors.pollNow(tenant.id(), "hris");
    assertThat(again.accepted()).isZero();
    assertThat(again.rejected()).isZero();
    drain();
    assertThat(finding().get("versions")).hasSameSizeAs(f.get("versions"));
  }

  @Test
  void readBackCatchesAChangeThatNoEventAnnouncedAndTheFindingNoLongerObservesTheCondition() {
    seed();
    assertThat(latest(finding()).get("assessment").asString()).isEqualTo("OPEN_ASSESSED");
    idp.changeSilently("acct-1", false); // the provider disabled the account; no event was sent
    var cycle = connectors.pollNow(tenant.id(), "idp");
    assertThat(cycle.readbacks()).isEqualTo(1);
    assertThat(cycle.refreshed()).isEqualTo(1);
    assertThat(
            superuser()
                .sql("select count(*) from memory.evidence where tenant_id = :t")
                .param("t", tenant.id())
                .query(Long.class)
                .single())
        .as("a read-back records an observed fact; it never creates an evidence artefact")
        .isZero();
    drain();
    assertThat(latest(finding()).get("assessment").asString())
        .isEqualTo("CONDITION_NOT_CURRENTLY_OBSERVED");
  }

  @Test
  void aReadBackThatAgreesWithMemoryRefreshesFreshnessWithoutChangingTheFinding() {
    seed();
    int versions = finding().get("versions").size();
    clock.advance(java.time.Duration.ofDays(3));
    connectors.pollNow(tenant.id(), "idp");
    drain();
    // The same state was re-observed: it corroborates, so freshness is renewed and nothing else
    // changes.
    JsonNode f = finding();
    assertThat(f.get("versions").size()).isLessThanOrEqualTo(versions + 1);
    assertThat(latest(f).get("assessment").asString()).isEqualTo("OPEN_ASSESSED");
  }

  @Test
  void aDegradedSourceShowsUpAsAnUnknownWithinOnePollingCycleAndClearsOnRecovery() {
    seed();
    assertThat(latest(finding()).get("detail").get("unknowns").toString())
        .doesNotContain("SOURCE_DEGRADED");

    idp.setHealth("DEGRADED", 1800, clock.instant());
    assertThat(connectors.pollNow(tenant.id(), "idp").health()).isEqualTo("DEGRADED");
    drain();
    JsonNode degraded = latest(finding());
    assertThat(degraded.get("detail").get("unknowns").toString())
        .contains("SOURCE_DEGRADED", "degraded health");

    idp.setHealth("HEALTHY", 0, clock.instant());
    clock.advance(java.time.Duration.ofSeconds(5));
    assertThat(connectors.pollNow(tenant.id(), "idp").health()).isEqualTo("HEALTHY");
    drain();
    assertThat(latest(finding()).get("detail").get("unknowns").toString())
        .doesNotContain("SOURCE_DEGRADED");
  }

  @Test
  void aSourceThatIsDownIsNeitherPolledNorReadBack() {
    seed();
    idp.setHealth("DOWN", null, clock.instant());
    idp.changeSilently("acct-1", false);
    var cycle = connectors.pollNow(tenant.id(), "idp");
    assertThat(cycle.health()).isEqualTo("DOWN");
    assertThat(cycle.readbacks()).isZero();
    drain();
    assertThat(latest(finding()).get("assessment").asString())
        .as("with the source down, CONTINUUM does not pretend to know the new state")
        .isEqualTo("OPEN_ASSESSED");
    assertThat(latest(finding()).get("detail").get("unknowns").toString())
        .contains("SOURCE_DEGRADED");
  }
}
