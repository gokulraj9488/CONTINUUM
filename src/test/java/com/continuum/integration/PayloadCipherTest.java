package com.continuum.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.integration.config.IntegrationProperties;
import com.continuum.integration.security.PayloadCipher;
import com.continuum.platform.error.ValidationException;
import com.continuum.testsupport.TestSecretProvider;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** AES-256-GCM properties that matter for raw payload protection. */
class PayloadCipherTest {

  private final TestSecretProvider secrets = new TestSecretProvider();
  private final PayloadCipher cipher =
      new PayloadCipher(
          secrets,
          new IntegrationProperties(
              Duration.ofMinutes(5),
              262144,
              600,
              "continuum.events.ingest",
              "continuum.source:",
              "payload-default",
              new IntegrationProperties.Webhooks(
                  List.of(), List.of(), Duration.ofSeconds(5), Duration.ofMinutes(5))));
  private final UUID tenant = UUID.randomUUID();
  private final UUID source = UUID.randomUUID();
  private final UUID event = UUID.randomUUID();
  private final byte[] plain = "{\"secret\":\"personal data\"}".getBytes(StandardCharsets.UTF_8);

  @Test
  void roundTripsAndHidesThePlaintext() {
    var sealed = cipher.seal(plain, tenant, source, event);
    assertThat(new String(sealed.ciphertext(), StandardCharsets.ISO_8859_1))
        .doesNotContain("personal data");
    assertThat(sealed.nonce()).hasSize(12);
    assertThat(sealed.keyRef()).isEqualTo("payload-default");
    assertThat(sealed.keyVersion()).isEqualTo(1);
    assertThat(
            cipher.open(
                sealed.ciphertext(),
                sealed.nonce(),
                sealed.keyRef(),
                sealed.keyVersion(),
                tenant,
                source,
                event))
        .isEqualTo(plain);
  }

  @Test
  void everyEncryptionUsesAFreshNonce() {
    Set<String> nonces = new HashSet<>();
    for (int i = 0; i < 500; i++) {
      nonces.add(HexFormat.of().formatHex(cipher.seal(plain, tenant, source, event).nonce()));
    }
    assertThat(nonces).hasSize(500);
  }

  @Test
  void aCiphertextBoundToOneTenantSourceAndEventCannotBeOpenedForAnother() {
    var s = cipher.seal(plain, tenant, source, event);
    assertThatThrownBy(
            () ->
                cipher.open(
                    s.ciphertext(),
                    s.nonce(),
                    s.keyRef(),
                    s.keyVersion(),
                    UUID.randomUUID(),
                    source,
                    event))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(
            () ->
                cipher.open(
                    s.ciphertext(),
                    s.nonce(),
                    s.keyRef(),
                    s.keyVersion(),
                    tenant,
                    UUID.randomUUID(),
                    event))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(
            () ->
                cipher.open(
                    s.ciphertext(),
                    s.nonce(),
                    s.keyRef(),
                    s.keyVersion(),
                    tenant,
                    source,
                    UUID.randomUUID()))
        .isInstanceOf(ValidationException.class);
  }

  @Test
  void tamperingIsDetected() {
    var s = cipher.seal(plain, tenant, source, event);
    byte[] flipped = s.ciphertext().clone();
    flipped[0] ^= 1;
    assertThatThrownBy(
            () ->
                cipher.open(flipped, s.nonce(), s.keyRef(), s.keyVersion(), tenant, source, event))
        .isInstanceOf(ValidationException.class);
  }

  @Test
  void rotationKeepsOldEventsReadableAndSealsNewOnesWithTheNewVersion() {
    var old = cipher.seal(plain, tenant, source, event);
    secrets.put("payload-default", 2, secrets.randomKey());
    var fresh = cipher.seal(plain, tenant, source, event);
    assertThat(fresh.keyVersion()).isEqualTo(2);
    assertThat(
            cipher.open(
                old.ciphertext(),
                old.nonce(),
                old.keyRef(),
                old.keyVersion(),
                tenant,
                source,
                event))
        .isEqualTo(plain);
    secrets.remove("payload-default");
    assertThatThrownBy(
            () ->
                cipher.open(
                    old.ciphertext(),
                    old.nonce(),
                    old.keyRef(),
                    old.keyVersion(),
                    tenant,
                    source,
                    event))
        .as("a retired key makes old payloads unreadable, by design")
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void aMissingOrShortKeyRefusesToEncrypt() {
    secrets.remove("payload-default");
    assertThatThrownBy(() -> cipher.seal(plain, tenant, source, event))
        .isInstanceOf(IllegalStateException.class);
    secrets.put("payload-default", 1, new byte[16]);
    assertThatThrownBy(() -> cipher.seal(plain, tenant, source, event))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("256");
  }
}
