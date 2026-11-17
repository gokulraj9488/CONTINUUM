package com.continuum.platform.secret;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Seals small secrets at rest (TOTP seeds, AI provider credentials, connector credentials) with
 * AES-256-GCM under a versioned key from the secret store.
 *
 * <p>Format: {@code version (4 bytes) | nonce (12 bytes) | ciphertext and tag}. The key version is
 * inside the blob, so a key rotation (a new version under the same reference) never breaks the
 * values sealed earlier: they open with their own version while new values use the current one. The
 * associated data binds a value to its owner (for example a tenant and provider), so a sealed value
 * copied to another row does not open.
 */
@Component
public class SecretBox {

  private static final int NONCE_BYTES = 12;
  private static final int TAG_BITS = 128;

  private final SecretProvider secrets;
  private final SecureRandom random = new SecureRandom();

  public SecretBox(SecretProvider secrets) {
    this.secrets = secrets;
  }

  /** True when a key exists under the reference. */
  public boolean available(String keyRef) {
    return keyRef != null && secrets.current(keyRef).isPresent();
  }

  public byte[] seal(String keyRef, byte[] plaintext, String associatedData) {
    SecretVersion key =
        secrets
            .current(keyRef)
            .orElseThrow(() -> new IllegalStateException("No encryption key under " + keyRef));
    byte[] nonce = new byte[NONCE_BYTES];
    random.nextBytes(nonce);
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.ENCRYPT_MODE, spec(key), new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
      byte[] sealed = cipher.doFinal(plaintext);
      return ByteBuffer.allocate(4 + NONCE_BYTES + sealed.length)
          .putInt(key.version())
          .put(nonce)
          .put(sealed)
          .array();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Encryption failed", e);
    }
  }

  public byte[] open(String keyRef, byte[] blob, String associatedData) {
    if (blob == null || blob.length < 4 + NONCE_BYTES + 16) {
      throw new IllegalStateException("Sealed value is malformed");
    }
    ByteBuffer in = ByteBuffer.wrap(blob);
    int version = in.getInt();
    byte[] nonce = new byte[NONCE_BYTES];
    in.get(nonce);
    byte[] sealed = new byte[in.remaining()];
    in.get(sealed);
    SecretVersion key =
        secrets
            .version(keyRef, version)
            .orElseThrow(() -> new IllegalStateException("Key version is unavailable"));
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(Cipher.DECRYPT_MODE, spec(key), new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
      return cipher.doFinal(sealed);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Sealed value cannot be opened", e);
    }
  }

  /** The key version a sealed value was written with. */
  public static int versionOf(byte[] blob) {
    return ByteBuffer.wrap(blob).getInt();
  }

  private static SecretKeySpec spec(SecretVersion key) {
    if (key.value().length != 32) {
      throw new IllegalStateException("The encryption key must be 256 bits");
    }
    return new SecretKeySpec(key.value(), "AES");
  }
}
