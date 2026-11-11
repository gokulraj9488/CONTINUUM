package com.continuum.platform.tenancy;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Resolves a validated token (issuer plus tenant claim value) to a tenant. This runs before any
 * tenant context exists, so it goes through a narrow SECURITY DEFINER database function rather than
 * reading the mapping table.
 */
@Component
public class TenantResolver {

  private final JdbcClient jdbc;

  public TenantResolver(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public Optional<UUID> resolve(String issuer, String claimValue) {
    if (issuer == null || issuer.isBlank() || claimValue == null || claimValue.isBlank()) {
      return Optional.empty();
    }
    return jdbc.sql("SELECT platform.resolve_tenant(:issuer, :claim)")
        .param("issuer", issuer)
        .param("claim", claimValue)
        .query((rs, i) -> rs.getObject(1, UUID.class))
        .optional();
  }
}
