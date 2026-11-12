package com.continuum.integration.config;

import com.continuum.platform.secret.SecretProvider;
import com.continuum.platform.secret.SecretVersion;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Refuses to start the production profile without a usable raw-payload encryption key. Without this
 * the first accepted event would fail at run time; with it a misconfigured deployment fails at
 * startup. The message names the secret reference, never a value.
 */
@Component
@Profile("prod")
public final class ProductionIntegrationGuard {

  public ProductionIntegrationGuard(SecretProvider secrets, IntegrationProperties properties) {
    SecretVersion key =
        secrets
            .current(properties.payloadKeyRef())
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "Production requires a payload encryption key: configure the secret reference '"
                            + properties.payloadKeyRef()
                            + "'"));
    if (key.value().length != 32) {
      throw new IllegalStateException(
          "The payload encryption key for '" + properties.payloadKeyRef() + "' must be 256 bits");
    }
  }
}
