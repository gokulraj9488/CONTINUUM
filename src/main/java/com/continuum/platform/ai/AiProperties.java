package com.continuum.platform.ai;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Platform-operator configuration of AI enrichment. Tenants never change this; they change their
 * own AI policy (which can only narrow what is configured here).
 *
 * <ul>
 *   <li>{@code enabled} is the global kill switch K1. When false, no context package is built and
 *       no provider is called for any tenant.
 *   <li>{@code catalogue} lists the models that may be routed to. Tenant policies refer to entries
 *       by key, never to raw model ids. Only APPROVED entries are routable, unless {@code
 *       allowCandidateModels} is set, which only the evaluation harness does.
 *   <li>Provider keys are secret references resolved through the SecretProvider; no key is ever
 *       configured here.
 * </ul>
 */
@ConfigurationProperties(prefix = "continuum.ai")
public record AiProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue Providers providers,
    @DefaultValue List<Model> catalogue,
    @DefaultValue("30s") Duration requestTimeout,
    @DefaultValue({"1m", "3m", "6m"}) List<Duration> retryOffsets,
    @DefaultValue("20s") Duration leaseMargin,
    @DefaultValue Circuit circuit,
    @DefaultValue("false") boolean allowCandidateModels,
    @DefaultValue("false") boolean freeTextInclusionPermitted,
    /**
     * Whether organisations may store their own provider API keys (sealed at rest). Off in the
     * public demonstration; on in the product.
     */
    @DefaultValue("false") boolean tenantCredentials) {

  public record Providers(
      @DefaultValue Gemini gemini,
      @DefaultValue Hosted groq,
      @DefaultValue Local ollama,
      @DefaultValue Stub stub,
      @DefaultValue Hosted openai,
      @DefaultValue Hosted anthropic) {}

  /**
   * Gemini through the Developer API. {@code disableRequestLogging} sends {@code store: false} so
   * that the provider's optional request logging does not keep the request (re-verify on the first
   * live run: item V1).
   */
  public record Gemini(
      String baseUrl,
      String keyRef,
      @DefaultValue("v1beta") String apiVersion,
      @DefaultValue("true") boolean disableRequestLogging) {
    public boolean configured() {
      return baseUrl != null && !baseUrl.isBlank();
    }
  }

  /** A hosted provider: HTTPS base URL and a secret reference for its key. */
  public record Hosted(String baseUrl, String keyRef) {
    public boolean configured() {
      return baseUrl != null && !baseUrl.isBlank();
    }
  }

  /** The local provider: a loopback or private base URL, no key. */
  public record Local(String baseUrl) {
    public boolean configured() {
      return baseUrl != null && !baseUrl.isBlank();
    }
  }

  /** The deterministic in-process stub (tests, CI and the demonstration). Refused in production. */
  public record Stub(@DefaultValue("false") boolean enabled) {}

  /**
   * One catalogue entry (section 5.3 of the Phase 5 specification). {@code reasoningEffort} is sent
   * only when set (Gemini thinking level, Groq reasoning effort); {@code sendTemperature} is false
   * for models that reject sampling parameters.
   */
  public record Model(
      String key,
      String provider,
      String modelId,
      @DefaultValue("CANDIDATE") String status,
      String region,
      @DefaultValue("2048") int maxOutputTokens,
      @DefaultValue("true") boolean nativeJsonSchema,
      @DefaultValue("0") double priceInputPerMtokUsd,
      @DefaultValue("0") double priceOutputPerMtokUsd,
      Duration requestTimeout,
      String approvedByRun,
      String reasoningEffort,
      @DefaultValue("true") boolean sendTemperature) {}

  /** Circuit breaker per provider (section 5.6). */
  public record Circuit(
      @DefaultValue("5") int consecutiveFailures,
      @DefaultValue("20") int window,
      @DefaultValue("0.5") double failureRate,
      @DefaultValue("2m") Duration windowDuration,
      @DefaultValue("60s") Duration openDuration) {}
}
