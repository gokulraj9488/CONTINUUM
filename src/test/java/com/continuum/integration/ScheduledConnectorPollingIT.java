package com.continuum.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.integration.app.ConnectorPollScheduler;
import com.continuum.integration.app.ConnectorService;
import com.continuum.integration.connector.synthetic.SyntheticHris;
import com.continuum.integration.connector.synthetic.SyntheticIdp;
import com.continuum.intelligence.app.RuleService;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * FR-C-08 with a schedule running: nothing in this test calls {@code pollNow}. Events are pulled
 * and a change that no event announced is read back by the scheduler alone.
 */
class ScheduledConnectorPollingIT extends IntegrationFlowTest {

  private static final Instant START = Instant.parse("2026-03-01T09:00:00Z");
  private static final Instant END = Instant.parse("2026-03-10T17:00:00Z");

  @Autowired ConnectorService connectors;
  @Autowired RuleService rules;
  @Autowired MeterRegistry meters;

  @Test
  void theScheduleAloneIngestsEventsAndReadsBackASilentChange() throws Exception {
    TenantFixture tenant = newTenant();
    // The application's own scheduler is off in tests (they drive cycles by hand); this one is the
    // same class on its own thread with a short interval. The connector registry is shared by every
    // test in this JVM, so the scheduler is shown only this test's tenant, as if it were the only
    // tenant of the deployment (otherwise it would poll the connectors earlier tests left behind,
    // every 300 ms, and the test would measure their load instead of this scenario).
    ConnectorService scoped = Mockito.spy(connectors);
    Mockito.doReturn(List.of(tenant.id())).when(scoped).registeredTenants();
    ConnectorPollScheduler scheduler =
        new ConnectorPollScheduler(scoped, meters, true, Duration.ofMillis(300));
    assertThat(scheduler.isAutoStartup()).isTrue();
    scheduler.start();
    try {
      runScenario(scheduler, tenant);
    } finally {
      scheduler.stop();
    }
    assertThat(scheduler.isRunning()).isFalse();
  }

  private void runScenario(ConnectorPollScheduler scheduler, TenantFixture tenant)
      throws Exception {
    rules.installBuiltIns(admin(tenant));
    registerSource(tenant, "hris", "HRIS");
    registerSource(tenant, "idp", "IDP");
    SyntheticHris hris = new SyntheticHris("hris");
    SyntheticIdp idp = new SyntheticIdp("idp");
    hris.useClock(clock);
    idp.useClock(clock);
    hris.hire("E1", "Dana Example", "dana@example.test", START);
    idp.createAccount("acct-1", "dana", "E1", true, false, START);
    hris.terminate("E1", END);
    String token = tenant.tokenFor(tenant.adminSubject());

    // The events arrive through scheduled polling, not through a call in this test. The HR source
    // is registered first so the person exists before the account that refers to them.
    connectors.register(tenant.id(), hris);
    awaitTrue(() -> rawEvents(tenant) >= 2, "scheduled polling ingests the HR events");
    drain();
    connectors.register(tenant.id(), idp);
    awaitTrue(() -> rawEvents(tenant) >= 3, "scheduled polling ingests the identity event");
    awaitTrue(
        () -> {
          drain();
          return "OPEN_ASSESSED".equals(assessment(token));
        },
        "the finding is produced from scheduled polling alone");

    // The provider disables the account and sends no event. Only a read-back can see this.
    long before = scheduler.completedCycles();
    idp.changeSilently("acct-1", false);
    awaitTrue(
        () -> scheduler.completedCycles() >= before + 2,
        "the schedule keeps cycling without being asked");
    awaitTrue(
        () -> {
          drain();
          return "CONDITION_NOT_CURRENTLY_OBSERVED".equals(assessment(token));
        },
        "scheduled read-back records the silent change and the finding follows it");

    assertThat(
            meters
                .get("continuum.connector.cycles")
                .tag("source", "idp")
                .tag("health", "HEALTHY")
                .counter()
                .count())
        .isPositive();
    assertThat(
            meters
                .get("continuum.connector.healthy")
                .tag("source", "idp")
                .tag("tenant", tenant.id().toString())
                .gauge()
                .value())
        .isEqualTo(1.0);
  }

  private long rawEvents(TenantFixture tenant) {
    return superuser()
        .sql("select count(*) from integration.raw_event where tenant_id = :t")
        .param("t", tenant.id())
        .query(Long.class)
        .single();
  }

  private String assessment(String token) {
    JsonNode list =
        JSON.readTree(
            new TestApi(port)
                .get(token, "/api/v1/intelligence/findings?ruleKey=R-ACCESS-001")
                .body());
    if (list.size() != 1) {
      return "NONE";
    }
    JsonNode f =
        JSON.readTree(
            new TestApi(port)
                .get(
                    token,
                    "/api/v1/intelligence/findings/" + list.get(0).get("findingId").asString())
                .body());
    JsonNode versions = f.get("versions");
    return versions.get(versions.size() - 1).get("assessment").asString();
  }

  private static void awaitTrue(BooleanSupplier condition, String what) throws Exception {
    Instant deadline = Instant.now().plus(Duration.ofSeconds(60));
    while (Instant.now().isBefore(deadline)) {
      if (condition.getAsBoolean()) {
        return;
      }
      Thread.sleep(200);
    }
    assertThat(condition.getAsBoolean()).as(what).isTrue();
  }
}
