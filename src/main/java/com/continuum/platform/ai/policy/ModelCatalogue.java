package com.continuum.platform.ai.policy;

import com.continuum.platform.ai.AiProperties;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * The models a tenant policy may route to (platform-operator configuration; a change is a
 * deployment). Tenant policies refer to entries by key. Only APPROVED entries are routable, except
 * that an evaluation run may route to CANDIDATE entries. No entry ever names an alias such as
 * "latest": the model id is pinned.
 */
@Component
public final class ModelCatalogue {

  public enum Status {
    CANDIDATE,
    APPROVED,
    RETIRED
  }

  public record Entry(
      String key,
      String providerId,
      String modelId,
      Status status,
      String region,
      int maxOutputTokens,
      boolean nativeJsonSchema,
      BigDecimal priceInputPerMtokUsd,
      BigDecimal priceOutputPerMtokUsd,
      Duration requestTimeout,
      String approvedByRun,
      String reasoningEffort,
      boolean sendTemperature) {

    /** Cost in micro-USD (1e-6 USD), rounded up: price is USD per million tokens. */
    public long costMicroUsd(long inputTokens, long outputTokens) {
      BigDecimal micro =
          priceInputPerMtokUsd
              .multiply(BigDecimal.valueOf(inputTokens))
              .add(priceOutputPerMtokUsd.multiply(BigDecimal.valueOf(outputTokens)));
      return micro.setScale(0, java.math.RoundingMode.CEILING).longValueExact();
    }
  }

  private static final Pattern KEY = Pattern.compile("^[a-z0-9][a-z0-9.-]{0,62}$");
  private static final Pattern PROVIDER = Pattern.compile("^[a-z][a-z0-9-]{1,30}$");
  private static final Pattern MODEL_ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:/-]{0,127}$");
  static final Duration MAX_TIMEOUT = Duration.ofSeconds(60);

  private final Map<String, Entry> entries = new LinkedHashMap<>();

  public ModelCatalogue(AiProperties properties) {
    for (AiProperties.Model m : properties.catalogue()) {
      if (m.key() == null || !KEY.matcher(m.key()).matches()) {
        throw new IllegalStateException("invalid model catalogue key");
      }
      if (m.provider() == null || !PROVIDER.matcher(m.provider()).matches()) {
        throw new IllegalStateException("invalid provider in catalogue entry " + m.key());
      }
      if (m.modelId() == null || !MODEL_ID.matcher(m.modelId()).matches()) {
        throw new IllegalStateException("invalid model id in catalogue entry " + m.key());
      }
      if (m.modelId().toLowerCase(java.util.Locale.ROOT).contains("latest")) {
        throw new IllegalStateException(
            "catalogue entry " + m.key() + " must pin a model version, not an alias");
      }
      Duration timeout =
          m.requestTimeout() != null ? m.requestTimeout() : properties.requestTimeout();
      if (timeout.isNegative() || timeout.isZero() || timeout.compareTo(MAX_TIMEOUT) > 0) {
        throw new IllegalStateException(
            "catalogue entry " + m.key() + ": the request timeout must be at most 60 seconds");
      }
      if (m.maxOutputTokens() < 64 || m.maxOutputTokens() > 16_384) {
        throw new IllegalStateException(
            "catalogue entry " + m.key() + ": maxOutputTokens 64..16384");
      }
      if (m.priceInputPerMtokUsd() < 0 || m.priceOutputPerMtokUsd() < 0) {
        throw new IllegalStateException("catalogue entry " + m.key() + ": negative price");
      }
      Status status;
      try {
        status = Status.valueOf(m.status());
      } catch (IllegalArgumentException e) {
        throw new IllegalStateException("catalogue entry " + m.key() + ": unknown status");
      }
      Entry e =
          new Entry(
              m.key(),
              m.provider(),
              m.modelId(),
              status,
              m.region() == null || m.region().isBlank() ? null : m.region(),
              m.maxOutputTokens(),
              m.nativeJsonSchema(),
              BigDecimal.valueOf(m.priceInputPerMtokUsd()),
              BigDecimal.valueOf(m.priceOutputPerMtokUsd()),
              timeout,
              m.approvedByRun(),
              m.reasoningEffort() == null || m.reasoningEffort().isBlank()
                  ? null
                  : m.reasoningEffort().trim(),
              m.sendTemperature());
      if (e.reasoningEffort() != null && !e.reasoningEffort().matches("^[A-Za-z_]{2,16}$")) {
        throw new IllegalStateException("catalogue entry " + m.key() + ": invalid reasoningEffort");
      }
      if (entries.put(e.key(), e) != null) {
        throw new IllegalStateException("duplicate model catalogue key " + e.key());
      }
    }
  }

  public Optional<Entry> find(String key) {
    return Optional.ofNullable(entries.get(key));
  }

  public List<Entry> all() {
    return List.copyOf(entries.values());
  }

  public java.util.Set<String> keys() {
    return java.util.Set.copyOf(entries.keySet());
  }
}
