package com.continuum.investigation.app;

import com.continuum.investigation.app.InvestigationViews.ApprovalRequestView;
import com.continuum.investigation.domain.Lifecycle.ApprovalSubject;
import com.continuum.investigation.domain.Lifecycle.Decision;
import com.continuum.investigation.domain.Lifecycle.InvestigationState;
import com.continuum.investigation.persistence.InvestigationRepository;
import com.continuum.investigation.persistence.InvestigationRepository.ApprovalRow;
import com.continuum.investigation.persistence.InvestigationRepository.RequestRow;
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
import com.continuum.platform.tenancy.TenantTransactions;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * Approvals with decision packages. A request holds the package the approver is shown, with its
 * hash. A decision must quote that hash, so the approver can only approve what was rendered to them
 * (P4-AC-07), and the package is never edited. Separation of duty: the requester cannot approve
 * (SEC-51) and the owner of an investigation cannot record a risk acceptance for it (SEC-52).
 */
@Service
public class ApprovalService {

  public record DecisionCommand(String decision, String justification, String packageHash) {}

  private final InvestigationRepository repository;
  private final InvestigationSupport support;
  private final OutcomeService outcomes;
  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;

  public ApprovalService(
      InvestigationRepository repository,
      InvestigationSupport support,
      OutcomeService outcomes,
      CommandRunner runner,
      TenantTransactions transactions,
      AuthorisationService authorisation) {
    this.repository = repository;
    this.support = support;
    this.outcomes = outcomes;
    this.runner = runner;
    this.transactions = transactions;
    this.authorisation = authorisation;
  }

  /** Stores a request and its package. Called inside the requesting command. */
  static UUID insertRequest(
      InvestigationRepository repository,
      InvestigationSupport support,
      CommandContext ctx,
      CommandScope scope,
      UUID investigationId,
      ApprovalSubject subject,
      UUID subjectId,
      Map<String, Object> pkg,
      Instant now) {
    UUID requestId = UUID.randomUUID();
    JsonNode tree = support.treeOf(pkg);
    byte[] hash = InvestigationSupport.canonicalHash(tree);
    repository.insertRequest(
        new RequestRow(
            requestId,
            investigationId,
            subject.name(),
            subjectId,
            ctx.actor().id(),
            now,
            support.toJson(pkg),
            HexFormat.of().formatHex(hash)),
        hash,
        scope.commandId());
    support.event(
        ctx,
        scope,
        investigationId,
        "APPROVAL_REQUESTED",
        Map.of("requestId", requestId.toString(), "subject", subject.name()));
    scope.detail("approvalRequestId", requestId);
    return requestId;
  }

  /** An exception to the method-preference rule: a person attests where a read-back is possible. */
  public ApprovalRequestView requestException(
      CommandContext ctx, UUID investigationId, UUID requirementId, String justification) {
    if (justification == null || justification.isBlank() || justification.length() > 2000) {
      throw new ValidationException("JUSTIFICATION_REQUIRED", "A justification is required");
    }
    return runner.execute(
        ctx,
        "investigation.approval.request_exception",
        scope -> {
          authorisation.require(ctx, Action.APPROVAL_REQUEST);
          scope.detail("investigationId", investigationId);
          scope.detail("requirementId", requirementId);
          support.requireInvestigation(investigationId);
          var requirement =
              repository
                  .findRequirement(requirementId)
                  .filter(r -> r.investigationId().equals(investigationId))
                  .orElseThrow(() -> new NotFoundException("Requirement not found"));
          Map<String, Object> pkg = new LinkedHashMap<>();
          pkg.put("subject", ApprovalSubject.EXCEPTION.name());
          pkg.put("investigationId", investigationId.toString());
          pkg.put("requirementId", requirementId.toString());
          pkg.put("method", requirement.method());
          pkg.put("justification", justification);
          pkg.put("requestedBy", ctx.actor().id().toString());
          UUID requestId =
              insertRequest(
                  repository,
                  support,
                  ctx,
                  scope,
                  investigationId,
                  ApprovalSubject.EXCEPTION,
                  requirementId,
                  pkg,
                  support.now());
          return support.requestView(repository.findRequest(requestId).orElseThrow());
        });
  }

  public ApprovalRequestView get(CommandContext ctx, UUID requestId) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.INVESTIGATION_READ);
          return support.requestView(
              repository
                  .findRequest(requestId)
                  .orElseThrow(() -> new NotFoundException("Approval request not found")));
        });
  }

  public ApprovalRequestView decide(CommandContext ctx, UUID requestId, DecisionCommand cmd) {
    if (cmd == null || cmd.decision() == null || cmd.packageHash() == null) {
      throw new ValidationException(
          "DECISION_FIELDS_REQUIRED", "decision and packageHash are required");
    }
    if (cmd.justification() == null
        || cmd.justification().isBlank()
        || cmd.justification().length() > 2000) {
      throw new ValidationException("JUSTIFICATION_REQUIRED", "A justification is required");
    }
    Decision decision;
    try {
      decision = Decision.valueOf(cmd.decision());
    } catch (IllegalArgumentException e) {
      throw new ValidationException("DECISION_INVALID", "decision must be APPROVED or REJECTED");
    }
    return runner.execute(
        ctx,
        "investigation.approval.decide",
        scope -> {
          RequestRow request =
              repository
                  .findRequest(requestId)
                  .orElseThrow(() -> new NotFoundException("Approval request not found"));
          ApprovalSubject subject = ApprovalSubject.valueOf(request.subjectKind());
          authorisation.require(
              ctx,
              subject == ApprovalSubject.OUTCOME
                  ? Action.OUTCOME_RISK_ACCEPT
                  : Action.APPROVAL_DECIDE);
          if (ctx.actor().type() != ActorType.HUMAN) {
            throw new AuthorisationDeniedException(
                "approval.decide", "Only a person can decide an approval");
          }
          UUID investigationId = request.investigationId();
          scope.detail("approvalRequestId", requestId);
          scope.detail("investigationId", investigationId);
          scope.detail("subject", subject.name());
          if (repository.approvalOfRequest(requestId).isPresent()) {
            throw new ConflictException("ALREADY_DECIDED", "This request has already been decided");
          }
          // SEC-51: the requester of an action cannot approve it. SEC-52: the owner cannot accept
          // the risk.
          if (ctx.actor().id().equals(request.requestedBy())) {
            throw new AuthorisationDeniedException(
                "approval.decide", "SEC-51: the requester cannot approve their own request");
          }
          if (subject == ApprovalSubject.OUTCOME
              && ctx.actor().id().equals(support.currentVersion(investigationId).ownerId())) {
            throw new AuthorisationDeniedException(
                Action.OUTCOME_RISK_ACCEPT.code(),
                "SEC-52: the owner cannot record a risk acceptance for their own investigation");
          }
          // What the approver saw must be what is stored, and what is stored must still hash to
          // itself.
          byte[] stored = InvestigationSupport.canonicalHash(support.tree(request.packageJson()));
          if (!HexFormat.of().formatHex(stored).equals(request.packageHashHex())) {
            throw new ConflictException(
                "PACKAGE_INTEGRITY", "The stored decision package does not match its hash");
          }
          if (!request.packageHashHex().equalsIgnoreCase(cmd.packageHash())) {
            throw new ConflictException(
                "PACKAGE_CHANGED",
                "The decision package differs from the one the approver was shown");
          }
          UUID approvalId = UUID.randomUUID();
          repository.insertApproval(
              new ApprovalRow(
                  approvalId,
                  requestId,
                  ctx.actor().id(),
                  decision.name(),
                  cmd.justification(),
                  request.packageHashHex(),
                  support.now()),
              stored,
              scope.commandId());
          scope.detail("approvalId", approvalId);
          scope.detail("decision", decision.name());
          support.event(
              ctx,
              scope,
              investigationId,
              "APPROVAL_DECIDED",
              Map.of(
                  "requestId",
                  requestId.toString(),
                  "approvalId",
                  approvalId.toString(),
                  "decision",
                  decision.name()));
          applyDecision(ctx, scope, request, subject, decision, approvalId, cmd.justification());
          return support.requestView(request);
        });
  }

  private void applyDecision(
      CommandContext ctx,
      CommandScope scope,
      RequestRow request,
      ApprovalSubject subject,
      Decision decision,
      UUID approvalId,
      String justification) {
    UUID investigationId = request.investigationId();
    switch (subject) {
      case ACTION -> {
        if (decision == Decision.APPROVED) {
          support.transition(
              ctx,
              scope,
              investigationId,
              InvestigationState.AWAITING_ACTION,
              null,
              "action approved");
        } else {
          repository.insertActionState(
              request.subjectId(),
              "WITHDRAWN",
              "approval rejected",
              ctx.actor().id(),
              support.now(),
              scope.commandId());
          boolean others = !support.openActions(investigationId).isEmpty();
          support.transition(
              ctx,
              scope,
              investigationId,
              others ? InvestigationState.AWAITING_ACTION : InvestigationState.INVESTIGATING,
              null,
              "action rejected");
        }
      }
      case OUTCOME -> {
        if (decision == Decision.APPROVED) {
          outcomes.recordRiskAcceptance(ctx, scope, request, approvalId, justification);
        } else {
          boolean others = !support.openActions(investigationId).isEmpty();
          support.transition(
              ctx,
              scope,
              investigationId,
              others ? InvestigationState.AWAITING_ACTION : InvestigationState.INVESTIGATING,
              null,
              "risk acceptance rejected");
        }
      }
      case EXCEPTION -> {
        // An approved exception is read by VerificationService when a person attests; nothing else
        // changes.
      }
    }
  }
}
