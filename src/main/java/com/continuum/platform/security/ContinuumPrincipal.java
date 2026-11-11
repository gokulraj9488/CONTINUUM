package com.continuum.platform.security;

import com.continuum.platform.actor.Actor;
import com.continuum.platform.actor.CommandContext;
import java.util.UUID;

/**
 * The authenticated caller: a validated token resolved to one tenant and one actor in that tenant. It carries
 * identifiers only. Roles are not cached here; they are read from policy data inside each command.
 */
public record ContinuumPrincipal(UUID tenantId, Actor actor) {

  public CommandContext toContext(String correlationId) {
    return new CommandContext(tenantId, actor, correlationId);
  }
}
