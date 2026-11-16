package com.continuum.platform.outbox;

import com.continuum.platform.authz.Action;
import com.continuum.platform.command.CommandScope;

/**
 * Consumes one event type. The worker runs {@link #handle} inside a tenant transaction as the
 * tenant's internal system actor, authorised under {@link #requiredAction()}, after recording the
 * event as processed in the same transaction. Handlers must therefore be safe to skip on
 * redelivery, and need not de-duplicate themselves.
 *
 * <p>Exactly one handler may be registered per event type.
 */
public interface OutboxHandler {

  /** Stable consumer name used for idempotency records. */
  String consumer();

  String eventType();

  /** Audit command type recorded for each processed event. */
  String commandType();

  Action requiredAction();

  void handle(OutboxEvent event, CommandScope scope);

  /**
   * Handlers that need to act as the internal system actor (read memory, write derived facts)
   * override this variant. The default ignores the context.
   */
  default void handle(
      OutboxEvent event, CommandScope scope, com.continuum.platform.actor.CommandContext ctx) {
    handle(event, scope);
  }

  /**
   * The SYSTEM actor the handler runs as. The default is the tenant's internal process actor; a
   * handler that must be attributable to a different named system process (the AI actor, SEC-54)
   * declares its subject here. The actor must exist in every tenant.
   */
  default String actorSubject() {
    return OutboxWorker.SYSTEM_SUBJECT;
  }
}
