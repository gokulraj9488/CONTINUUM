package com.continuum.memory.persistence;

import com.continuum.memory.domain.EvidenceView;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.time.TimeSupport;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Explicit SQL for evidence METADATA. A row records that an actor refers to an artefact. It does
 * not mean the artefact was stored, fetched or verified, and the schema forbids saying otherwise.
 */
@Repository
public class EvidenceRepository {

  public record NewEvidence(
      UUID evidenceId,
      String evidenceType,
      String title,
      String description,
      String sourceSystemKey,
      String sourceReference,
      byte[] declaredContentHash,
      Instant capturedAt,
      String retentionClass,
      String sensitivity,
      UUID subjectEntityId,
      Instant registeredAt,
      UUID registeredBy,
      ActorType registeredByType,
      UUID commandId) {}

  private final JdbcClient jdbc;

  public EvidenceRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public void insert(NewEvidence e) {
    jdbc.sql(
            """
            INSERT INTO memory.evidence
              (tenant_id, evidence_id, evidence_type, title, description, source_system_key, source_reference,
               content_hash, content_hash_algorithm, captured_at, retention_class, sensitivity,
               subject_entity_id, registered_at, registered_by, registered_by_type, command_id)
            VALUES
              (:tenant, :id, :type, :title, :description, :sourceKey, :sourceRef,
               :hash, :hashAlgorithm, :capturedAt, :retention, :sensitivity,
               :subject, :registeredAt, :registeredBy, :registeredByType, :commandId)
            """)
        .param("tenant", TenantContext.require())
        .param("id", e.evidenceId())
        .param("type", e.evidenceType())
        .param("title", e.title())
        .param("description", e.description())
        .param("sourceKey", e.sourceSystemKey())
        .param("sourceRef", e.sourceReference())
        .param("hash", e.declaredContentHash())
        .param("hashAlgorithm", e.declaredContentHash() == null ? null : "SHA-256")
        .param("capturedAt", TimeSupport.toDb(e.capturedAt()))
        .param("retention", e.retentionClass())
        .param("sensitivity", e.sensitivity())
        .param("subject", e.subjectEntityId())
        .param("registeredAt", TimeSupport.toDb(e.registeredAt()))
        .param("registeredBy", e.registeredBy())
        .param("registeredByType", e.registeredByType().name())
        .param("commandId", e.commandId())
        .update();
  }

  /** The tenant's evidence, newest registration first. */
  public java.util.List<EvidenceView> list(int limit) {
    return jdbc
        .sql(
            """
            SELECT evidence_id FROM memory.evidence
             WHERE tenant_id = :tenant ORDER BY registered_at DESC, evidence_id LIMIT :limit
            """)
        .param("tenant", TenantContext.require())
        .param("limit", limit)
        .query(UUID.class)
        .list()
        .stream()
        .map(id -> find(id).orElseThrow())
        .toList();
  }

  public Optional<EvidenceView> find(UUID evidenceId) {
    return jdbc.sql(
            """
            SELECT evidence_id, evidence_type, title, description, source_system_key, source_reference,
                   content_hash, hash_verified, storage_status, captured_at, retention_class, sensitivity,
                   subject_entity_id, registered_at, registered_by, (erased_at IS NOT NULL) AS erased
              FROM memory.evidence
             WHERE tenant_id = :tenant AND evidence_id = :id
            """)
        .param("tenant", TenantContext.require())
        .param("id", evidenceId)
        .query(
            (rs, i) -> {
              byte[] hash = rs.getBytes("content_hash");
              return new EvidenceView(
                  rs.getObject("evidence_id", UUID.class),
                  rs.getString("evidence_type"),
                  rs.getString("title"),
                  rs.getString("description"),
                  rs.getString("source_system_key"),
                  rs.getString("source_reference"),
                  hash == null ? null : HexFormat.of().formatHex(hash),
                  rs.getBoolean("hash_verified"),
                  rs.getString("storage_status"),
                  TimeSupport.fromDb(rs.getObject("captured_at", java.time.OffsetDateTime.class)),
                  rs.getString("retention_class"),
                  rs.getString("sensitivity"),
                  rs.getObject("subject_entity_id", UUID.class),
                  TimeSupport.fromDb(rs.getObject("registered_at", java.time.OffsetDateTime.class)),
                  rs.getObject("registered_by", UUID.class),
                  rs.getBoolean("erased"));
            })
        .optional();
  }
}
