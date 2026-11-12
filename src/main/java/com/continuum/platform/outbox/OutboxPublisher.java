package com.continuum.platform.outbox;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.time.TimeSupport;
import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes an outbox row in the CALLER's transaction, so the event exists if and only if the business
 * write committed. Must be called inside a tenant transaction.
 */
@Component
public class OutboxPublisher {

  private final JdbcClient jdbc;
  private final JsonMapper json;
  private final Clock clock;

  public OutboxPublisher(JdbcClient jdbc, JsonMapper json, Clock clock) {
    this.jdbc = jdbc;
    this.json = json;
    this.clock = clock;
  }

  public UUID publish(
      CommandContext ctx,
      String aggregateType,
      String aggregateId,
      String eventType,
      String partitionKey,
      Map<String, Object> payload) {
    return publish(
        ctx.correlationId(), aggregateType, aggregateId, eventType, partitionKey, payload, null);
  }

  /**
   * Publishes an event that becomes deliverable at {@code availableAt} (or at once when null). A
   * delayed event is how a time condition (a grace period, a contract end date) is evaluated later
   * without a separate scheduler.
   */
  public UUID publish(
      String correlationId,
      String aggregateType,
      String aggregateId,
      String eventType,
      String partitionKey,
      Map<String, Object> payload,
      Instant availableAt) {
    UUID tenant = TenantContext.require();
    UUID id = UUID.randomUUID();
    Instant now = TimeSupport.now(clock);
    jdbc.sql(
            """
            INSERT INTO platform.outbox
              (tenant_id, id, aggregate_type, aggregate_id, event_type, partition_key, payload,
               correlation_id, created_at, available_at)
            VALUES
              (:tenant, :id, :aggregateType, :aggregateId, :eventType, :partitionKey, CAST(:payload AS jsonb),
               :correlationId, :now, :available)
            """)
        .param("tenant", tenant)
        .param("id", id)
        .param("aggregateType", aggregateType)
        .param("aggregateId", aggregateId)
        .param("eventType", eventType)
        .param("partitionKey", partitionKey)
        .param("payload", json.writeValueAsString(payload))
        .param("correlationId", correlationId)
        .param("now", TimeSupport.toDb(now))
        .param("available", TimeSupport.toDb(availableAt != null ? availableAt : now))
        .update();
    return id;
  }
}
