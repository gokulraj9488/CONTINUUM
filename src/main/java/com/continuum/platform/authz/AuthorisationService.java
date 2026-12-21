package com.continuum.platform.authz;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.internal.PolicyEvaluator;
import com.continuum.platform.authz.internal.PolicyRepository;
import com.continuum.platform.error.AuthorisationDeniedException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The single authorisation decision point (D-3). Policies are data in the database; evaluation is
 * plain, deterministic Java ({@link PolicyEvaluator}). No external policy engine is used.
 *
 * <p>Roles and grants are read fresh inside the command's own tenant transaction, so a revoked or
 * added role takes effect on the next command. Must be called inside a tenant transaction.
 */
@Service
public class AuthorisationService {

  private final PolicyRepository repository;

  public AuthorisationService(PolicyRepository repository) {
    this.repository = repository;
  }

  private static final Object MEMO = new Object();

  /**
   * Decisions are remembered for the life of one database transaction only. A command asks the same
   * question many times (every read inside a handler is authorised); the policy cannot change
   * inside one transaction in a way that matters, and the next transaction asks again, so a policy
   * rollout takes effect on the next request.
   */
  @SuppressWarnings("unchecked")
  private static Map<String, Decision> memo() {
    if (!TransactionSynchronizationManager.isSynchronizationActive()) {
      return null;
    }
    Map<String, Decision> memo =
        (Map<String, Decision>) TransactionSynchronizationManager.getResource(MEMO);
    if (memo == null) {
      memo = new HashMap<>();
      TransactionSynchronizationManager.bindResource(MEMO, memo);
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
              TransactionSynchronizationManager.unbindResourceIfPossible(MEMO);
            }
          });
    }
    return memo;
  }

  public Decision decide(CommandContext ctx, Action action, AuthzContext context) {
    Map<String, Decision> memo = memo();
    String key =
        ctx.actor().id() + "|" + action.code() + "|" + context.basis() + "|" + context.sourceKey();
    if (memo != null) {
      Decision known = memo.get(key);
      if (known != null) {
        return known;
      }
    }
    Decision decision = compute(ctx, action, context);
    if (memo != null) {
      memo.put(key, decision);
    }
    return decision;
  }

  private Decision compute(CommandContext ctx, Action action, AuthzContext context) {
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

  /**
   * The decision for every one of {@code actions}, asked once. The policy, the caller's roles and
   * the caller's grants are read once and every action is evaluated against them, so the cost is
   * three queries however many actions are asked about. Asking {@link #decide} once per action
   * reads them again each time: the whole rule set (hundreds of rows) for every one of the ~90
   * actions. The decisions are the same, because the same evaluator is used.
   */
  public Map<Action, Decision> decideAll(
      CommandContext ctx, Iterable<Action> actions, AuthzContext context) {
    var policy = repository.activePolicy();
    var roles = repository.roles(ctx.actor().id());
    var grants = repository.sourceGrants(ctx.actor().id());
    Map<Action, Decision> out = new LinkedHashMap<>();
    for (Action action : actions) {
      out.put(
          action,
          PolicyEvaluator.evaluate(
              policy.version(),
              policy.rules(),
              roles,
              grants,
              ctx.actor().type(),
              action,
              context));
    }
    return out;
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
