package com.continuum.platform.ai.provider;

import java.time.Duration;
import tools.jackson.databind.JsonNode;

/**
 * What an adapter sends. {@code systemInstructions} is the template's fixed text; {@code
 * userContent} is the delimited JSON model view of the context package (already pseudonymised). No
 * package value is ever interpolated into the instructions.
 *
 * @param requestId the invocation id, sent as a request header where the provider supports one
 * @param modelId the exact catalogue model id, never an alias such as "latest"
 * @param temperature null when the model must not receive sampling parameters
 * @param reasoningEffort the model's reasoning or thinking level, or null to use its default
 */
public record ProviderRequest(
    String requestId,
    String modelId,
    String systemInstructions,
    String userContent,
    JsonNode outputSchema,
    boolean nativeJsonSchema,
    int maxOutputTokens,
    Double temperature,
    String reasoningEffort,
    Duration timeout) {

  @Override
  public String toString() {
    // Never print prompt content.
    return "ProviderRequest[requestId=" + requestId + ", model=" + modelId + "]";
  }
}
