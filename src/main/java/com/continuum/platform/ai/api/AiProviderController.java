package com.continuum.platform.ai.api;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.ai.gateway.AiCredentialService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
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
 * AI providers for the organisation: which are configured, the organisation's own sealed keys (set,
 * rotate, revoke; never returned), a connectivity test and recent usage. Routing, budgets and
 * enablement per capability are the AI policy (/api/v1/ai/policy).
 */
@RestController
@RequestMapping(path = "/api/v1/ai/providers", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "AI")
public class AiProviderController {

  public record CredentialRequest(@NotBlank @Size(max = 500) String apiKey) {}

  public record TestRequest(@Size(max = 120) String modelId) {}

  private final AiCredentialService credentials;

  public AiProviderController(AiCredentialService credentials) {
    this.credentials = credentials;
  }

  @GetMapping
  @Operation(
      operationId = "listAiProviders",
      summary = "Configured providers, approved models, key status")
  public List<AiCredentialService.CredentialView> list(CommandContext ctx) {
    return credentials.list(ctx);
  }

  @PutMapping("/{provider}/credential")
  @Operation(
      operationId = "setAiCredential",
      summary = "Set or rotate the organisation's API key (write-only)")
  public AiCredentialService.CredentialView set(
      CommandContext ctx, @PathVariable String provider, @Valid @RequestBody CredentialRequest r) {
    return credentials.set(ctx, provider, r.apiKey());
  }

  @PostMapping("/{provider}/credential/revoke")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  @Operation(operationId = "revokeAiCredential", summary = "Revoke the organisation's API key")
  public void revoke(CommandContext ctx, @PathVariable String provider) {
    credentials.revoke(ctx, provider);
  }

  @PostMapping("/{provider}/test")
  @Operation(
      operationId = "testAiProvider",
      summary = "Minimal connectivity test (at most 16 output tokens)")
  public AiCredentialService.TestResult test(
      CommandContext ctx,
      @PathVariable String provider,
      @RequestBody(required = false) TestRequest r) {
    return credentials.test(ctx, provider, r == null ? null : r.modelId());
  }

  @GetMapping("/usage")
  @Operation(
      operationId = "aiProviderUsage",
      summary = "Model calls by provider and model, last 30 days")
  public List<Map<String, Object>> usage(CommandContext ctx) {
    return credentials.usage(ctx);
  }
}
