package com.continuum.memory.app;

import com.continuum.memory.domain.ConflictView;
import com.continuum.memory.domain.FactResolver;
import com.continuum.memory.domain.FactView;
import com.continuum.memory.domain.PointInTimeView;
import com.continuum.memory.domain.StaleConclusion;
import com.continuum.memory.domain.SupersessionView;
import com.continuum.memory.persistence.EntityRepository;
import com.continuum.memory.persistence.FactRepository;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Point-in-time reconstruction (WP7). Two independent time axes:
 *
 * <ul>
 *   <li>valid time: what was true in the world at an instant;
 *   <li>known time: what CONTINUUM had recorded, and not yet superseded, at an instant.
 * </ul>
 *
 * The modes name the useful combinations. Every result states its mode and both instants so a
 * reader can never mistake "as it was" for "as we knew it".
 */
@Service
public class MemoryQueryService {

  public enum Mode {
    /** Now, as known now. */
    CURRENT,
    /** As the world was at T, using everything we know now (including what we learned later). */
    WORLD_AT,
    /** As we believed it at T about T: what an auditor means by "what did you know then". */
    KNEW_AT,
    /** Explicit valid time and explicit known time. */
    AS_OF
  }

  public record FactDetail(
      FactView fact,
      List<SupersessionView> supersessions,
      List<ConflictView> conflicts,
      List<UUID> dependsOn,
      List<UUID> evidenceIds) {}

  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final EntityRepository entities;
  private final FactRepository facts;
  private final Clock clock;

  public MemoryQueryService(
      TenantTransactions transactions,
      AuthorisationService authorisation,
      EntityRepository entities,
      FactRepository facts,
      Clock clock) {
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.entities = entities;
    this.facts = facts;
    this.clock = clock;
  }

  public PointInTimeView query(
      CommandContext ctx,
      UUID entityId,
      Mode mode,
      Instant validAtParam,
      Instant knownAtParam,
      boolean incoming) {
    Instant now = TimeSupport.now(clock);
    Instant validAt;
    Instant knownAt;
    switch (mode) {
      case CURRENT -> {
        validAt = now;
        knownAt = now;
      }
      case WORLD_AT -> {
        validAt = require(validAtParam, "validAt");
        knownAt = now;
      }
      case KNEW_AT -> {
        validAt = require(validAtParam, "validAt");
        knownAt = validAt;
      }
      case AS_OF -> {
        validAt = require(validAtParam, "validAt");
        knownAt = require(knownAtParam, "knownAt");
      }
      default -> throw new IllegalStateException("unreachable");
    }
    Instant v = validAt;
    Instant k = knownAt;
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.FACT_READ);
          entities.find(entityId).orElseThrow(() -> new NotFoundException("Entity not found"));
          List<FactView> rows = facts.pointInTime(entityId, incoming, v, k);
          FactResolver.Resolution r = FactResolver.resolve(rows, k, incoming);
          return new PointInTimeView(
              entityId, mode.name(), v, k, r.entries(), r.superseded(), r.learnedLater());
        });
  }

  /**
   * The same read as {@link #query} for a caller that already runs inside a tenant transaction (an
   * outbox handler). The caller supplies explicit valid and known times; nothing is read from the
   * clock, which is what makes rule evaluation reproducible.
   */
  public PointInTimeView queryWithinCommand(
      CommandContext ctx, UUID entityId, Instant validAt, Instant knownAt, boolean incoming) {
    return queryWithinCommand(ctx, entityId, validAt, knownAt, incoming, null);
  }

  /**
   * As above, restricted to one predicate when {@code predicate} is not null (the entries for that
   * predicate are identical to those of the unrestricted read; the superseded and learned-later
   * lists then concern only that predicate).
   */
  public PointInTimeView queryWithinCommand(
      CommandContext ctx,
      UUID entityId,
      Instant validAt,
      Instant knownAt,
      boolean incoming,
      String predicate) {
    authorisation.require(ctx, Action.FACT_READ);
    entities.find(entityId).orElseThrow(() -> new NotFoundException("Entity not found"));
    List<FactView> rows = facts.pointInTime(entityId, incoming, validAt, knownAt, predicate);
    FactResolver.Resolution r = FactResolver.resolve(rows, knownAt, incoming);
    return new PointInTimeView(
        entityId,
        Mode.AS_OF.name(),
        validAt,
        knownAt,
        r.entries(),
        r.superseded(),
        r.learnedLater());
  }

  /**
   * The next time this attribute is known to change after {@code after}, for a caller inside a
   * command.
   */
  public java.util.Optional<Instant> nextValidFromAfter(
      CommandContext ctx, UUID entityId, String predicate, Instant after) {
    authorisation.require(ctx, Action.FACT_READ);
    return facts.nextValidFromAfter(entityId, predicate, after);
  }

  public record RecordedFactRef(
      UUID factId,
      UUID subjectEntityId,
      UUID objectEntityId,
      String predicate,
      Instant recordedAt) {}

  /**
   * Facts of the given predicates recorded in [from, to), for dry-run and replay inside a command.
   */
  public List<RecordedFactRef> factsRecordedBetween(
      CommandContext ctx,
      java.util.Collection<String> predicates,
      Instant from,
      Instant to,
      int limit) {
    authorisation.require(ctx, Action.FACT_READ);
    return facts.recordedBetween(predicates, from, to, limit).stream()
        .map(
            r ->
                new RecordedFactRef(
                    r.factId(),
                    r.subjectEntityId(),
                    r.objectEntityId(),
                    r.predicate(),
                    r.recordedAt()))
        .toList();
  }

  /**
   * Every distinct personal string value of the tenant for the given {@code
   * "SUBJECT_TYPE|predicate"} keys (current and historical, erased values excluded), newest first,
   * at most {@code limit}. For redaction only: a caller inside a command that must keep personal
   * values out of text.
   */
  public List<com.continuum.memory.domain.PersonalValue> personalValuesWithinCommand(
      CommandContext ctx, java.util.Collection<String> keys, int limit) {
    authorisation.require(ctx, Action.FACT_READ);
    return facts.personalStringValues(keys, limit);
  }

  /** The type of an entity, for a caller inside a command. */
  public java.util.Optional<String> entityTypeWithinCommand(CommandContext ctx, UUID entityId) {
    authorisation.require(ctx, Action.ENTITY_READ);
    return entities.find(entityId).map(e -> e.type());
  }

  /** Evidence attached to any of the facts, for a caller inside a command. Metadata ids only. */
  public List<UUID> evidenceOfFactsWithinCommand(CommandContext ctx, List<UUID> factIds) {
    authorisation.require(ctx, Action.FACT_READ);
    java.util.LinkedHashSet<UUID> out = new java.util.LinkedHashSet<>();
    for (UUID id : factIds) {
      out.addAll(facts.evidenceOf(id));
    }
    return new java.util.ArrayList<>(out);
  }

  /** One fact by id, for a caller inside a command (read-only). */
  public java.util.Optional<FactView> factWithinCommand(CommandContext ctx, UUID factId) {
    authorisation.require(ctx, Action.FACT_READ);
    return facts.findById(factId);
  }

  public FactDetail factDetail(CommandContext ctx, UUID factId) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.FACT_READ);
          FactView fact =
              facts.findById(factId).orElseThrow(() -> new NotFoundException("Fact not found"));
          return new FactDetail(
              fact,
              facts.supersessionsInvolving(factId),
              facts.conflictsInvolving(factId),
              facts.dependencies(factId),
              facts.evidenceOf(factId));
        });
  }

  public List<StaleConclusion> staleConclusions(CommandContext ctx, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.CONCLUSION_READ);
          return facts.staleConclusions(Math.min(Math.max(limit, 1), 1_000));
        });
  }

  private static Instant require(Instant value, String name) {
    if (value == null) {
      throw new ValidationException(
          "PARAMETER_REQUIRED", "Parameter '" + name + "' is required for this mode");
    }
    return TimeSupport.truncate(value);
  }
}
