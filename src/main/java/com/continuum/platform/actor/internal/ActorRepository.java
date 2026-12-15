package com.continuum.platform.actor.internal;

import com.continuum.platform.actor.Actor;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.ActorView;
import com.continuum.platform.tenancy.TenantContext;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Explicit SQL for actors, their roles and source grants. All methods run inside a tenant
 * transaction.
 */
@Repository
public class ActorRepository {

  private final JdbcClient jdbc;

  public ActorRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public Optional<Actor> findBySubject(String subject) {
    UUID tenant = TenantContext.require();
    return jdbc.sql(
            """
            SELECT id, actor_type, subject FROM platform.actor
             WHERE tenant_id = :tenant AND subject = :subject
            """)
        .param("tenant", tenant)
        .param("subject", subject)
        .query(
            (rs, i) ->
                new Actor(
                    rs.getObject("id", UUID.class),
                    ActorType.valueOf(rs.getString("actor_type")),
                    rs.getString("subject")))
        .optional();
  }

  public Optional<Actor> findById(UUID id) {
    UUID tenant = TenantContext.require();
    return jdbc.sql(
            """
            SELECT id, actor_type, subject FROM platform.actor
             WHERE tenant_id = :tenant AND id = :id
            """)
        .param("tenant", tenant)
        .param("id", id)
        .query(
            (rs, i) ->
                new Actor(
                    rs.getObject("id", UUID.class),
                    ActorType.valueOf(rs.getString("actor_type")),
                    rs.getString("subject")))
        .optional();
  }

  public boolean subjectExists(String subject) {
    return findBySubject(subject).isPresent();
  }

  public void insertActor(
      UUID id, ActorType type, String subject, String displayName, UUID createdBy) {
    UUID tenant = TenantContext.require();
    jdbc.sql(
            """
            INSERT INTO platform.actor (tenant_id, id, actor_type, subject, display_name, created_by)
            VALUES (:tenant, :id, :type, :subject, :displayName, :createdBy)
            """)
        .param("tenant", tenant)
        .param("id", id)
        .param("type", type.name())
        .param("subject", subject)
        .param("displayName", displayName)
        .param("createdBy", createdBy)
        .update();
  }

  public void insertRole(UUID actorId, String role, UUID grantedBy) {
    UUID tenant = TenantContext.require();
    jdbc.sql(
            """
            INSERT INTO platform.actor_role (tenant_id, actor_id, role, granted_by)
            VALUES (:tenant, :actor, :role, :grantedBy)
            """)
        .param("tenant", tenant)
        .param("actor", actorId)
        .param("role", role)
        .param("grantedBy", grantedBy)
        .update();
  }

  public void insertSourceGrant(UUID actorId, String sourceKey, UUID grantedBy) {
    UUID tenant = TenantContext.require();
    jdbc.sql(
            """
            INSERT INTO platform.actor_grant (tenant_id, actor_id, grant_type, grant_value, granted_by)
            VALUES (:tenant, :actor, 'SOURCE_SYSTEM', :value, :grantedBy)
            """)
        .param("tenant", tenant)
        .param("actor", actorId)
        .param("value", sourceKey)
        .param("grantedBy", grantedBy)
        .update();
  }

  public List<ActorView> list(int limit) {
    UUID tenant = TenantContext.require();
    return jdbc.sql(
            """
            SELECT a.id, a.actor_type, a.subject, a.display_name,
                   COALESCE((SELECT array_agg(r.role ORDER BY r.role) FROM platform.actor_role r
                              WHERE r.tenant_id = a.tenant_id AND r.actor_id = a.id
                                AND COALESCE((SELECT e.event FROM platform.actor_role_event e
                                               WHERE e.tenant_id = r.tenant_id AND e.actor_id = r.actor_id
                                                 AND e.role = r.role ORDER BY e.id DESC LIMIT 1), 'GRANT')
                                    = 'GRANT'), '{}') AS roles,
                   COALESCE((SELECT array_agg(g.grant_value ORDER BY g.grant_value) FROM platform.actor_grant g
                              WHERE g.tenant_id = a.tenant_id AND g.actor_id = a.id), '{}') AS grants
              FROM platform.actor a
             WHERE a.tenant_id = :tenant
             ORDER BY a.created_at, a.id
             LIMIT :limit
            """)
        .param("tenant", tenant)
        .param("limit", limit)
        .query(
            (rs, i) ->
                new ActorView(
                    rs.getObject("id", UUID.class),
                    ActorType.valueOf(rs.getString("actor_type")),
                    rs.getString("subject"),
                    rs.getString("display_name"),
                    List.of((String[]) rs.getArray("roles").getArray()),
                    List.of((String[]) rs.getArray("grants").getArray())))
        .list();
  }

  /** True when the actor's latest status event is SUSPENDED (V026). */
  public boolean isSuspended(UUID actorId) {
    UUID tenant = TenantContext.require();
    return jdbc.sql(
            """
            SELECT status FROM platform.actor_status_event
             WHERE tenant_id = :tenant AND actor_id = :actor ORDER BY id DESC LIMIT 1
            """)
        .param("tenant", tenant)
        .param("actor", actorId)
        .query((rs, i) -> rs.getString(1))
        .optional()
        .map("SUSPENDED"::equals)
        .orElse(false);
  }

  /** Records a suspension or reactivation; history is never rewritten. */
  public void insertStatusEvent(UUID actorId, String status, String reason, UUID recordedBy) {
    UUID tenant = TenantContext.require();
    jdbc.sql(
            """
            INSERT INTO platform.actor_status_event (tenant_id, actor_id, status, reason, recorded_by)
            VALUES (:tenant, :actor, :status, :reason, :by)
            """)
        .param("tenant", tenant)
        .param("actor", actorId)
        .param("status", status)
        .param("reason", reason)
        .param("by", recordedBy)
        .update();
  }

  /** Every role ever granted to the actor (the append-only grant rows). */
  public java.util.Set<String> grantedRoles(UUID actorId) {
    UUID tenant = TenantContext.require();
    return new java.util.TreeSet<>(
        jdbc.sql(
                "SELECT role FROM platform.actor_role WHERE tenant_id = :tenant AND actor_id = :actor")
            .param("tenant", tenant)
            .param("actor", actorId)
            .query((rs, i) -> rs.getString(1))
            .list());
  }

  /** The roles currently in effect: granted and not revoked by a later event. */
  public java.util.Set<String> effectiveRoles(UUID actorId) {
    UUID tenant = TenantContext.require();
    return new java.util.TreeSet<>(
        jdbc.sql(
                """
                SELECT r.role FROM platform.actor_role r
                 WHERE r.tenant_id = :tenant AND r.actor_id = :actor
                   AND COALESCE((SELECT e.event FROM platform.actor_role_event e
                                  WHERE e.tenant_id = r.tenant_id AND e.actor_id = r.actor_id
                                    AND e.role = r.role ORDER BY e.id DESC LIMIT 1), 'GRANT') = 'GRANT'
                """)
            .param("tenant", tenant)
            .param("actor", actorId)
            .query((rs, i) -> rs.getString(1))
            .list());
  }

  /**
   * Records a GRANT (re-grant of a revoked role) or a REVOKE; the grant row itself is never
   * deleted.
   */
  public void insertRoleEvent(
      UUID actorId, String role, String event, String reason, UUID recordedBy) {
    UUID tenant = TenantContext.require();
    jdbc.sql(
            """
            INSERT INTO platform.actor_role_event (tenant_id, actor_id, role, event, reason, recorded_by)
            VALUES (:tenant, :actor, :role, :event, :reason, :by)
            """)
        .param("tenant", tenant)
        .param("actor", actorId)
        .param("role", role)
        .param("event", event)
        .param("reason", reason)
        .param("by", recordedBy)
        .update();
  }
}
