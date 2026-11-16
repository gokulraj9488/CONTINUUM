package com.continuum.platform.ai.policy.internal;

import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.time.TimeSupport;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Tenant AI policy versions (insert-only, row-level security). */
@Repository
public class AiPolicyRepository {

  public record Row(int version, String policyJson, Instant recordedAt, UUID recordedBy) {}

  private final JdbcClient jdbc;

  public AiPolicyRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Serialises policy changes of one tenant for the rest of the transaction. */
  public void lockTenantPolicy() {
    jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('continuum.ai.policy:' || :tenant, 0))")
        .param("tenant", TenantContext.require().toString())
        .query((rs, i) -> 1)
        .single();
  }

  public Optional<Row> latest() {
    return jdbc.sql(
            """
            SELECT version, policy::text AS policy, recorded_at, recorded_by
              FROM platform.ai_policy_version
             WHERE tenant_id = :tenant
             ORDER BY version DESC LIMIT 1
            """)
        .param("tenant", TenantContext.require())
        .query(
            (rs, i) ->
                new Row(
                    rs.getInt("version"),
                    rs.getString("policy"),
                    TimeSupport.fromDb(rs.getObject("recorded_at", java.time.OffsetDateTime.class)),
                    rs.getObject("recorded_by", UUID.class)))
        .optional();
  }

  public void insert(
      int version,
      String policyJson,
      List<String> changedKeys,
      UUID recordedBy,
      Instant at,
      UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO platform.ai_policy_version
              (tenant_id, version, policy, changed_keys, recorded_by, recorded_at, command_id)
            VALUES (:tenant, :version, CAST(:policy AS jsonb), :keys, :by, :at, :command)
            """)
        .param("tenant", TenantContext.require())
        .param("version", version)
        .param("policy", policyJson)
        .param("keys", changedKeys.toArray(String[]::new))
        .param("by", recordedBy)
        .param("at", TimeSupport.toDb(at))
        .param("command", commandId)
        .update();
  }
}
