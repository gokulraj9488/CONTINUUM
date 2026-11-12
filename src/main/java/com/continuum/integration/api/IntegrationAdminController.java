package com.continuum.integration.api;

import com.continuum.integration.app.IntegrationQueryService;
import com.continuum.integration.app.IntegrationQueryService.EventStatus;
import com.continuum.integration.app.SourceSystemService;
import com.continuum.integration.app.SourceSystemService.RegisterSource;
import com.continuum.integration.app.SourceSystemService.SourceView;
import com.continuum.platform.actor.CommandContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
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

/** Source registration and event processing status. Raw payload access is separate and audited. */
@RestController
@RequestMapping(path = "/api/v1/integration", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Integration")
public class IntegrationAdminController {

  public record RegisterSourceRequest(
      @NotBlank String key,
      @NotBlank String displayName,
      @NotBlank String kind,
      UUID actorId,
      @NotBlank String connectorVersion) {}

  public record SourceStateRequest(@NotBlank String state, String reason) {}

  private final SourceSystemService sources;
  private final IntegrationQueryService queries;

  public IntegrationAdminController(SourceSystemService sources, IntegrationQueryService queries) {
    this.sources = sources;
    this.queries = queries;
  }

  @PostMapping("/sources")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(operationId = "registerSource", summary = "Register a source system")
  public SourceView register(CommandContext ctx, @Valid @RequestBody RegisterSourceRequest r) {
    return sources.register(
        ctx,
        new RegisterSource(r.key(), r.displayName(), r.kind(), r.actorId(), r.connectorVersion()));
  }

  @GetMapping("/sources")
  @Operation(operationId = "listSources", summary = "List source systems")
  public List<SourceView> list(CommandContext ctx) {
    return sources.list(ctx);
  }

  @PostMapping("/sources/{sourceId}/state")
  @Operation(operationId = "setSourceState", summary = "Activate or suspend a source system")
  public SourceView setState(
      CommandContext ctx, @PathVariable UUID sourceId, @Valid @RequestBody SourceStateRequest r) {
    return sources.setState(ctx, sourceId, r.state(), r.reason());
  }

  @GetMapping("/events")
  @Operation(operationId = "listEvents", summary = "Recent accepted event identifiers")
  public List<UUID> events(CommandContext ctx, @RequestParam(defaultValue = "50") int limit) {
    return queries.recent(ctx, limit);
  }

  @GetMapping("/events/{eventId}")
  @Operation(
      operationId = "getEventStatus",
      summary = "Processing status, failure class, retries and the facts an event produced")
  public EventStatus status(CommandContext ctx, @PathVariable UUID eventId) {
    return queries.status(ctx, eventId);
  }

  @io.swagger.v3.oas.annotations.responses.ApiResponse(
      responseCode = "200",
      description = "The original CloudEvents envelope as received",
      content =
          @io.swagger.v3.oas.annotations.media.Content(
              mediaType = "application/json",
              schema = @io.swagger.v3.oas.annotations.media.Schema(type = "object")))
  @GetMapping(path = "/events/{eventId}/raw", produces = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      operationId = "readRawEvent",
      summary =
          "Decrypt and return the original event. Audited; integration_admin and auditor only.")
  public String raw(CommandContext ctx, @PathVariable UUID eventId) {
    return queries.readRaw(ctx, eventId);
  }

  @GetMapping("/rejections")
  @Operation(operationId = "listRejections", summary = "Reason codes of recently refused events")
  public List<String> rejections(CommandContext ctx, @RequestParam(defaultValue = "50") int limit) {
    return queries.recentRejections(ctx, limit);
  }
}
