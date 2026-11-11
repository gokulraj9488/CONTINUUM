package com.continuum.platform.audit.internal;

import com.continuum.platform.actor.ActorType;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.audit.AuditRecordView;
import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.time.TimeSupport;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Explicit SQL for the audit log. Every statement is scoped by tenant and runs inside a tenant
 * transaction.
 */
@Repository
public class AuditRepository {

  public record Head(long sequence, byte[] hash) {}

  private final JdbcClient jdbc;

  public AuditRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Serialises appends for one tenant until the surrounding transaction ends. */
  public void lockChain() {
    UUID tenant = TenantContext.require();
    jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
        .param("key", "audit-chain:" + tenant)
        .query((rs, i) -> Boolean.TRUE) // the function returns void; only its side effect matters
        .optional();
  }

  public Optional<Head> head() {
    UUID tenant = TenantContext.require();
    return jdbc.sql(
            """
            SELECT sequence, record_hash
              FROM platform.audit_record
             WHERE tenant_id = :tenant
             ORDER BY sequence DESC
             LIMIT 1
            """)
        .param("tenant", tenant)
        .query((rs, i) -> new Head(rs.getLong("sequence"), rs.getBytes("record_hash")))
        .optional();
  }

  public void insert(
      long sequence,
      UUID id,
      Instant occurredAt,
      UUID actorId,
      ActorType actorType,
      String commandType,
      AuditOutcome outcome,
      String correlationId,
      String details,
      byte[] previousHash,
      byte[] recordHash) {
    UUID tenant = TenantContext.require();
    jdbc.sql(
            """
            INSERT INTO platform.audit_record
              (tenant_id, sequence, id, occurred_at, actor_id, actor_type, command_type, outcome,
               correlation_id, details, hash_version, previous_hash, record_hash)
            VALUES
              (:tenant, :sequence, :id, :occurredAt, :actorId, :actorType, :commandType, :outcome,
               :correlationId, :details, :hashVersion, :previousHash, :recordHash)
            """)
        .param("tenant", tenant)
        .param("sequence", sequence)
        .param("id", id)
        .param("occurredAt", TimeSupport.toDb(occurredAt))
        .param("actorId", actorId)
        .param("actorType", actorType.name())
        .param("commandType", commandType)
        .param("outcome", outcome.name())
        .param("correlationId", correlationId)
        .param("details", details)
        .param("hashVersion", (short) AuditHasher.VERSION)
        .param("previousHash", previousHash)
        .param("recordHash", recordHash)
        .update();
  }

  public List<AuditRecordView> page(long afterSequence, int limit) {
    UUID tenant = TenantContext.require();
    return jdbc.sql(
            """
            SELECT sequence, id, occurred_at, actor_id, actor_type, command_type, outcome,
                   correlation_id, details, previous_hash, record_hash
              FROM platform.audit_record
             WHERE tenant_id = :tenant AND sequence > :after
             ORDER BY sequence
             LIMIT :limit
            """)
        .param("tenant", tenant)
        .param("after", afterSequence)
        .param("limit", limit)
        .query(
            (rs, i) ->
                new AuditRecordView(
                    rs.getLong("sequence"),
                    rs.getObject("id", UUID.class),
                    TimeSupport.fromDb(rs.getObject("occurred_at", java.time.OffsetDateTime.class)),
                    rs.getObject("actor_id", UUID.class),
                    ActorType.valueOf(rs.getString("actor_type")),
                    rs.getString("command_type"),
                    AuditOutcome.valueOf(rs.getString("outcome")),
                    rs.getString("correlation_id"),
                    rs.getString("details"),
                    hex(rs.getBytes("previous_hash")),
                    hex(rs.getBytes("record_hash"))))
        .list();
  }

  private static String hex(byte[] bytes) {
    return bytes == null ? null : HexFormat.of().formatHex(bytes);
  }
}
