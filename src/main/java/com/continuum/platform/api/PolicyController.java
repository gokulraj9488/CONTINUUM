package com.continuum.platform.api;

import com.continuum.platform.actor.ActorMembershipService;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.PolicyRolloutQueryService;
import com.continuum.platform.authz.PolicyRolloutQueryService.PolicyRollout;
import com.continuum.platform.authz.TenantPolicyService;
import com.continuum.platform.authz.TenantPolicyService.ChangeCommand;
import com.continuum.platform.authz.TenantPolicyService.PolicyView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * The tenant's policy: rollouts applied after provisioning, the active roles and permissions, and
 * (FR-A-02) changes a tenant administrator makes to them.
 */
@RestController
@RequestMapping(path = "/api/v1/platform", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Platform")
public class PolicyController {

  private final PolicyRolloutQueryService rollouts;
  private final TenantPolicyService policies;
  private final ActorMembershipService members;

  public PolicyController(
      PolicyRolloutQueryService rollouts,
      TenantPolicyService policies,
      ActorMembershipService members) {
    this.rollouts = rollouts;
    this.policies = policies;
    this.members = members;
  }

  public record CustomRolesRequest(
      @NotNull List<@NotBlank String> customRoles, @NotBlank @Size(max = 300) String reason) {}

  public record CustomRolesView(UUID actorId, List<String> roles) {}

  @GetMapping("/policy")
  @Operation(
      operationId = "getTenantPolicy",
      summary =
          "The tenant's active policy: each person's role and custom role with what it may do, the"
              + " permissions that can be handed out, and the history of changes")
  public PolicyView policy(CommandContext ctx) {
    return policies.view(ctx);
  }

  @PostMapping("/policy/changes")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "changeTenantPolicy",
      summary =
          "Grant or revoke permissions of people's roles and custom roles; publishes the next"
              + " policy version (tenant administrator; a reason is required)")
  public PolicyView change(CommandContext ctx, @RequestBody ChangeCommand body) {
    return policies.change(ctx, body);
  }

  @PutMapping("/actors/{actorId}/custom-roles")
  @Operation(
      operationId = "setCustomRoles",
      summary = "Set a person's custom roles; their built-in roles are kept")
  public CustomRolesView setCustomRoles(
      CommandContext ctx, @PathVariable UUID actorId, @Valid @RequestBody CustomRolesRequest body) {
    var roles =
        members.setCustomRoles(
            ctx, actorId, new java.util.TreeSet<>(body.customRoles()), body.reason());
    return new CustomRolesView(actorId, List.copyOf(new java.util.TreeSet<>(roles)));
  }

  @GetMapping("/policy-rollouts")
  @Operation(
      operationId = "listPolicyRollouts",
      summary = "Policy versions rolled out to this tenant after provisioning")
  public List<PolicyRollout> list(CommandContext ctx) {
    return rollouts.list(ctx);
  }
}
