package com.continuum.memory.resolution;

import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.time.TimeSupport;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Explicit SQL for identity keys, match proposals and decisions. */
@Repository
public class ResolutionRepository {

  public enum KeyKind {
    SOURCE_REF,
    EMPLOYEE_ID,
    EMAIL,
    NAME
  }

  public record MatchRow(
      UUID matchId,
      UUID resolutionId,
      UUID eventId,
      String sourceKey,
      UUID subjectEntityId,
      UUID candidateEntityId,
      String targetEntityType,
      String relationship,
      String ruleKey,
      String ruleVersion,
      int score,
      String classification,
      Instant recordedAt,
      String decision) {}

  private final JdbcClient jdbc;

  public ResolutionRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  private static UUID tenant() {
    return TenantContext.require();
  }

  /** Hash of the normalised identifier. A hash is a lookup key, not an anonymisation guarantee. */
  static byte[] hash(UUID tenant, KeyKind kind, String value) {
    String normalised =
        switch (kind) {
          case EMAIL, NAME -> value.trim().toLowerCase(Locale.ROOT);
          default -> value.trim();
        };
    try {
      return MessageDigest.getInstance("SHA-256")
          .digest(
              ("continuum:idkey:v1|" + tenant + "|" + kind + "|" + normalised)
                  .getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  public void registerKey(
      KeyKind kind,
      String value,
      String sourceKey,
      UUID entityId,
      String entityType,
      Instant now,
      UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO memory.identity_key
              (tenant_id, key_kind, key_hash, source_key, entity_id, entity_type, registered_at, command_id)
            VALUES (:tenant, :kind, :hash, :source, :entity, :type, :now, :cmd)
            ON CONFLICT DO NOTHING
            """)
        .param("tenant", tenant())
        .param("kind", kind.name())
        .param("hash", hash(tenant(), kind, value))
        .param("source", sourceKey)
        .param("entity", entityId)
        .param("type", entityType)
        .param("now", TimeSupport.toDb(now))
        .param("cmd", commandId)
        .update();
  }

  public List<UUID> entitiesForKey(KeyKind kind, String value, String entityType) {
    return jdbc.sql(
            """
            SELECT entity_id FROM memory.identity_key
             WHERE tenant_id = :tenant AND key_kind = :kind AND key_hash = :hash AND entity_type = :type
             ORDER BY entity_id
            """)
        .param("tenant", tenant())
        .param("kind", kind.name())
        .param("hash", hash(tenant(), kind, value))
        .param("type", entityType)
        .query(UUID.class)
        .list();
  }

  public void insertMatch(
      UUID resolutionId,
      UUID eventId,
      String sourceKey,
      UUID subjectEntityId,
      UUID candidateEntityId,
      String targetType,
      String relationship,
      String ruleKey,
      String ruleVersion,
      int score,
      String classification,
      List<String> attributes,
      Instant now,
      UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO memory.entity_match
              (tenant_id, resolution_id, event_id, source_key, subject_entity_id, candidate_entity_id,
               target_entity_type, relationship, rule_key, rule_version, score, classification,
               attributes_compared, recorded_at, command_id)
            VALUES (:tenant, :res, :event, :source, :subject, :candidate, :target, :rel, :rule, :rv,
                    :score, :class, CAST(:attrs AS text[]), :now, :cmd)
            """)
        .param("tenant", tenant())
        .param("res", resolutionId)
        .param("event", eventId)
        .param("source", sourceKey)
        .param("subject", subjectEntityId)
        .param("candidate", candidateEntityId)
        .param("target", targetType)
        .param("rel", relationship)
        .param("rule", ruleKey)
        .param("rv", ruleVersion)
        .param("score", score)
        .param("class", classification)
        .param("attrs", "{" + String.join(",", attributes) + "}")
        .param("now", TimeSupport.toDb(now))
        .param("cmd", commandId)
        .update();
  }

  private static final String MATCH_SELECT =
      """
      SELECT m.match_id, m.resolution_id, m.event_id, m.source_key, m.subject_entity_id,
             m.candidate_entity_id, m.target_entity_type, m.relationship, m.rule_key, m.rule_version,
             m.score, m.classification, m.recorded_at,
             (SELECT d.decision FROM memory.entity_match_decision d
               WHERE d.tenant_id = m.tenant_id AND d.match_id = m.match_id) AS decision
        FROM memory.entity_match m
       WHERE m.tenant_id = :tenant
      """;

  private static MatchRow match(java.sql.ResultSet rs) throws java.sql.SQLException {
    return new MatchRow(
        rs.getObject("match_id", UUID.class),
        rs.getObject("resolution_id", UUID.class),
        rs.getObject("event_id", UUID.class),
        rs.getString("source_key"),
        rs.getObject("subject_entity_id", UUID.class),
        rs.getObject("candidate_entity_id", UUID.class),
        rs.getString("target_entity_type"),
        rs.getString("relationship"),
        rs.getString("rule_key"),
        rs.getString("rule_version"),
        rs.getInt("score"),
        rs.getString("classification"),
        rs.getObject("recorded_at", java.time.OffsetDateTime.class).toInstant(),
        rs.getString("decision"));
  }

  public Optional<MatchRow> findMatch(UUID matchId) {
    return jdbc.sql(MATCH_SELECT + " AND m.match_id = :id")
        .param("tenant", tenant())
        .param("id", matchId)
        .query((rs, i) -> match(rs))
        .optional();
  }

  /** Proposals still awaiting a human decision (STRONG, AMBIGUOUS, WEAK without a decision). */
  public List<MatchRow> pendingReviews(int limit) {
    return jdbc.sql(
            MATCH_SELECT
                + " AND m.classification IN ('STRONG','AMBIGUOUS','WEAK')"
                + " AND NOT EXISTS (SELECT 1 FROM memory.entity_match_decision d"
                + "   WHERE d.tenant_id = m.tenant_id AND d.match_id = m.match_id)"
                + " ORDER BY m.recorded_at, m.match_id LIMIT :limit")
        .param("tenant", tenant())
        .param("limit", limit)
        .query((rs, i) -> match(rs))
        .list();
  }

  /** Proposals about the entity that were open at the given known time. */
  public int pendingReviewCountFor(UUID subjectEntityId, Instant knownAt) {
    return jdbc.sql(
            """
            SELECT count(*) FROM memory.entity_match m
             WHERE m.tenant_id = :tenant AND m.subject_entity_id = :subject
               AND m.classification IN ('STRONG','AMBIGUOUS','WEAK')
               AND m.recorded_at <= :known
               AND NOT EXISTS (SELECT 1 FROM memory.entity_match_decision d
                                WHERE d.tenant_id = m.tenant_id AND d.match_id = m.match_id
                                  AND d.recorded_at <= :known)
            """)
        .param("tenant", tenant())
        .param("subject", subjectEntityId)
        .param("known", TimeSupport.toDb(knownAt))
        .query(Integer.class)
        .single();
  }

  public void insertDecision(
      UUID matchId,
      String decision,
      UUID decidedBy,
      String reason,
      UUID factId,
      Instant now,
      UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO memory.entity_match_decision
              (tenant_id, match_id, decision, decided_by, reason, fact_id, recorded_at, command_id)
            VALUES (:tenant, :match, :decision, :by, :reason, :fact, :now, :cmd)
            """)
        .param("tenant", tenant())
        .param("match", matchId)
        .param("decision", decision)
        .param("by", decidedBy)
        .param("reason", reason)
        .param("fact", factId)
        .param("now", TimeSupport.toDb(now))
        .param("cmd", commandId)
        .update();
  }
}
