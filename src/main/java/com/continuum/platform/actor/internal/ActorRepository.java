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
                              WHERE r.tenant_id = a.tenant_id AND r.actor_id = a.id), '{}') AS roles,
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
}
