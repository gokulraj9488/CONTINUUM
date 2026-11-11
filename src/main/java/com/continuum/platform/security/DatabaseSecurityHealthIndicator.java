package com.continuum.platform.security;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

/**
 * Readiness contributor: DOWN when the database privilege model is violated. The result is cached
 * briefly so frequent probes do not hammer the catalog. Violation details are not exposed on the
 * health endpoint.
 */
@Component("databaseSecurity")
public class DatabaseSecurityHealthIndicator implements HealthIndicator {

  private static final Duration TTL = Duration.ofSeconds(30);

  private final DatabaseSecurityVerifier verifier;
  private volatile long checkedAtNanos;
  private volatile boolean healthy;

  public DatabaseSecurityHealthIndicator(DatabaseSecurityVerifier verifier) {
    this.verifier = verifier;
  }

  @Override
  public Health health() {
    long now = System.nanoTime();
    if (checkedAtNanos == 0 || now - checkedAtNanos > TTL.toNanos()) {
      try {
        List<String> violations = verifier.verify();
        healthy = violations.isEmpty();
      } catch (RuntimeException e) {
        healthy = false;
      }
      checkedAtNanos = now;
    }
    return healthy ? Health.up().build() : Health.down().build();
  }
}
