package com.continuum.platform.tenancy;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * The ids of the active tenants, for background work that must visit each tenant in turn (the
 * scheduled Entra synchronisation). {@code platform.tenant} is under forced row-level security, so
 * the application role cannot read it across tenants; this goes through a narrow SECURITY DEFINER
 * function that returns identifiers only (migration V042). What a tenant has is still read only
 * inside that tenant's own transaction.
 */
@Component
public class TenantDirectory {

  private final JdbcClient jdbc;

  public TenantDirectory(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public List<UUID> activeTenants() {
    return jdbc.sql("SELECT platform.list_active_tenants()")
        .query((rs, i) -> rs.getObject(1, UUID.class))
        .list();
  }
}
