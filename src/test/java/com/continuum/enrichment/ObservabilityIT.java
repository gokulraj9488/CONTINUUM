package com.continuum.enrichment;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.tenancy.TenantTransactions;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * NFR-10 on the running application: rule evaluation and AI invocation metrics per tenant, outbox
 * metrics, and every tenant transaction as an observation (a span once tracing is on) carrying its
 * tenant, with the tenant in the logging context. Connector health meters are asserted in {@code
 * ScheduledConnectorPollingIT}.
 */
class ObservabilityIT extends EnrichmentScenario {

  @Autowired MeterRegistry meters;
  @Autowired ObservationRegistry observations;

  @Test
  void rulesAiAndOutboxAreMeasuredPerTenantAndEveryTenantTransactionIsAnObservation() {
    List<String> tenantsSeen = new CopyOnWriteArrayList<>();
    observations
        .observationConfig()
        .observationHandler(
            new ObservationHandler<Observation.Context>() {
              @Override
              public boolean supportsContext(Observation.Context context) {
                return "continuum.tenant.transaction".equals(context.getName());
              }

              @Override
              public void onStart(Observation.Context context) {
                var kv = context.getHighCardinalityKeyValue("continuum.tenant");
                if (kv != null) {
                  tenantsSeen.add(kv.getValue());
                }
              }
            });

    double processedBefore = count("continuum.outbox.processed");
    World w = seed(true);
    String tenant = w.tenant().id().toString();

    // Rule evaluation metrics: latency and outcome, per rule and per tenant.
    List<Timer> evaluations =
        List.copyOf(meters.find("continuum.rule.evaluation").tag("tenant", tenant).timers());
    assertThat(evaluations).isNotEmpty();
    assertThat(evaluations.stream().mapToLong(Timer::count).sum()).isPositive();
    assertThat(evaluations)
        .allSatisfy(
            t -> {
              assertThat(t.getId().getTag("rule")).isNotBlank();
              assertThat(t.getId().getTag("outcome")).isNotBlank();
            });
    assertThat(evaluations.stream().map(t -> t.getId().getTag("outcome"))).contains("MATCH");

    // AI invocation metrics: outcome and cost per tenant, latency, citation results.
    assertThat(
            meters
                .find("continuum.ai.invocations")
                .tag("tenant", tenant)
                .tag("outcome", "SUCCEEDED")
                .counters())
        .isNotEmpty()
        .allSatisfy(c -> assertThat(c.count()).isPositive());
    assertThat(meters.find("continuum.ai.cost.micro.usd").tag("tenant", tenant).counters())
        .isNotEmpty();
    assertThat(meters.find("continuum.ai.latency").timers())
        .anySatisfy(t -> assertThat(t.count()).isPositive());
    assertThat(meters.find("continuum.ai.statements").tag("result", "VALID").counters())
        .anySatisfy(c -> assertThat(c.count()).isPositive());

    // Outbox metrics.
    assertThat(count("continuum.outbox.processed")).isGreaterThan(processedBefore);
    assertThat(meters.find("continuum.outbox.pending").gauge()).isNotNull();

    // Every tenant transaction is observed with its tenant; inside it the tenant is in the logs.
    assertThat(tenantsSeen).contains(tenant);
    assertThat(transactions.executeReadOnly(w.tenant().id(), () -> MDC.get("tenantId")))
        .isEqualTo(tenant);
    assertThat(MDC.get(TenantTransactions.MDC_TENANT)).isNull();
  }

  private double count(String name) {
    return meters.find(name).counters().stream().mapToDouble(Counter::count).sum();
  }
}
