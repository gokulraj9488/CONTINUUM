package com.continuum.platform.config;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/**
 * The application refuses to start on invalid configuration, and configuration never prints
 * credentials.
 */
class ContinuumPropertiesTest {

  private static final Validator VALIDATOR =
      Validation.buildDefaultValidatorFactory().getValidator();

  private static ContinuumProperties.Connection conn(
      String url, String user, String password, int pool) {
    return new ContinuumProperties.Connection(url, user, password, pool);
  }

  private static ContinuumProperties valid() {
    return new ContinuumProperties(
        new ContinuumProperties.Database(
            conn("jdbc:postgresql://h/db", "app", "secret-pw", 10),
            conn("jdbc:postgresql://h/db", "worker", "secret-pw2", 2),
            conn("jdbc:postgresql://h/db", "payload", "secret-pw3", 2)),
        new ContinuumProperties.Security("tenant", false),
        new ContinuumProperties.Outbox(
            true, 100, Duration.ofSeconds(1), 5, Duration.ofMinutes(5), Duration.ofSeconds(2)),
        new ContinuumProperties.Startup(true));
  }

  @Test
  void validConfigurationHasNoViolations() {
    assertThat(VALIDATOR.validate(valid())).isEmpty();
  }

  @Test
  void missingCredentialsAreRejected() {
    var p =
        new ContinuumProperties(
            new ContinuumProperties.Database(
                conn("jdbc:postgresql://h/db", "app", "", 10),
                conn("", "worker", "x", 2),
                conn("jdbc:postgresql://h/db", "payload", "", 2)),
            valid().security(),
            valid().outbox(),
            valid().startup());
    assertThat(VALIDATOR.validate(p))
        .extracting(v -> v.getPropertyPath().toString())
        .anyMatch(path -> path.contains("app.password"))
        .anyMatch(path -> path.contains("worker.url"))
        .anyMatch(path -> path.contains("payload.password"));
  }

  @Test
  void nonsensicalOutboxSettingsAreRejected() {
    var p =
        new ContinuumProperties(
            valid().database(),
            valid().security(),
            new ContinuumProperties.Outbox(
                true, 0, Duration.ofSeconds(1), 0, Duration.ofMinutes(5), Duration.ofSeconds(2)),
            valid().startup());
    assertThat(VALIDATOR.validate(p)).hasSizeGreaterThanOrEqualTo(2);
  }

  @Test
  void aBlankTenantClaimIsRejected() {
    var p =
        new ContinuumProperties(
            valid().database(),
            new ContinuumProperties.Security(" ", false),
            valid().outbox(),
            valid().startup());
    assertThat(VALIDATOR.validate(p)).isNotEmpty();
  }

  @Test
  void connectionStringsNeverContainThePassword() {
    var c = conn("jdbc:postgresql://h/db", "app", "super-secret-value", 10);
    assertThat(c.toString()).doesNotContain("super-secret-value").contains("password=***");
    assertThat(valid().toString()).doesNotContain("secret-pw");
  }
}
