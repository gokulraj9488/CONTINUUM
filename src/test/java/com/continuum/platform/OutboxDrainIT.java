package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.outbox.OutboxPublisher;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestOutboxHandlers;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The worker keeps claiming batches while a full batch comes back. With a long poll interval and a
 * small batch, a backlog of 55 events must still be cleared in about a second, not in six poll
 * intervals. (Before this change the worker did one batch per interval, a throughput ceiling of
 * batch size divided by the interval.)
 */
class OutboxDrainIT extends MemoryIntegrationTest {

  @DynamicPropertySource
  static void slowPolling(DynamicPropertyRegistry r) {
    r.add("continuum.outbox.poll-interval", () -> "30s");
    r.add("continuum.outbox.batch-size", () -> "10");
  }

  @Autowired OutboxPublisher publisher;
  @Autowired CommandRunner runner;
  @Autowired TestOutboxHandlers.Recording recording;

  @Test
  void aBacklogIsDrainedWithoutWaitingOutAnIntervalPerBatch() throws Exception {
    TenantFixture t = newTenant();
    CommandContext admin = admin(t);
    recording.reset();
    superuser()
        .sql("update platform.outbox set status = 'DONE' where status in ('PENDING', 'PROCESSING')")
        .update();
    for (int i = 0; i < 55; i++) {
      String key = "drain-" + i;
      runner.execute(
          admin,
          "test.publish",
          scope ->
              publisher.publish(
                  admin, "test", key, TestOutboxHandlers.Recording.TYPE, "p-" + key, Map.of()));
    }
    worker.start();
    try {
      long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
      while (recording.handled.size() < 55 && System.nanoTime() < deadline) {
        Thread.sleep(100);
      }
      assertThat(recording.handled)
          .as("all events handled well inside one 30 s interval")
          .hasSize(55);
    } finally {
      worker.stop();
    }
  }
}
