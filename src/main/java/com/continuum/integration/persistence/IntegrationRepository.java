package com.continuum.integration.persistence;

import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.time.TimeSupport;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Explicit SQL for the integration schema. Every statement runs inside a tenant transaction. */
@Repository
public class IntegrationRepository {

  public record SourceRow(
      UUID sourceId,
      String sourceKey,
      String displayName,
      String kind,
      UUID actorId,
      String connectorVersion,
      String state,
      Instant createdAt) {
    public boolean active() {
      return "ACTIVE".equals(state);
    }
  }

  public record RawRow(
      UUID eventId,
      UUID sourceId,
      String sourceKey,
      String dedupKey,
      String canonicalType,
      String schemaVersion,
      Instant occurredAt,
      Instant receivedAt,
      byte[] envelopeHash,
      byte[] ciphertext,
      byte[] nonce,
      String keyRef,
      int keyVersion,
      String ingress) {}

  public record ProcessingRow(
      UUID eventId,
      String status,
      int attempt,
      String failureClass,
      String detail,
      String mappingVersion,
      Instant recordedAt) {}

  public record HealthRow(
      UUID sourceId, Instant probedAt, String status, Instant lastSuccess, Integer lagSeconds) {}

  private final JdbcClient jdbc;
  private final RawPayloadStore payloads;

  public IntegrationRepository(JdbcClient jdbc, RawPayloadStore payloads) {
    this.jdbc = jdbc;
    this.payloads = payloads;
  }

  private static UUID tenant() {
    return TenantContext.require();
  }

  // ------------------------------------------------------------------ sources

  private static final String SOURCE_SELECT =
      """
      SELECT s.source_id, s.source_key, s.display_name, s.kind, s.actor_id, s.connector_version,
             COALESCE((SELECT st.state FROM integration.source_system_state st
                        WHERE st.tenant_id = s.tenant_id AND st.source_id = s.source_id
                        ORDER BY st.seq DESC LIMIT 1), 'SUSPENDED') AS state,
             s.created_at
        FROM integration.source_system s
       WHERE s.tenant_id = :tenant
      """;

  private static SourceRow source(java.sql.ResultSet rs) throws java.sql.SQLException {
    return new SourceRow(
        rs.getObject("source_id", UUID.class),
        rs.getString("source_key"),
        rs.getString("display_name"),
        rs.getString("kind"),
        rs.getObject("actor_id", UUID.class),
        rs.getString("connector_version"),
        rs.getString("state"),
        rs.getObject("created_at", java.time.OffsetDateTime.class).toInstant());
  }

  public Optional<SourceRow> findSourceByKey(String key) {
    return jdbc.sql(SOURCE_SELECT + " AND s.source_key = :key")
        .param("tenant", tenant())
        .param("key", key)
        .query((rs, i) -> source(rs))
        .optional();
  }

  public Optional<SourceRow> findSourceById(UUID id) {
    return jdbc.sql(SOURCE_SELECT + " AND s.source_id = :id")
        .param("tenant", tenant())
        .param("id", id)
        .query((rs, i) -> source(rs))
        .optional();
  }

  public List<SourceRow> listSources() {
    return jdbc.sql(SOURCE_SELECT + " ORDER BY s.source_key")
        .param("tenant", tenant())
        .query((rs, i) -> source(rs))
        .list();
  }

  /** The actor must be a SYSTEM actor holding a SOURCE_SYSTEM grant for the key. */
  public boolean actorMayWriteSource(UUID actorId, String sourceKey) {
    return jdbc.sql(
            """
            SELECT EXISTS (
              SELECT 1 FROM platform.actor a
                JOIN platform.actor_grant g
                  ON g.tenant_id = a.tenant_id AND g.actor_id = a.id
               WHERE a.tenant_id = :tenant AND a.id = :actor AND a.actor_type = 'SYSTEM'
                 AND g.grant_type = 'SOURCE_SYSTEM' AND g.grant_value = :key)
            """)
        .param("tenant", tenant())
        .param("actor", actorId)
        .param("key", sourceKey)
        .query(Boolean.class)
        .single();
  }

  public void insertSource(
      UUID id,
      String key,
      String displayName,
      String kind,
      UUID actorId,
      String connectorVersion,
      Instant now,
      UUID createdBy,
      UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO integration.source_system
              (tenant_id, source_id, source_key, display_name, kind, actor_id, connector_version,
               created_at, created_by, command_id)
            VALUES (:tenant, :id, :key, :name, :kind, :actor, :version, :now, :by, :cmd)
            """)
        .param("tenant", tenant())
        .param("id", id)
        .param("key", key)
        .param("name", displayName)
        .param("kind", kind)
        .param("actor", actorId)
        .param("version", connectorVersion)
        .param("now", TimeSupport.toDb(now))
        .param("by", createdBy)
        .param("cmd", commandId)
        .update();
  }

  public void insertSourceState(
      UUID sourceId, String state, String reason, Instant now, UUID actor, UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO integration.source_system_state
              (tenant_id, source_id, state, reason, recorded_at, actor_id, command_id)
            VALUES (:tenant, :source, :state, :reason, :now, :actor, :cmd)
            """)
        .param("tenant", tenant())
        .param("source", sourceId)
        .param("state", state)
        .param("reason", reason)
        .param("now", TimeSupport.toDb(now))
        .param("actor", actor)
        .param("cmd", commandId)
        .update();
  }

  // ------------------------------------------------------------------ raw events

  /** Inserts the raw event unless the (source, dedup key) already exists. True when inserted. */
  public boolean insertRawIfAbsent(
      UUID eventId,
      UUID sourceId,
      String sourceKey,
      String dedupKey,
      String type,
      String schemaVersion,
      Instant occurredAt,
      Instant receivedAt,
      byte[] envelopeHash,
      byte[] ciphertext,
      byte[] nonce,
      String keyRef,
      int keyVersion,
      String ingress,
      String correlationId,
      UUID actorId,
      UUID commandId) {
    boolean inserted =
        jdbc.sql(
                    """
                INSERT INTO integration.raw_event
                  (tenant_id, event_id, source_id, source_key, dedup_key, canonical_type, schema_version,
                   occurred_at, received_at, envelope_hash, ingress, correlation_id, actor_id, command_id)
                VALUES (:tenant, :event, :source, :sourceKey, :dedup, :type, :schema, :occurred, :received,
                        :hash, :ingress, :corr, :actor, :cmd)
                ON CONFLICT (tenant_id, source_id, dedup_key) DO NOTHING
                """)
                .param("tenant", tenant())
                .param("event", eventId)
                .param("source", sourceId)
                .param("sourceKey", sourceKey)
                .param("dedup", dedupKey)
                .param("type", type)
                .param("schema", schemaVersion)
                .param("occurred", TimeSupport.toDb(occurredAt))
                .param("received", TimeSupport.toDb(receivedAt))
                .param("hash", envelopeHash)
                .param("ingress", ingress)
                .param("corr", correlationId)
                .param("actor", actorId)
                .param("cmd", commandId)
                .update()
            == 1;
    if (inserted) {
      // The application role may add a payload in the same transaction; it cannot read one back.
      jdbc.sql(
              """
              INSERT INTO integration.raw_payload
                (tenant_id, event_id, payload_ciphertext, payload_nonce, key_ref, key_version)
              VALUES (:tenant, :event, :cipher, :nonce, :keyRef, :keyVersion)
              """)
          .param("tenant", tenant())
          .param("event", eventId)
          .param("cipher", ciphertext)
          .param("nonce", nonce)
          .param("keyRef", keyRef)
          .param("keyVersion", keyVersion)
          .update();
    }
    return inserted;
  }

  public Optional<UUID[]> findEventByDedup(UUID sourceId, String dedupKey) {
    return jdbc.sql(
            "SELECT event_id FROM integration.raw_event"
                + " WHERE tenant_id = :tenant AND source_id = :source AND dedup_key = :dedup")
        .param("tenant", tenant())
        .param("source", sourceId)
        .param("dedup", dedupKey)
        .query((rs, i) -> new UUID[] {rs.getObject(1, UUID.class)})
        .optional();
  }

  public byte[] envelopeHashOf(UUID eventId) {
    return jdbc.sql(
            "SELECT envelope_hash FROM integration.raw_event WHERE tenant_id = :tenant AND event_id = :e")
        .param("tenant", tenant())
        .param("e", eventId)
        .query((rs, i) -> rs.getBytes(1))
        .single();
  }

  /**
   * The event's metadata, without its payload (the payload fields of the row are null and zero).
   * Read on the application connection; use this wherever the payload is not needed.
   */
  public Optional<RawRow> findRawMeta(UUID eventId) {
    return jdbc.sql(
            """
            SELECT event_id, source_id, source_key, dedup_key, canonical_type, schema_version, occurred_at,
                   received_at, envelope_hash, ingress
              FROM integration.raw_event WHERE tenant_id = :tenant AND event_id = :e
            """)
        .param("tenant", tenant())
        .param("e", eventId)
        .query(
            (rs, i) ->
                new RawRow(
                    rs.getObject("event_id", UUID.class),
                    rs.getObject("source_id", UUID.class),
                    rs.getString("source_key"),
                    rs.getString("dedup_key"),
                    rs.getString("canonical_type"),
                    rs.getString("schema_version"),
                    rs.getObject("occurred_at", java.time.OffsetDateTime.class).toInstant(),
                    rs.getObject("received_at", java.time.OffsetDateTime.class).toInstant(),
                    rs.getBytes("envelope_hash"),
                    null,
                    null,
                    null,
                    0,
                    rs.getString("ingress")))
        .optional();
  }

  /**
   * The event with its sealed payload. The metadata is read on the application connection; the
   * payload is read through {@link RawPayloadStore}, the only reader of {@code
   * integration.raw_payload}.
   */
  public Optional<RawRow> findRaw(UUID eventId) {
    Optional<RawRow> meta = findRawMeta(eventId);
    if (meta.isEmpty()) {
      return Optional.empty();
    }
    RawRow m = meta.get();
    RawPayloadStore.Sealed sealed =
        payloads
            .find(eventId)
            .orElseThrow(
                () -> new IllegalStateException("Event " + eventId + " has no stored payload"));
    return Optional.of(
        new RawRow(
            m.eventId(),
            m.sourceId(),
            m.sourceKey(),
            m.dedupKey(),
            m.canonicalType(),
            m.schemaVersion(),
            m.occurredAt(),
            m.receivedAt(),
            m.envelopeHash(),
            sealed.ciphertext(),
            sealed.nonce(),
            sealed.keyRef(),
            sealed.keyVersion(),
            m.ingress()));
  }

  // ------------------------------------------------------------------ processing log

  public void insertProcessing(
      UUID eventId,
      String status,
      int attempt,
      String failureClass,
      String detail,
      String mappingVersion,
      Instant now,
      UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO integration.event_processing
              (tenant_id, event_id, status, attempt, failure_class, detail, mapping_version, recorded_at, command_id)
            VALUES (:tenant, :event, :status, :attempt, :fc, :detail, :mv, :now, :cmd)
            """)
        .param("tenant", tenant())
        .param("event", eventId)
        .param("status", status)
        .param("attempt", attempt)
        .param("fc", failureClass)
        .param("detail", detail)
        .param("mv", mappingVersion)
        .param("now", TimeSupport.toDb(now))
        .param("cmd", commandId)
        .update();
  }

  public Optional<ProcessingRow> latestProcessing(UUID eventId) {
    return jdbc.sql(
            """
            SELECT event_id, status, attempt, failure_class, detail, mapping_version, recorded_at
              FROM integration.event_processing
             WHERE tenant_id = :tenant AND event_id = :e ORDER BY seq DESC LIMIT 1
            """)
        .param("tenant", tenant())
        .param("e", eventId)
        .query(
            (rs, i) ->
                new ProcessingRow(
                    rs.getObject("event_id", UUID.class),
                    rs.getString("status"),
                    rs.getInt("attempt"),
                    rs.getString("failure_class"),
                    rs.getString("detail"),
                    rs.getString("mapping_version"),
                    rs.getObject("recorded_at", java.time.OffsetDateTime.class).toInstant()))
        .optional();
  }

  public List<ProcessingRow> processingHistory(UUID eventId) {
    return jdbc.sql(
            """
            SELECT event_id, status, attempt, failure_class, detail, mapping_version, recorded_at
              FROM integration.event_processing
             WHERE tenant_id = :tenant AND event_id = :e ORDER BY seq
            """)
        .param("tenant", tenant())
        .param("e", eventId)
        .query(
            (rs, i) ->
                new ProcessingRow(
                    rs.getObject("event_id", UUID.class),
                    rs.getString("status"),
                    rs.getInt("attempt"),
                    rs.getString("failure_class"),
                    rs.getString("detail"),
                    rs.getString("mapping_version"),
                    rs.getObject("recorded_at", java.time.OffsetDateTime.class).toInstant()))
        .list();
  }

  /** The outbox state of the event's pipeline stage, so retries and dead letters are visible. */
  public Optional<String[]> outboxState(UUID eventId) {
    return jdbc.sql(
            """
            SELECT status, attempts::text FROM platform.outbox
             WHERE tenant_id = :tenant AND aggregate_type = 'integration.event' AND aggregate_id = :e
               AND event_type = 'integration.event.received'
            """)
        .param("tenant", tenant())
        .param("e", eventId.toString())
        .query((rs, i) -> new String[] {rs.getString(1), rs.getString(2)})
        .optional();
  }

  public List<UUID> recentEvents(int limit) {
    return jdbc.sql(
            "SELECT event_id FROM integration.raw_event WHERE tenant_id = :tenant"
                + " ORDER BY seq DESC LIMIT :limit")
        .param("tenant", tenant())
        .param("limit", limit)
        .query(UUID.class)
        .list();
  }

  // ------------------------------------------------------------------ rejections and links

  public void insertRejection(
      String sourceKey,
      UUID actorId,
      String reasonCode,
      String ingress,
      byte[] envelopeHash,
      String correlationId,
      Instant now) {
    jdbc.sql(
            """
            INSERT INTO integration.event_rejection
              (tenant_id, source_key, actor_id, reason_code, ingress, envelope_hash, correlation_id, received_at)
            VALUES (:tenant, :source, :actor, :reason, :ingress, :hash, :corr, :now)
            """)
        .param("tenant", tenant())
        .param("source", sourceKey)
        .param("actor", actorId)
        .param("reason", reasonCode)
        .param("ingress", ingress)
        .param("hash", envelopeHash)
        .param("corr", correlationId)
        .param("now", TimeSupport.toDb(now))
        .update();
  }

  public List<String> recentRejections(int limit) {
    return jdbc.sql(
            "SELECT reason_code FROM integration.event_rejection WHERE tenant_id = :tenant"
                + " ORDER BY received_at DESC LIMIT :limit")
        .param("tenant", tenant())
        .param("limit", limit)
        .query(String.class)
        .list();
  }

  public void insertFactLink(
      UUID eventId, int ordinal, UUID factId, String mappingVersion, boolean duplicate) {
    jdbc.sql(
            """
            INSERT INTO integration.event_fact_link
              (tenant_id, event_id, ordinal, fact_id, mapping_version, duplicate)
            VALUES (:tenant, :event, :ordinal, :fact, :mv, :dup)
            ON CONFLICT DO NOTHING
            """)
        .param("tenant", tenant())
        .param("event", eventId)
        .param("ordinal", ordinal)
        .param("fact", factId)
        .param("mv", mappingVersion)
        .param("dup", duplicate)
        .update();
  }

  public record EventOfFact(
      UUID eventId,
      String canonicalType,
      Instant occurredAt,
      Instant receivedAt,
      String sourceKey) {}

  /** The accepted event a fact was derived from, if any. Carries no payload. */
  public Optional<EventOfFact> eventOfFact(UUID factId) {
    return jdbc.sql(
            """
            SELECT e.event_id, e.canonical_type, e.occurred_at, e.received_at, e.source_key
              FROM integration.event_fact_link l
              JOIN integration.raw_event e ON e.tenant_id = l.tenant_id AND e.event_id = l.event_id
             WHERE l.tenant_id = :tenant AND l.fact_id = :fact
             ORDER BY e.seq LIMIT 1
            """)
        .param("tenant", tenant())
        .param("fact", factId)
        .query(
            (rs, i) ->
                new EventOfFact(
                    rs.getObject(1, UUID.class),
                    rs.getString(2),
                    rs.getObject(3, java.time.OffsetDateTime.class).toInstant(),
                    rs.getObject(4, java.time.OffsetDateTime.class).toInstant(),
                    rs.getString(5)))
        .optional();
  }

  public List<UUID> factsOfEvent(UUID eventId) {
    return jdbc.sql(
            "SELECT fact_id FROM integration.event_fact_link"
                + " WHERE tenant_id = :tenant AND event_id = :e ORDER BY ordinal")
        .param("tenant", tenant())
        .param("e", eventId)
        .query(UUID.class)
        .list();
  }

  // ------------------------------------------------------------------ connector health

  public void insertHealth(
      UUID sourceId,
      Instant probedAt,
      String status,
      Instant lastSuccess,
      Integer lagSeconds,
      String detail) {
    jdbc.sql(
            """
            INSERT INTO integration.connector_health
              (tenant_id, source_id, probed_at, status, last_success, lag_seconds, detail)
            VALUES (:tenant, :source, :probed, :status, :last, :lag, :detail)
            """)
        .param("tenant", tenant())
        .param("source", sourceId)
        .param("probed", TimeSupport.toDb(probedAt))
        .param("status", status)
        .param("last", TimeSupport.toDb(lastSuccess))
        .param("lag", lagSeconds)
        .param("detail", detail)
        .update();
  }

  /** The status of the last probe of a source, by key, at or before the given instant. */
  public Optional<String> healthStatusAt(String sourceKey, Instant asOf) {
    return jdbc.sql(
            """
            SELECT h.status FROM integration.connector_health h
              JOIN integration.source_system s ON s.tenant_id = h.tenant_id AND s.source_id = h.source_id
             WHERE h.tenant_id = :tenant AND s.source_key = :key AND h.probed_at <= :asof
             ORDER BY h.seq DESC LIMIT 1
            """)
        .param("tenant", tenant())
        .param("key", sourceKey)
        .param("asof", TimeSupport.toDb(asOf))
        .query(String.class)
        .optional();
  }

  public Optional<HealthRow> latestHealth(UUID sourceId) {
    return jdbc.sql(
            """
            SELECT source_id, probed_at, status, last_success, lag_seconds FROM integration.connector_health
             WHERE tenant_id = :tenant AND source_id = :source ORDER BY seq DESC LIMIT 1
            """)
        .param("tenant", tenant())
        .param("source", sourceId)
        .query(
            (rs, i) ->
                new HealthRow(
                    rs.getObject("source_id", UUID.class),
                    rs.getObject("probed_at", java.time.OffsetDateTime.class).toInstant(),
                    rs.getString("status"),
                    rs.getObject("last_success", java.time.OffsetDateTime.class) == null
                        ? null
                        : rs.getObject("last_success", java.time.OffsetDateTime.class).toInstant(),
                    (Integer) rs.getObject("lag_seconds")))
        .optional();
  }
}
