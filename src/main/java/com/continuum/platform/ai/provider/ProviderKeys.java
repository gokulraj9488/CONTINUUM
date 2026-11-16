package com.continuum.platform.ai.provider;

import com.continuum.platform.secret.SecretProvider;
import java.nio.charset.StandardCharsets;

/** Provider keys come only from the SecretProvider, by reference, at call time (rotation-safe). */
final class ProviderKeys {

  private ProviderKeys() {}

  static String key(SecretProvider secrets, String ref) throws ProviderFailure {
    if (ref == null || ref.isBlank()) {
      throw new ProviderFailure(
          ProviderFailure.Kind.PERMANENT, "KEY_NOT_CONFIGURED", ProviderFailure.Billing.NOT_BILLED);
    }
    return secrets
        .current(ref)
        .map(v -> new String(v.value(), StandardCharsets.UTF_8).trim())
        .filter(k -> !k.isEmpty())
        .orElseThrow(
            () ->
                new ProviderFailure(
                    ProviderFailure.Kind.PERMANENT,
                    "KEY_MISSING",
                    ProviderFailure.Billing.NOT_BILLED));
  }
}
