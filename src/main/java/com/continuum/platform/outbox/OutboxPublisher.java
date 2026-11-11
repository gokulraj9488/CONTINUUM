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
 * Writes an outbox row in the CALLER's transaction, so the event exists if and only if the business write
 * committed. Must be called inside a tenant transaction.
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
               :correlationId, :now, :now)
            """)
        .param("tenant", tenant)
        .param("id", id)
        .param("aggregateType", aggregateType)
        .param("aggregateId", aggregateId)
        .param("eventType", eventType)
        .param("partitionKey", partitionKey)
        .param("payload", json.writeValueAsString(payload))
        .param("correlationId", ctx.correlationId())
        .param("now", TimeSupport.toDb(now))
        .update();
    return id;
  }
}
