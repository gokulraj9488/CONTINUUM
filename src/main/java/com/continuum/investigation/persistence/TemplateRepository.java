package com.continuum.investigation.persistence;

import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.time.TimeSupport;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Investigation templates (FR-I-14). Insert-only and versioned: the current template is its latest
 * version, and every version stays readable, so an investigation that applied version N can always
 * show what version N said.
 */
@Repository
public class TemplateRepository {

  public record TemplateRow(
      UUID templateId,
      int version,
      String name,
      String description,
      String ruleKey,
      String hypothesis,
      String actionsJson,
      String requirementsJson,
      boolean retired,
      UUID recordedBy,
      Instant recordedAt) {}

  private static final String COLUMNS =
      "template_id, version, name, description, rule_key, hypothesis, actions, requirements,"
          + " retired, recorded_by, recorded_at";

  private final JdbcClient jdbc;

  public TemplateRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  private static UUID tenant() {
    return TenantContext.require();
  }

  public void insert(TemplateRow t, UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO investigation.template
              (tenant_id, template_id, version, name, description, rule_key, hypothesis, actions,
               requirements, retired, recorded_by, recorded_at, command_id)
            VALUES (:tenant, :id, :version, :name, :description, :ruleKey, :hypothesis,
                    CAST(:actions AS jsonb), CAST(:requirements AS jsonb), :retired, :by, :at, :cmd)
            """)
        .param("tenant", tenant())
        .param("id", t.templateId())
        .param("version", t.version())
        .param("name", t.name())
        .param("description", t.description())
        .param("ruleKey", t.ruleKey())
        .param("hypothesis", t.hypothesis())
        .param("actions", t.actionsJson())
        .param("requirements", t.requirementsJson())
        .param("retired", t.retired())
        .param("by", t.recordedBy())
        .param("at", TimeSupport.toDb(t.recordedAt()))
        .param("cmd", commandId)
        .update();
  }

  public Optional<TemplateRow> latest(UUID templateId) {
    return jdbc.sql(
            "SELECT "
                + COLUMNS
                + " FROM investigation.template WHERE tenant_id = :tenant AND template_id = :id"
                + " ORDER BY version DESC LIMIT 1")
        .param("tenant", tenant())
        .param("id", templateId)
        .query((rs, i) -> row(rs))
        .optional();
  }

  public Optional<TemplateRow> version(UUID templateId, int version) {
    return jdbc.sql(
            "SELECT "
                + COLUMNS
                + " FROM investigation.template WHERE tenant_id = :tenant AND template_id = :id"
                + " AND version = :version")
        .param("tenant", tenant())
        .param("id", templateId)
        .param("version", version)
        .query((rs, i) -> row(rs))
        .optional();
  }

  /** The latest version of every template, optionally for one finding rule, newest first. */
  public List<TemplateRow> listLatest(String ruleKey, boolean includeRetired, int limit) {
    return jdbc.sql(
            "SELECT "
                + COLUMNS
                + " FROM (SELECT DISTINCT ON (template_id) * FROM investigation.template"
                + " WHERE tenant_id = :tenant ORDER BY template_id, version DESC) t"
                + " WHERE (CAST(:ruleKey AS text) IS NULL OR rule_key = CAST(:ruleKey AS text))"
                + " AND (:includeRetired OR NOT retired)"
                + " ORDER BY recorded_at DESC, template_id LIMIT :limit")
        .param("tenant", tenant())
        .param("ruleKey", ruleKey)
        .param("includeRetired", includeRetired)
        .param("limit", limit)
        .query((rs, i) -> row(rs))
        .list();
  }

  private static TemplateRow row(ResultSet rs) throws SQLException {
    Object id = rs.getObject("template_id");
    java.sql.Timestamp at = rs.getTimestamp("recorded_at");
    Object by = rs.getObject("recorded_by");
    return new TemplateRow(
        id instanceof UUID u ? u : UUID.fromString(id.toString()),
        rs.getInt("version"),
        rs.getString("name"),
        rs.getString("description"),
        rs.getString("rule_key"),
        rs.getString("hypothesis"),
        rs.getString("actions"),
        rs.getString("requirements"),
        rs.getBoolean("retired"),
        by instanceof UUID u ? u : UUID.fromString(by.toString()),
        at == null ? null : at.toInstant());
  }
}
