package com.continuum.investigation.app;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** The read models of the investigation module. They contain identifiers, codes and times. */
public final class InvestigationViews {

  private InvestigationViews() {}

  public record ActionView(
      UUID actionId,
      String description,
      UUID assigneeId,
      String acceptanceCriteria,
      Instant dueAt,
      String impactClass,
      String state,
      UUID requestedBy,
      UUID approvalRequestId,
      List<UUID> claimIds) {}

  public record ResultView(
      UUID resultId,
      int attemptNo,
      Instant attemptedAt,
      String methodUsed,
      String source,
      UUID actorId,
      String result,
      JsonNode evidence,
      String failureReason) {}

  public record RequirementView(
      UUID requirementId,
      UUID actionId,
      JsonNode predicate,
      String method,
      String independenceRule,
      JsonNode timing,
      JsonNode retryPolicy,
      boolean required,
      String latestResult,
      int attempts,
      List<ResultView> results) {}

  public record OutcomeView(
      UUID outcomeId,
      String kind,
      UUID recordedBy,
      Instant recordedAt,
      String summary,
      UUID approvalId,
      Instant expiryAt,
      UUID referenceId) {}

  public record EventView(long seq, String kind, UUID actorId, Instant at, JsonNode payload) {}

  public record InvestigationView(
      UUID investigationId,
      String title,
      String priority,
      String state,
      String outcome,
      UUID ownerId,
      List<UUID> scopeEntityIds,
      String hypothesis,
      List<UUID> findingIds,
      List<ActionView> actions,
      List<RequirementView> requirements,
      List<OutcomeView> outcomes,
      Instant createdAt,
      Instant asOf,
      boolean alreadyExisted,
      int detailsVersion) {}

  public record SummaryView(
      UUID investigationId, String title, String priority, String state, UUID ownerId) {}

  public record ApprovalRequestView(
      UUID requestId,
      UUID investigationId,
      String subjectKind,
      UUID subjectId,
      UUID requestedBy,
      Instant requestedAt,
      JsonNode decisionPackage,
      String packageHash,
      String decision,
      UUID approverId,
      Instant decidedAt) {}

  public record NotificationView(
      long seq,
      String kind,
      UUID investigationId,
      UUID subjectId,
      JsonNode detail,
      Instant createdAt) {}
}
