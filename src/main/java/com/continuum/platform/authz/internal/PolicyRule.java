package com.continuum.platform.authz.internal;

import java.util.Set;

/** One rule of a tenant's policy, as stored. Role {@code *} matches every actor. */
public record PolicyRule(
    int ruleNo, String role, String action, Effect effect, Condition condition) {

  public enum Effect {
    ALLOW,
    DENY
  }

  /**
   * Conditions use a deliberately small, closed vocabulary so every decision is deterministic and testable.
   * An empty set means "no restriction on that attribute".
   */
  public record Condition(Set<String> basis, Set<String> actorTypes, boolean requireSourceGrant) {

    public static final Condition NONE = new Condition(Set.of(), Set.of(), false);
  }
}
