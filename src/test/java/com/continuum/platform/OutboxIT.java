package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.audit.AuditRecordView;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.outbox.OutboxPublisher;
import com.continuum.platform.outbox.OutboxQueryService;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestDatabase;
import com.continuum.testsupport.TestOutboxHandlers;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * WP11: transactional outbox. Atomic with the business write, durable, reliably processed, retried
 * with backoff, idempotent under redelivery, visible when it fails, and processed under the owning
 * tenant's context.
 */
class OutboxIT extends MemoryIntegrationTest {

  @Autowired CommandRunner runner;
  @Autowired OutboxPublisher publisher;
  @Autowired OutboxQueryService outboxQueries;
  @Autowired TestOutboxHandlers.Recording recording;
  @Autowired MeterRegistry meters;

  private TenantFixture tenant;
  private CommandContext admin;

  @BeforeEach
  void setUp() {
    // Other test classes leave unprocessed events in the shared database. Close them so that every
    // poll in this
    // class deals only with events created here.
    superuser()
        .sql("update platform.outbox set status = 'DONE' where status in ('PENDING', 'PROCESSING')")
        .update();
    recording.reset();
    tenant = newTenant();
    admin = admin(tenant);
  }

  private UUID publish(CommandContext ctx, String type, String aggregateId, String partition) {
    return runner.execute(
        ctx,
        "test.publish",
        scope -> publisher.publish(ctx, "test", aggregateId, type, partition, Map.of("k", "v")));
  }

  private String status(UUID id) {
    return superuser()
        .sql("select status from platform.outbox where id = :id")
        .param("id", id)
        .query(String.class)
        .single();
  }

  private int attempts(UUID id) {
    return superuser()
        .sql("select attempts from platform.outbox where id = :id")
        .param("id", id)
        .query(Integer.class)
        .single();
  }

  private void drain(int maxPolls) {
    for (int i = 0; i < maxPolls; i++) {
      if (worker.pollOnce() == 0) {
        return;
      }
    }
  }

  // ------------------------------------------------------------------ atomicity

  @Test
  void anEventIsNotCreatedWhenTheBusinessTransactionRollsBack() {
    assertThatThrownBy(
            () ->
                runner.execute(
                    admin,
                    "test.rollback",
                    scope -> {
                      publisher.publish(
                          admin, "test", "agg-1", TestOutboxHandlers.Recording.TYPE, "p", Map.of());
                      throw new IllegalStateException("business failure after publishing");
                    }))
        .isInstanceOf(IllegalStateException.class);
    assertThat(
            superuser()
                .sql("select count(*) from platform.outbox where tenant_id = :t")
                .param("t", tenant.id())
                .query(Long.class)
                .single())
        .isZero();
    assertThat(auditRecords(admin))
        .last()
        .extracting(AuditRecordView::outcome)
        .isEqualTo(AuditOutcome.FAILED);
  }

  @Test
  void anEventIsDurablyCreatedWhenTheBusinessTransactionCommits() {
    UUID id = publish(admin, TestOutboxHandlers.Recording.TYPE, "agg-1", "partition-1");
    var row =
        superuser()
            .sql(
                "select status, attempts, partition_key, tenant_id, payload::text from platform.outbox where id = :id")
            .param("id", id)
            .query(
                (rs, i) ->
                    List.of(
                        rs.getString(1),
                        rs.getString(2),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5)))
            .single();
    assertThat(row)
        .containsExactly("PENDING", "0", "partition-1", tenant.id().toString(), "{\"k\": \"v\"}");
  }

  // ------------------------------------------------------------------ processing

  @Test
  void theWorkerProcessesAnEventOnceUnderTheOwningTenantContextAndAuditsIt() {
    UUID id = publish(admin, TestOutboxHandlers.Recording.TYPE, "agg-1", "p");
    drain(5);
    assertThat(status(id)).isEqualTo("DONE");
    assertThat(recording.handled).hasSize(1);
    assertThat(recording.tenantSeenDuringHandling).containsExactly(tenant.id());
    AuditRecordView record =
        auditRecords(admin).stream()
            .filter(r -> r.commandType().equals("test.recording.handle"))
            .findFirst()
            .orElseThrow();
    assertThat(record.outcome()).isEqualTo(AuditOutcome.SUCCESS);
    assertThat(record.actorType().name()).isEqualTo("SYSTEM");
    assertThat(record.details()).contains(id.toString());
    assertThat(
            superuser()
                .sql("select count(*) from platform.processed_event where event_id = :id")
                .param("id", id)
                .query(Long.class)
                .single())
        .isEqualTo(1);
  }

  @Test
  void eventsOfDifferentTenantsAreEachHandledUnderTheirOwnContext() {
    TenantFixture other = newTenant();
    publish(admin, TestOutboxHandlers.Recording.TYPE, "a", "p");
    publish(admin(other), TestOutboxHandlers.Recording.TYPE, "b", "p");
    drain(5);
    assertThat(recording.handled).hasSize(2);
    for (int i = 0; i < 2; i++) {
      assertThat(recording.tenantSeenDuringHandling.get(i))
          .isEqualTo(recording.handled.get(i).tenantId());
    }
    assertThat(recording.tenantSeenDuringHandling)
        .containsExactlyInAnyOrder(tenant.id(), other.id());
  }

  @Test
  void redeliveryOfAnAlreadyProcessedEventHasNoSecondEffect() {
    UUID id = publish(admin, TestOutboxHandlers.Recording.TYPE, "agg-1", "p");
    drain(5);
    assertThat(recording.handled).hasSize(1);
    // Simulate a crash between "handler committed" and "marked done": the event is redelivered.
    superuser()
        .sql("update platform.outbox set status = 'PENDING', locked_until = null where id = :id")
        .param("id", id)
        .update();
    drain(5);
    assertThat(recording.handled).as("the handler is not run a second time").hasSize(1);
    assertThat(status(id)).isEqualTo("DONE");
    assertThat(
            auditRecords(admin).stream()
                .filter(r -> r.commandType().equals("test.recording.handle"))
                .map(AuditRecordView::outcome))
        .containsExactly(AuditOutcome.SUCCESS, AuditOutcome.DUPLICATE);
  }

  // ------------------------------------------------------------------ retry and failure visibility

  @Test
  void aFailedEventIsRetriedWithBackoffAndThenParkedAsDeadAndVisible() {
    UUID id = publish(admin, TestOutboxHandlers.Failing.TYPE, "agg-bad", "p");
    for (int attempt = 1; attempt <= 5; attempt++) {
      drain(1);
      assertThat(attempts(id)).isEqualTo(attempt);
      if (attempt < 5) {
        assertThat(status(id)).as("retry %d", attempt).isEqualTo("PENDING");
        assertThat(worker.pollOnce()).as("not due yet, so not reclaimed during backoff").isZero();
        clock.advance(Duration.ofHours(1));
      }
    }
    assertThat(status(id)).isEqualTo("DEAD");

    String lastError =
        superuser()
            .sql("select last_error from platform.outbox where id = :id")
            .param("id", id)
            .query(String.class)
            .single();
    assertThat(lastError).isEqualTo("IllegalStateException");
    assertThat(lastError)
        .as("exception messages can embed row values and are never stored")
        .doesNotContain("alice");

    List<OutboxQueryService.DeadEvent> dead = outboxQueries.listDead(admin, 50);
    assertThat(dead).extracting(OutboxQueryService.DeadEvent::id).contains(id);
    assertThat(dead.get(0).attempts()).isEqualTo(5);
    assertThat(meters.get("continuum.outbox.dead").counter().count()).isGreaterThanOrEqualTo(1);
    assertThat(meters.get("continuum.outbox.dead.current").gauge().value())
        .isGreaterThanOrEqualTo(1);
    assertThat(
            auditRecords(admin).stream()
                .filter(r -> r.commandType().equals("test.failing.handle"))
                .map(AuditRecordView::outcome))
        .containsOnly(AuditOutcome.FAILED);
  }

  @Test
  void deadEventsAreVisibleOnlyToTheOwningTenantsAdministrators() {
    UUID id = publish(admin, TestOutboxHandlers.Failing.TYPE, "agg-bad", "p");
    for (int i = 0; i < 5; i++) {
      drain(1);
      clock.advance(Duration.ofHours(1));
    }
    TenantFixture other = newTenant();
    assertThat(outboxQueries.listDead(admin(other), 50)).isEmpty();
    assertThat(outboxQueries.listDead(admin, 50))
        .extracting(OutboxQueryService.DeadEvent::id)
        .contains(id);
    assertThatThrownBy(() -> outboxQueries.listDead(analyst(tenant, "an"), 10))
        .isInstanceOf(com.continuum.platform.error.AuthorisationDeniedException.class);
  }

  @Test
  void anEventWithNoHandlerIsRetriedThenParkedNotLost() {
    UUID id = publish(admin, "test.unknown.type", "agg", "p");
    for (int i = 0; i < 5; i++) {
      drain(1);
      clock.advance(Duration.ofHours(1));
    }
    assertThat(status(id)).isEqualTo("DEAD");
  }

  // ------------------------------------------------------------------ crash recovery and ordering

  @Test
  void anEventLeftProcessingByACrashedWorkerIsReclaimedAfterItsLeaseExpires() {
    UUID id = publish(admin, TestOutboxHandlers.Recording.TYPE, "agg-1", "p");
    superuser()
        .sql(
            "update platform.outbox set status = 'PROCESSING', attempts = 1, locked_until = now() - interval '1 minute' where id = :id")
        .param("id", id)
        .update();
    drain(5);
    assertThat(recording.handled).hasSize(1);
    assertThat(status(id)).isEqualTo("DONE");
  }

  @Test
  void anEventWithALiveLeaseIsNotClaimedByAnotherPoll() {
    UUID id = publish(admin, TestOutboxHandlers.Recording.TYPE, "agg-1", "p");
    superuser()
        .sql(
            "update platform.outbox set status = 'PROCESSING', attempts = 1, locked_until = now() + interval '10 minutes' where id = :id")
        .param("id", id)
        .update();
    drain(5);
    assertThat(recording.handled).isEmpty();
    assertThat(status(id)).isEqualTo("PROCESSING");
  }

  @Test
  void eventsOfOnePartitionAreProcessedInOrderAndAFailedHeadBlocksItsPartitionOnly() {
    recording.failOnceFor.add("A1");
    UUID a1 = publish(admin, TestOutboxHandlers.Recording.TYPE, "A1", "partition-A");
    UUID a2 = publish(admin, TestOutboxHandlers.Recording.TYPE, "A2", "partition-A");
    UUID a3 = publish(admin, TestOutboxHandlers.Recording.TYPE, "A3", "partition-A");
    UUID b1 = publish(admin, TestOutboxHandlers.Recording.TYPE, "B1", "partition-B");

    drain(3); // A1 fails (head of A); B1 proceeds; A2 and A3 are held behind A1
    assertThat(recording.handled).extracting(e -> e.aggregateId()).containsExactly("B1");
    assertThat(status(a1)).isEqualTo("PENDING");
    assertThat(status(a2)).isEqualTo("PENDING");

    clock.advance(Duration.ofHours(1));
    drain(10);
    assertThat(recording.handled)
        .extracting(e -> e.aggregateId())
        .containsExactly("B1", "A1", "A2", "A3");
    assertThat(List.of(status(a1), status(a2), status(a3), status(b1))).containsOnly("DONE");
  }

  @Test
  void aDeadEventDoesNotBlockLaterEventsOfItsPartition() {
    UUID dead = publish(admin, TestOutboxHandlers.Failing.TYPE, "bad", "partition-X");
    UUID later = publish(admin, TestOutboxHandlers.Recording.TYPE, "ok", "partition-X");
    for (int i = 0; i < 5; i++) {
      drain(1);
      clock.advance(Duration.ofHours(1));
    }
    drain(5);
    assertThat(status(dead)).isEqualTo("DEAD");
    assertThat(status(later)).isEqualTo("DONE");
  }

  // ------------------------------------------------------------------ lifecycle and privileges

  @Test
  void theBackgroundWorkerProcessesEventsWithoutBeingPolledByHand() throws Exception {
    UUID id = publish(admin, TestOutboxHandlers.Recording.TYPE, "agg-bg", "p");
    worker.start();
    try {
      assertThat(worker.isRunning()).isTrue();
      long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
      while (!status(id).equals("DONE") && System.nanoTime() < deadline) {
        Thread.sleep(50);
      }
      assertThat(status(id)).isEqualTo("DONE");
    } finally {
      worker.stop();
    }
    assertThat(worker.isRunning()).isFalse();
  }

  @Test
  void theWorkerRoleCanSeeAndAdvanceOutboxRowsButNothingElse() throws Exception {
    publish(admin, TestOutboxHandlers.Recording.TYPE, "agg-1", "p");
    try (Connection c = TestDatabase.workerConnection();
        Statement s = c.createStatement()) {
      c.setAutoCommit(false);
      var rs = s.executeQuery("select count(distinct tenant_id) from platform.outbox");
      rs.next();
      assertThat(rs.getLong(1)).as("the worker role spans tenants for the outbox").isPositive();
      assertThat(s.executeUpdate("update platform.outbox set status = 'PENDING' where false"))
          .isZero();
      c.rollback();
    }
    for (String sql :
        List.of(
            "select * from memory.fact",
            "select * from platform.actor",
            "select * from platform.audit_record",
            "update platform.outbox set payload = '{}'::jsonb",
            "update platform.outbox set event_type = 'x'",
            "delete from platform.outbox",
            "insert into platform.outbox (tenant_id, aggregate_type, aggregate_id, event_type, partition_key, payload, created_at, available_at) values (gen_random_uuid(),'x','x','x','x','{}',now(),now())")) {
      try (Connection c = TestDatabase.workerConnection();
          Statement s = c.createStatement()) {
        assertThatThrownBy(() -> s.execute(sql))
            .as(sql)
            .isInstanceOf(SQLException.class)
            .hasMessageContaining("permission denied");
      }
    }
  }

  @Test
  void theMetricsExposeBacklogAndFailures() {
    assertThat(meters.get("continuum.outbox.processed").counter()).isNotNull();
    assertThat(meters.get("continuum.outbox.failed").counter()).isNotNull();
    assertThat(meters.get("continuum.outbox.pending").gauge().value()).isNotNaN();
  }

  @Test
  void aSecondPollDoesNotReprocessWhatTheFirstFinished() {
    publish(admin, TestOutboxHandlers.Recording.TYPE, "agg-1", "p");
    drain(5);
    int handledAfterFirst = recording.handled.size();
    assertThat(worker.pollOnce()).isZero();
    assertThat(recording.handled).hasSize(handledAfterFirst);
    assertThat(Instant.now()).isNotNull();
  }
}
