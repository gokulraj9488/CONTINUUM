package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.outbox.OutboxEvent;
import com.continuum.platform.outbox.OutboxPublisher;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestOutboxHandlers;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Tenant-affine parallel processing: with several worker threads, every event is still handled
 * exactly once, under its own tenant's context, and each tenant's events are handled in the order
 * they were published.
 */
class OutboxParallelIT extends MemoryIntegrationTest {

  @DynamicPropertySource
  static void parallel(DynamicPropertyRegistry r) {
    r.add("continuum.outbox.parallelism", () -> "4");
    r.add("continuum.outbox.batch-size", () -> "50");
  }

  @Autowired OutboxPublisher publisher;
  @Autowired CommandRunner runner;
  @Autowired TestOutboxHandlers.Recording recording;

  @Test
  void tenantsRunInParallelButEachTenantKeepsItsOrderAndItsOwnContext() throws Exception {
    List<TenantFixture> tenants = new ArrayList<>();
    for (int i = 0; i < 4; i++) {
      tenants.add(newTenant());
    }
    recording.reset();
    superuser()
        .sql("update platform.outbox set status = 'DONE' where status in ('PENDING', 'PROCESSING')")
        .update();
    int perTenant = 20;
    // interleave tenants so the claimed batch mixes them
    for (int n = 0; n < perTenant; n++) {
      for (TenantFixture t : tenants) {
        CommandContext admin = admin(t);
        String key = "par-" + String.format("%03d", n);
        runner.execute(
            admin,
            "test.publish",
            scope ->
                publisher.publish(
                    admin, "test", key, TestOutboxHandlers.Recording.TYPE, key, Map.of()));
      }
    }
    worker.start();
    try {
      int total = perTenant * tenants.size();
      long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
      while (recording.handled.size() < total && System.nanoTime() < deadline) {
        Thread.sleep(100);
      }
      assertThat(recording.handled).as("every event handled once").hasSize(total);
    } finally {
      worker.stop();
    }
    for (TenantFixture t : tenants) {
      List<String> order =
          recording.handled.stream()
              .filter(e -> e.tenantId().equals(t.id()))
              .map(OutboxEvent::aggregateId)
              .toList();
      List<String> expected = new ArrayList<>();
      for (int n = 0; n < perTenant; n++) {
        expected.add("par-" + String.format("%03d", n));
      }
      assertThat(order).as("per-tenant order for " + t.id()).isEqualTo(expected);
    }
    List<UUID> handledTenants = recording.handled.stream().map(OutboxEvent::tenantId).toList();
    assertThat(recording.tenantSeenDuringHandling)
        .as("each event ran under the tenant that owns it")
        .containsExactlyInAnyOrderElementsOf(handledTenants);
  }
}
