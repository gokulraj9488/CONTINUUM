package com.continuum.integration.security;

import com.continuum.integration.config.IntegrationProperties;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.secret.SecretProvider;
import com.continuum.platform.secret.SecretVersion;
import com.continuum.platform.secret.TenantKeys;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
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
 *   <li>New payloads are encrypted under the tenant's own key, derived from the master key (NFR-09,
 *       {@link TenantKeys}); the recorded key version carries the derived marker. Payloads stored
 *       before per-tenant keys keep their plain master version and open as before.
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
    byte[] tenantKey = TenantKeys.derive(master(key), ref, tenantId);
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(
          Cipher.ENCRYPT_MODE,
          new SecretKeySpec(tenantKey, "AES"),
          new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(aad(tenantId, sourceId, eventId));
      return new Sealed(
          cipher.doFinal(plaintext), nonce, ref, TenantKeys.derivedVersion(key.version()));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Payload encryption failed", e);
    } finally {
      Arrays.fill(tenantKey, (byte) 0);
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
            .version(keyRef, TenantKeys.masterVersion(keyVersion))
            .orElseThrow(() -> new IllegalStateException("The payload key version is unavailable"));
    boolean derived = TenantKeys.isDerived(keyVersion);
    byte[] raw = derived ? TenantKeys.derive(master(key), keyRef, tenantId) : master(key);
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(
          Cipher.DECRYPT_MODE,
          new SecretKeySpec(raw, "AES"),
          new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(aad(tenantId, sourceId, eventId));
      return cipher.doFinal(ciphertext);
    } catch (GeneralSecurityException e) {
      // Authentication failed: wrong key, wrong binding, or tampering. Say nothing more.
      throw new ValidationException("PAYLOAD_UNREADABLE", "The stored payload cannot be read");
    } finally {
      if (derived) {
        Arrays.fill(raw, (byte) 0);
      }
    }
  }

  private static byte[] master(SecretVersion key) {
    if (key.value().length != 32) {
      throw new IllegalStateException("The payload encryption key must be 256 bits");
    }
    return key.value();
  }

  private static byte[] aad(UUID tenantId, UUID sourceId, UUID eventId) {
    return (tenantId + "|" + sourceId + "|" + eventId).getBytes(StandardCharsets.US_ASCII);
  }
}
