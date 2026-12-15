package com.continuum.investigation.api;

import com.continuum.investigation.app.ActionService;
import com.continuum.investigation.app.ActionService.ClaimCommand;
import com.continuum.investigation.app.ActionService.RequestActionCommand;
import com.continuum.investigation.app.ApprovalService;
import com.continuum.investigation.app.ApprovalService.DecisionCommand;
import com.continuum.investigation.app.InvestigationExportService;
import com.continuum.investigation.app.InvestigationService;
import com.continuum.investigation.app.InvestigationService.CreateCommand;
import com.continuum.investigation.app.InvestigationService.DetailsCommand;
import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.app.InvestigationViews.ApprovalRequestView;
import com.continuum.investigation.app.InvestigationViews.EventView;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.app.InvestigationViews.NotificationView;
import com.continuum.investigation.app.InvestigationViews.RequirementView;
import com.continuum.investigation.app.InvestigationViews.SummaryView;
import com.continuum.investigation.app.OutcomeService;
import com.continuum.investigation.app.OutcomeService.CloseCommand;
import com.continuum.investigation.app.OutcomeService.RiskProposal;
import com.continuum.investigation.app.VerificationService;
import com.continuum.investigation.app.VerificationService.AttestCommand;
import com.continuum.investigation.app.VerificationService.DefineCommand;
import com.continuum.platform.actor.CommandContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

/**
 * Persistent investigations, actions and claims, approvals, independent verification, outcomes and
 * reopening. Every state-changing call is a command with one audit record; there is no call that
 * writes an observed fact or that can disable anything in another system.
 */
@RestController
@RequestMapping(path = "/api/v1/investigations", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Investigations")
public class InvestigationController {

  public record ReasonRequest(@jakarta.validation.constraints.NotBlank String reason) {}

  private final InvestigationService investigations;
  private final ActionService actions;
  private final ApprovalService approvals;
  private final VerificationService verification;
  private final OutcomeService outcomes;
  private final InvestigationExportService exports;

  public InvestigationController(
      InvestigationService investigations,
      ActionService actions,
      ApprovalService approvals,
      VerificationService verification,
      OutcomeService outcomes,
      InvestigationExportService exports) {
    this.investigations = investigations;
    this.actions = actions;
    this.approvals = approvals;
    this.verification = verification;
    this.outcomes = outcomes;
    this.exports = exports;
  }

  @PostMapping
  @Operation(
      operationId = "createInvestigation",
      summary =
          "Create an investigation from a finding, or manually without one (then a title is"
              + " required). A finding belongs to at most one investigation: asking again returns"
              + " the existing one (200) and creates nothing",
      responses = {
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "201",
            description = "Created",
            content =
                @io.swagger.v3.oas.annotations.media.Content(
                    schema =
                        @io.swagger.v3.oas.annotations.media.Schema(
                            implementation = InvestigationView.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200",
            description = "The finding already has an investigation",
            content =
                @io.swagger.v3.oas.annotations.media.Content(
                    schema =
                        @io.swagger.v3.oas.annotations.media.Schema(
                            implementation = InvestigationView.class)))
      })
  public ResponseEntity<InvestigationView> create(
      CommandContext ctx, @RequestBody CreateCommand body) {
    InvestigationView view = investigations.create(ctx, body);
    return ResponseEntity.status(view.alreadyExisted() ? HttpStatus.OK : HttpStatus.CREATED)
        .body(view);
  }

  @GetMapping
  @Operation(
      operationId = "listInvestigations",
      summary = "List investigations, optionally by current state")
  public List<SummaryView> list(
      CommandContext ctx,
      @RequestParam(required = false) String state,
      @RequestParam(defaultValue = "100") int limit) {
    return investigations.list(ctx, state, limit);
  }

  @GetMapping("/{id}")
  @Operation(
      operationId = "getInvestigation",
      summary =
          "An investigation, now or as it was at asOf (the latest rows recorded at or before that instant)")
  public InvestigationView get(
      CommandContext ctx, @PathVariable UUID id, @RequestParam(required = false) Instant asOf) {
    return investigations.get(ctx, id, asOf);
  }

  @GetMapping("/{id}/timeline")
  @Operation(operationId = "getInvestigationTimeline", summary = "The investigation's own timeline")
  public List<EventView> timeline(
      CommandContext ctx, @PathVariable UUID id, @RequestParam(required = false) Instant asOf) {
    return investigations.timeline(ctx, id, asOf);
  }

  @PostMapping("/{id}/details")
  @Operation(
      operationId = "updateInvestigationDetails",
      summary = "Change owner, scope or hypothesis (a new version)")
  public InvestigationView details(
      CommandContext ctx, @PathVariable UUID id, @RequestBody DetailsCommand body) {
    return investigations.updateDetails(ctx, id, body);
  }

  /**
   * Body of a finding link. Named distinctly: the assurance API has its own link request, and two
   * schemas with one name would overwrite each other in the published document.
   */
  public record InvestigationFindingLink(UUID findingId) {}

  @PostMapping("/{id}/findings")
  @Operation(
      operationId = "linkInvestigationFinding",
      summary =
          "Link a further finding to an open investigation (a finding belongs to at most one"
              + " investigation; linking it again changes nothing)")
  public InvestigationView linkFinding(
      CommandContext ctx, @PathVariable UUID id, @RequestBody InvestigationFindingLink body) {
    return investigations.linkFinding(ctx, id, body == null ? null : body.findingId());
  }

  @PostMapping("/{id}/start")
  @Operation(
      operationId = "startInvestigation",
      summary = "OPEN to INVESTIGATING: analysis started")
  public InvestigationView start(CommandContext ctx, @PathVariable UUID id) {
    return investigations.start(ctx, id);
  }

  @PostMapping("/{id}/reopen")
  @Operation(
      operationId = "reopenInvestigation",
      summary =
          "Reopen a closed investigation by an authorised person; the closure stays in the history")
  public InvestigationView reopen(
      CommandContext ctx, @PathVariable UUID id, @RequestBody ReasonRequest body) {
    return investigations.reopen(ctx, id, body.reason());
  }

  @PostMapping("/{id}/actions")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "requestRemediationAction",
      summary =
          "Request a remediation action. A high or critical impact action creates an approval request")
  public ActionView requestAction(
      CommandContext ctx, @PathVariable UUID id, @RequestBody RequestActionCommand body) {
    return actions.request(ctx, id, body);
  }

  @PostMapping("/actions/{actionId}/start")
  @Operation(operationId = "startRemediationAction", summary = "Start work on an action")
  public ActionView startAction(CommandContext ctx, @PathVariable UUID actionId) {
    return actions.start(ctx, actionId);
  }

  @PostMapping("/actions/{actionId}/withdraw")
  @Operation(
      operationId = "withdrawRemediationAction",
      summary = "Withdraw an action, by the owner or an approver, with a reason")
  public ActionView withdrawAction(
      CommandContext ctx, @PathVariable UUID actionId, @RequestBody ReasonRequest body) {
    return actions.withdraw(ctx, actionId, body.reason());
  }

  @PostMapping("/actions/{actionId}/claims")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "claimRemediationAction",
      summary =
          "The assignee claims the action is complete. A claim is an assertion; it changes nothing in memory")
  public ActionView claim(
      CommandContext ctx, @PathVariable UUID actionId, @RequestBody ClaimCommand body) {
    return actions.claim(ctx, actionId, body);
  }

  @PostMapping("/{id}/verification-requirements")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "defineVerificationRequirement",
      summary =
          "Define what must be independently verified, by which method and under which independence rule")
  public RequirementView defineRequirement(
      CommandContext ctx, @PathVariable UUID id, @RequestBody DefineCommand body) {
    return verification.define(ctx, id, body);
  }

  @PostMapping("/verification-requirements/{requirementId}/runs")
  @Operation(
      operationId = "runVerification",
      summary = "Run a connector read-back verification now (not by the claimant)")
  public RequirementView run(CommandContext ctx, @PathVariable UUID requirementId) {
    return verification.runNow(ctx, requirementId);
  }

  @PostMapping("/verification-requirements/{requirementId}/attestations")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "attestVerification",
      summary = "Record an independent attestation citing evidence (not by the claimant)")
  public RequirementView attest(
      CommandContext ctx, @PathVariable UUID requirementId, @RequestBody AttestCommand body) {
    return verification.attest(ctx, requirementId, body);
  }

  public record ExceptionRequest(
      @jakarta.validation.constraints.NotNull UUID requirementId,
      @jakarta.validation.constraints.NotBlank String justification) {}

  @PostMapping("/{id}/verification-exceptions")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "requestVerificationException",
      summary = "Ask an approver to allow an attestation where a connector read-back is possible")
  public ApprovalRequestView requestException(
      CommandContext ctx, @PathVariable UUID id, @RequestBody ExceptionRequest body) {
    return approvals.requestException(ctx, id, body.requirementId(), body.justification());
  }

  @PostMapping("/{id}/risk-acceptance-proposals")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "proposeRiskAcceptance",
      summary =
          "Propose accepting the risk, with a justification and an expiry; a risk acceptor decides")
  public ApprovalRequestView proposeRisk(
      CommandContext ctx, @PathVariable UUID id, @RequestBody RiskProposal body) {
    return outcomes.proposeRiskAcceptance(ctx, id, body);
  }

  @GetMapping("/approval-requests/{requestId}")
  @Operation(
      operationId = "getApprovalRequest",
      summary = "An approval request with the decision package and its hash")
  public ApprovalRequestView approvalRequest(CommandContext ctx, @PathVariable UUID requestId) {
    return approvals.get(ctx, requestId);
  }

  @PostMapping("/approval-requests/{requestId}/decision")
  @Operation(
      operationId = "decideApprovalRequest",
      summary = "Approve or reject, quoting the hash of the package that was shown")
  public ApprovalRequestView decide(
      CommandContext ctx, @PathVariable UUID requestId, @RequestBody DecisionCommand body) {
    return approvals.decide(ctx, requestId, body);
  }

  @PostMapping("/{id}/outcomes")
  @Operation(
      operationId = "recordInvestigationOutcome",
      summary =
          "Close with an outcome other than risk_accepted; resolved_verified is refused unless every required verification is verified")
  public InvestigationView close(
      CommandContext ctx, @PathVariable UUID id, @RequestBody CloseCommand body) {
    return outcomes.close(ctx, id, body);
  }

  @GetMapping("/{id}/export")
  @Operation(
      operationId = "exportInvestigation",
      summary = "The full evidentiary record as JSON, with every evidence hash and a content hash")
  public JsonNode export(CommandContext ctx, @PathVariable UUID id) {
    return exports.export(ctx, id);
  }

  @GetMapping("/{id}/export/pdf")
  @Operation(
      operationId = "exportInvestigationPdf",
      summary =
          "The same evidentiary record rendered as a PDF (base64, with its SHA-256); the PDF states the record's content hash and the JSON export stays authoritative")
  public InvestigationExportService.PdfExport exportPdf(CommandContext ctx, @PathVariable UUID id) {
    return exports.exportPdf(ctx, id);
  }

  @GetMapping("/notifications")
  @Operation(
      operationId = "listMyInvestigationNotifications",
      summary = "Notifications addressed to the caller")
  public List<NotificationView> notifications(
      CommandContext ctx, @RequestParam(defaultValue = "50") int limit) {
    return investigations.myNotifications(ctx, limit);
  }
}
