package com.continuum.memory.app;

import com.continuum.memory.persistence.EntityRepository;
import com.continuum.memory.persistence.PredicateRepository;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Creates and reads identity-only entities. Descriptive state is recorded as facts, never on the
 * entity.
 */
@Service
public class EntityService {

  public record EntityView(UUID id, String type, Instant createdAt) {}

  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final EntityRepository entities;
  private final PredicateRepository predicates;
  private final Clock clock;

  public EntityService(
      CommandRunner runner,
      TenantTransactions transactions,
      AuthorisationService authorisation,
      EntityRepository entities,
      PredicateRepository predicates,
      Clock clock) {
    this.runner = runner;
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.entities = entities;
    this.predicates = predicates;
    this.clock = clock;
  }

  /**
   * Creates an entity. A caller-supplied id makes creation idempotent: repeating the same id and
   * type is recognised as a duplicate; the same id with a different type is a conflict.
   */
  public EntityView create(CommandContext ctx, String type, UUID requestedId) {
    return runner.execute(
        ctx, "memory.entity.create", scope -> createWithinCommand(ctx, type, requestedId, scope));
  }

  /** Creates (or recognises) an entity inside a command that is already running. */
  public EntityView createWithinCommand(
      CommandContext ctx, String type, UUID requestedId, CommandScope scope) {
    authorisation.require(ctx, Action.ENTITY_CREATE);
    if (type == null || !predicates.entityTypeExists(type)) {
      throw new ValidationException("ENTITY_TYPE_UNKNOWN", "Unknown entity type");
    }
    UUID id = requestedId != null ? requestedId : UUID.randomUUID();
    Instant now = TimeSupport.now(clock);
    scope.detail("entityId", id);
    scope.detail("entityType", type);
    boolean inserted = entities.insertIfAbsent(id, type, now, ctx.actor().id(), scope.commandId());
    var row = entities.find(id).orElseThrow();
    if (!inserted) {
      if (!row.type().equals(type)) {
        throw new ConflictException(
            "ENTITY_ID_IN_USE", "The entity id is already used by another type");
      }
      scope.outcome(AuditOutcome.DUPLICATE);
    }
    return new EntityView(row.id(), row.type(), row.createdAt());
  }

  public EntityView get(CommandContext ctx, UUID id) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ENTITY_READ);
          var row = entities.find(id).orElseThrow(() -> new NotFoundException("Entity not found"));
          return new EntityView(row.id(), row.type(), row.createdAt());
        });
  }
}
