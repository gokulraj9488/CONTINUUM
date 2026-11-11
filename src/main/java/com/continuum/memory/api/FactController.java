package com.continuum.memory.api;

import com.continuum.memory.app.FactCommandService;
import com.continuum.memory.app.MemoryQueryService;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.Confidence;
import com.continuum.memory.domain.PointInTimeView;
import com.continuum.memory.domain.StaleConclusion;
import com.continuum.memory.domain.TimePrecision;
import com.continuum.platform.actor.CommandContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/api/v1/memory", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Memory")
public class FactController {

  public enum Direction {
    OUTGOING,
    INCOMING
  }

  public record RecordFactRequest(
      @NotNull UUID entityId,
      @NotBlank String predicate,
      UUID objectEntityId,
      Object value,
      @NotNull Instant validFrom,
      Instant validTo,
      @NotNull Basis basis,
      Confidence confidence,
      TimePrecision timePrecision,
      String sourceSystemKey,
      String sourceRecordRef,
      String idempotencyKey,
      List<UUID> evidenceIds,
      List<UUID> dependsOnFactIds) {}

  private final FactCommandService commands;
  private final MemoryQueryService queries;

  public FactController(FactCommandService commands, MemoryQueryService queries) {
    this.commands = commands;
    this.queries = queries;
  }

  @PostMapping("/facts")
  @Operation(
      operationId = "recordFact",
      summary =
          "Append a fact with provenance. Existing facts are superseded or preserved by basis precedence.")
  @ApiResponses({
    @ApiResponse(
        responseCode = "201",
        description = "A new fact was recorded",
        content =
            @Content(schema = @Schema(implementation = FactCommandService.RecordFactResult.class))),
    @ApiResponse(
        responseCode = "200",
        description = "A repeated source event was recognised; no new fact was recorded",
        content =
            @Content(schema = @Schema(implementation = FactCommandService.RecordFactResult.class)))
  })
  public ResponseEntity<FactCommandService.RecordFactResult> record(
      CommandContext ctx, @Valid @RequestBody RecordFactRequest r) {
    var result =
        commands.record(
            ctx,
            new FactCommandService.RecordFactCommand(
                r.entityId(),
                r.predicate(),
                r.objectEntityId(),
                r.value(),
                r.validFrom(),
                r.validTo(),
                r.basis(),
                r.confidence(),
                r.timePrecision(),
                r.sourceSystemKey(),
                r.sourceRecordRef(),
                r.idempotencyKey(),
                r.evidenceIds(),
                r.dependsOnFactIds()));
    return ResponseEntity.status(result.duplicate() ? HttpStatus.OK : HttpStatus.CREATED)
        .body(result);
  }

  @GetMapping("/entities/{id}/facts")
  @Operation(
      operationId = "getEntityFacts",
      summary =
          "Point-in-time view of an entity: what was valid, what was known, what was superseded or disputed")
  public PointInTimeView facts(
      CommandContext ctx,
      @PathVariable UUID id,
      @RequestParam(defaultValue = "CURRENT") MemoryQueryService.Mode mode,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
          Instant validAt,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME)
          Instant knownAt,
      @RequestParam(defaultValue = "OUTGOING") Direction direction) {
    return queries.query(ctx, id, mode, validAt, knownAt, direction == Direction.INCOMING);
  }

  @GetMapping("/facts/{id}")
  @Operation(
      operationId = "getFact",
      summary = "A fact with its provenance, supersessions, conflicts and dependencies")
  public MemoryQueryService.FactDetail fact(CommandContext ctx, @PathVariable UUID id) {
    return queries.factDetail(ctx, id);
  }

  @GetMapping("/conclusions/stale")
  @Operation(
      operationId = "listStaleConclusions",
      summary = "Conclusions flagged because an input fact was superseded")
  public List<StaleConclusion> stale(
      CommandContext ctx, @RequestParam(defaultValue = "100") int limit) {
    return queries.staleConclusions(ctx, limit);
  }
}
