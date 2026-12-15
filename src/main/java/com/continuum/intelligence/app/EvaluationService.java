package com.continuum.intelligence.app;

import com.continuum.integration.app.EventProvenanceService;
import com.continuum.integration.app.EventProvenanceService.EventRef;
import com.continuum.intelligence.domain.EvaluationResult;
import com.continuum.intelligence.domain.EvaluationResult.Outcome;
import com.continuum.intelligence.domain.Rule;
import com.continuum.intelligence.domain.Rule.Trigger;
import com.continuum.intelligence.domain.RuleEvaluator;
import com.continuum.intelligence.persistence.IntelligenceRepository;
import com.continuum.intelligence.persistence.IntelligenceRepository.ActiveRule;
import com.continuum.intelligence.persistence.IntelligenceRepository.EvaluationRow;
import com.continuum.memory.app.MemoryQueryService;
import com.continuum.memory.domain.ResolvedEntry;
import com.continuum.memory.resolution.EntityResolutionService;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.outbox.OutboxPublisher;
import com.continuum.platform.time.TimeSupport;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Live rule evaluation. Called from outbox handlers, so it always runs inside the caller's tenant
 * transaction and never opens one. Each evaluation reads memory at one explicit instant, is stored
 * with its inputs and hash, and is idempotent per (rule version, root, trigger).
 *
 * <p>Every stored evaluation is timed in {@code continuum.rule.evaluation} (NFR-10), tagged with
 * the rule, its outcome and the tenant, so evaluation volume, latency and outcome mix are visible
 * per rule and per tenant. Replays of an already evaluated trigger count in {@code
 * continuum.rule.evaluation.duplicates} instead.
 */
@Service
public class EvaluationService {

  public record Evaluated(UUID evaluationId, EvaluationResult result) {}

  private final MemoryQueryService queries;
  private final EntityResolutionService resolution;
  private final IntelligenceRepository repository;
  private final RuleCatalog catalog;
  private final FindingService findings;
  private final EventProvenanceService provenance;
  private final OutboxPublisher outbox;
  private final JsonMapper json;
  private final Clock clock;
  private final MeterRegistry meters;
  private final java.util.concurrent.ConcurrentHashMap<String, Rule> parsed =
      new java.util.concurrent.ConcurrentHashMap<>();

  public EvaluationService(
      MemoryQueryService queries,
      EntityResolutionService resolution,
      IntelligenceRepository repository,
      RuleCatalog catalog,
      FindingService findings,
      EventProvenanceService provenance,
      OutboxPublisher outbox,
      JsonMapper json,
      Clock clock,
      MeterRegistry meters) {
    this.queries = queries;
    this.resolution = resolution;
    this.repository = repository;
    this.catalog = catalog;
    this.findings = findings;
    this.provenance = provenance;
    this.outbox = outbox;
    this.json = json;
    this.clock = clock;
    this.meters = meters;
  }

  /** The active rules at the given time, parsed. */
  public List<ParsedRule> activeRules(Instant at) {
    List<ParsedRule> out = new ArrayList<>();
    for (ActiveRule ar : repository.activeRules(at)) {
      out.add(new ParsedRule(ar.ruleKey(), ar.version(), parse(ar.documentJson())));
    }
    return out;
  }

  public record ParsedRule(String ruleKey, int version, Rule rule) {}

  /** Rule documents are immutable, so a parsed rule can be reused for the same text. */
  private Rule parse(String documentJson) {
    if (parsed.size() > 1_000) {
      parsed.clear();
    }
    return parsed.computeIfAbsent(documentJson, catalog::parse);
  }

  /**
   * Evaluates every active rule that a newly recorded fact can affect. {@code objectEntityId} is
   * the relationship object, when the fact is a relationship.
   */
  public int onFactRecorded(
      CommandContext ctx,
      CommandScope scope,
      UUID factId,
      UUID subjectEntityId,
      UUID objectEntityId,
      String predicate) {
    Instant now = TimeSupport.now(clock);
    // Most recorded facts concern predicates no active rule listens to: do nothing for those.
    List<ParsedRule> listening =
        activeRules(now).stream()
            .filter(
                r -> r.rule().triggers().stream().anyMatch(t -> t.predicate().equals(predicate)))
            .toList();
    if (listening.isEmpty()) {
      return 0;
    }
    Optional<EventRef> event = provenance.eventOfFact(factId);
    FindingService.Trigger trigger =
        event
            .map(e -> new FindingService.Trigger("EVENT", e.eventId().toString(), e))
            .orElseGet(() -> new FindingService.Trigger("FACT", factId.toString(), null));
    int evaluated = 0;
    for (ParsedRule pr : listening) {
      Set<UUID> roots = rootsFor(ctx, pr.rule(), predicate, subjectEntityId, objectEntityId, now);
      for (UUID root : roots) {
        if (evaluate(ctx, scope, pr, root, trigger, now).isPresent()) {
          evaluated++;
        }
      }
    }
    return evaluated;
  }

  /** The proposal-decision pseudo trigger: re-evaluate rules that depend on identity review. */
  public int onMatchDecided(
      CommandContext ctx, CommandScope scope, UUID subjectEntityId, String ref) {
    Instant now = TimeSupport.now(clock);
    int evaluated = 0;
    for (ParsedRule pr : activeRules(now)) {
      boolean listens =
          pr.rule().triggers().stream().anyMatch(t -> t.predicate().equals("@match-decision"));
      if (listens
          && typeOf(ctx, subjectEntityId).filter(pr.rule().rootType()::equals).isPresent()
          && evaluate(
                  ctx,
                  scope,
                  pr,
                  subjectEntityId,
                  new FindingService.Trigger("REVIEW", ref, null),
                  now)
              .isPresent()) {
        evaluated++;
      }
    }
    return evaluated;
  }

  /** The roots a recorded fact makes the rule evaluate, as of the given instant. */
  public Set<UUID> rootsFor(
      CommandContext ctx, Rule rule, String predicate, UUID subject, UUID object, Instant at) {
    Set<UUID> roots = new LinkedHashSet<>();
    for (Trigger t : rule.triggers()) {
      if (t.predicate().equals(predicate)) {
        roots.addAll(roots(ctx, rule, t, subject, object, at));
      }
    }
    return roots;
  }

  /**
   * Evaluates without storing anything: valid and known times and the evaluation time are explicit.
   */
  public EvaluationResult evaluateAt(
      CommandContext ctx,
      Rule rule,
      UUID root,
      Instant validAt,
      Instant knownAt,
      Instant evaluationTime) {
    MemorySnapshot snap =
        new MemorySnapshot(queries, resolution, provenance, ctx, validAt, knownAt);
    return RuleEvaluator.evaluate(rule, root, snap, evaluationTime, catalog.functions());
  }

  private Set<UUID> roots(
      CommandContext ctx, Rule rule, Trigger t, UUID subject, UUID object, Instant now) {
    Set<UUID> out = new LinkedHashSet<>();
    switch (t.root().kind()) {
      case SELF -> out.add(subject);
      case OBJECT -> {
        if (object != null) {
          out.add(object);
        }
      }
      case VIA -> {
        MemorySnapshot snap = new MemorySnapshot(queries, resolution, provenance, ctx, now, now);
        boolean incoming = t.root().direction() == Rule.Direction.IN;
        for (ResolvedEntry e : snap.entries(subject, incoming, t.root().predicate())) {
          if (e.effective() != null && e.status() == ResolvedEntry.Status.RESOLVED) {
            out.add(incoming ? e.effective().subjectEntityId() : e.effective().objectEntityId());
          }
        }
      }
    }
    out.removeIf(id -> id == null || typeOf(ctx, id).filter(rule.rootType()::equals).isEmpty());
    return out;
  }

  private Optional<String> typeOf(CommandContext ctx, UUID entityId) {
    return queries.entityTypeWithinCommand(ctx, entityId);
  }

  /**
   * Evaluates one rule for one root. Empty when the trigger was already evaluated or is out of
   * effect.
   */
  public Optional<Evaluated> evaluate(
      CommandContext ctx,
      CommandScope scope,
      ParsedRule pr,
      UUID root,
      FindingService.Trigger trigger,
      Instant now) {
    Rule rule = pr.rule();
    if ((rule.effectiveFrom() != null && now.isBefore(rule.effectiveFrom()))
        || (rule.effectiveTo() != null && !now.isBefore(rule.effectiveTo()))) {
      return Optional.empty();
    }
    long started = System.nanoTime();
    MemorySnapshot snap = new MemorySnapshot(queries, resolution, provenance, ctx, now, now);
    EvaluationResult result = RuleEvaluator.evaluate(rule, root, snap, now, catalog.functions());
    long elapsed = System.nanoTime() - started;
    UUID evaluationId = UUID.randomUUID();
    boolean inserted =
        repository.insertEvaluation(
            new EvaluationRow(
                evaluationId,
                null,
                "LIVE",
                pr.ruleKey(),
                pr.version(),
                root,
                trigger.kind(),
                trigger.ref(),
                now,
                now,
                now,
                result.outcome().name(),
                result.resultHash(),
                json.writeValueAsString(result.trace()),
                result.citedFactIds()),
            now,
            scope.commandId());
    if (!inserted) {
      meters
          .counter(
              "continuum.rule.evaluation.duplicates",
              "rule",
              pr.ruleKey(),
              "tenant",
              String.valueOf(ctx.tenantId()))
          .increment();
      return Optional.empty();
    }
    Timer.builder("continuum.rule.evaluation")
        .description("Live rule evaluations: latency, volume and outcome")
        .tag("rule", pr.ruleKey())
        .tag("outcome", result.outcome().name())
        .tag("tenant", String.valueOf(ctx.tenantId()))
        .register(meters)
        .record(elapsed, java.util.concurrent.TimeUnit.NANOSECONDS);
    findings.apply(ctx, scope, pr.version(), result, evaluationId, trigger, now);
    if (result.outcome() != Outcome.MATCH
        && result.dueAt() != null
        && result.dueAt().isAfter(now)) {
      outbox.publish(
          ctx.correlationId(),
          "intelligence.rule",
          pr.ruleKey() + ":" + root,
          "intelligence.evaluation.due",
          root.toString(),
          Map.of(
              "ruleKey", pr.ruleKey(),
              "rootEntityId", root.toString(),
              "dueAt", result.dueAt().toString()),
          result.dueAt());
    }
    scope.detail("evaluationId", evaluationId);
    return Optional.of(new Evaluated(evaluationId, result));
  }
}
