package com.continuum.enrichment.api;

import com.continuum.enrichment.app.EnrichmentService;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.error.ValidationException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI enrichment (advisory): read enrichments with provenance and staleness, read the explainability
 * trace, request an enrichment, and rate or correct one. Nothing here can change a finding, an
 * investigation, an approval, a verification result or a memory fact.
 */
@RestController
@RequestMapping(path = "/api/v1/enrichment", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "AI enrichment")
public class EnrichmentController {

  private final EnrichmentService enrichments;

  public EnrichmentController(EnrichmentService enrichments) {
    this.enrichments = enrichments;
  }

  @GetMapping("/enrichments")
  @Operation(
      operationId = "listEnrichments",
      summary =
          "Enrichments of a finding or investigation, with per-capability status and staleness")
  public EnrichmentService.EnrichmentList list(
      CommandContext ctx,
      @RequestParam("subjectKind") String subjectKind,
      @RequestParam("subjectId") UUID subjectId) {
    return enrichments.list(ctx, subjectKind, subjectId);
  }

  @GetMapping("/recent")
  @Operation(
      operationId = "listRecentEnrichments",
      summary = "The organisation's AI recommendations, newest first, with model identity")
  public java.util.List<com.continuum.enrichment.persistence.EnrichmentRepository.RecentRow> recent(
      CommandContext ctx, @RequestParam(defaultValue = "100") int limit) {
    return enrichments.recent(ctx, limit);
  }

  @GetMapping("/enrichments/{id}")
  @Operation(
      operationId = "getEnrichment",
      summary = "One enrichment with provenance and staleness")
  public EnrichmentService.EnrichmentView get(CommandContext ctx, @PathVariable("id") UUID id) {
    return enrichments.get(ctx, id);
  }

  @GetMapping("/enrichments/{id}/trace")
  @Operation(
      operationId = "getEnrichmentTrace",
      summary =
          "The explainability trace: context package as sent, redaction report, routing, validation, usage")
  public EnrichmentService.Trace trace(CommandContext ctx, @PathVariable("id") UUID id) {
    return enrichments.trace(ctx, id);
  }

  @PostMapping(path = "/requests", consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.ACCEPTED)
  @Operation(
      operationId = "requestEnrichment",
      summary = "Ask for an enrichment (a re-run, or a draft narrative); processed asynchronously")
  public EnrichmentService.RequestSummary request(
      CommandContext ctx, @RequestBody EnrichmentService.RequestCommand body) {
    if (body == null) {
      throw new ValidationException("ENRICHMENT_REQUEST_INVALID", "A request body is required");
    }
    return enrichments.request(ctx, body);
  }

  @PostMapping(path = "/enrichments/{id}/feedback", consumes = MediaType.APPLICATION_JSON_VALUE)
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "recordEnrichmentFeedback",
      summary = "Rate an enrichment or one of its statements, optionally with a correction")
  public EnrichmentService.FeedbackView feedback(
      CommandContext ctx,
      @PathVariable("id") UUID id,
      @RequestBody EnrichmentService.FeedbackCommand body) {
    if (body == null) {
      throw new ValidationException("FEEDBACK_INVALID", "A request body is required");
    }
    return enrichments.feedback(ctx, id, body);
  }
}
