package com.continuum.intelligence.app;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Outbound webhook policy. Only hosts named in {@code allowedHosts} may be called, over HTTPS.
 * Hosts in {@code insecureHosts} may also use plain HTTP and loopback addresses; that list is empty
 * in production and exists for local development and tests. No secret lives here.
 */
@ConfigurationProperties(prefix = "continuum.webhooks")
public record WebhookProperties(
    @DefaultValue List<String> allowedHosts,
    @DefaultValue List<String> insecureHosts,
    @DefaultValue("PT5S") Duration timeout,
    @DefaultValue("5") int maxAttempts,
    @DefaultValue("PT5S") Duration retryBase) {}
