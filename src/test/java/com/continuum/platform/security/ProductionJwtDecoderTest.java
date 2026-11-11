package com.continuum.platform.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assumptions.assumeThat;

import com.continuum.testsupport.FakeIdentityProvider;
import com.continuum.testsupport.TestTokens;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.security.oauth2.server.resource.autoconfigure.OAuth2ResourceServerAutoConfiguration;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/**
 * Exercises the JWT decoder exactly as production builds it: Spring Boot's resource-server
 * auto-configuration, driven by the real {@code application.yml} and {@code application-prod.yml}.
 * There is no custom decoder in the application, so the issuer and audience rules live entirely in
 * those properties. Only the identity provider is substituted: a local stand-in serves the
 * discovery document and the verification key, so the issuer and audience properties are the
 * production ones.
 */
class ProductionJwtDecoderTest {

  private static final String AUDIENCE = "continuum-api";

  private FakeIdentityProvider idp;
  private String issuer;

  @BeforeEach
  void startIdentityProvider() {
    idp = new FakeIdentityProvider();
    issuer = idp.issuer();
  }

  @AfterEach
  void stopIdentityProvider() {
    idp.close();
  }

  private WebApplicationContextRunner production() {
    return new WebApplicationContextRunner()
        .withInitializer(new ConfigDataApplicationContextInitializer())
        .withPropertyValues("spring.profiles.active=prod")
        .withConfiguration(AutoConfigurations.of(OAuth2ResourceServerAutoConfiguration.class))
        .withUserConfiguration(ProductionAuthenticationGuard.class);
  }

  private WebApplicationContextRunner productionWith(String audience) {
    return production()
        .withPropertyValues(
            "CONTINUUM_OIDC_ISSUER_URI=" + issuer, "CONTINUUM_OIDC_AUDIENCE=" + audience);
  }

  @Test
  void aTokenWithTheCorrectIssuerAndAudienceIsAccepted() {
    productionWith(AUDIENCE)
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              JwtDecoder decoder = context.getBean(JwtDecoder.class);
              assertThat(decoder.decode(TestTokens.tokenWithAudience(issuer, "t", "u", AUDIENCE)))
                  .isNotNull();
            });
  }

  @Test
  void aTokenForADifferentAudienceIsRejected() {
    productionWith(AUDIENCE)
        .run(
            context -> {
              JwtDecoder decoder = context.getBean(JwtDecoder.class);
              String other = TestTokens.tokenWithAudience(issuer, "t", "u", "another-api");
              org.assertj.core.api.Assertions.assertThatThrownBy(() -> decoder.decode(other))
                  .isInstanceOf(JwtException.class)
                  .hasMessageContaining("aud");
            });
  }

  @Test
  void aTokenWithNoAudienceIsRejected() {
    productionWith(AUDIENCE)
        .run(
            context -> {
              JwtDecoder decoder = context.getBean(JwtDecoder.class);
              String none = TestTokens.token(issuer, "t", "u");
              org.assertj.core.api.Assertions.assertThatThrownBy(() -> decoder.decode(none))
                  .isInstanceOf(JwtException.class)
                  .hasMessageContaining("aud");
            });
  }

  @Test
  void aTokenFromADifferentIssuerIsRejectedEvenWithTheRightAudience() {
    productionWith(AUDIENCE)
        .run(
            context -> {
              JwtDecoder decoder = context.getBean(JwtDecoder.class);
              String wrong =
                  TestTokens.tokenWithAudience("https://other.example", "t", "u", AUDIENCE);
              org.assertj.core.api.Assertions.assertThatThrownBy(() -> decoder.decode(wrong))
                  .isInstanceOf(JwtException.class)
                  .hasMessageContaining("iss");
            });
  }

  @Test
  void productionStartupFailsWhenTheAudienceIsNotConfigured() {
    assumeThat(System.getenv("CONTINUUM_OIDC_AUDIENCE"))
        .as("the test machine must not define the variable under test")
        .isNull();
    production()
        .withPropertyValues("CONTINUUM_OIDC_ISSUER_URI=" + issuer)
        .run(
            context -> {
              assertThat(context).hasFailed();
              assertThat(rootMessage(context.getStartupFailure()))
                  .contains("CONTINUUM_OIDC_AUDIENCE");
            });
  }

  @Test
  void productionStartupFailsWhenTheAudienceIsBlank() {
    productionWith("")
        .run(
            context -> {
              assertThat(context).hasFailed();
            });
  }

  private static String rootMessage(Throwable t) {
    Throwable cur = t;
    while (cur.getCause() != null) {
      cur = cur.getCause();
    }
    return String.valueOf(cur.getMessage());
  }
}
