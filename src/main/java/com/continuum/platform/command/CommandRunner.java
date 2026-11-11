package com.continuum.platform.command;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.audit.AuditService;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Executes a command in one tenant transaction and writes exactly one audit record for it.
 *
 * <ul>
 *   <li>On success the audit record is written inside the same transaction, so it commits
 *       atomically with the command's effects.
 *   <li>On denial, rejection or failure the command's transaction is rolled back and a record with
 *       outcome DENIED, REJECTED or FAILED is written in a fresh transaction, so refused and failed
 *       commands are still audited and leave no partial effects.
 * </ul>
 *
 * Nothing but identifiers, counts, codes and exception class names is recorded for failures.
 */
@Component
public class CommandRunner {

  private static final Logger log = LoggerFactory.getLogger(CommandRunner.class);

  private final TenantTransactions transactions;
  private final AuditService audit;

  public CommandRunner(TenantTransactions transactions, AuditService audit) {
    this.transactions = transactions;
    this.audit = audit;
  }

  public <T> T execute(CommandContext ctx, String commandType, Function<CommandScope, T> body) {
    CommandScope scope = new CommandScope();
    try {
      return transactions.execute(
          ctx.tenantId(),
          () -> {
            T result = body.apply(scope);
            audit.append(ctx, commandType, scope.outcome(), scope.commandId(), scope.details());
            return result;
          });
    } catch (AuthorisationDeniedException e) {
      Map<String, Object> extra = new LinkedHashMap<>();
      extra.put("action", e.action());
      extra.put("reason", e.reason());
      recordFailure(ctx, commandType, scope, AuditOutcome.DENIED, extra);
      throw e;
    } catch (ValidationException | ConflictException e) {
      String code = e instanceof ValidationException v ? v.code() : ((ConflictException) e).code();
      recordFailure(ctx, commandType, scope, AuditOutcome.REJECTED, Map.of("code", code));
      throw e;
    } catch (NotFoundException e) {
      recordFailure(ctx, commandType, scope, AuditOutcome.REJECTED, Map.of("code", "NOT_FOUND"));
      throw e;
    } catch (RuntimeException e) {
      recordFailure(
          ctx,
          commandType,
          scope,
          AuditOutcome.FAILED,
          Map.of("error", e.getClass().getSimpleName()));
      throw e;
    }
  }

  private void recordFailure(
      CommandContext ctx,
      String commandType,
      CommandScope scope,
      AuditOutcome outcome,
      Map<String, Object> extra) {
    try {
      transactions.executeVoid(
          ctx.tenantId(),
          () -> {
            Map<String, Object> details = new LinkedHashMap<>(scope.details());
            details.putAll(extra);
            audit.append(ctx, commandType, outcome, scope.commandId(), details);
          });
    } catch (RuntimeException auditFailure) {
      // The original failure is rethrown by the caller; an audit-write failure must not mask it.
      log.error(
          "Could not record {} audit record for command {} (tenant {}): {}",
          outcome,
          commandType,
          ctx.tenantId(),
          auditFailure.getClass().getSimpleName());
    }
  }
}
