package com.continuum.intelligence.app;

import com.continuum.intelligence.app.EvaluationService.ParsedRule;
import com.continuum.intelligence.persistence.IntelligenceRepository;
import com.continuum.intelligence.persistence.IntelligenceRepository.FindingRow;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.outbox.OutboxEvent;
import com.continuum.platform.outbox.OutboxHandler;
import com.continuum.platform.time.TimeSupport;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The outbox handlers that drive change intelligence. Each runs as the internal system actor inside
 * one tenant transaction, is idempotent through the worker's processed-event record and the
 * evaluation's own idempotency, and writes nothing outside the intelligence and memory models.
 */
public final class IntelligenceHandlers {

  private IntelligenceHandlers() {}

  /** A new fact may change what an active rule concludes. */
  @Component
  public static class FactRecorded implements OutboxHandler {
    private final EvaluationService evaluation;
    private final JsonMapper json;

    public FactRecorded(EvaluationService evaluation, JsonMapper json) {
      this.evaluation = evaluation;
      this.json = json;
    }

    @Override
    public String consumer() {
      return "intelligence.fact-recorded";
    }

    @Override
    public String eventType() {
      return "memory.fact.recorded";
    }

    @Override
    public String commandType() {
      return "intelligence.fact.recorded";
    }

    @Override
    public Action requiredAction() {
      return Action.RULE_EVALUATE;
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope) {
      throw new UnsupportedOperationException("needs the command context");
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope, CommandContext ctx) {
      JsonNode p = json.readTree(event.payloadJson());
      UUID object =
          p.has("objectEntityId") ? UUID.fromString(p.get("objectEntityId").asString()) : null;
      int n =
          evaluation.onFactRecorded(
              ctx,
              scope,
              UUID.fromString(p.get("factId").asString()),
              UUID.fromString(p.get("entityId").asString()),
              object,
              p.get("predicate").asString());
      scope.detail("evaluations", n);
    }
  }

  /**
   * A supporting fact of a finding's conclusion was superseded: record that the finding is stale,
   * then reassess it against the current state.
   */
  @Component
  public static class ConclusionFlagged implements OutboxHandler {
    private final IntelligenceRepository repository;
    private final FindingService findings;
    private final EvaluationService evaluation;
    private final JsonMapper json;
    private final Clock clock;

    public ConclusionFlagged(
        IntelligenceRepository repository,
        FindingService findings,
        EvaluationService evaluation,
        JsonMapper json,
        Clock clock) {
      this.repository = repository;
      this.findings = findings;
      this.evaluation = evaluation;
      this.json = json;
      this.clock = clock;
    }

    @Override
    public String consumer() {
      return "intelligence.conclusion-flagged";
    }

    @Override
    public String eventType() {
      return "memory.conclusion.flagged";
    }

    @Override
    public String commandType() {
      return "intelligence.finding.reassess";
    }

    @Override
    public Action requiredAction() {
      return Action.RULE_EVALUATE;
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope) {
      throw new UnsupportedOperationException("needs the command context");
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope, CommandContext ctx) {
      JsonNode p = json.readTree(event.payloadJson());
      UUID cause = UUID.fromString(p.get("causeFactId").asString());
      Instant now = TimeSupport.now(clock);
      List<ParsedRule> active = evaluation.activeRules(now);
      int reassessed = 0;
      for (JsonNode id : p.get("conclusionFactIds")) {
        UUID conclusion = UUID.fromString(id.asString());
        Optional<UUID> findingId = repository.findingOfConclusion(conclusion);
        if (findingId.isEmpty()) {
          continue;
        }
        FindingRow finding = repository.findFinding(findingId.get()).orElseThrow();
        // Reassess against the current state. Only when no active rule can do that is the finding
        // recorded as stale and pending, so a reassessable change does not add a transient version.
        Optional<ParsedRule> rule =
            active.stream().filter(r -> r.ruleKey().equals(finding.ruleKey())).findFirst();
        if (rule.isPresent()) {
          evaluation.evaluate(
              ctx,
              scope,
              rule.get(),
              finding.rootEntityId(),
              new FindingService.Trigger("REASSESSMENT", conclusion + ":" + cause, null),
              now);
        } else {
          findings.markStale(ctx, scope, finding.findingId(), cause, now);
        }
        reassessed++;
      }
      scope.detail("findingsReassessed", reassessed);
    }
  }

  /** A time condition (grace period, contract end) has come due. */
  @Component
  public static class EvaluationDue implements OutboxHandler {
    private final EvaluationService evaluation;
    private final JsonMapper json;
    private final Clock clock;

    public EvaluationDue(EvaluationService evaluation, JsonMapper json, Clock clock) {
      this.evaluation = evaluation;
      this.json = json;
      this.clock = clock;
    }

    @Override
    public String consumer() {
      return "intelligence.evaluation-due";
    }

    @Override
    public String eventType() {
      return "intelligence.evaluation.due";
    }

    @Override
    public String commandType() {
      return "intelligence.evaluation.due";
    }

    @Override
    public Action requiredAction() {
      return Action.RULE_EVALUATE;
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope) {
      throw new UnsupportedOperationException("needs the command context");
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope, CommandContext ctx) {
      JsonNode p = json.readTree(event.payloadJson());
      String key = p.get("ruleKey").asString();
      UUID root = UUID.fromString(p.get("rootEntityId").asString());
      String dueAt = p.get("dueAt").asString();
      Instant now = TimeSupport.now(clock);
      evaluation.activeRules(now).stream()
          .filter(r -> r.ruleKey().equals(key))
          .findFirst()
          .ifPresent(
              rule ->
                  evaluation.evaluate(
                      ctx,
                      scope,
                      rule,
                      root,
                      new FindingService.Trigger("DUE", "due:" + dueAt, null),
                      now));
      scope.detail("ruleKey", key);
    }
  }

  /** A person confirmed or rejected a proposed identity match. */
  @Component
  public static class MatchDecided implements OutboxHandler {
    private final EvaluationService evaluation;
    private final JsonMapper json;

    public MatchDecided(EvaluationService evaluation, JsonMapper json) {
      this.evaluation = evaluation;
      this.json = json;
    }

    @Override
    public String consumer() {
      return "intelligence.match-decided";
    }

    @Override
    public String eventType() {
      return "memory.match.decided";
    }

    @Override
    public String commandType() {
      return "intelligence.match.decided";
    }

    @Override
    public Action requiredAction() {
      return Action.RULE_EVALUATE;
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope) {
      throw new UnsupportedOperationException("needs the command context");
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope, CommandContext ctx) {
      JsonNode p = json.readTree(event.payloadJson());
      int n =
          evaluation.onMatchDecided(
              ctx,
              scope,
              UUID.fromString(p.get("subjectEntityId").asString()),
              p.get("matchId").asString());
      scope.detail("evaluations", n);
    }
  }

  /**
   * A source's health changed. Open findings are reassessed so that a degraded source shows up as
   * an explicit unknown within one polling interval, and disappears when the source recovers.
   */
  @Component
  public static class HealthChanged implements OutboxHandler {
    private final IntelligenceRepository repository;
    private final EvaluationService evaluation;
    private final JsonMapper json;
    private final Clock clock;

    public HealthChanged(
        IntelligenceRepository repository,
        EvaluationService evaluation,
        JsonMapper json,
        Clock clock) {
      this.repository = repository;
      this.evaluation = evaluation;
      this.json = json;
      this.clock = clock;
    }

    @Override
    public String consumer() {
      return "intelligence.health-changed";
    }

    @Override
    public String eventType() {
      return "integration.health.changed";
    }

    @Override
    public String commandType() {
      return "intelligence.health.reassess";
    }

    @Override
    public Action requiredAction() {
      return Action.RULE_EVALUATE;
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope) {
      throw new UnsupportedOperationException("needs the command context");
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope, CommandContext ctx) {
      JsonNode p = json.readTree(event.payloadJson());
      String ref = p.get("sourceKey").asString() + ":" + p.get("probedAt").asString();
      Instant now = TimeSupport.now(clock);
      List<ParsedRule> active = evaluation.activeRules(now);
      int reassessed = 0;
      for (UUID id : repository.openFindingIds(1000)) {
        FindingRow finding = repository.findFinding(id).orElseThrow();
        Optional<ParsedRule> rule =
            active.stream().filter(r -> r.ruleKey().equals(finding.ruleKey())).findFirst();
        if (rule.isPresent()
            && evaluation
                .evaluate(
                    ctx,
                    scope,
                    rule.get(),
                    finding.rootEntityId(),
                    new FindingService.Trigger("HEALTH", ref, null),
                    now)
                .isPresent()) {
          reassessed++;
        }
      }
      scope.detail("findingsReassessed", reassessed);
    }
  }
}
