package com.continuum.investigation.app;

import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.domain.Lifecycle.ActionState;
import com.continuum.investigation.domain.Lifecycle.ApprovalSubject;
import com.continuum.investigation.domain.Lifecycle.Impact;
import com.continuum.investigation.domain.Lifecycle.InvestigationState;
import com.continuum.investigation.persistence.InvestigationRepository;
import com.continuum.investigation.persistence.InvestigationRepository.ActionRow;
import com.continuum.investigation.persistence.InvestigationRepository.ClaimRow;
import com.continuum.investigation.persistence.InvestigationRepository.RequirementRow;
import com.continuum.memory.app.EvidenceService;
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
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Remediation actions and claims. An action is a request that a person change something outside
 * CONTINUUM; a claim is that person's statement that they did. A claim is recorded with basis
 * ASSERTED and creates no fact in memory: whether the world changed is established only by
 * verification (invariant 2, FR-I-04). A high or critical impact action needs an approval before
 * work can start.
 */
@Service
public class ActionService {

  public record RequestActionCommand(
      String description,
      UUID assigneeId,
      String acceptanceCriteria,
      Instant dueAt,
      String impactClass) {}

  public record ClaimCommand(String statement, List<UUID> evidenceIds) {}

  private final InvestigationRepository repository;
  private final InvestigationSupport support;
  private final CommandRunner runner;
  private final AuthorisationService authorisation;
  private final OutboxPublisher outbox;
  private final EvidenceService evidenceService;

  public ActionService(
      InvestigationRepository repository,
      InvestigationSupport support,
      CommandRunner runner,
      AuthorisationService authorisation,
      OutboxPublisher outbox,
      EvidenceService evidenceService) {
    this.evidenceService = evidenceService;
    this.repository = repository;
    this.support = support;
    this.runner = runner;
    this.authorisation = authorisation;
    this.outbox = outbox;
  }

  public ActionView request(CommandContext ctx, UUID investigationId, RequestActionCommand cmd) {
    validateRequest(cmd);
    return runner.execute(
        ctx,
        "investigation.action.request",
        scope -> {
          scope.detail("investigationId", investigationId);
          return requestWithin(ctx, scope, investigationId, cmd);
        });
  }

  /** The checks a request must pass before anything is read; also used to validate a template. */
  static Impact validateRequest(RequestActionCommand cmd) {
    if (cmd == null) {
      throw new ValidationException("BODY_REQUIRED", "A request body is required");
    }
    requireText(cmd.description(), 1000, "description");
    requireText(cmd.acceptanceCriteria(), 1000, "acceptanceCriteria");
    if (cmd.assigneeId() == null) {
      throw new ValidationException("ASSIGNEE_REQUIRED", "assigneeId is required");
    }
    return parseImpact(cmd.impactClass());
  }

  /**
   * Requests an action inside a command that is already running: the same authorisation, state
   * rules and approval routing as {@link #request}. Used when a template is applied, so that every
   * action it creates obeys exactly the rules of an action requested by hand.
   */
  ActionView requestWithin(
      CommandContext ctx, CommandScope scope, UUID investigationId, RequestActionCommand cmd) {
    Impact impact = validateRequest(cmd);
    authorisation.require(ctx, Action.ACTION_REQUEST);
    support.requireInvestigation(investigationId);
    InvestigationState state = support.currentState(investigationId);
    if (state != InvestigationState.INVESTIGATING && state != InvestigationState.AWAITING_ACTION) {
      throw new ConflictException(
          "ACTION_NOT_ALLOWED_IN_STATE",
          "An action cannot be requested while the investigation is " + state);
    }
    UUID actionId = UUID.randomUUID();
    Instant now = support.now();
    repository.insertAction(
        new ActionRow(
            actionId,
            investigationId,
            cmd.description(),
            cmd.assigneeId(),
            cmd.acceptanceCriteria(),
            cmd.dueAt(),
            impact.name(),
            ctx.actor().id(),
            now),
        scope.commandId());
    repository.insertActionState(
        actionId, ActionState.REQUESTED.name(), null, ctx.actor().id(), now, scope.commandId());
    scope.detail("actionId", actionId);
    scope.detail("impactClass", impact.name());
    support.event(
        ctx,
        scope,
        investigationId,
        "ACTION_REQUESTED",
        Map.of("actionId", actionId.toString(), "impactClass", impact.name()));
    if (impact.needsApproval()) {
      createActionApprovalRequest(ctx, scope, investigationId, actionId, now);
      support.transition(
          ctx,
          scope,
          investigationId,
          InvestigationState.AWAITING_APPROVAL,
          null,
          "high-impact action proposed");
    } else if (state == InvestigationState.INVESTIGATING) {
      support.transition(
          ctx,
          scope,
          investigationId,
          InvestigationState.AWAITING_ACTION,
          null,
          "action requested");
    }
    return support.actionView(repository.findAction(actionId).orElseThrow(), null);
  }

  /**
   * The decision package shown to the approver: what is proposed, and the investigation's context.
   */
  private void createActionApprovalRequest(
      CommandContext ctx, CommandScope scope, UUID investigationId, UUID actionId, Instant now) {
    ActionRow a = repository.findAction(actionId).orElseThrow();
    var inv = support.requireInvestigation(investigationId);
    var version = support.currentVersion(investigationId);
    Map<String, Object> pkg = new LinkedHashMap<>();
    pkg.put("subject", ApprovalSubject.ACTION.name());
    pkg.put("investigationId", investigationId.toString());
    pkg.put("title", inv.title());
    pkg.put("priority", inv.priority());
    pkg.put(
        "findingIds", repository.findingsOf(investigationId).stream().map(UUID::toString).toList());
    pkg.put("scopeEntityIds", version.scopeEntityIds().stream().map(UUID::toString).toList());
    Map<String, Object> action = new LinkedHashMap<>();
    action.put("actionId", actionId.toString());
    action.put("description", a.description());
    action.put("assigneeId", a.assigneeId().toString());
    action.put("acceptanceCriteria", a.acceptanceCriteria());
    action.put("impactClass", a.impactClass());
    action.put("dueAt", a.dueAt() == null ? null : a.dueAt().toString());
    pkg.put("action", action);
    pkg.put("requestedBy", ctx.actor().id().toString());
    ApprovalService.insertRequest(
        repository,
        support,
        ctx,
        scope,
        investigationId,
        ApprovalSubject.ACTION,
        actionId,
        pkg,
        now);
  }

  /** The assignee starts work: REQUESTED to IN_PROGRESS. */
  public ActionView start(CommandContext ctx, UUID actionId) {
    return runner.execute(
        ctx,
        "investigation.action.start",
        scope -> {
          authorisation.require(ctx, Action.ACTION_UPDATE);
          ActionRow a = requireAction(actionId);
          scope.detail("actionId", actionId);
          scope.detail("investigationId", a.investigationId());
          requireInState(a.investigationId(), InvestigationState.AWAITING_ACTION);
          requireActionState(actionId, ActionState.REQUESTED);
          repository.insertActionState(
              actionId,
              ActionState.IN_PROGRESS.name(),
              null,
              ctx.actor().id(),
              support.now(),
              scope.commandId());
          support.event(
              ctx,
              scope,
              a.investigationId(),
              "ACTION_STARTED",
              Map.of("actionId", actionId.toString()));
          return support.actionView(a, null);
        });
  }

  /** Withdraws an action, by the owner or an approver, with a reason. */
  public ActionView withdraw(CommandContext ctx, UUID actionId, String reason) {
    requireText(reason, 1000, "reason");
    return runner.execute(
        ctx,
        "investigation.action.withdraw",
        scope -> {
          authorisation.require(ctx, Action.ACTION_UPDATE);
          ActionRow a = requireAction(actionId);
          scope.detail("actionId", actionId);
          scope.detail("investigationId", a.investigationId());
          boolean owner =
              ctx.actor().id().equals(support.currentVersion(a.investigationId()).ownerId());
          boolean approver =
              authorisation
                  .decide(
                      ctx, Action.APPROVAL_DECIDE, com.continuum.platform.authz.AuthzContext.NONE)
                  .allowed();
          if (!owner && !approver) {
            throw new AuthorisationDeniedException(
                Action.ACTION_UPDATE.code(),
                "Only the owner or an approver may withdraw an action");
          }
          String state = support.actionState(actionId, null);
          if (!state.equals("REQUESTED") && !state.equals("IN_PROGRESS")) {
            throw new ConflictException(
                "ACTION_CANNOT_BE_WITHDRAWN",
                "An action in state " + state + " cannot be withdrawn");
          }
          repository.insertActionState(
              actionId,
              ActionState.WITHDRAWN.name(),
              reason,
              ctx.actor().id(),
              support.now(),
              scope.commandId());
          support.event(
              ctx,
              scope,
              a.investigationId(),
              "ACTION_WITHDRAWN",
              Map.of("actionId", actionId.toString()));
          if (support.currentState(a.investigationId()) == InvestigationState.AWAITING_ACTION
              && support.openActions(a.investigationId()).isEmpty()) {
            support.transition(
                ctx,
                scope,
                a.investigationId(),
                InvestigationState.INVESTIGATING,
                null,
                "no open action remains");
          }
          return support.actionView(a, null);
        });
  }

  /**
   * The assignee states that the action is complete. The claim changes nothing in memory. When
   * every open action is claimed, verification is scheduled: the investigation moves to
   * AWAITING_VERIFICATION and every connector read-back requirement with immediate timing is queued
   * for the verification process.
   */
  public ActionView claim(CommandContext ctx, UUID actionId, ClaimCommand cmd) {
    if (cmd == null) {
      throw new ValidationException("BODY_REQUIRED", "A request body is required");
    }
    requireText(cmd.statement(), 2000, "statement");
    List<UUID> evidence = cmd.evidenceIds() == null ? List.of() : cmd.evidenceIds();
    return runner.execute(
        ctx,
        "investigation.action.claim",
        scope -> {
          authorisation.require(ctx, Action.ACTION_CLAIM);
          if (ctx.actor().type() != ActorType.HUMAN) {
            throw new AuthorisationDeniedException(
                Action.ACTION_CLAIM.code(), "Only a person can claim");
          }
          ActionRow a = requireAction(actionId);
          UUID investigationId = a.investigationId();
          scope.detail("actionId", actionId);
          scope.detail("investigationId", investigationId);
          if (!ctx.actor().id().equals(a.assigneeId())) {
            throw new AuthorisationDeniedException(
                Action.ACTION_CLAIM.code(),
                "Only the assignee may claim that the action is complete");
          }
          requireInState(investigationId, InvestigationState.AWAITING_ACTION);
          String state = support.actionState(actionId, null);
          if (!state.equals("REQUESTED") && !state.equals("IN_PROGRESS")) {
            throw new ConflictException(
                "ACTION_NOT_CLAIMABLE", "An action in state " + state + " cannot be claimed");
          }
          if (requirementsCovering(investigationId, actionId).isEmpty()) {
            throw new ConflictException(
                "NO_VERIFICATION_REQUIREMENT",
                "A verification requirement must cover the action before it can be claimed");
          }
          for (UUID evidenceId : evidence) {
            evidenceService.getWithinCommand(
                ctx, evidenceId); // the cited evidence must exist and be readable
          }
          Instant now = support.now();
          UUID claimId = UUID.randomUUID();
          repository.insertClaim(
              new ClaimRow(claimId, actionId, ctx.actor().id(), cmd.statement(), evidence, now),
              scope.commandId());
          repository.insertActionState(
              actionId,
              ActionState.COMPLETED_CLAIMED.name(),
              null,
              ctx.actor().id(),
              now,
              scope.commandId());
          support.event(
              ctx,
              scope,
              investigationId,
              "ACTION_CLAIMED",
              Map.of(
                  "actionId",
                  actionId.toString(),
                  "claimId",
                  claimId.toString(),
                  "basis",
                  "ASSERTED"));
          scope.detail("claimId", claimId);
          boolean allClaimed =
              support.openActions(investigationId).stream()
                  .allMatch(
                      x -> support.actionState(x.actionId(), null).equals("COMPLETED_CLAIMED"));
          if (allClaimed) {
            support.transition(
                ctx,
                scope,
                investigationId,
                InvestigationState.ACTION_CLAIMED,
                null,
                "all actions claimed");
            support.transition(
                ctx,
                scope,
                investigationId,
                InvestigationState.AWAITING_VERIFICATION,
                null,
                "verification scheduled");
            for (RequirementRow r : repository.requirementsOf(investigationId, null)) {
              // "periodic" requirements (FR-I-13) are verified now as well; their re-checks start
              // after a verified closure.
              String timingKind = support.tree(r.timingJson()).path("kind").asString();
              if (r.method().equals("CONNECTOR_READBACK") && timingKind.equals("scheduled")) {
                // FR-I-05: read back at the stated time, or now if that time has passed.
                Instant at = Instant.parse(support.tree(r.timingJson()).path("at").asString());
                Instant due = at.isAfter(support.now()) ? at : support.now();
                outbox.publish(
                    ctx.correlationId(),
                    "investigation",
                    investigationId.toString(),
                    "investigation.verification_due",
                    investigationId.toString(),
                    Map.<String, Object>of(
                        "investigationId", investigationId.toString(),
                        "requirementId", r.requirementId().toString()),
                    due);
                support.event(
                    ctx,
                    scope,
                    investigationId,
                    "VERIFICATION_DUE_AT",
                    Map.of("requirementId", r.requirementId().toString(), "dueAt", due.toString()));
              } else if (r.method().equals("CONNECTOR_READBACK")
                  && (timingKind.equals("immediate") || timingKind.equals("periodic"))) {
                outbox.publish(
                    ctx,
                    "investigation",
                    investigationId.toString(),
                    "investigation.verification_due",
                    investigationId.toString(),
                    Map.of(
                        "investigationId", investigationId.toString(),
                        "requirementId", r.requirementId().toString()));
              }
            }
          }
          return support.actionView(a, null);
        });
  }

  /** Requirements that apply to the action: its own, and those of the whole investigation. */
  List<RequirementRow> requirementsCovering(UUID investigationId, UUID actionId) {
    return repository.requirementsOf(investigationId, null).stream()
        .filter(r -> r.actionId() == null || r.actionId().equals(actionId))
        .toList();
  }

  private ActionRow requireAction(UUID actionId) {
    return repository
        .findAction(actionId)
        .orElseThrow(() -> new NotFoundException("Action not found"));
  }

  private void requireInState(UUID investigationId, InvestigationState expected) {
    InvestigationState actual = support.currentState(investigationId);
    if (actual != expected) {
      throw new ConflictException(
          "INVESTIGATION_NOT_" + expected.name(),
          "The investigation is " + actual + ", not " + expected);
    }
  }

  private void requireActionState(UUID actionId, ActionState expected) {
    String actual = support.actionState(actionId, null);
    if (!actual.equals(expected.name())) {
      throw new ConflictException(
          "ACTION_NOT_" + expected.name(), "The action is " + actual + ", not " + expected);
    }
  }

  private static void requireText(String value, int max, String field) {
    if (value == null || value.isBlank() || value.length() > max) {
      throw new ValidationException(
          "FIELD_INVALID", field + " is required and at most " + max + " characters");
    }
  }

  private static Impact parseImpact(String impact) {
    try {
      return Impact.valueOf(impact == null ? "MEDIUM" : impact);
    } catch (IllegalArgumentException e) {
      throw new ValidationException(
          "IMPACT_INVALID", "impactClass must be LOW, MEDIUM, HIGH or CRITICAL");
    }
  }
}
