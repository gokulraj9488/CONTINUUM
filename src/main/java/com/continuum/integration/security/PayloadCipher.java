package com.continuum.integration.security;

import com.continuum.integration.config.IntegrationProperties;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.secret.SecretProvider;
import com.continuum.platform.secret.SecretVersion;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * AES-256-GCM encryption of raw event payloads.
 *
 * <ul>
 *   <li>Keys come from the {@link SecretProvider}; the database stores the key reference and
 *       version only, so a key can be rotated by adding a new version and old events stay readable.
 *   <li>Every encryption uses a fresh 96-bit random nonce from a {@link SecureRandom}.
 *   <li>The authenticated additional data binds the ciphertext to its tenant, source and event, so
 *       a ciphertext copied to another row or tenant fails authentication.
 * </ul>
 */
@Component
public class PayloadCipher {

  public record Sealed(byte[] ciphertext, byte[] nonce, String keyRef, int keyVersion) {}

  private static final int NONCE_BYTES = 12;
  private static final int TAG_BITS = 128;
  private final SecureRandom random = new SecureRandom();
  private final SecretProvider secrets;
  private final IntegrationProperties properties;

  public PayloadCipher(SecretProvider secrets, IntegrationProperties properties) {
    this.secrets = secrets;
    this.properties = properties;
  }

  public Sealed seal(byte[] plaintext, UUID tenantId, UUID sourceId, UUID eventId) {
    String ref = properties.payloadKeyRef();
    SecretVersion key =
        secrets
            .current(ref)
            .orElseThrow(
                () -> new IllegalStateException("No payload encryption key is configured"));
    byte[] nonce = new byte[NONCE_BYTES];
    random.nextBytes(nonce);
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, keySpec(key), new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(aad(tenantId, sourceId, eventId));
      return new Sealed(cipher.doFinal(plaintext), nonce, ref, key.version());
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Payload encryption failed", e);
    }
  }

  public byte[] open(
      byte[] ciphertext,
      byte[] nonce,
      String keyRef,
      int keyVersion,
      UUID tenantId,
      UUID sourceId,
      UUID eventId) {
    SecretVersion key =
        secrets
            .version(keyRef, keyVersion)
            .orElseThrow(() -> new IllegalStateException("The payload key version is unavailable"));
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, keySpec(key), new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(aad(tenantId, sourceId, eventId));
      return cipher.doFinal(ciphertext);
    } catch (GeneralSecurityException e) {
      // Authentication failed: wrong key, wrong binding, or tampering. Say nothing more.
      throw new ValidationException("PAYLOAD_UNREADABLE", "The stored payload cannot be read");
    }
  }

  private static SecretKeySpec keySpec(SecretVersion key) {
    if (key.value().length != 32) {
      throw new IllegalStateException("The payload encryption key must be 256 bits");
    }
    return new SecretKeySpec(key.value(), "AES");
  }

  private static byte[] aad(UUID tenantId, UUID sourceId, UUID eventId) {
    return (tenantId + "|" + sourceId + "|" + eventId).getBytes(StandardCharsets.US_ASCII);
  }
}
