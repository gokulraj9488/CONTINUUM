package com.continuum.intelligence.api;

import com.continuum.intelligence.app.FindingQueryService;
import com.continuum.intelligence.app.FindingQueryService.EvaluationView;
import com.continuum.intelligence.app.FindingQueryService.FindingDetail;
import com.continuum.intelligence.app.FindingQueryService.FindingSummary;
import com.continuum.intelligence.app.ReplayService;
import com.continuum.intelligence.app.ReplayService.RunView;
import com.continuum.intelligence.app.RuleService;
import com.continuum.intelligence.app.RuleService.RuleView;
import com.continuum.platform.actor.CommandContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Instant;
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
import tools.jackson.databind.JsonNode;

/** Rules and findings. Findings are read-only: they are produced by evaluation, not edited. */
@RestController
@RequestMapping(path = "/api/v1/intelligence", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Intelligence")
public class IntelligenceController {

  public record ActivationRequest(Instant effectiveFrom) {}

  public record DryRunRequest(
      @jakarta.validation.constraints.NotBlank String ruleKey,
      int version,
      @jakarta.validation.constraints.NotNull Instant from,
      @jakarta.validation.constraints.NotNull Instant to,
      Integer limit) {}

  public record ReplayRequest(
      @jakarta.validation.constraints.NotBlank String ruleKey, int version, Integer limit) {}

  private final RuleService rules;
  private final FindingQueryService findings;
  private final ReplayService runs;

  public IntelligenceController(
      RuleService rules, FindingQueryService findings, ReplayService runs) {
    this.rules = rules;
    this.findings = findings;
    this.runs = runs;
  }

  @PostMapping("/rules")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "createRuleVersion",
      summary =
          "Create an immutable rule version from a declarative document. Nothing is executed.")
  public RuleView createRule(CommandContext ctx, @RequestBody JsonNode document) {
    return rules.createVersion(ctx, document);
  }

  @PostMapping("/rules/builtin")
  @Operation(
      operationId = "installBuiltInRules",
      summary = "Install and activate the built-in rules for this tenant (idempotent)")
  public List<RuleView> installBuiltIns(CommandContext ctx) {
    return rules.installBuiltIns(ctx);
  }

  @GetMapping("/rules")
  @Operation(operationId = "listRules", summary = "List rule versions and whether each is active")
  public List<RuleView> listRules(CommandContext ctx) {
    return rules.list(ctx);
  }

  @GetMapping("/rules/{ruleKey}/versions/{version}")
  @Operation(operationId = "getRuleVersion", summary = "Read one rule version")
  public RuleView getRule(
      CommandContext ctx, @PathVariable String ruleKey, @PathVariable int version) {
    return rules.get(ctx, ruleKey, version);
  }

  @PostMapping("/rules/{ruleKey}/versions/{version}/activation")
  @Operation(
      operationId = "activateRuleVersion",
      summary =
          "Activate a rule version from an effective date. This replaces any earlier active version.")
  public RuleView activate(
      CommandContext ctx,
      @PathVariable String ruleKey,
      @PathVariable int version,
      @RequestBody(required = false) ActivationRequest request) {
    return rules.activate(ctx, ruleKey, version, request == null ? null : request.effectiveFrom());
  }

  @PostMapping("/rules/{ruleKey}/deactivation")
  @Operation(operationId = "deactivateRule", summary = "Deactivate a rule. History is kept.")
  public RuleView deactivate(CommandContext ctx, @PathVariable String ruleKey) {
    return rules.deactivate(ctx, ruleKey);
  }

  @GetMapping("/findings")
  @Operation(
      operationId = "listFindings",
      summary = "List findings, optionally for one entity or rule")
  public List<FindingSummary> list(
      CommandContext ctx,
      @RequestParam(required = false) UUID entityId,
      @RequestParam(required = false) String ruleKey,
      @RequestParam(defaultValue = "100") int limit) {
    return findings.list(ctx, entityId, ruleKey, limit);
  }

  @GetMapping("/findings/{findingId}")
  @Operation(
      operationId = "getFinding",
      summary =
          "A finding with every version, its triggering events, supporting facts, relationship paths,"
              + " unknowns and freshness statements")
  public FindingDetail get(CommandContext ctx, @PathVariable UUID findingId) {
    return findings.get(ctx, findingId);
  }

  @GetMapping("/evaluations/{evaluationId}")
  @Operation(
      operationId = "getEvaluation",
      summary =
          "A stored evaluation with its explicit times, input facts, result hash and reasoning trace")
  public EvaluationView evaluation(CommandContext ctx, @PathVariable UUID evaluationId) {
    return findings.evaluation(ctx, evaluationId);
  }

  @PostMapping("/runs/dry-run")
  @Operation(
      operationId = "dryRunRule",
      summary =
          "Evaluate a rule version against a historical window and report what it would have found."
              + " Creates no finding and changes no live state.")
  public RunView dryRun(
      CommandContext ctx, @jakarta.validation.Valid @RequestBody DryRunRequest r) {
    return runs.dryRun(ctx, r.ruleKey(), r.version(), r.from(), r.to(), r.limit());
  }

  @PostMapping("/runs/replay")
  @Operation(
      operationId = "replayRule",
      summary =
          "Re-evaluate stored evaluations of a rule version at their stored times and compare result"
              + " hashes. Changes no live state.")
  public RunView replay(
      CommandContext ctx, @jakarta.validation.Valid @RequestBody ReplayRequest r) {
    return runs.replay(ctx, r.ruleKey(), r.version(), r.limit());
  }

  @GetMapping("/runs/{runId}")
  @Operation(operationId = "getRun", summary = "A dry-run or replay report")
  public RunView run(CommandContext ctx, @PathVariable UUID runId) {
    return runs.get(ctx, runId);
  }
}
