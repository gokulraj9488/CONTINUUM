package com.continuum.platform.security;

import java.util.List;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Refuses to start the production profile unless the token issuer and at least one audience are
 * configured with real values. The decoder itself is Spring Boot's property-driven one, and it
 * silently skips audience validation when the audience list is empty, so without this guard an
 * empty {@code CONTINUUM_OIDC_AUDIENCE} would accept tokens minted for any other API of the same
 * issuer. The message names the environment variable, never a value.
 */
@Component
@Profile("prod")
public final class ProductionAuthenticationGuard {

  public ProductionAuthenticationGuard(
      OAuth2ResourceServerProperties properties, org.springframework.core.env.Environment env) {
    if (env.getProperty("continuum.identity.enabled", Boolean.class, false)) {
      // CONTINUUM issues its own access tokens (product identity); an external issuer is optional.
      return;
    }
    OAuth2ResourceServerProperties.Jwt jwt = properties.getJwt();
    if (isMissing(jwt.getIssuerUri())) {
      throw new IllegalStateException(
          "Production requires a token issuer: set CONTINUUM_OIDC_ISSUER_URI");
    }
    List<String> audiences = jwt.getAudiences();
    if (audiences == null || audiences.isEmpty() || audiences.stream().anyMatch(this::isMissing)) {
      throw new IllegalStateException(
          "Production requires a token audience: set CONTINUUM_OIDC_AUDIENCE to a non-empty value");
    }
  }

  private boolean isMissing(String value) {
    return value == null || value.isBlank() || value.contains("${");
  }
}
