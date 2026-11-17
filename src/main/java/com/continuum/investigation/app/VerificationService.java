package com.continuum.investigation.app;

import com.continuum.integration.app.ConnectorService;
import com.continuum.integration.app.ConnectorService.ReadbackOutcome;
import com.continuum.investigation.app.InvestigationViews.RequirementView;
import com.continuum.investigation.domain.Lifecycle.ActionState;
import com.continuum.investigation.domain.Lifecycle.IndependenceRule;
import com.continuum.investigation.domain.Lifecycle.InvestigationState;
import com.continuum.investigation.domain.Lifecycle.ResultKind;
import com.continuum.investigation.domain.Lifecycle.VerificationMethod;
import com.continuum.investigation.persistence.InvestigationRepository;
import com.continuum.investigation.persistence.InvestigationRepository.ActionRow;
import com.continuum.investigation.persistence.InvestigationRepository.ClaimRow;
import com.continuum.investigation.persistence.InvestigationRepository.RequirementRow;
import com.continuum.investigation.persistence.InvestigationRepository.ResultRow;
import com.continuum.memory.app.EvidenceService;
import com.continuum.memory.domain.EvidenceView;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.outbox.OutboxPublisher;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * Independent outcome verification (DOMAIN_MODEL 7). A requirement says what must be true, by which
 * method, and who may supply the evidence. Verification is where CONTINUUM differs from a task
 * tracker: closing as resolved needs a verified result, and a claim alone never counts.
 *
 * <ul>
 *   <li>A connector read-back asks the source what it reports now and records the answer as an
 *       OBSERVED fact. It is VERIFIED when the observation is fresh and matches, FAILED when it
 *       does not (the action is reopened and the assignee told), INCONCLUSIVE when the source
 *       cannot answer or the answer is stale (retry on the policy, then escalate).
 *   <li>A person may attest only when no read-back is possible for the predicate, unless an
 *       approver recorded an exception; they must not be the claimant (SEC-50) and must cite
 *       evidence.
 * </ul>
 */
@Service
public class VerificationService {

  public static final String DUE_EVENT = "investigation.verification_due";
  public static final String RETRY_EVENT = "investigation.verification_retry_due";
  private static final long DEFAULT_MAX_AGE_SECONDS = 3600;

  public record DefineCommand(
      UUID actionId,
      JsonNode predicate,
      String method,
      String independenceRule,
      JsonNode timing,
      JsonNode retryPolicy,
      Boolean required) {}

  public record AttestCommand(String result, String statement, List<UUID> evidenceIds) {}

  private final InvestigationRepository repository;
  private final InvestigationSupport support;
  private final ConnectorService connectors;
  private final CommandRunner runner;
  private final AuthorisationService authorisation;
  private final OutboxPublisher outbox;
  private final EvidenceService evidenceService;

  public VerificationService(
      InvestigationRepository repository,
      InvestigationSupport support,
      ConnectorService connectors,
      CommandRunner runner,
      AuthorisationService authorisation,
      OutboxPublisher outbox,
      EvidenceService evidenceService) {
    this.evidenceService = evidenceService;
    this.repository = repository;
    this.support = support;
    this.connectors = connectors;
    this.runner = runner;
    this.authorisation = authorisation;
    this.outbox = outbox;
  }

  // ------------------------------------------------------------------ define

  public RequirementView define(CommandContext ctx, UUID investigationId, DefineCommand cmd) {
    if (cmd == null || cmd.predicate() == null || cmd.method() == null) {
      throw new ValidationException(
          "REQUIREMENT_FIELDS_REQUIRED", "predicate and method are required");
    }
    VerificationMethod method = parse(VerificationMethod.class, cmd.method(), "METHOD_INVALID");
    IndependenceRule rule =
        cmd.independenceRule() == null
            ? IndependenceRule.SOURCE_NOT_CLAIMANT
            : parse(IndependenceRule.class, cmd.independenceRule(), "INDEPENDENCE_RULE_INVALID");
    if (rule == IndependenceRule.TWO_PERSON) {
      throw new ValidationException(
          "INDEPENDENCE_RULE_NOT_SUPPORTED",
          "The two-person rule is not available in this release");
    }
    if (rule == IndependenceRule.SOURCE_IS_SYSTEM_OF_RECORD
        && method != VerificationMethod.CONNECTOR_READBACK) {
      throw new ValidationException(
          "INDEPENDENCE_RULE_INCOMPATIBLE",
          "Evidence from the system of record needs the connector read-back method");
    }
    if (method == VerificationMethod.CONNECTOR_READBACK) {
      if (!cmd.predicate().hasNonNull("sourceKey")
          || !cmd.predicate().hasNonNull("sourceRef")
          || !"enabled".equals(cmd.predicate().path("attribute").asString())
          || !cmd.predicate().path("expected").isBoolean()) {
        throw new ValidationException(
            "PREDICATE_INVALID",
            "A connector read-back predicate needs sourceKey, sourceRef, attribute \"enabled\" and a boolean expected");
      }
    }
    JsonNode timing =
        cmd.timing() != null ? cmd.timing() : support.treeOf(Map.of("kind", "immediate"));
    String timingKind = timing.path("kind").asString();
    if (!timingKind.equals("immediate")) {
      throw new ValidationException(
          "TIMING_NOT_SUPPORTED",
          "Only immediate verification timing is available in this release");
    }
    JsonNode retry =
        cmd.retryPolicy() != null
            ? cmd.retryPolicy()
            : support.treeOf(Map.of("intervalSeconds", 60, "maxAttempts", 3));
    if (retry.path("intervalSeconds").asLong(0) < 1 || retry.path("maxAttempts").asInt(0) < 1) {
      throw new ValidationException(
          "RETRY_POLICY_INVALID", "retryPolicy needs intervalSeconds >= 1 and maxAttempts >= 1");
    }
    boolean required = cmd.required() == null || cmd.required();
    return runner.execute(
        ctx,
        "investigation.verification.define",
        scope -> {
          authorisation.require(ctx, Action.VERIFICATION_DEFINE);
          scope.detail("investigationId", investigationId);
          support.requireInvestigation(investigationId);
          InvestigationState state = support.currentState(investigationId);
          if (state == InvestigationState.CLOSED) {
            throw new ConflictException(
                "INVESTIGATION_CLOSED", "A closed investigation must be reopened first");
          }
          if (cmd.actionId() != null) {
            ActionRow action =
                repository
                    .findAction(cmd.actionId())
                    .filter(a -> a.investigationId().equals(investigationId))
                    .orElseThrow(
                        () -> new NotFoundException("Action not found in this investigation"));
            if (rule == IndependenceRule.NONE && !action.impactClass().equals("LOW")) {
              throw new ValidationException(
                  "INDEPENDENCE_NONE_ONLY_FOR_LOW_IMPACT",
                  "No independence is allowed only for low-impact actions");
            }
          } else if (rule == IndependenceRule.NONE) {
            throw new ValidationException(
                "INDEPENDENCE_NONE_ONLY_FOR_LOW_IMPACT",
                "No independence is allowed only for low-impact actions");
          }
          UUID id = UUID.randomUUID();
          repository.insertRequirement(
              new RequirementRow(
                  id,
                  investigationId,
                  cmd.actionId(),
                  support.toJson(cmd.predicate()),
                  method.name(),
                  rule.name(),
                  support.toJson(timing),
                  support.toJson(retry),
                  required,
                  ctx.actor().id(),
                  support.now()),
              scope.commandId());
          support.event(
              ctx,
              scope,
              investigationId,
              "VERIFICATION_REQUIREMENT_DEFINED",
              Map.of(
                  "requirementId", id.toString(), "method", method.name(), "required", required));
          scope.detail("requirementId", id);
          return support.requirementView(repository.findRequirement(id).orElseThrow(), null);
        });
  }

  // ------------------------------------------------------------------ connector read-back

  /**
   * A person asks for a read-back now. Both checks apply, in this order: the role must allow {@code
   * verification.run}, and the person must not have claimed an action the requirement covers
   * (SEC-50, under every independence rule). Both refusals are audited as DENIED and change
   * nothing.
   */
  public RequirementView runNow(CommandContext ctx, UUID requirementId) {
    return runner.execute(
        ctx,
        "investigation.verification.run",
        scope -> {
          authorisation.require(ctx, Action.VERIFICATION_RUN);
          scope.detail("trigger", "PERSON");
          attempt(ctx, scope, requirementId);
          return support.requirementView(
              repository.findRequirement(requirementId).orElseThrow(), null);
        });
  }

  /**
   * One read-back attempt for a requirement, inside the caller's command. Called by the outbox
   * handlers (as the named system process) and by {@link #runNow}.
   */
  public void attempt(CommandContext ctx, CommandScope scope, UUID requirementId) {
    RequirementRow req = requireRequirement(requirementId);
    UUID investigationId = req.investigationId();
    scope.detail("investigationId", investigationId);
    scope.detail("requirementId", requirementId);
    if (!req.method().equals(VerificationMethod.CONNECTOR_READBACK.name())) {
      throw new ConflictException(
          "METHOD_NOT_READBACK", "This requirement is verified by attestation, not by read-back");
    }
    requireAwaitingVerification(investigationId);
    scope.detail("independenceRule", req.independenceRule());
    requireNotClaimant(ctx, req);
    Optional<ResultRow> latest = repository.latestResult(requirementId);
    if (latest.isPresent()
        && latest.get().result().equals(ResultKind.VERIFIED.name())
        && !claimedAfter(req, latest.get().attemptedAt())) {
      scope.detail("skipped", "already verified");
      return;
    }
    JsonNode predicate = support.tree(req.predicateJson());
    String sourceKey = predicate.get("sourceKey").asString();
    String ref = predicate.get("sourceRef").asString();
    boolean expected = predicate.get("expected").asBoolean();
    long maxAge = predicate.path("maxAgeSeconds").asLong(DEFAULT_MAX_AGE_SECONDS);
    Instant now = support.now();
    ReadbackOutcome read = connectors.readBackWithinCommand(ctx.tenantId(), scope, sourceKey, ref);

    ResultKind kind;
    String reason = null;
    if (read.enabled() == null) {
      kind = ResultKind.INCONCLUSIVE;
      reason = "SOURCE_" + read.sourceStatus();
    } else if (Duration.between(read.observedAt(), now).compareTo(Duration.ofSeconds(maxAge)) > 0) {
      kind = ResultKind.INCONCLUSIVE;
      reason = "OBSERVATION_STALE";
    } else if (read.enabled() == expected) {
      kind = ResultKind.VERIFIED;
    } else {
      kind = ResultKind.FAILED;
      reason = "PREDICATE_NOT_SATISFIED";
    }
    Map<String, Object> evidence = new LinkedHashMap<>();
    evidence.put("sourceKey", sourceKey);
    evidence.put("sourceStatus", read.sourceStatus());
    evidence.put("attribute", "enabled");
    evidence.put("expected", expected);
    evidence.put("observed", read.enabled());
    evidence.put("observedAt", read.observedAt() == null ? null : read.observedAt().toString());
    evidence.put("factId", read.factId() == null ? null : read.factId().toString());
    int attemptNo = repository.nextAttempt(requirementId);
    UUID resultId = UUID.randomUUID();
    repository.insertResult(
        new ResultRow(
            resultId,
            requirementId,
            attemptNo,
            now,
            VerificationMethod.CONNECTOR_READBACK.name(),
            "connector:" + sourceKey,
            ctx.actor().id(),
            kind.name(),
            support.toJson(evidence),
            reason),
        scope.commandId());
    scope.detail("result", kind.name());
    scope.detail("attempt", attemptNo);
    support.event(
        ctx,
        scope,
        investigationId,
        "VERIFICATION_" + kind.name(),
        Map.of(
            "requirementId",
            requirementId.toString(),
            "attempt",
            attemptNo,
            "method",
            "CONNECTOR_READBACK"));
    apply(ctx, scope, req, kind, attemptNo);
  }

  // ------------------------------------------------------------------ attestation

  /** A person who is not the claimant records an independent attestation, citing evidence. */
  public RequirementView attest(CommandContext ctx, UUID requirementId, AttestCommand cmd) {
    if (cmd == null || cmd.result() == null) {
      throw new ValidationException("RESULT_REQUIRED", "result is required");
    }
    ResultKind kind = parse(ResultKind.class, cmd.result(), "RESULT_INVALID");
    if (kind == ResultKind.INCONCLUSIVE) {
      throw new ValidationException("RESULT_INVALID", "An attestation is VERIFIED or FAILED");
    }
    if (cmd.statement() == null || cmd.statement().isBlank() || cmd.statement().length() > 2000) {
      throw new ValidationException("STATEMENT_REQUIRED", "A statement is required");
    }
    if (cmd.evidenceIds() == null || cmd.evidenceIds().isEmpty()) {
      throw new ValidationException(
          "EVIDENCE_REQUIRED", "An attestation must cite at least one piece of evidence");
    }
    return runner.execute(
        ctx,
        "investigation.verification.attest",
        scope -> {
          authorisation.require(ctx, Action.VERIFICATION_ATTEST);
          if (ctx.actor().type() != ActorType.HUMAN) {
            throw new AuthorisationDeniedException(
                Action.VERIFICATION_ATTEST.code(), "Only a person can attest");
          }
          RequirementRow req = requireRequirement(requirementId);
          UUID investigationId = req.investigationId();
          scope.detail("investigationId", investigationId);
          scope.detail("requirementId", requirementId);
          if (req.method().equals(VerificationMethod.CONNECTOR_READBACK.name())) {
            throw new ConflictException(
                "METHOD_IS_READBACK",
                "This requirement is verified by read-back, not by attestation");
          }
          requireAwaitingVerification(investigationId);
          IndependenceRule rule = IndependenceRule.valueOf(req.independenceRule());
          scope.detail("independenceRule", rule.name());
          requireNotClaimant(ctx, req);
          if (rule == IndependenceRule.SOURCE_IS_SYSTEM_OF_RECORD) {
            throw new AuthorisationDeniedException(
                Action.VERIFICATION_ATTEST.code(),
                "The independence rule requires evidence from the system of record, not an attestation");
          }
          requireNoReadbackOrException(ctx, req);
          Set<UUID> claimants = claimantsOf(req);
          for (UUID evidenceId : cmd.evidenceIds()) {
            // the cited evidence must exist and be readable
            EvidenceView cited = evidenceService.getWithinCommand(ctx, evidenceId);
            if (rule == IndependenceRule.SOURCE_NOT_CLAIMANT
                && cited.registeredBy() != null
                && claimants.contains(cited.registeredBy())) {
              throw new AuthorisationDeniedException(
                  Action.VERIFICATION_ATTEST.code(),
                  "FR-I-06: under SOURCE_NOT_CLAIMANT the evidence cannot come from the claimant");
            }
          }
          Instant now = support.now();
          int attemptNo = repository.nextAttempt(requirementId);
          Map<String, Object> evidence = new LinkedHashMap<>();
          evidence.put("statement", cmd.statement());
          evidence.put("evidenceIds", cmd.evidenceIds().stream().map(UUID::toString).toList());
          repository.insertResult(
              new ResultRow(
                  UUID.randomUUID(),
                  requirementId,
                  attemptNo,
                  now,
                  req.method(),
                  "attestation",
                  ctx.actor().id(),
                  kind.name(),
                  support.toJson(evidence),
                  kind == ResultKind.FAILED ? "ATTESTED_NOT_SATISFIED" : null),
              scope.commandId());
          scope.detail("result", kind.name());
          support.event(
              ctx,
              scope,
              investigationId,
              "VERIFICATION_" + kind.name(),
              Map.of(
                  "requirementId",
                  requirementId.toString(),
                  "attempt",
                  attemptNo,
                  "method",
                  req.method()));
          apply(ctx, scope, req, kind, attemptNo);
          return support.requirementView(
              repository.findRequirement(requirementId).orElseThrow(), null);
        });
  }

  /**
   * Method preference (DOMAIN_MODEL 7): when a connector can read the predicate back, a person
   * cannot substitute, unless an approver recorded an exception for this requirement.
   */
  private void requireNoReadbackOrException(CommandContext ctx, RequirementRow req) {
    JsonNode predicate = support.tree(req.predicateJson());
    String sourceKey = predicate.path("sourceKey").asString(null);
    if (sourceKey == null || !connectors.canReadBack(ctx.tenantId(), sourceKey)) {
      return;
    }
    boolean exception =
        repository.requestsOf(req.investigationId()).stream()
            .filter(
                r ->
                    r.subjectKind().equals("EXCEPTION")
                        && r.subjectId().equals(req.requirementId()))
            .anyMatch(
                r ->
                    repository
                        .approvalOfRequest(r.requestId())
                        .map(a -> a.decision().equals("APPROVED"))
                        .orElse(false));
    if (!exception) {
      throw new ConflictException(
          "CONNECTOR_READBACK_REQUIRED",
          "A connector read-back is possible, so an attestation needs an approved exception");
    }
  }

  // ------------------------------------------------------------------ applying a result

  private void apply(
      CommandContext ctx, CommandScope scope, RequirementRow req, ResultKind kind, int attemptNo) {
    UUID investigationId = req.investigationId();
    switch (kind) {
      case VERIFIED -> applyVerified(ctx, scope, req);
      case FAILED -> applyFailed(ctx, scope, req);
      case INCONCLUSIVE -> applyInconclusive(ctx, scope, req, attemptNo);
    }
    scope.detail("investigationState", support.currentState(investigationId).name());
  }

  private void applyVerified(CommandContext ctx, CommandScope scope, RequirementRow req) {
    UUID investigationId = req.investigationId();
    // An action is verified when every requirement that covers it (its own, and the
    // investigation's) is.
    for (ActionRow a : support.openActions(investigationId)) {
      if (!support.actionState(a.actionId(), null).equals("COMPLETED_CLAIMED")) {
        continue;
      }
      List<RequirementRow> covering =
          repository.requirementsOf(investigationId, null).stream()
              .filter(r -> r.actionId() == null || r.actionId().equals(a.actionId()))
              .toList();
      if (!covering.isEmpty()
          && covering.stream().allMatch(r -> latestIs(r.requirementId(), "VERIFIED"))) {
        repository.insertActionState(
            a.actionId(),
            ActionState.VERIFIED.name(),
            null,
            ctx.actor().id(),
            support.now(),
            scope.commandId());
      }
    }
    boolean requiredAllVerified =
        repository.requirementsOf(investigationId, null).stream()
            .filter(RequirementRow::required)
            .allMatch(r -> latestIs(r.requirementId(), "VERIFIED"));
    boolean actionsAllVerified = support.openActions(investigationId).isEmpty();
    if (requiredAllVerified
        && actionsAllVerified
        && support.currentState(investigationId) == InvestigationState.AWAITING_VERIFICATION) {
      support.transition(
          ctx,
          scope,
          investigationId,
          InvestigationState.VERIFIED,
          null,
          "all required verifications verified");
    }
  }

  private void applyFailed(CommandContext ctx, CommandScope scope, RequirementRow req) {
    UUID investigationId = req.investigationId();
    List<ActionRow> toReopen =
        req.actionId() != null
            ? List.of(repository.findAction(req.actionId()).orElseThrow())
            : support.openActions(investigationId).stream()
                .filter(a -> support.actionState(a.actionId(), null).equals("COMPLETED_CLAIMED"))
                .toList();
    Instant now = support.now();
    for (ActionRow a : toReopen) {
      repository.insertActionState(
          a.actionId(),
          ActionState.VERIFICATION_FAILED.name(),
          "verification failed",
          ctx.actor().id(),
          now,
          scope.commandId());
      repository.insertActionState(
          a.actionId(),
          ActionState.REQUESTED.name(),
          "reopened after failed verification",
          ctx.actor().id(),
          now,
          scope.commandId());
      repository.insertNotification(
          a.assigneeId(),
          "ACTION_REOPENED",
          investigationId,
          a.actionId(),
          support.toJson(
              Map.of(
                  "reason",
                  "VERIFICATION_FAILED",
                  "requirementId",
                  req.requirementId().toString())),
          now,
          scope.commandId());
      support.event(
          ctx,
          scope,
          investigationId,
          "ACTION_REOPENED",
          Map.of("actionId", a.actionId().toString()));
    }
    if (support.currentState(investigationId) == InvestigationState.AWAITING_VERIFICATION) {
      support.transition(
          ctx,
          scope,
          investigationId,
          InvestigationState.AWAITING_ACTION,
          null,
          "verification failed; action reopened");
    }
  }

  private void applyInconclusive(
      CommandContext ctx, CommandScope scope, RequirementRow req, int attemptNo) {
    UUID investigationId = req.investigationId();
    JsonNode retry = support.tree(req.retryPolicyJson());
    int max = retry.path("maxAttempts").asInt(3);
    long interval = retry.path("intervalSeconds").asLong(60);
    Instant now = support.now();
    if (attemptNo < max) {
      if (req.method().equals(VerificationMethod.CONNECTOR_READBACK.name())) {
        outbox.publish(
            ctx.correlationId(),
            "investigation",
            investigationId.toString(),
            RETRY_EVENT,
            investigationId.toString(),
            Map.of(
                "investigationId",
                investigationId.toString(),
                "requirementId",
                req.requirementId().toString()),
            now.plusSeconds(interval));
      }
      support.event(
          ctx,
          scope,
          investigationId,
          "VERIFICATION_RETRY_SCHEDULED",
          Map.of("requirementId", req.requirementId().toString(), "afterAttempt", attemptNo));
      if (support.currentState(investigationId) == InvestigationState.AWAITING_VERIFICATION) {
        support.transition(
            ctx,
            scope,
            investigationId,
            InvestigationState.AWAITING_VERIFICATION,
            null,
            "inconclusive; retry scheduled");
      }
    } else {
      support.event(
          ctx,
          scope,
          investigationId,
          "VERIFICATION_ESCALATED",
          Map.of("requirementId", req.requirementId().toString(), "attempts", attemptNo));
      repository.insertNotification(
          support.currentVersion(investigationId).ownerId(),
          "VERIFICATION_ESCALATED",
          investigationId,
          req.requirementId(),
          support.toJson(Map.of("attempts", attemptNo)),
          now,
          scope.commandId());
    }
  }

  // ------------------------------------------------------------------ helpers

  private boolean latestIs(UUID requirementId, String result) {
    return repository.latestResult(requirementId).map(r -> r.result().equals(result)).orElse(false);
  }

  /**
   * True when a claim was recorded after {@code at}: an earlier VERIFIED no longer covers the
   * action.
   */
  private boolean claimedAfter(RequirementRow req, Instant at) {
    List<UUID> actions =
        req.actionId() != null
            ? List.of(req.actionId())
            : repository.actionsOf(req.investigationId(), null).stream()
                .map(ActionRow::actionId)
                .toList();
    for (UUID action : actions) {
      for (ClaimRow c : repository.claimsOf(action)) {
        if (c.claimedAt().isAfter(at)) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * SEC-50, the floor under every independence rule (NONE included): a person who claimed an action
   * the requirement covers cannot record or trigger its verification, whatever roles they hold. A
   * system process (the scheduled read-back) is not a claimant and is not affected.
   */
  private void requireNotClaimant(CommandContext ctx, RequirementRow req) {
    if (ctx.actor().type() != ActorType.HUMAN) {
      return;
    }
    if (claimantsOf(req).contains(ctx.actor().id())) {
      throw new AuthorisationDeniedException(
          "verification.record", "SEC-50: the claimant of an action cannot verify it");
    }
  }

  /** Everyone who claimed an action the requirement covers. */
  private Set<UUID> claimantsOf(RequirementRow req) {
    List<UUID> actions =
        req.actionId() != null
            ? List.of(req.actionId())
            : repository.actionsOf(req.investigationId(), null).stream()
                .map(ActionRow::actionId)
                .toList();
    Set<UUID> out = new java.util.HashSet<>();
    for (UUID action : actions) {
      for (ClaimRow c : repository.claimsOf(action)) {
        out.add(c.claimantId());
      }
    }
    return out;
  }

  private void requireAwaitingVerification(UUID investigationId) {
    InvestigationState state = support.currentState(investigationId);
    if (state != InvestigationState.AWAITING_VERIFICATION) {
      throw new ConflictException(
          "NOT_AWAITING_VERIFICATION",
          "The investigation is " + state + ", not awaiting verification");
    }
  }

  private RequirementRow requireRequirement(UUID requirementId) {
    return repository
        .findRequirement(requirementId)
        .orElseThrow(() -> new NotFoundException("Requirement not found"));
  }

  private static <E extends Enum<E>> E parse(Class<E> type, String value, String code) {
    try {
      return Enum.valueOf(type, value);
    } catch (IllegalArgumentException e) {
      throw new ValidationException(code, "Unknown value for " + type.getSimpleName());
    }
  }
}
