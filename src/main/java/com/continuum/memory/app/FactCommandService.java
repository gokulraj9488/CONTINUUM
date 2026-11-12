package com.continuum.memory.app;

import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.Cardinality;
import com.continuum.memory.domain.Confidence;
import com.continuum.memory.domain.FactContentHash;
import com.continuum.memory.domain.FactKind;
import com.continuum.memory.domain.PrecedenceRule;
import com.continuum.memory.domain.PredicateDef;
import com.continuum.memory.domain.SourceRelationship;
import com.continuum.memory.domain.TimePrecision;
import com.continuum.memory.domain.ValidPeriod;
import com.continuum.memory.persistence.EntityRepository;
import com.continuum.memory.persistence.FactRepository;
import com.continuum.memory.persistence.PredicateRepository;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.authz.AuthzContext;
import com.continuum.platform.authz.Decision;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.outbox.OutboxPublisher;
import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.time.TimeSupport;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * The only write path for facts (WP6). Every fact is appended, never edited:
 *
 * <ol>
 *   <li>the actor is authorised for the basis and, for observed facts, for the named source system;
 *   <li>the predicate, entity types, value, valid period, source and references are validated;
 *   <li>a repeated source event (same source relationship and idempotency key) is recognised and
 *       ignored;
 *   <li>the new fact is inserted with full provenance;
 *   <li>overlapping existing facts are superseded or preserved according to {@link PrecedenceRule};
 *   <li>an outbox event announces supersession in the same transaction; one audit record is
 *       written.
 * </ol>
 */
@Service
public class FactCommandService {

  private static final Pattern SOURCE_KEY = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,62}$");

  public record RecordFactCommand(
      UUID entityId,
      String predicate,
      UUID objectEntityId,
      Object value,
      Instant validFrom,
      Instant validTo,
      Basis basis,
      Confidence confidence,
      TimePrecision timePrecision,
      String sourceSystemKey,
      String sourceRecordRef,
      String idempotencyKey,
      List<UUID> evidenceIds,
      List<UUID> dependsOnFactIds) {}

  public record RecordFactResult(
      UUID factId,
      boolean duplicate,
      List<UUID> supersededFactIds,
      List<UUID> conflictingFactIds,
      String authorisationRef,
      Instant recordedAt) {}

  private final CommandRunner runner;
  private final AuthorisationService authorisation;
  private final EntityRepository entities;
  private final PredicateRepository predicates;
  private final FactRepository facts;
  private final ValueCodec valueCodec;
  private final OutboxPublisher outbox;
  private final Clock clock;

  public FactCommandService(
      CommandRunner runner,
      AuthorisationService authorisation,
      EntityRepository entities,
      PredicateRepository predicates,
      FactRepository facts,
      ValueCodec valueCodec,
      OutboxPublisher outbox,
      Clock clock) {
    this.runner = runner;
    this.authorisation = authorisation;
    this.entities = entities;
    this.predicates = predicates;
    this.facts = facts;
    this.valueCodec = valueCodec;
    this.outbox = outbox;
    this.clock = clock;
  }

  public RecordFactResult record(CommandContext ctx, RecordFactCommand cmd) {
    return runner.execute(ctx, "memory.fact.record", scope -> doRecord(ctx, cmd, scope));
  }

  /**
   * Records a fact inside a command that is already running (an outbox handler or another service's
   * command), so the fact commits atomically with that command. {@code ctx} names the actor the
   * fact is attributed to and authorised for; the caller's runner writes the audit record.
   */
  public RecordFactResult recordWithinCommand(
      CommandContext ctx, RecordFactCommand cmd, CommandScope scope) {
    return doRecord(ctx, cmd, scope);
  }

  private RecordFactResult doRecord(CommandContext ctx, RecordFactCommand cmd, CommandScope scope) {
    UUID tenant = TenantContext.require();
    if (cmd.basis() == null) {
      throw new ValidationException("BASIS_REQUIRED", "basis is required");
    }
    Basis basis = cmd.basis();
    String sourceKey = sourceKeyFor(basis, cmd.sourceSystemKey());
    scope.detail("basis", basis);
    scope.detail("sourceSystemKey", sourceKey);

    // 1. Authorisation: basis and source identity are part of the decision (observed facts need a
    // source grant).
    Decision decision =
        authorisation.require(
            ctx, Action.FACT_WRITE, AuthzContext.forFactWrite(basis.name(), sourceKey));

    // 2. Validation.
    if (cmd.entityId() == null) {
      throw new ValidationException("ENTITY_REQUIRED", "entityId is required");
    }
    var subject =
        entities.find(cmd.entityId()).orElseThrow(() -> new NotFoundException("Entity not found"));
    var object =
        cmd.objectEntityId() == null
            ? null
            : entities
                .find(cmd.objectEntityId())
                .orElseThrow(() -> new NotFoundException("Related entity not found"));
    if (cmd.predicate() == null || cmd.predicate().isBlank()) {
      throw new ValidationException("PREDICATE_REQUIRED", "predicate is required");
    }
    PredicateDef def =
        predicates
            .find(cmd.predicate(), subject.type(), object == null ? null : object.type())
            .orElseThrow(
                () ->
                    new ValidationException(
                        "PREDICATE_UNKNOWN",
                        "Predicate '"
                            + cmd.predicate()
                            + "' is not defined for subject type "
                            + subject.type()
                            + (object == null ? "" : " and object type " + object.type())));
    String valueJson;
    if (def.kind() == FactKind.ATTRIBUTE) {
      valueJson = valueCodec.normalise(def.valueType(), cmd.value());
    } else {
      if (cmd.value() != null) {
        throw new ValidationException("VALUE_NOT_ALLOWED", "Relationship facts carry no value");
      }
      valueJson = null;
    }
    ValidPeriod period = new ValidPeriod(cmd.validFrom(), cmd.validTo());
    Confidence confidence = cmd.confidence() == null ? Confidence.CERTAIN : cmd.confidence();
    TimePrecision precision =
        cmd.timePrecision() == null ? TimePrecision.INSTANT : cmd.timePrecision();
    String idempotencyKey = cmd.idempotencyKey();
    if (idempotencyKey != null && (idempotencyKey.isBlank() || idempotencyKey.length() > 200)) {
      throw new ValidationException(
          "IDEMPOTENCY_KEY_INVALID", "idempotencyKey must be 1 to 200 characters");
    }
    String sourceRef = cmd.sourceRecordRef();
    if (sourceRef != null && (sourceRef.isBlank() || sourceRef.length() > 500)) {
      throw new ValidationException(
          "SOURCE_REF_INVALID", "sourceRecordRef must be 1 to 500 characters");
    }
    Set<UUID> evidenceIds =
        new LinkedHashSet<>(cmd.evidenceIds() == null ? List.of() : cmd.evidenceIds());
    Set<UUID> dependsOn =
        new LinkedHashSet<>(cmd.dependsOnFactIds() == null ? List.of() : cmd.dependsOnFactIds());
    if (!dependsOn.isEmpty() && basis != Basis.DERIVED && basis != Basis.INFERRED) {
      throw new ValidationException(
          "DEPENDENCY_NOT_ALLOWED",
          "Only DERIVED or INFERRED facts (conclusions) can declare dependencies");
    }
    if (facts.countExistingEvidence(evidenceIds) != evidenceIds.size()) {
      throw new ValidationException(
          "EVIDENCE_NOT_FOUND", "One or more evidence references do not exist");
    }
    if (facts.countExisting(dependsOn) != dependsOn.size()) {
      throw new ValidationException(
          "DEPENDENCY_NOT_FOUND", "One or more dependency facts do not exist");
    }

    String sourceRelationship = SourceRelationship.of(basis, sourceKey, ctx.actor().id());
    byte[] contentHash =
        FactContentHash.compute(
            tenant,
            subject.id(),
            def.predicate(),
            object == null ? null : object.id(),
            valueJson,
            period,
            basis,
            sourceKey,
            sourceRef,
            confidence,
            precision);

    // 3. Idempotency: a repeated source event is safe.
    if (idempotencyKey != null) {
      facts.lockIdempotency(sourceRelationship, idempotencyKey);
      var existing = facts.findByIdempotency(sourceRelationship, idempotencyKey);
      if (existing.isPresent()) {
        if (!java.util.Arrays.equals(existing.get().contentHash(), contentHash)) {
          throw new ConflictException(
              "IDEMPOTENCY_KEY_REUSED",
              "The idempotency key was already used for different content");
        }
        var original = facts.findById(existing.get().factId()).orElseThrow();
        scope.outcome(AuditOutcome.DUPLICATE);
        scope.detail("factId", original.factId());
        return new RecordFactResult(
            original.factId(),
            true,
            List.of(),
            List.of(),
            original.authorisationRef(),
            original.recordedAt());
      }
    }

    // 4. Serialise writers of the same (subject, predicate), then append the fact.
    facts.lockKey(subject.id(), def.predicate());
    Instant recordedAt = TimeSupport.now(clock);
    UUID factId = UUID.randomUUID();
    facts.insert(
        new FactRepository.NewFact(
            factId,
            def.kind(),
            subject.id(),
            subject.type(),
            def.predicate(),
            object == null ? null : object.id(),
            object == null ? null : object.type(),
            valueJson,
            period,
            recordedAt,
            basis,
            confidence,
            precision,
            sourceKey,
            sourceRelationship,
            sourceRef,
            idempotencyKey,
            ctx.actor().id(),
            ctx.actor().type(),
            decision.policyRef(),
            scope.commandId(),
            contentHash));
    for (UUID evidenceId : evidenceIds) {
      facts.linkEvidence(factId, evidenceId);
    }
    for (UUID input : dependsOn) {
      facts.insertDependency(factId, input, recordedAt);
    }

    // 5. Precedence: supersede or preserve every overlapping existing fact of the same key.
    String signatureJson = def.kind() == FactKind.ATTRIBUTE ? valueJson : "\"" + object.id() + "\"";
    UUID objectKey = def.cardinality() == Cardinality.MANY && object != null ? object.id() : null;
    List<FactRepository.Candidate> candidates =
        facts.overlappingCandidates(
            subject.id(), def.predicate(), objectKey, factId, period, signatureJson);
    Set<UUID> superseded = new LinkedHashSet<>();
    Set<UUID> conflicting = new LinkedHashSet<>();
    for (FactRepository.Candidate c : candidates) {
      boolean sameSource = c.sourceRelationship().equals(sourceRelationship);
      PrecedenceRule.Outcome outcome = PrecedenceRule.decide(basis, c.basis(), sameSource);
      if (outcome.supersedes()) {
        facts.insertSupersession(
            c.factId(),
            factId,
            c.overlapFrom(),
            c.overlapTo(),
            outcome.code(),
            recordedAt,
            ctx.actor().id(),
            decision.policyRef(),
            scope.commandId());
        superseded.add(c.factId());
      } else if (c.differs() && !c.erased()) {
        facts.insertConflict(
            c.factId(),
            factId,
            c.overlapFrom(),
            c.overlapTo(),
            outcome.code(),
            recordedAt,
            scope.commandId());
        conflicting.add(c.factId());
      }
    }

    // 6. Announce supersession atomically with the write.
    if (!superseded.isEmpty()) {
      outbox.publish(
          ctx,
          "fact",
          factId.toString(),
          "memory.fact.superseded",
          subject.id().toString(),
          Map.of(
              "supersedingFactId", factId.toString(), "supersededFactIds", toStrings(superseded)));
    }

    // 7. Announce every new fact (change detection starts here), atomically with the write.
    Map<String, Object> recorded = new java.util.LinkedHashMap<>();
    recorded.put("factId", factId.toString());
    recorded.put("entityId", subject.id().toString());
    recorded.put("predicate", def.predicate());
    if (object != null) {
      recorded.put("objectEntityId", object.id().toString());
    }
    recorded.put("basis", basis.name());
    recorded.put("validFrom", period.from().toString());
    recorded.put("recordedAt", recordedAt.toString());
    outbox.publish(
        ctx, "fact", factId.toString(), "memory.fact.recorded", subject.id().toString(), recorded);

    scope.detail("factId", factId);
    scope.detail("entityId", subject.id());
    scope.detail("predicate", def.predicate());
    scope.detail("authorisationRef", decision.policyRef());
    scope.detail("contentHash", HexFormat.of().formatHex(contentHash));
    scope.detail("supersededFactIds", new ArrayList<>(superseded));
    scope.detail("conflictingFactIds", new ArrayList<>(conflicting));
    scope.detail("evidenceCount", evidenceIds.size());
    scope.detail("dependencyCount", dependsOn.size());
    return new RecordFactResult(
        factId,
        false,
        new ArrayList<>(superseded),
        new ArrayList<>(conflicting),
        decision.policyRef(),
        recordedAt);
  }

  /** The source key a fact is attributed to. Only observed facts name a real source system. */
  private static String sourceKeyFor(Basis basis, String requested) {
    return switch (basis) {
      case ASSERTED -> {
        if (requested != null && !SourceRelationship.MANUAL.equals(requested)) {
          throw new ValidationException(
              "SOURCE_KEY_NOT_ALLOWED",
              "Asserted facts are attributed to 'manual', not to a source system");
        }
        yield SourceRelationship.MANUAL;
      }
      case DERIVED -> SourceRelationship.DERIVATION;
      case INFERRED -> SourceRelationship.INFERENCE;
      case OBSERVED -> {
        if (requested == null || !SOURCE_KEY.matcher(requested).matches()) {
          throw new ValidationException(
              "SOURCE_KEY_REQUIRED", "Observed facts require a valid sourceSystemKey");
        }
        yield requested;
      }
    };
  }

  private static List<String> toStrings(Set<UUID> ids) {
    return ids.stream().map(UUID::toString).toList();
  }
}
