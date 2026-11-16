package com.continuum.platform.ai;

import com.continuum.platform.secret.SecretProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Production starts only with a safe AI configuration (section 21): the in-process stub is refused,
 * and when AI is enabled every APPROVED model must have its provider configured and, for a hosted
 * provider, a key available through the secret provider. HTTPS for hosted providers is enforced
 * when the provider client is created.
 */
@Component
@Profile("prod")
public final class ProductionAiGuard {

  public ProductionAiGuard(AiProperties properties, SecretProvider secrets) {
    if (properties.providers().stub().enabled()) {
      throw new IllegalStateException(
          "continuum.ai.providers.stub.enabled must be false in production");
    }
    if (properties.allowCandidateModels()) {
      throw new IllegalStateException(
          "continuum.ai.allow-candidate-models is for evaluation runs only and must be false in production");
    }
    if (!properties.enabled()) {
      return;
    }
    for (AiProperties.Model m : properties.catalogue()) {
      if (!"APPROVED".equals(m.status())) {
        continue;
      }
      String keyRef =
          switch (m.provider()) {
            case "gemini" ->
                properties.providers().gemini().configured()
                    ? properties.providers().gemini().keyRef()
                    : missing(m);
            case "groq" ->
                properties.providers().groq().configured()
                    ? properties.providers().groq().keyRef()
                    : missing(m);
            case "ollama" -> properties.providers().ollama().configured() ? null : missing(m);
            default -> missing(m);
          };
      if (keyRef != null && secrets.current(keyRef).isEmpty()) {
        throw new IllegalStateException(
            "AI is enabled but the key of approved model " + m.key() + " is not available");
      }
    }
  }

  private static String missing(AiProperties.Model m) {
    throw new IllegalStateException(
        "AI is enabled but the provider of approved model " + m.key() + " is not configured");
  }
}
