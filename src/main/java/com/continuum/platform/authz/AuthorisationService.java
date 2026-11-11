package com.continuum.platform.authz;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.internal.PolicyEvaluator;
import com.continuum.platform.authz.internal.PolicyRepository;
import com.continuum.platform.error.AuthorisationDeniedException;
import org.springframework.stereotype.Service;

/**
 * The single authorisation decision point (D-3). Policies are data in the database; evaluation is plain,
 * deterministic Java ({@link PolicyEvaluator}). No external policy engine is used.
 *
 * <p>Roles and grants are read fresh inside the command's own tenant transaction, so a revoked or added role
 * takes effect on the next command. Must be called inside a tenant transaction.
 */
@Service
public class AuthorisationService {

  private final PolicyRepository repository;

  public AuthorisationService(PolicyRepository repository) {
    this.repository = repository;
  }

  public Decision decide(CommandContext ctx, Action action, AuthzContext context) {
    var policy = repository.activePolicy();
    return PolicyEvaluator.evaluate(
        policy.version(),
        policy.rules(),
        repository.roles(ctx.actor().id()),
        repository.sourceGrants(ctx.actor().id()),
        ctx.actor().type(),
        action,
        context);
  }

  /** Returns the allowing decision, or throws {@link AuthorisationDeniedException}. */
  public Decision require(CommandContext ctx, Action action, AuthzContext context) {
    Decision decision = decide(ctx, action, context);
    if (!decision.allowed()) {
      throw new AuthorisationDeniedException(action.code(), decision.reason());
    }
    return decision;
  }

  public Decision require(CommandContext ctx, Action action) {
    return require(ctx, action, AuthzContext.NONE);
  }
}
