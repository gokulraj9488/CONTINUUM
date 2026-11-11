package com.continuum.platform.authz.internal;

import com.continuum.platform.actor.ActorType;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthzContext;
import com.continuum.platform.authz.Decision;
import java.util.List;
import java.util.Set;

/**
 * Pure, deterministic policy evaluation. No I/O, no clock, no randomness.
 *
 * <ol>
 *   <li>A rule applies when its action matches, its role is {@code *} or held by the actor, and
 *       every condition it states is satisfied by the request.
 *   <li>Any applicable DENY rule denies (DENY overrides ALLOW).
 *   <li>Otherwise the lowest-numbered applicable ALLOW rule allows.
 *   <li>Otherwise the request is denied (default deny).
 * </ol>
 */
public final class PolicyEvaluator {

  private PolicyEvaluator() {}

  public static Decision evaluate(
      int policyVersion,
      List<PolicyRule> rules,
      Set<String> actorRoles,
      Set<String> sourceGrants,
      ActorType actorType,
      Action action,
      AuthzContext context) {
    PolicyRule firstAllow = null;
    for (PolicyRule rule : rules) {
      if (!rule.action().equals(action.code())) {
        continue;
      }
      if (!"*".equals(rule.role()) && !actorRoles.contains(rule.role())) {
        continue;
      }
      if (!conditionHolds(rule.condition(), sourceGrants, actorType, context)) {
        continue;
      }
      if (rule.effect() == PolicyRule.Effect.DENY) {
        return Decision.deny(
            "explicit deny by policy v" + policyVersion + " rule " + rule.ruleNo());
      }
      if (firstAllow == null || rule.ruleNo() < firstAllow.ruleNo()) {
        firstAllow = rule;
      }
    }
    if (firstAllow != null) {
      return Decision.allow("v" + policyVersion + ":r" + firstAllow.ruleNo());
    }
    return Decision.deny("no applicable allow rule in policy v" + policyVersion);
  }

  static boolean conditionHolds(
      PolicyRule.Condition c, Set<String> sourceGrants, ActorType actorType, AuthzContext ctx) {
    if (!c.basis().isEmpty() && (ctx.basis() == null || !c.basis().contains(ctx.basis()))) {
      return false;
    }
    if (!c.actorTypes().isEmpty() && !c.actorTypes().contains(actorType.name())) {
      return false;
    }
    if (c.requireSourceGrant()
        && (ctx.sourceKey() == null || !sourceGrants.contains(ctx.sourceKey()))) {
      return false;
    }
    return true;
  }
}
