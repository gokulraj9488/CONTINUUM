package com.continuum.platform.tenancy;

import java.util.UUID;

/**
 * The tenant bound to the current thread for the duration of a tenant transaction. It is set and
 * cleared only by {@link TenantTransactions}. Repositories call {@link #require()} so that
 * tenant-scoped SQL can never run outside a tenant transaction (the database enforces the same rule
 * independently through row-level security).
 */
public final class TenantContext {

  private static final ThreadLocal<UUID> CURRENT = new ThreadLocal<>();

  private TenantContext() {}

  /** Returns the current tenant or fails closed with {@link MissingTenantContextException}. */
  public static UUID require() {
    UUID tenantId = CURRENT.get();
    if (tenantId == null) {
      throw new MissingTenantContextException();
    }
    return tenantId;
  }

  public static boolean isActive() {
    return CURRENT.get() != null;
  }

  static void bind(UUID tenantId) {
    CURRENT.set(tenantId);
  }

  static void clear() {
    CURRENT.remove();
  }
}
