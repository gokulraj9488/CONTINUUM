package com.continuum.memory.persistence;

import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.time.TimeSupport;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Explicit SQL for the entity registry. Entities carry identity only; everything descriptive is a
 * fact.
 */
@Repository
public class EntityRepository {

  public record EntityRow(UUID id, String type, Instant createdAt, UUID createdBy) {}

  private final JdbcClient jdbc;

  public EntityRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Inserts the entity unless one with the same id exists. Returns true when a row was inserted.
   */
  public boolean insertIfAbsent(
      UUID id, String type, Instant createdAt, UUID createdBy, UUID commandId) {
    int n =
        jdbc.sql(
                """
                INSERT INTO memory.entity (tenant_id, id, entity_type, created_at, created_by, command_id)
                VALUES (:tenant, :id, :type, :createdAt, :createdBy, :commandId)
                ON CONFLICT (tenant_id, id) DO NOTHING
                """)
            .param("tenant", TenantContext.require())
            .param("id", id)
            .param("type", type)
            .param("createdAt", TimeSupport.toDb(createdAt))
            .param("createdBy", createdBy)
            .param("commandId", commandId)
            .update();
    return n == 1;
  }

  public Optional<EntityRow> find(UUID id) {
    return jdbc.sql(
            """
            SELECT id, entity_type, created_at, created_by
              FROM memory.entity
             WHERE tenant_id = :tenant AND id = :id
            """)
        .param("tenant", TenantContext.require())
        .param("id", id)
        .query(
            (rs, i) ->
                new EntityRow(
                    rs.getObject("id", UUID.class),
                    rs.getString("entity_type"),
                    TimeSupport.fromDb(rs.getObject("created_at", java.time.OffsetDateTime.class)),
                    rs.getObject("created_by", UUID.class)))
        .optional();
  }
}
