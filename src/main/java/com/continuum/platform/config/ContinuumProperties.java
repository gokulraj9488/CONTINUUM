package com.continuum.platform.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Validated application configuration. The application refuses to start on invalid configuration.
 * Secrets (database passwords) are supplied by the environment and are never given defaults here.
 */
@Validated
@ConfigurationProperties(prefix = "continuum")
public record ContinuumProperties(
    @Valid @NotNull Database database,
    @Valid @NotNull Security security,
    @Valid @NotNull Outbox outbox,
    @Valid @NotNull Startup startup) {

  public record Database(
      @Valid @NotNull Connection app,
      @Valid @NotNull Connection worker,
      @Valid @NotNull Connection payload) {}

  public record Connection(
      @NotBlank String url,
      @NotBlank String username,
      @NotBlank String password,
      @Positive int maximumPoolSize) {

    /** Never print credentials. */
    @Override
    public String toString() {
      return "Connection[url=" + url + ", username=" + username + ", password=***]";
    }
  }

  public record Security(@NotBlank String tenantClaim, boolean publicApiDocs) {}

  public record Outbox(
      boolean workerEnabled,
      @Positive int batchSize,
      @NotNull Duration pollInterval,
      @Positive int maxAttempts,
      @NotNull Duration lockDuration,
      @NotNull Duration retryBackoffBase) {}

  public record Startup(boolean verifyDatabaseRoles) {}
}
