package com.continuum.platform.ai.provider;

import java.time.Duration;

/**
 * What an adapter received.
 *
 * @param rawText the model's text output as received (at most 64 KiB, otherwise the adapter throws
 *     MALFORMED)
 * @param finishReason the provider's own vocabulary, mapped by the gateway to a closed set
 * @param usage token counts as reported, or estimated when the provider reports none
 * @param reportedModelVersion the model version the provider reports, when it reports one
 */
public record ProviderResponse(
    String rawText,
    String finishReason,
    Usage usage,
    String reportedModelVersion,
    String providerRequestId,
    Duration latency) {

  /** Token usage of one call. */
  public record Usage(int inputTokens, int outputTokens, boolean reportedByProvider) {}

  @Override
  public String toString() {
    return "ProviderResponse[finish=" + finishReason + ", usage=" + usage + "]";
  }
}
