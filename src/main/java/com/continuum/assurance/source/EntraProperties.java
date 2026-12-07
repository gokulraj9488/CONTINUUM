package com.continuum.assurance.source;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The Microsoft Entra ID read-only source (continuum.assurance.entra.*). Off unless explicitly
 * enabled; the endpoints are deployment configuration, never per-tenant input (no request-supplied
 * URL is ever fetched). No default points at a production directory with credentials.
 */
@ConfigurationProperties(prefix = "continuum.assurance.entra")
public record EntraProperties(
    @DefaultValue("false") boolean enabled,
    @DefaultValue("https://graph.microsoft.com") String graphBaseUrl,
    @DefaultValue("https://login.microsoftonline.com") String loginBaseUrl,
    @DefaultValue("4") int maxAttempts,
    @DefaultValue("500") long baseBackoffMillis,
    @DefaultValue("60") long maxRetryAfterSeconds,
    @DefaultValue("20") long requestTimeoutSeconds,
    @DefaultValue("500") int maxPages,
    @DefaultValue("200000") int maxUsers) {}
