package com.continuum.memory.api;

import com.continuum.memory.app.EvidenceService;
import com.continuum.memory.domain.EvidenceView;
import com.continuum.platform.actor.CommandContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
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

@RestController
@RequestMapping(path = "/api/v1/memory/evidence", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Memory")
public class EvidenceController {

  public record RegisterEvidenceRequest(
      @NotBlank String evidenceType,
      String title,
      String description,
      @NotBlank String sourceSystemKey,
      String sourceReference,
      String declaredSha256,
      Instant capturedAt,
      @NotBlank String retentionClass,
      @NotBlank String sensitivity,
      UUID subjectEntityId) {}

  private final EvidenceService evidence;

  public EvidenceController(EvidenceService evidence) {
    this.evidence = evidence;
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "registerEvidence",
      summary = "Register evidence METADATA only. The artefact is not stored, fetched or verified.")
  public EvidenceView register(CommandContext ctx, @Valid @RequestBody RegisterEvidenceRequest r) {
    return evidence.register(
        ctx,
        new EvidenceService.RegisterEvidence(
            r.evidenceType(),
            r.title(),
            r.description(),
            r.sourceSystemKey(),
            r.sourceReference(),
            r.declaredSha256(),
            r.capturedAt(),
            r.retentionClass(),
            r.sensitivity(),
            r.subjectEntityId()));
  }

  @GetMapping
  @Operation(operationId = "listEvidence", summary = "The organisation's evidence, newest first")
  public java.util.List<EvidenceView> list(
      CommandContext ctx,
      @org.springframework.web.bind.annotation.RequestParam(defaultValue = "100") int limit) {
    return evidence.list(ctx, limit);
  }

  @GetMapping("/{id}")
  @Operation(operationId = "getEvidence", summary = "Read evidence metadata")
  public EvidenceView get(CommandContext ctx, @PathVariable UUID id) {
    return evidence.get(ctx, id);
  }
}
