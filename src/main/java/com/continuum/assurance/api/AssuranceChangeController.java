package com.continuum.assurance.api;

import com.continuum.assurance.app.AssuranceInvestigationService;
import com.continuum.assurance.app.ReassessmentService;
import com.continuum.assurance.app.RunCurrencyService;
import com.continuum.platform.actor.CommandContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Change intelligence and persistent investigation of assurance findings (AP-3 M3). Staleness is
 * computed and shown; reassessment and investigation are started by a person. Nothing here changes
 * a verdict, a review or a signed decision.
 */
@RestController
@RequestMapping(path = "/api/v1/assurance", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Assurance change intelligence")
public class AssuranceChangeController {

  public record OpenInvestigationRequest(
      @Size(max = 200) String title,
      UUID ownerId,
      @Size(max = 2000) String hypothesis,
      @Size(max = 20) String priority) {}

  public record LinkFindingRequest(
      @NotNull UUID runId, @NotNull Integer findingNo, @Size(max = 1000) String note) {}

  @io.swagger.v3.oas.annotations.media.Schema(name = "ReassessRunRequest")
  public record ReassessRequest(
      @NotBlank @Size(max = 2000) String reason,
      UUID hrSnapshotId,
      UUID identitySnapshotId,
      UUID decisionSnapshotId) {}

  private final RunCurrencyService currency;
  private final ReassessmentService reassessments;
  private final AssuranceInvestigationService investigations;

  public AssuranceChangeController(
      RunCurrencyService currency,
      ReassessmentService reassessments,
      AssuranceInvestigationService investigations) {
    this.currency = currency;
    this.reassessments = reassessments;
    this.investigations = investigations;
  }

  @GetMapping("/runs/{id}/staleness")
  @Operation(
      operationId = "getRunStaleness",
      summary = "Whether a run still reflects its data, with every reason it may not")
  public RunCurrencyService.CurrencyView staleness(CommandContext ctx, @PathVariable UUID id) {
    return currency.get(ctx, id);
  }

  @PostMapping(path = "/runs/{id}/reassess", consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "reassessAssuranceRun",
      summary = "A person starts a reassessment: a new run, with the differences recorded")
  public ReassessmentService.ReassessmentView reassess(
      CommandContext ctx, @PathVariable UUID id, @Valid @RequestBody ReassessRequest r) {
    Map<String, UUID> snapshots = new LinkedHashMap<>();
    if (r.hrSnapshotId() != null) {
      snapshots.put("HR", r.hrSnapshotId());
    }
    if (r.identitySnapshotId() != null) {
      snapshots.put("IDENTITY", r.identitySnapshotId());
    }
    if (r.decisionSnapshotId() != null) {
      snapshots.put("REVIEW_DECISION", r.decisionSnapshotId());
    }
    return reassessments.reassess(ctx, id, r.reason(), snapshots);
  }

  @GetMapping("/runs/{id}/reassessments")
  @Operation(
      operationId = "listRunReassessments",
      summary = "Reassessments of, or resulting in, a run, with the recorded differences")
  public List<ReassessmentService.ReassessmentView> listReassessments(
      CommandContext ctx, @PathVariable UUID id) {
    return reassessments.list(ctx, id);
  }

  @PostMapping(path = "/runs/{id}/findings/{findingNo}/investigation")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "openInvestigationFromFinding",
      summary = "Open an investigation from an assurance finding (or return the existing one)")
  public AssuranceInvestigationService.LinkedInvestigation open(
      CommandContext ctx,
      @PathVariable UUID id,
      @PathVariable int findingNo,
      @Valid @RequestBody(required = false) OpenInvestigationRequest r) {
    OpenInvestigationRequest req =
        r == null ? new OpenInvestigationRequest(null, null, null, null) : r;
    return investigations.open(
        ctx,
        new AssuranceInvestigationService.OpenCommand(
            id, findingNo, req.title(), req.ownerId(), req.hypothesis(), req.priority()));
  }

  @PostMapping(
      path = "/investigations/{investigationId}/findings",
      consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "linkFindingToInvestigation",
      summary = "Link another assurance finding to an existing investigation")
  public AssuranceInvestigationService.LinkedInvestigation link(
      CommandContext ctx,
      @PathVariable UUID investigationId,
      @Valid @RequestBody LinkFindingRequest r) {
    return investigations.link(ctx, investigationId, r.runId(), r.findingNo(), r.note());
  }

  @GetMapping("/investigations/{investigationId}/explanation")
  @Operation(
      operationId = "explainAssuranceInvestigation",
      summary = "Why an investigation was opened, what changed since, and the human decisions")
  public AssuranceInvestigationService.Explanation explain(
      CommandContext ctx, @PathVariable UUID investigationId) {
    return investigations.explain(ctx, investigationId);
  }
}
