package com.continuum.intelligence.app;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Production webhooks must use HTTPS to public addresses only. The insecure-host list (plain HTTP,
 * loopback) exists for local development and tests, so a production start with it set is refused.
 */
@Component
@Profile("prod")
public final class ProductionWebhookGuard {

  public ProductionWebhookGuard(WebhookProperties properties) {
    if (!properties.insecureHosts().isEmpty()) {
      throw new IllegalStateException(
          "continuum.webhooks.insecure-hosts must be empty in production");
    }
  }
}
