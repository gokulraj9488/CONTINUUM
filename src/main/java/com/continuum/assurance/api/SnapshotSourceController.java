package com.continuum.assurance.api;

import com.continuum.assurance.app.SnapshotSourceService;
import com.continuum.platform.actor.CommandContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Live snapshot sources (AP-3 M4): configure, see health, synchronise on request. Read-only toward
 * the source; a failed or incomplete synchronisation produces no snapshot.
 */
@RestController
@RequestMapping(path = "/api/v1/assurance/sources", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Assurance live sources")
public class SnapshotSourceController {

  @io.swagger.v3.oas.annotations.media.Schema(name = "EntraSourceConfigRequest")
  public record ConfigRequest(
      @NotBlank @Size(max = 36) String directoryId,
      @NotBlank @Size(max = 36) String clientId,
      @NotBlank @Size(max = 100) String secretRef) {}

  private final SnapshotSourceService service;

  public SnapshotSourceController(SnapshotSourceService service) {
    this.service = service;
  }

  @PutMapping(path = "/entra-id", consumes = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      operationId = "configureEntraSource",
      summary =
          "Name the Entra directory to read and the secret reference that holds its credential")
  public SnapshotSourceService.ConfigView configure(
      CommandContext ctx, @Valid @RequestBody ConfigRequest r) {
    return service.configure(
        ctx, new SnapshotSourceService.ConfigCommand(r.directoryId(), r.clientId(), r.secretRef()));
  }

  @io.swagger.v3.oas.annotations.media.Schema(name = "EntraSyncScheduleRequest")
  public record ScheduleRequest(
      @jakarta.validation.constraints.Min(0) @jakarta.validation.constraints.Max(24)
          int intervalHours) {}

  @PutMapping(path = "/entra-id/schedule", consumes = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      operationId = "scheduleEntraSync",
      summary =
          "Set how often the Entra directory is synchronised (0 = off, 1, 6, 12 or 24 hours); off by default")
  public SnapshotSourceService.SourceStatus schedule(
      CommandContext ctx, @Valid @RequestBody ScheduleRequest r) {
    return service.setSchedule(ctx, r.intervalHours());
  }

  @GetMapping
  @Operation(
      operationId = "listSnapshotSources",
      summary = "Live sources with their health and lag")
  public List<SnapshotSourceService.SourceStatus> status(CommandContext ctx) {
    return service.status(ctx);
  }

  @PostMapping("/entra-id/sync")
  @Operation(
      operationId = "syncEntraSource",
      summary =
          "Read the whole directory now; on success the population becomes an identity snapshot")
  public SnapshotSourceService.FetchView sync(CommandContext ctx) {
    return service.sync(ctx);
  }

  @GetMapping("/entra-id/fetches")
  @Operation(operationId = "listEntraFetches", summary = "Synchronisation attempts, newest first")
  public List<SnapshotSourceService.FetchView> fetches(
      CommandContext ctx, @RequestParam(defaultValue = "50") int limit) {
    return service.fetches(ctx, limit);
  }
}
