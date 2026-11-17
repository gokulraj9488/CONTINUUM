package com.continuum.demo;

import java.util.Arrays;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Keeps the demonstration out of any real deployment. With {@code continuum.demo.enabled=true} the
 * application refuses to start if the production profile is active or if an organisation's OpenID
 * Connect issuer is configured: a demonstration deployment trusts only its own demonstration key,
 * and holds only synthetic sandbox tenants.
 */
@Component
public final class DemoGuard {

  public DemoGuard(DemoProperties properties, Environment env) {
    if (!properties.enabled()) {
      return;
    }
    if (Arrays.asList(env.getActiveProfiles()).contains("prod")) {
      throw new IllegalStateException(
          "continuum.demo.enabled must not be combined with the prod profile");
    }
    String issuerUri = env.getProperty("spring.security.oauth2.resourceserver.jwt.issuer-uri");
    if (issuerUri != null && !issuerUri.isBlank()) {
      throw new IllegalStateException(
          "continuum.demo.enabled must not be combined with an organisation's identity provider"
              + " (spring.security.oauth2.resourceserver.jwt.issuer-uri)");
    }
    var p = properties.provisioner();
    if (p == null || p.url() == null || p.username() == null || p.password() == null) {
      throw new IllegalStateException(
          "continuum.demo.provisioner url, username and password are required");
    }
  }
}
