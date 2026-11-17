package com.continuum.platform.outbox;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.command.CommandScope;
import java.util.Optional;

/**
 * A handler whose work includes a slow external call that must not run inside a database
 * transaction (D5-01): a database connection must never be held while a remote service is awaited.
 * The worker runs it in three steps.
 *
 * <ol>
 *   <li>{@link #prepare}: inside a tenant transaction, as {@link #actorSubject()}, audited as
 *       {@link #commandType()}. Returns the call to make, or empty when there is nothing to call;
 *       in that case the event is recorded as processed in the same transaction.
 *   <li>{@link #call}: outside any transaction and without a tenant context. It must not touch the
 *       database, and it must report expected failures in its result rather than throw.
 *   <li>{@link #complete}: inside a new tenant transaction, audited as {@link
 *       #completeCommandType()}. The event is recorded as processed in this transaction.
 * </ol>
 *
 * <p>Redelivery: when the worker stops between the steps (a crash, a failed completion), the event
 * is delivered again and {@link #prepare} runs again. Prepare must therefore be idempotent and must
 * itself recognise an earlier call whose outcome was never recorded (the handler, not the worker,
 * owns that state). A delivery whose event was already recorded as processed never reaches prepare.
 */
public interface TwoPhaseOutboxHandler<P, R> extends OutboxHandler {

  Optional<P> prepare(OutboxEvent event, CommandScope scope, CommandContext ctx);

  R call(P prepared);

  void complete(OutboxEvent event, P prepared, R result, CommandScope scope, CommandContext ctx);

  /** Audit command type of the completion step. */
  String completeCommandType();

  /** A two-phase handler waits on a remote service, so it runs on the external lane. */
  @Override
  default OutboxLane lane() {
    return OutboxLane.EXTERNAL;
  }

  /** Not used: the worker calls the three steps instead. */
  @Override
  default void handle(OutboxEvent event, CommandScope scope) {
    throw new UnsupportedOperationException("a two-phase handler is run through its three steps");
  }
}
