package com.continuum.platform.ai.api;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.ai.AiProperties;
import com.continuum.platform.ai.gateway.AiCatalogueQuery;
import com.continuum.platform.ai.policy.AiPolicyService;
import com.continuum.platform.ai.policy.BudgetLedger;
import com.continuum.platform.error.ValidationException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tenant AI policy (including the tenant kill switch), budget and model catalogue. Changing the
 * policy is the only way to switch a tenant's provider or model: no code change, no restart.
 */
@RestController
@RequestMapping(path = "/api/v1/ai", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "AI policy")
public class AiController {

  /** The current policy version. {@code policy} is the complete policy document. */
  public record AiPolicyView(
      int version,
      boolean globallyEnabled,
      boolean freeTextInclusionPermitted,
      JsonNode policy,
      Instant recordedAt,
      UUID recordedBy) {}

  /** A complete replacement policy, applied only if {@code expectedVersion} is still current. */
  public record UpdateAiPolicyRequest(Integer expectedVersion, JsonNode policy) {}

  public record AiBudgetView(
      LocalDate period,
      LocalDate periodEnd,
      String state,
      long tokensUsed,
      long tokenCap,
      BigDecimal costUsd,
      BigDecimal costCapUsd,
      int softThresholdPercent,
      int openReservations,
      int conservativeCharges,
      String notice) {}

  private final AiPolicyService policies;
  private final BudgetLedger budget;
  private final AiCatalogueQuery catalogue;
  private final AiProperties properties;
  private final JsonMapper json;

  public AiController(
      AiPolicyService policies,
      BudgetLedger budget,
      AiCatalogueQuery catalogue,
      AiProperties properties,
      JsonMapper json) {
    this.policies = policies;
    this.budget = budget;
    this.catalogue = catalogue;
    this.properties = properties;
    this.json = json;
  }

  @GetMapping("/policy")
  @Operation(operationId = "getAiPolicy", summary = "The tenant's current AI policy")
  public AiPolicyView getPolicy(CommandContext ctx) {
    return view(policies.get(ctx));
  }

  @PostMapping(path = "/policy", consumes = MediaType.APPLICATION_JSON_VALUE)
  @Operation(
      operationId = "updateAiPolicy",
      summary = "Replace the tenant's AI policy (audited; includes the tenant kill switch)")
  public AiPolicyView updatePolicy(CommandContext ctx, @RequestBody UpdateAiPolicyRequest body) {
    if (body == null || body.expectedVersion() == null || body.policy() == null) {
      throw new ValidationException(
          "AI_POLICY_REQUEST_INVALID", "expectedVersion and policy are required");
    }
    return view(policies.update(ctx, body.expectedVersion(), body.policy()));
  }

  @GetMapping("/budget")
  @Operation(
      operationId = "getAiBudget",
      summary = "The tenant's AI budget for the current month: usage, caps and state")
  public AiBudgetView getBudget(CommandContext ctx) {
    BudgetLedger.Snapshot s = budget.get(ctx);
    String notice =
        switch (s.state()) {
          case NEAR_LIMIT -> "AI budget nearly used";
          case EXHAUSTED -> "AI budget used up until " + s.periodEnd();
          default -> null;
        };
    return new AiBudgetView(
        s.period(),
        s.periodEnd(),
        s.state().name(),
        s.tokensUsed(),
        s.tokenCap(),
        usd(s.costMicroUsd()),
        usd(s.costCapMicroUsd()),
        s.softThresholdPercent(),
        s.openReservations(),
        s.conservativeCharges(),
        notice);
  }

  @GetMapping("/catalogue")
  @Operation(
      operationId = "listAiModels",
      summary = "The models this installation can route to, with provider health (no secrets)")
  public AiCatalogueQuery.Catalogue listModels(CommandContext ctx) {
    return catalogue.get(ctx);
  }

  private AiPolicyView view(AiPolicyService.PolicyVersion v) {
    return new AiPolicyView(
        v.version(),
        properties.enabled(),
        properties.freeTextInclusionPermitted(),
        v.policy().toJson(json),
        v.recordedAt(),
        v.recordedBy());
  }

  private static BigDecimal usd(long micro) {
    return BigDecimal.valueOf(micro)
        .divide(BigDecimal.valueOf(1_000_000), 6, RoundingMode.UNNECESSARY);
  }
}
