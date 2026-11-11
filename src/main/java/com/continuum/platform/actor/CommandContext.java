package com.continuum.platform.actor;

import java.util.UUID;

/**
 * Who is doing what, for which tenant, and under which correlation id. Passed explicitly to every
 * command so that tenant and actor are never ambient state inside application services.
 */
public record CommandContext(UUID tenantId, Actor actor, String correlationId) {

  public CommandContext {
    if (tenantId == null || actor == null) {
      throw new IllegalArgumentException("tenant and actor are required");
    }
  }
}
