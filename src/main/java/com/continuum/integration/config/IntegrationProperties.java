package com.continuum.integration.config;

import java.time.Duration;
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
    @DefaultValue("payload-default") String payloadKeyRef) {}
