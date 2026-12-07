package com.continuum.assurance.api;

import com.continuum.assurance.app.AssessmentService;
import com.continuum.assurance.app.AssuranceEvidenceService;
import com.continuum.assurance.app.PopulationService;
import com.continuum.assurance.app.ReviewService;
import com.continuum.assurance.app.RunService;
import com.continuum.assurance.app.SubjectErasureService;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.error.ValidationException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Independent assurance: evidence, population snapshots, assessments (claims), runs, reviews and
 * replays. Every operation is authorised and audited by its service; this class only maps HTTP.
 */
@RestController
@RequestMapping(path = "/api/v1/assurance", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Assurance")
public class AssuranceController {

  public record EvidenceRequest(
      @NotBlank @Size(max = 200) String logicalRef,
      @NotBlank String purpose,
      @NotBlank @Size(max = 128) String sourceSystem,
      @NotBlank String contentType,
      @NotBlank String sensitivity,
      @Size(max = 64) String declaredSha256,
      @NotBlank String contentBase64) {}

  public record SnapshotRequest(
      @NotBlank String kind,
      @NotBlank @Size(max = 200) String logicalRef,
      @NotBlank @Size(max = 128) String sourceSystem,
      @NotNull Instant asOf,
      @Size(max = 64) String declaredSha256,
      @NotBlank String contentBase64) {}

  @io.swagger.v3.oas.annotations.media.Schema(name = "AssuranceReasonRequest")
  public record ReasonRequest(@NotBlank @Size(max = 500) String reason) {}

  public record PurgeRequest(@NotBlank @Size(max = 500) String reason, boolean early) {}

  public record RetentionRequest(int days) {}

  @io.swagger.v3.oas.annotations.media.Schema(name = "AssuranceErasureRequest")
  public record ErasureRequest(
      @NotNull @Size(min = 1, max = 100) List<@NotBlank @Size(max = 200) String> subjects,
      @NotBlank @Size(max = 500) String reason,
      Boolean purgeOriginals) {}

  /** {@code decisionSnapshotId} is required for families that test reviewer decisions. */
  public record RunRequest(
      @NotNull UUID versionId,
      @NotNull UUID hrSnapshotId,
      @NotNull UUID identitySnapshotId,
      UUID decisionSnapshotId) {}

  public record ReviewRequest(
      @NotBlank String disposition,
      @Size(max = 2000) String reason,
      List<Integer> findingNos,
      List<UUID> evidenceIds,
      UUID supersedesReviewId) {}

  public record ContentResponse(
      AssuranceEvidenceService.EvidenceView evidence, String contentBase64) {}

  private final AssuranceEvidenceService evidence;
  private final PopulationService populations;
  private final AssessmentService assessments;
  private final RunService runs;
  private final ReviewService reviews;
  private final SubjectErasureService erasures;

  public AssuranceController(
      AssuranceEvidenceService evidence,
      PopulationService populations,
      AssessmentService assessments,
      RunService runs,
      ReviewService reviews,
      SubjectErasureService erasures) {
    this.erasures = erasures;
    this.evidence = evidence;
    this.populations = populations;
    this.assessments = assessments;
    this.runs = runs;
    this.reviews = reviews;
  }

  // ------------------------------------------------------------------------------ evidence

  @PostMapping(path = "/evidence", consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "ingestEvidence",
      summary = "Store evidence: hashed, sealed with the platform key, immutable")
  public AssuranceEvidenceService.EvidenceView ingest(
      CommandContext ctx, @Valid @RequestBody EvidenceRequest r) {
    return evidence.ingest(
        ctx,
        new AssuranceEvidenceService.IngestCommand(
            r.logicalRef(),
            r.purpose(),
            r.sourceSystem(),
            r.contentType(),
            r.sensitivity(),
            r.declaredSha256(),
            decode(r.contentBase64())));
  }

  @GetMapping("/evidence")
  @Operation(operationId = "listAssuranceEvidence", summary = "Evidence metadata (never content)")
  public List<AssuranceEvidenceService.EvidenceView> listEvidence(
      CommandContext ctx, @RequestParam(defaultValue = "100") int limit) {
    return evidence.list(ctx, limit);
  }

  @GetMapping("/evidence/deletions")
  @Operation(
      operationId = "listEvidenceDeletions",
      summary = "Records that evidence existed and was deleted (no content, no personal data)")
  public List<AssuranceEvidenceService.DeletionView> deletions(
      CommandContext ctx, @RequestParam(defaultValue = "100") int limit) {
    return evidence.deletions(ctx, limit);
  }

  @GetMapping("/evidence/{id}")
  @Operation(operationId = "getAssuranceEvidence", summary = "One evidence item's metadata")
  public AssuranceEvidenceService.EvidenceView getEvidence(
      CommandContext ctx, @PathVariable UUID id) {
    return evidence.get(ctx, id);
  }

  @PostMapping("/evidence/{id}/verify")
  @Operation(
      operationId = "verifyEvidence",
      summary = "Re-open the evidence and compare its SHA-256 with the recorded digest")
  public AssuranceEvidenceService.Verification verifyEvidence(
      CommandContext ctx, @PathVariable UUID id) {
    return evidence.verify(ctx, id);
  }

  @GetMapping("/evidence/{id}/content")
  @Operation(
      operationId = "readEvidenceContent",
      summary = "The original bytes, only after their digest is re-verified (audited)")
  public ContentResponse content(CommandContext ctx, @PathVariable UUID id) {
    AssuranceEvidenceService.Content c = evidence.content(ctx, id);
    return new ContentResponse(c.evidence(), Base64.getEncoder().encodeToString(c.bytes()));
  }

  @PostMapping("/evidence/{id}/hold")
  @Operation(operationId = "placeEvidenceHold", summary = "Place a legal hold (blocks deletion)")
  public AssuranceEvidenceService.EvidenceView hold(
      CommandContext ctx, @PathVariable UUID id, @Valid @RequestBody ReasonRequest r) {
    return evidence.placeHold(ctx, id, r.reason());
  }

  @PostMapping("/evidence/{id}/hold/release")
  @Operation(operationId = "releaseEvidenceHold", summary = "Release a legal hold")
  public AssuranceEvidenceService.EvidenceView release(
      CommandContext ctx, @PathVariable UUID id, @Valid @RequestBody ReasonRequest r) {
    return evidence.releaseHold(ctx, id, r.reason());
  }

  @PostMapping("/evidence/{id}/purge")
  @Operation(
      operationId = "purgeEvidence",
      summary = "Delete the content and the personal data derived from it; keep a minimal record")
  public AssuranceEvidenceService.EvidenceView purge(
      CommandContext ctx, @PathVariable UUID id, @Valid @RequestBody PurgeRequest r) {
    return evidence.purge(ctx, id, r.reason(), r.early());
  }

  @PostMapping("/subjects/erase")
  @Operation(
      operationId = "eraseAssuranceSubjects",
      summary = "Erase named subjects' personal data; signed records keep only unresolvable tokens")
  public SubjectErasureService.ErasureView eraseSubjects(
      CommandContext ctx, @Valid @RequestBody ErasureRequest r) {
    return erasures.erase(ctx, r.subjects(), r.reason(), Boolean.TRUE.equals(r.purgeOriginals()));
  }

  @GetMapping("/erasures")
  @Operation(operationId = "listAssuranceErasures", summary = "Non-identifying erasure records")
  public List<SubjectErasureService.ErasureView> listErasures(
      CommandContext ctx, @RequestParam(defaultValue = "100") int limit) {
    return erasures.list(ctx, limit);
  }

  @GetMapping("/retention")
  @Operation(operationId = "getRetention", summary = "Retention days per sensitivity")
  public Map<String, Integer> retention(CommandContext ctx) {
    return evidence.retention(ctx);
  }

  @PutMapping(path = "/retention/{sensitivity}", consumes = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      operationId = "setRetention",
      summary = "Set retention for a sensitivity (applies to evidence ingested afterwards)")
  public Map<String, Integer> setRetention(
      CommandContext ctx, @PathVariable String sensitivity, @RequestBody RetentionRequest r) {
    return evidence.setRetention(ctx, sensitivity, r.days());
  }

  // ----------------------------------------------------------------------------- snapshots

  @PostMapping(path = "/snapshots", consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "importSnapshot",
      summary = "Import an HR or identity CSV; rejected rows are reported, never dropped silently")
  public PopulationService.SnapshotView importSnapshot(
      CommandContext ctx, @Valid @RequestBody SnapshotRequest r) {
    return populations.importSnapshot(
        ctx,
        new PopulationService.ImportCommand(
            r.kind(),
            r.logicalRef(),
            r.sourceSystem(),
            r.asOf(),
            r.declaredSha256(),
            decode(r.contentBase64())));
  }

  @GetMapping("/snapshots")
  @Operation(operationId = "listSnapshots", summary = "Imported population snapshots")
  public List<PopulationService.SnapshotView> snapshots(
      CommandContext ctx,
      @RequestParam(required = false) String kind,
      @RequestParam(defaultValue = "50") int limit) {
    return populations.list(ctx, kind, limit);
  }

  @GetMapping("/snapshots/{id}")
  @Operation(operationId = "getSnapshot", summary = "One snapshot with its validation issues")
  public PopulationService.SnapshotView snapshot(CommandContext ctx, @PathVariable UUID id) {
    return populations.get(ctx, id);
  }

  // --------------------------------------------------------------------------- assessments

  @PostMapping(path = "/assessments", consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "submitAssessment",
      summary = "Submit a structured assessment (schema version 1); its claims are ASSERTED",
      requestBody =
          @io.swagger.v3.oas.annotations.parameters.RequestBody(
              description = "The assessment document, schema version 1 (validated strictly)",
              required = true,
              content =
                  @io.swagger.v3.oas.annotations.media.Content(
                      mediaType = "application/json",
                      schema =
                          @io.swagger.v3.oas.annotations.media.Schema(
                              type = "object",
                              additionalProperties =
                                  io.swagger.v3.oas.annotations.media.Schema
                                      .AdditionalPropertiesValue.TRUE))))
  public AssessmentService.Submission submit(CommandContext ctx, @RequestBody String body) {
    return assessments.submit(ctx, body);
  }

  @GetMapping("/assessments")
  @Operation(operationId = "listAssessments", summary = "Assessment versions (asserted claims)")
  public List<AssessmentService.VersionView> assessments(
      CommandContext ctx, @RequestParam(defaultValue = "100") int limit) {
    return assessments.list(ctx, limit);
  }

  @GetMapping("/assessments/{versionId}")
  @Operation(operationId = "getAssessment", summary = "One immutable assessment version")
  public AssessmentService.VersionView assessment(
      CommandContext ctx, @PathVariable UUID versionId) {
    return assessments.get(ctx, versionId);
  }

  // ------------------------------------------------------------------------------ runs

  @GetMapping("/tests")
  @Operation(operationId = "listControlTests", summary = "The versioned control-test registry")
  public List<RunService.TestDefinition> tests(CommandContext ctx) {
    return runs.catalogue(ctx);
  }

  @PostMapping(path = "/runs", consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "startAssuranceRun",
      summary = "Test an assessment's claims against the pinned evidence and populations")
  public RunService.RunDetail start(CommandContext ctx, @Valid @RequestBody RunRequest r) {
    java.util.Map<String, UUID> snapshots = new java.util.LinkedHashMap<>();
    snapshots.put("HR", r.hrSnapshotId());
    snapshots.put("IDENTITY", r.identitySnapshotId());
    if (r.decisionSnapshotId() != null) {
      snapshots.put("REVIEW_DECISION", r.decisionSnapshotId());
    }
    return runs.start(ctx, r.versionId(), snapshots);
  }

  @GetMapping("/runs")
  @Operation(operationId = "listAssuranceRuns", summary = "Assurance runs")
  public List<RunService.RunSummary> runs(
      CommandContext ctx, @RequestParam(defaultValue = "50") int limit) {
    return runs.list(ctx, limit);
  }

  @GetMapping("/runs/{id}")
  @Operation(
      operationId = "getAssuranceRun",
      summary = "A run: verdict, reasons, tests, claim outcomes, findings, reconciliation, reviews")
  public RunService.RunDetail run(CommandContext ctx, @PathVariable UUID id) {
    return runs.get(ctx, id);
  }

  @PostMapping("/runs/{id}/replay")
  @Operation(
      operationId = "replayAssuranceRun",
      summary = "Re-compute a run from its pinned inputs and test versions")
  public RunService.ReplayView replay(CommandContext ctx, @PathVariable UUID id) {
    return runs.replay(ctx, id);
  }

  @GetMapping("/runs/{id}/reviews")
  @Operation(operationId = "listRunReviews", summary = "Human reviews of a run, with supersession")
  public List<ReviewService.ReviewView> listReviews(CommandContext ctx, @PathVariable UUID id) {
    return reviews.list(ctx, id);
  }

  @PostMapping(path = "/runs/{id}/reviews", consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "recordRunReview",
      summary = "Record ACCEPT, REJECT or QUALIFY on a run's verdict (signed, append-only)")
  public ReviewService.ReviewView review(
      CommandContext ctx, @PathVariable UUID id, @Valid @RequestBody ReviewRequest r) {
    return reviews.record(
        ctx,
        id,
        new ReviewService.RecordCommand(
            r.disposition(), r.reason(), r.findingNos(), r.evidenceIds(), r.supersedesReviewId()));
  }

  // ------------------------------------------------------------------------------ helpers

  private static byte[] decode(String base64) {
    try {
      return Base64.getDecoder().decode(base64);
    } catch (IllegalArgumentException e) {
      throw new ValidationException("CONTENT_NOT_BASE64", "contentBase64 is not valid base64");
    }
  }
}
