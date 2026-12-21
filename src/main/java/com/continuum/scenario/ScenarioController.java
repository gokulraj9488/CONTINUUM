package com.continuum.scenario;

import com.continuum.platform.actor.CommandContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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
import tools.jackson.databind.JsonNode;

/**
 * The end-to-end scenario (docs/UNIFIED_DEMONSTRATION.md). Served only with {@code
 * continuum.scenario.enabled=true}; starting and replaying runs is further limited to tenants the
 * operator designated as synthetic showcase tenants.
 */
@RestController
@RequestMapping(path = "/api/v1/scenario", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Scenario")
@ConditionalOnProperty(prefix = "continuum.scenario", name = "enabled", havingValue = "true")
public class ScenarioController {

  private final ScenarioService scenarios;

  public ScenarioController(ScenarioService scenarios) {
    this.scenarios = scenarios;
  }

  @GetMapping("/runs")
  @Operation(operationId = "listScenarioRuns", summary = "The organisation's scenario runs")
  public ScenarioService.ScenarioOverview runs(CommandContext ctx) {
    return scenarios.overview(ctx);
  }

  @PostMapping("/runs")
  @ResponseStatus(HttpStatus.ACCEPTED)
  @Operation(
      operationId = "startScenarioRun",
      summary = "Start a run (showcase organisations only); it executes in the background")
  public ScenarioService.ScenarioRunSummary start(
      CommandContext ctx,
      @RequestBody(required = false) ScenarioService.ScenarioStartCommand body) {
    return scenarios.start(ctx, body);
  }

  @GetMapping("/runs/{id}")
  @Operation(operationId = "getScenarioRun", summary = "A run with every stage and its history")
  public ScenarioService.ScenarioRunDetail get(CommandContext ctx, @PathVariable UUID id) {
    return scenarios.get(ctx, id);
  }

  @PostMapping("/runs/{id}/replay")
  @Operation(
      operationId = "replayScenarioRun",
      summary = "Replay a finished run without changing live data; the result is stored")
  public ScenarioService.ScenarioReplayView replay(CommandContext ctx, @PathVariable UUID id) {
    return scenarios.replay(ctx, id);
  }

  @GetMapping("/runs/{id}/report")
  @Operation(operationId = "getScenarioReport", summary = "The run's evidence report with SHA-256")
  public JsonNode report(CommandContext ctx, @PathVariable UUID id) {
    return scenarios.report(ctx, id);
  }

  @GetMapping("/compare")
  @Operation(operationId = "compareScenarioRuns", summary = "Stage-by-stage comparison of two runs")
  public JsonNode compare(CommandContext ctx, @RequestParam UUID a, @RequestParam UUID b) {
    return scenarios.compare(ctx, a, b);
  }
}
