package com.continuum.investigation.app;

import com.continuum.investigation.app.InvestigationViews.ApprovalRequestView;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.domain.InvestigationStateMachine;
import com.continuum.investigation.domain.InvestigationStateMachine.ClosureFacts;
import com.continuum.investigation.domain.InvestigationStateMachine.RequirementStatus;
import com.continuum.investigation.domain.Lifecycle.ApprovalSubject;
import com.continuum.investigation.domain.Lifecycle.InvestigationState;
import com.continuum.investigation.domain.Lifecycle.OutcomeKind;
import com.continuum.investigation.persistence.InvestigationRepository;
import com.continuum.investigation.persistence.InvestigationRepository.OutcomeRow;
import com.continuum.investigation.persistence.InvestigationRepository.RequestRow;
import com.continuum.investigation.persistence.InvestigationRepository.RequirementRow;
import com.continuum.investigation.persistence.InvestigationRepository.ResultRow;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.outbox.OutboxPublisher;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * Closing an investigation, accepting a risk, and reopening. The closure guards are the pure
 * functions of {@link InvestigationStateMachine}; this class gathers the facts they need and writes
 * the result. A refused closure is a conflict, so it is audited as REJECTED and nothing is written
 * (P4-AC-02). Risk acceptance is a proposal that a separate person approves (SEC-52), with a
 * justification and an expiry; when the expiry passes a delayed event reopens the investigation by
 * the named system process (P4-AC-06).
 */
@Service
public class OutcomeService {

  public static final String RISK_EXPIRED_EVENT = "investigation.risk_acceptance_expired";

  public record CloseCommand(String kind, String summary, UUID referenceId) {}

  public record RiskProposal(String justification, Instant expiresAt) {}

  private final InvestigationRepository repository;
  private final InvestigationSupport support;
  private final CommandRunner runner;
  private final AuthorisationService authorisation;
  private final OutboxPublisher outbox;
  private final VerificationService verification;

  public OutcomeService(
      InvestigationRepository repository,
      InvestigationSupport support,
      CommandRunner runner,
      AuthorisationService authorisation,
      OutboxPublisher outbox,
      VerificationService verification) {
    this.verification = verification;
    this.repository = repository;
    this.support = support;
    this.runner = runner;
    this.authorisation = authorisation;
    this.outbox = outbox;
  }

  /** Closes with any outcome except RISK_ACCEPTED, which has its own approved path. */
  public InvestigationView close(CommandContext ctx, UUID investigationId, CloseCommand cmd) {
    if (cmd == null || cmd.kind() == null) {
      throw new ValidationException("OUTCOME_KIND_REQUIRED", "kind is required");
    }
    OutcomeKind kind;
    try {
      kind = OutcomeKind.valueOf(cmd.kind());
    } catch (IllegalArgumentException e) {
      throw new ValidationException("OUTCOME_KIND_INVALID", "Unknown outcome kind");
    }
    if (kind == OutcomeKind.RISK_ACCEPTED) {
      throw new ValidationException(
          "USE_RISK_ACCEPTANCE_PROPOSAL",
          "A risk acceptance is proposed and approved, not recorded directly");
    }
    if (cmd.summary() == null || cmd.summary().isBlank() || cmd.summary().length() > 2000) {
      throw new ValidationException(
          "SUMMARY_REQUIRED", "A summary of at most 2000 characters is required");
    }
    return runner.execute(
        ctx,
        "investigation.close",
        scope -> {
          authorisation.require(ctx, Action.INVESTIGATION_CLOSE);
          if (ctx.actor().type() != ActorType.HUMAN) {
            throw new AuthorisationDeniedException(
                Action.INVESTIGATION_CLOSE.code(), "Only a person can record an outcome");
          }
          scope.detail("investigationId", investigationId);
          scope.detail("outcomeKind", kind.name());
          support.requireInvestigation(investigationId);
          if (cmd.referenceId() != null
              && repository.findInvestigation(cmd.referenceId()).isEmpty()) {
            throw new ValidationException(
                "REFERENCE_UNKNOWN", "The referenced investigation does not exist");
          }
          ClosureFacts facts =
              facts(
                  investigationId, false, false, cmd.summary() != null, cmd.referenceId() != null);
          Optional<String> violation = InvestigationStateMachine.closureViolation(kind, facts);
          if (violation.isPresent()) {
            throw new ConflictException(
                violation.get(),
                "The investigation cannot be closed as " + kind + ": " + violation.get());
          }
          UUID outcomeId = UUID.randomUUID();
          repository.insertOutcome(
              new OutcomeRow(
                  outcomeId,
                  investigationId,
                  kind.name(),
                  ctx.actor().id(),
                  support.now(),
                  cmd.summary(),
                  null,
                  null,
                  cmd.referenceId()),
              scope.commandId());
          support.transition(
              ctx, scope, investigationId, InvestigationState.CLOSED, kind, cmd.summary());
          support.event(
              ctx,
              scope,
              investigationId,
              "OUTCOME_RECORDED",
              Map.of("outcomeId", outcomeId.toString(), "kind", kind.name()));
          if (kind == OutcomeKind.RESOLVED_VERIFIED) {
            // FR-I-13: requirements that need ongoing assurance are re-checked after closure.
            verification.schedulePeriodic(ctx, scope, investigationId, outcomeId);
          }
          scope.detail("outcomeId", outcomeId);
          return support.view(investigationId, null, false);
        });
  }

  /** An analyst proposes accepting the risk. A person with the risk_acceptor role then decides. */
  public ApprovalRequestView proposeRiskAcceptance(
      CommandContext ctx, UUID investigationId, RiskProposal cmd) {
    if (cmd == null
        || cmd.justification() == null
        || cmd.justification().isBlank()
        || cmd.justification().length() > 2000) {
      throw new ValidationException("JUSTIFICATION_REQUIRED", "A justification is required");
    }
    if (cmd.expiresAt() == null) {
      throw new ValidationException("EXPIRY_REQUIRED", "An expiry is required");
    }
    return runner.execute(
        ctx,
        "investigation.risk_acceptance.propose",
        scope -> {
          authorisation.require(ctx, Action.APPROVAL_REQUEST);
          scope.detail("investigationId", investigationId);
          var inv = support.requireInvestigation(investigationId);
          Instant now = support.now();
          if (!cmd.expiresAt().isAfter(now)) {
            throw new ValidationException("EXPIRY_IN_PAST", "The expiry must be in the future");
          }
          InvestigationState state = support.currentState(investigationId);
          if (state != InvestigationState.INVESTIGATING
              && state != InvestigationState.AWAITING_ACTION) {
            throw new ConflictException(
                "RISK_ACCEPTANCE_NOT_ALLOWED_IN_STATE",
                "A risk acceptance cannot be proposed while the investigation is " + state);
          }
          Map<String, Object> pkg = new LinkedHashMap<>();
          pkg.put("subject", ApprovalSubject.OUTCOME.name());
          pkg.put("investigationId", investigationId.toString());
          pkg.put("title", inv.title());
          pkg.put("priority", inv.priority());
          pkg.put(
              "findingIds",
              repository.findingsOf(investigationId).stream().map(UUID::toString).toList());
          pkg.put("justification", cmd.justification());
          pkg.put("expiresAt", cmd.expiresAt().toString());
          pkg.put(
              "openActionIds",
              support.openActions(investigationId).stream()
                  .map(a -> a.actionId().toString())
                  .toList());
          pkg.put("requestedBy", ctx.actor().id().toString());
          UUID requestId =
              ApprovalService.insertRequest(
                  repository,
                  support,
                  ctx,
                  scope,
                  investigationId,
                  ApprovalSubject.OUTCOME,
                  investigationId,
                  pkg,
                  now);
          support.transition(
              ctx,
              scope,
              investigationId,
              InvestigationState.AWAITING_APPROVAL,
              null,
              "risk acceptance proposed");
          return support.requestView(repository.findRequest(requestId).orElseThrow());
        });
  }

  /**
   * Called by {@link ApprovalService} inside the approving command, after the approval is stored:
   * records the outcome, closes, and schedules the expiry.
   */
  void recordRiskAcceptance(
      CommandContext ctx,
      CommandScope scope,
      RequestRow request,
      UUID approvalId,
      String justification) {
    UUID investigationId = request.investigationId();
    JsonNode pkg = support.tree(request.packageJson());
    Instant expiry = Instant.parse(pkg.get("expiresAt").asString());
    ClosureFacts facts = facts(investigationId, true, true, !justification.isBlank(), false);
    Optional<String> violation =
        InvestigationStateMachine.closureViolation(OutcomeKind.RISK_ACCEPTED, facts);
    if (violation.isPresent()) {
      throw new ConflictException(
          violation.get(), "The risk cannot be accepted: " + violation.get());
    }
    UUID outcomeId = UUID.randomUUID();
    repository.insertOutcome(
        new OutcomeRow(
            outcomeId,
            investigationId,
            OutcomeKind.RISK_ACCEPTED.name(),
            ctx.actor().id(),
            support.now(),
            justification,
            approvalId,
            expiry,
            null),
        scope.commandId());
    support.transition(
        ctx,
        scope,
        investigationId,
        InvestigationState.CLOSED,
        OutcomeKind.RISK_ACCEPTED,
        justification);
    support.event(
        ctx,
        scope,
        investigationId,
        "OUTCOME_RECORDED",
        Map.of(
            "outcomeId",
            outcomeId.toString(),
            "kind",
            OutcomeKind.RISK_ACCEPTED.name(),
            "expiresAt",
            expiry.toString()));
    outbox.publish(
        ctx.correlationId(),
        "investigation",
        investigationId.toString(),
        RISK_EXPIRED_EVENT,
        investigationId.toString(),
        Map.of("investigationId", investigationId.toString(), "outcomeId", outcomeId.toString()),
        expiry);
    scope.detail("outcomeId", outcomeId);
  }

  /**
   * The expiry event: if the investigation is still closed by that same risk acceptance, reopen it
   * by rule and tell the owner. A later closure, or an earlier reopening, makes the event a no-op.
   */
  public void handleRiskExpiry(
      CommandContext ctx, CommandScope scope, UUID investigationId, UUID outcomeId) {
    var state = repository.latestState(investigationId);
    if (state.isEmpty() || !state.get().state().equals(InvestigationState.CLOSED.name())) {
      scope.detail("skipped", "not closed");
      return;
    }
    List<OutcomeRow> outcomes = repository.outcomesOf(investigationId, null);
    OutcomeRow latest = outcomes.get(outcomes.size() - 1);
    if (!latest.outcomeId().equals(outcomeId)) {
      scope.detail("skipped", "a later outcome exists");
      return;
    }
    scope.detail("investigationId", investigationId);
    support.transition(
        ctx, scope, investigationId, InvestigationState.OPEN, null, "RISK_ACCEPTANCE_EXPIRED");
    support.event(
        ctx,
        scope,
        investigationId,
        "REOPENED_BY_RULE",
        Map.of("rule", "RISK_ACCEPTANCE_EXPIRED", "outcomeId", outcomeId.toString()));
    repository.insertNotification(
        support.currentVersion(investigationId).ownerId(),
        "INVESTIGATION_REOPENED",
        investigationId,
        outcomeId,
        support.toJson(Map.of("reason", "RISK_ACCEPTANCE_EXPIRED")),
        support.now(),
        scope.commandId());
  }

  /**
   * FR-I-10 "new contradicting event": the condition of a finding was observed again after it had
   * cleared (a new episode). If the investigation of the earlier episode is closed as resolved and
   * verified, that closure is contradicted: the investigation is reopened by rule as the system
   * process, the new episode is linked to it, and the owner is told. The closure stays in the
   * record. Any other closure (risk accepted, false positive, not applicable, duplicate,
   * superseded) did not claim the condition was gone, so it is left as it is, as is an
   * investigation that is not closed or a new episode already linked elsewhere.
   */
  public void handleContradictingEvent(
      CommandContext ctx, CommandScope scope, UUID findingId, UUID predecessorId) {
    scope.detail("findingId", findingId);
    scope.detail("predecessorId", predecessorId);
    Optional<UUID> investigation = repository.investigationOfFinding(predecessorId);
    if (investigation.isEmpty()) {
      scope.detail("skipped", "the earlier episode has no investigation");
      return;
    }
    UUID investigationId = investigation.get();
    scope.detail("investigationId", investigationId);
    if (support.currentState(investigationId) != InvestigationState.CLOSED) {
      scope.detail("skipped", "not closed");
      return;
    }
    List<OutcomeRow> outcomes = repository.outcomesOf(investigationId, null);
    OutcomeRow latest = outcomes.get(outcomes.size() - 1);
    if (!latest.kind().equals("RESOLVED_VERIFIED")) {
      scope.detail("skipped", "closed as " + latest.kind());
      return;
    }
    if (repository.investigationOfFinding(findingId).isPresent()) {
      scope.detail("skipped", "the new episode is already investigated");
      return;
    }
    Instant now = support.now();
    repository.linkFinding(investigationId, findingId, ctx.actor().id(), now, scope.commandId());
    support.transition(
        ctx, scope, investigationId, InvestigationState.OPEN, null, "CONTRADICTING_EVENT");
    support.event(
        ctx,
        scope,
        investigationId,
        "REOPENED_BY_RULE",
        Map.of(
            "rule",
            "CONTRADICTING_EVENT",
            "findingId",
            findingId.toString(),
            "predecessorId",
            predecessorId.toString(),
            "outcomeId",
            latest.outcomeId().toString()));
    repository.insertNotification(
        support.currentVersion(investigationId).ownerId(),
        "INVESTIGATION_REOPENED",
        investigationId,
        findingId,
        support.toJson(Map.of("reason", "CONTRADICTING_EVENT", "findingId", findingId.toString())),
        now,
        scope.commandId());
  }

  /** Gathers what the closure guards need. Must run inside a tenant transaction. */
  ClosureFacts facts(
      UUID investigationId,
      boolean approvedByRiskAcceptor,
      boolean hasExpiry,
      boolean hasReason,
      boolean hasReference) {
    InvestigationState state = support.currentState(investigationId);
    Instant since = repository.lastReopenedAt(investigationId).orElse(Instant.EPOCH);
    List<RequirementStatus> statuses = new ArrayList<>();
    for (RequirementRow r : repository.requirementsOf(investigationId, null)) {
      Optional<ResultRow> latest = repository.latestResult(r.requirementId());
      boolean verified =
          latest.isPresent()
              && latest.get().result().equals("VERIFIED")
              && !latest.get().attemptedAt().isBefore(since);
      statuses.add(new RequirementStatus(r.requirementId(), r.required(), verified));
    }
    return new ClosureFacts(
        state,
        statuses,
        support.openActions(investigationId).size(),
        approvedByRiskAcceptor,
        hasExpiry,
        hasReason,
        hasReference);
  }
}
