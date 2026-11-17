package com.continuum.platform.outbox.internal;

import com.continuum.platform.outbox.OutboxEvent;
import com.continuum.platform.time.TimeSupport;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Outbox delivery state, accessed ONLY through the worker database role. That role can see every
 * tenant's outbox rows and can update delivery-state columns of that one table, and nothing else.
 */
@Repository
public class OutboxWorkerRepository {

  private final JdbcClient jdbc;

  public OutboxWorkerRepository(@Qualifier("workerJdbcClient") JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Claims up to {@code batch} events of one lane: PENDING and due, or PROCESSING with an expired
   * lease (a crashed worker). The lane is the set {@code laneTypes} of event types when {@code
   * inLane} is true, and every other event type when it is false. An event is not claimable while
   * an earlier event of the same lane with the same partition key is still pending or processing,
   * which preserves per-partition order within a lane for a single worker instance. At most {@code
   * perTenant} events of one tenant are claimed (a fair share for the external lane; the core lane
   * passes {@code batch}).
   */
  public List<OutboxEvent> claim(
      int batch,
      Instant now,
      Instant lockedUntil,
      Collection<String> laneTypes,
      boolean inLane,
      int perTenant) {
    String typeFilter = inLane ? "IN (:types)" : "NOT IN (:types)";
    return jdbc
        .sql(
            """
            UPDATE platform.outbox o
               SET status = 'PROCESSING', attempts = o.attempts + 1, locked_until = :lockedUntil
             WHERE (o.tenant_id, o.id) IN (
               SELECT r.tenant_id, r.id FROM (
                 SELECT l.tenant_id, l.id, l.seq,
                        row_number() OVER (PARTITION BY l.tenant_id ORDER BY l.seq) AS rn
                   FROM (
                     SELECT c.tenant_id, c.id, c.seq
                       FROM platform.outbox c
                      WHERE ((c.status = 'PENDING' AND c.available_at <= :now)
                             OR (c.status = 'PROCESSING' AND c.locked_until < :now))
                        AND c.event_type __LANE_FILTER__
                        AND NOT EXISTS (
                              SELECT 1 FROM platform.outbox p
                               WHERE p.tenant_id = c.tenant_id
                                 AND p.partition_key = c.partition_key
                                 AND p.event_type __LANE_FILTER__
                                 AND p.seq < c.seq
                                 AND p.status IN ('PENDING', 'PROCESSING'))
                      ORDER BY c.seq
                      LIMIT :scan
                      FOR UPDATE SKIP LOCKED) l) r
              WHERE r.rn <= :perTenant
              ORDER BY r.seq
              LIMIT :batch)
            RETURNING o.tenant_id, o.id, o.seq, o.aggregate_type, o.aggregate_id, o.event_type,
                      o.partition_key, o.payload::text AS payload, o.correlation_id, o.attempts
            """
                .replace("__LANE_FILTER__", typeFilter))
        .param("now", TimeSupport.toDb(now))
        .param("lockedUntil", TimeSupport.toDb(lockedUntil))
        .param("types", laneTypes.isEmpty() ? List.of("") : List.copyOf(laneTypes))
        .param("batch", batch)
        .param("perTenant", perTenant)
        .param("scan", perTenant >= batch ? batch : batch * 8)
        .query(
            (rs, i) ->
                new OutboxEvent(
                    rs.getObject("tenant_id", UUID.class),
                    rs.getObject("id", UUID.class),
                    rs.getLong("seq"),
                    rs.getString("aggregate_type"),
                    rs.getString("aggregate_id"),
                    rs.getString("event_type"),
                    rs.getString("partition_key"),
                    rs.getString("payload"),
                    rs.getString("correlation_id"),
                    rs.getInt("attempts")))
        .list()
        .stream()
        .sorted(Comparator.comparingLong(OutboxEvent::seq))
        .toList();
  }

  /** Events of the given types waiting to be delivered (the external lane's backlog). */
  public long pendingOf(Collection<String> types) {
    if (types.isEmpty()) {
      return 0;
    }
    return jdbc.sql(
            "SELECT count(*) FROM platform.outbox WHERE status = 'PENDING' AND event_type IN (:types)")
        .param("types", List.copyOf(types))
        .query(Long.class)
        .single();
  }

  /**
   * Acknowledges the claim. The attempt number of the claim is a fencing token: a worker whose
   * lease expired and whose event was claimed again (a higher attempt) cannot acknowledge or fail
   * the newer claim.
   */
  public void markDone(OutboxEvent event, Instant now) {
    jdbc.sql(
            """
            UPDATE platform.outbox
               SET status = 'DONE', processed_at = :now, locked_until = NULL, last_error = NULL
             WHERE tenant_id = :tenant AND id = :id AND status = 'PROCESSING' AND attempts = :attempt
            """)
        .param("now", TimeSupport.toDb(now))
        .param("tenant", event.tenantId())
        .param("id", event.id())
        .param("attempt", event.attempts())
        .update();
  }

  /**
   * Releases an event for retry at {@code retryAt}, or parks it as DEAD when attempts are
   * exhausted. Fenced by the claim's attempt number like {@link #markDone}.
   */
  public void markFailed(OutboxEvent event, boolean dead, Instant retryAt, String safeError) {
    jdbc.sql(
            """
            UPDATE platform.outbox
               SET status = CASE WHEN :dead THEN 'DEAD' ELSE 'PENDING' END,
                   available_at = :retryAt, locked_until = NULL, last_error = :error
             WHERE tenant_id = :tenant AND id = :id AND status = 'PROCESSING' AND attempts = :attempt
            """)
        .param("dead", dead)
        .param("retryAt", TimeSupport.toDb(retryAt))
        .param("error", safeError)
        .param("tenant", event.tenantId())
        .param("id", event.id())
        .param("attempt", event.attempts())
        .update();
  }

  /** Cross-tenant counts by status, for operational metrics only. */
  public Map<String, Long> countsByStatus() {
    return jdbc
        .sql("SELECT status, count(*) AS n FROM platform.outbox GROUP BY status")
        .query((rs, i) -> Map.entry(rs.getString("status"), rs.getLong("n")))
        .list()
        .stream()
        .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
  }
}
