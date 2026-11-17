package com.continuum.trust.api;

import com.continuum.platform.actor.CommandContext;
import com.continuum.trust.app.TrustService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Signatures, verification, signing keys and replayable decision records. */
@RestController
@RequestMapping(path = "/api/v1/trust", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Trust")
public class TrustController {

  public record VerifyRequest(
      @NotBlank @Size(max = 60) String recordType, @NotBlank @Size(max = 100) String recordId) {}

  private final TrustService trust;

  public TrustController(TrustService trust) {
    this.trust = trust;
  }

  @GetMapping("/public-keys")
  @Operation(
      operationId = "listSigningKeys",
      summary = "Public signing keys and their status (no authentication)")
  public List<TrustService.KeyView> keys() {
    return trust.publicKeys();
  }

  @GetMapping("/summary")
  @Operation(operationId = "trustSummary", summary = "Signed records by type")
  public Map<String, Object> summary(CommandContext ctx) {
    return trust.summary(ctx);
  }

  @GetMapping("/signatures")
  @Operation(operationId = "listSignatures", summary = "Recent signatures")
  public List<TrustService.SignatureView> signatures(
      CommandContext ctx,
      @RequestParam(required = false) String recordType,
      @RequestParam(defaultValue = "100") int limit) {
    return trust.signatures(ctx, recordType, limit);
  }

  @PostMapping("/verify")
  @Operation(operationId = "verifyRecord", summary = "Verify a record's signature and content")
  public TrustService.Verification verify(CommandContext ctx, @Valid @RequestBody VerifyRequest r) {
    return trust.verify(ctx, r.recordType(), r.recordId());
  }

  @GetMapping("/decisions")
  @Operation(operationId = "listDecisionRecords", summary = "Replayable decision records")
  public List<TrustService.Decision> decisions(
      CommandContext ctx,
      @RequestParam(required = false) String type,
      @RequestParam(defaultValue = "100") int limit) {
    return trust.decisions(ctx, type, limit);
  }

  @GetMapping("/decisions/{id}")
  @Operation(operationId = "getDecisionRecord", summary = "One decision record with its signature")
  public TrustService.Decision decision(CommandContext ctx, @PathVariable UUID id) {
    return trust.decision(ctx, id);
  }

  @PostMapping("/decisions/{id}/replay")
  @Operation(
      operationId = "replayDecisionRecord",
      summary = "Re-check fingerprints and signatures; re-run rules")
  public TrustService.Replay replay(CommandContext ctx, @PathVariable UUID id) {
    return trust.replay(ctx, id);
  }
}
