package com.continuum.integration.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Settings for event ingestion and outbound webhooks. No secrets live here. */
@ConfigurationProperties(prefix = "continuum.integration")
public record IntegrationProperties(
    @DefaultValue("PT5M") Duration timestampTolerance,
    @DefaultValue("262144") int maxPayloadBytes,
    @DefaultValue("600") int webhookRatePerMinute,
    @DefaultValue("continuum.events.ingest") String ingestScope,
    @DefaultValue("continuum.source:") String sourceScopePrefix,
    @DefaultValue("payload-default") String payloadKeyRef,
    @DefaultValue Webhooks webhooks) {

  /**
   * Outbound webhook policy. Only hosts named here may be called. Hosts in {@code insecureHosts}
   * may use plain HTTP and a loopback address and exist for tests and local development only.
   */
  public record Webhooks(
      @DefaultValue List<String> allowedHosts,
      @DefaultValue List<String> insecureHosts,
      @DefaultValue("PT5S") Duration timeout,
      @DefaultValue("PT5M") Duration signatureTolerance) {}
}
