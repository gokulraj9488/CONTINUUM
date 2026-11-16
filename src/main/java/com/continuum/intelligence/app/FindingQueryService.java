package com.continuum.intelligence.app;

import com.continuum.intelligence.persistence.IntelligenceRepository;
import com.continuum.intelligence.persistence.IntelligenceRepository.EvaluationRow;
import com.continuum.intelligence.persistence.IntelligenceRepository.FindingRow;
import com.continuum.intelligence.persistence.IntelligenceRepository.FindingVersionRow;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.tenancy.TenantTransactions;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Read model of findings. A finding can be traced from its current assessment to the event that
 * triggered it, the facts and relationships it relied on, the rule version, and the stored
 * evaluation with its reasoning trace.
 */
@Service
public class FindingQueryService {

  public record FindingSummary(
      UUID findingId,
      String ruleKey,
      String findingType,
      UUID rootEntityId,
      int episode,
      UUID predecessorId,
      int version,
      String assessment,
      String severity,
      String confidenceClass,
      Instant createdAt) {}

  public record VersionView(
      int version,
      String assessment,
      String severity,
      String confidenceClass,
      double confidenceScore,
      UUID evaluationId,
      String ruleKey,
      int ruleVersion,
      List<UUID> affectedEntityIds,
      List<UUID> supportingFactIds,
      List<UUID> evidenceIds,
      JsonNode detail,
      UUID conclusionFactId,
      Instant recordedAt) {}

  public record TriggerView(String kind, String ref, String eventId) {}

  public record FindingDetail(
      FindingSummary summary, List<VersionView> versions, List<TriggerView> triggers) {}

  public record EvaluationView(
      UUID evaluationId,
      String mode,
      String ruleKey,
      int ruleVersion,
      UUID rootEntityId,
      String triggerKind,
      String triggerRef,
      Instant validAt,
      Instant knownAt,
      Instant evaluatedAt,
      String result,
      String resultHash,
      List<String> trace,
      List<UUID> inputFactIds) {}

  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final IntelligenceRepository repository;
  private final JsonMapper json;

  public FindingQueryService(
      TenantTransactions transactions,
      AuthorisationService authorisation,
      IntelligenceRepository repository,
      JsonMapper json) {
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.repository = repository;
    this.json = json;
  }

  public List<FindingSummary> list(CommandContext ctx, UUID entityId, String ruleKey, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.FINDING_READ);
          return repository
              .listFindings(entityId, ruleKey, Math.max(1, Math.min(limit, 500)))
              .stream()
              .map(this::summary)
              .toList();
        });
  }

  public FindingDetail get(CommandContext ctx, UUID findingId) {
    return transactions.executeReadOnly(ctx.tenantId(), () -> getWithinCommand(ctx, findingId));
  }

  /** As {@link #get} for a caller that already runs inside a tenant transaction (a command). */
  public FindingDetail getWithinCommand(CommandContext ctx, UUID findingId) {
    authorisation.require(ctx, Action.FINDING_READ);
    FindingRow f =
        repository
            .findFinding(findingId)
            .orElseThrow(() -> new NotFoundException("Finding not found"));
    return new FindingDetail(
        summary(f),
        repository.versions(findingId).stream().map(this::version).toList(),
        repository.triggers(findingId).stream()
            .map(t -> new TriggerView(t[0], t[1], t[2].isEmpty() ? null : t[2]))
            .toList());
  }

  /** A finding with its latest version, as a candidate for similar-case scoring. */
  public record CaseCandidate(
      UUID findingId,
      String ruleKey,
      String findingType,
      UUID rootEntityId,
      int episode,
      UUID predecessorId,
      Instant createdAt,
      VersionView latest) {}

  /**
   * The most recent findings of one rule with their latest version, for a caller inside a command
   * (read-only; used by AI enrichment to find earlier, structurally similar cases).
   */
  public List<CaseCandidate> recentOfRuleWithinCommand(
      CommandContext ctx, String ruleKey, int limit) {
    authorisation.require(ctx, Action.FINDING_READ);
    return repository.listFindings(null, ruleKey, Math.max(1, Math.min(limit, 200))).stream()
        .map(
            f ->
                new CaseCandidate(
                    f.findingId(),
                    f.ruleKey(),
                    f.findingType(),
                    f.rootEntityId(),
                    f.episode(),
                    f.predecessorId(),
                    f.createdAt(),
                    version(repository.latestVersion(f.findingId()).orElseThrow())))
        .toList();
  }

  public EvaluationView evaluation(CommandContext ctx, UUID evaluationId) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.FINDING_READ);
          EvaluationRow e =
              repository
                  .findEvaluation(evaluationId)
                  .orElseThrow(() -> new NotFoundException("Evaluation not found"));
          return new EvaluationView(
              e.evaluationId(),
              e.mode(),
              e.ruleKey(),
              e.ruleVersion(),
              e.rootEntityId(),
              e.triggerKind(),
              e.triggerRef(),
              e.validAt(),
              e.knownAt(),
              e.evaluatedAt(),
              e.result(),
              e.resultHashHex(),
              json.readValue(e.traceJson(), List.class),
              e.inputFactIds());
        });
  }

  private FindingSummary summary(FindingRow f) {
    FindingVersionRow v = repository.latestVersion(f.findingId()).orElseThrow();
    return new FindingSummary(
        f.findingId(),
        f.ruleKey(),
        f.findingType(),
        f.rootEntityId(),
        f.episode(),
        f.predecessorId(),
        v.version(),
        v.assessment(),
        v.severity(),
        v.confidenceClass(),
        f.createdAt());
  }

  private VersionView version(FindingVersionRow v) {
    return new VersionView(
        v.version(),
        v.assessment(),
        v.severity(),
        v.confidenceClass(),
        v.confidenceScore(),
        v.evaluationId(),
        v.ruleKey(),
        v.ruleVersion(),
        v.affectedEntityIds(),
        v.supportingFactIds(),
        v.evidenceIds(),
        json.readTree(v.detailJson()),
        v.conclusionFactId(),
        v.recordedAt());
  }
}
