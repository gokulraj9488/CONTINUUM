package com.continuum.platform.api;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.PolicyRolloutQueryService;
import com.continuum.platform.authz.PolicyRolloutQueryService.PolicyRollout;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Read-only view of the policy rollouts applied to the caller's tenant. */
@RestController
@RequestMapping(path = "/api/v1/platform", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Platform")
public class PolicyController {

  private final PolicyRolloutQueryService rollouts;

  public PolicyController(PolicyRolloutQueryService rollouts) {
    this.rollouts = rollouts;
  }

  @GetMapping("/policy-rollouts")
  @Operation(
      operationId = "listPolicyRollouts",
      summary = "Policy versions rolled out to this tenant after provisioning")
  public List<PolicyRollout> list(CommandContext ctx) {
    return rollouts.list(ctx);
  }
}
