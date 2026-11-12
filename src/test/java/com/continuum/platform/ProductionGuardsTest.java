package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.integration.config.IntegrationProperties;
import com.continuum.integration.config.ProductionIntegrationGuard;
import com.continuum.intelligence.app.ProductionWebhookGuard;
import com.continuum.intelligence.app.WebhookProperties;
import com.continuum.platform.secret.ConfiguredSecretProvider;
import com.continuum.platform.secret.SecretsProperties;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** Misconfigured production deployments fail at startup, not on the first event. */
class ProductionGuardsTest {

  @Configuration
  @EnableConfigurationProperties({
    SecretsProperties.class,
    IntegrationProperties.class,
    WebhookProperties.class
  })
  static class Config {}

  private final ApplicationContextRunner runner =
      new ApplicationContextRunner()
          .withUserConfiguration(
              Config.class,
              ConfiguredSecretProvider.class,
              ProductionIntegrationGuard.class,
              ProductionWebhookGuard.class);

  private static String key(int bytes) {
    return Base64.getEncoder().encodeToString(new byte[bytes]);
  }

  private static String[] withKey(String base64, String... more) {
    String[] base = {
      "spring.profiles.active=prod",
      "continuum.secrets.refs.payload-default[0].version=1",
      "continuum.secrets.refs.payload-default[0].value=" + base64
    };
    String[] all = java.util.Arrays.copyOf(base, base.length + more.length);
    System.arraycopy(more, 0, all, base.length, more.length);
    return all;
  }

  @Test
  void productionStartsWithAPayloadKeyAndNoInsecureWebhookHosts() {
    runner.withPropertyValues(withKey(key(32))).run(c -> assertThat(c).hasNotFailed());
  }

  @Test
  void productionRefusesToStartWithoutAPayloadEncryptionKey() {
    runner
        .withPropertyValues("spring.profiles.active=prod")
        .run(
            c -> {
              assertThat(c).hasFailed();
              Throwable root = c.getStartupFailure();
              while (root.getCause() != null) {
                root = root.getCause();
              }
              assertThat(root.getMessage())
                  .contains("payload encryption key")
                  .contains("payload-default");
            });
  }

  @Test
  void productionRefusesAKeyThatIsNot256Bits() {
    runner.withPropertyValues(withKey(key(16))).run(c -> assertThat(c).hasFailed());
  }

  @Test
  void productionRefusesInsecureWebhookHosts() {
    runner
        .withPropertyValues(withKey(key(32), "continuum.webhooks.insecure-hosts=127.0.0.1"))
        .run(c -> assertThat(c).hasFailed());
  }

  @Test
  void theKeyValueNeverAppearsInTheFailureMessage() {
    String leaked = key(16);
    runner
        .withPropertyValues(withKey(leaked))
        .run(
            c -> {
              assertThat(c).hasFailed();
              assertThat(String.valueOf(c.getStartupFailure().getMessage())).doesNotContain(leaked);
            });
  }

  @Test
  void otherProfilesAreNotAffected() {
    runner.run(c -> assertThat(c).hasNotFailed());
  }
}
