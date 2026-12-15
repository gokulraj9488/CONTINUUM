package com.continuum.memory.api;

import com.continuum.memory.app.EvidenceService;
import com.continuum.memory.domain.EvidenceView;
import com.continuum.platform.actor.CommandContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.time.Instant;
import java.util.Base64;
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

  /**
   * Evidence whose bytes CONTINUUM keeps (FR-M-11). The bytes travel base64-encoded in JSON (the
   * console's proxy forwards JSON only); at most 4 MiB decoded by default.
   */
  public record RetainEvidenceRequest(
      @NotBlank String evidenceType,
      String title,
      String description,
      @NotBlank String sourceSystemKey,
      String sourceReference,
      String declaredSha256,
      Instant capturedAt,
      @NotBlank String retentionClass,
      @NotBlank String sensitivity,
      UUID subjectEntityId,
      @NotBlank String contentType,
      @NotBlank String contentBase64) {}

  /** Re-verified bytes of retained evidence, base64-encoded, with their digest. */
  public record EvidenceContentView(
      UUID evidenceId,
      String title,
      String contentType,
      long sizeBytes,
      String sha256,
      boolean hashVerified,
      String contentBase64) {}

  private final EvidenceService evidence;

  public EvidenceController(EvidenceService evidence) {
    this.evidence = evidence;
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "registerEvidence",
      summary =
          "Register evidence METADATA only. The artefact is not stored, fetched or verified (see"
              + " registerEvidenceWithContent to retain it)")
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

  @PostMapping("/files")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "registerEvidenceWithContent",
      summary =
          "Register evidence and retain its bytes: CONTINUUM computes the SHA-256, checks the media"
              + " type, and stores the bytes sealed (the row is RETAINED with a verified hash)")
  public EvidenceView registerWithContent(
      CommandContext ctx, @Valid @RequestBody RetainEvidenceRequest r) {
    byte[] bytes;
    try {
      bytes = Base64.getDecoder().decode(r.contentBase64());
    } catch (IllegalArgumentException e) {
      throw new com.continuum.platform.error.ValidationException(
          "EVIDENCE_ENCODING_INVALID", "contentBase64 is not valid base64");
    }
    return evidence.registerWithContent(
        ctx,
        new EvidenceService.RetainEvidence(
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
                r.subjectEntityId()),
            r.contentType(),
            bytes));
  }

  @GetMapping("/{id}/content")
  @Operation(
      operationId = "getEvidenceContent",
      summary =
          "The retained bytes of evidence, re-verified against their digest (audited; refused if the"
              + " evidence is a reference only, erased, altered or unreadable)")
  public EvidenceContentView content(CommandContext ctx, @PathVariable UUID id) {
    EvidenceService.EvidenceContent c = evidence.content(ctx, id);
    return new EvidenceContentView(
        c.evidence().evidenceId(),
        c.evidence().title(),
        c.evidence().contentType(),
        c.bytes().length,
        c.evidence().declaredContentHash(),
        c.evidence().hashVerified(),
        Base64.getEncoder().encodeToString(c.bytes()));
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
