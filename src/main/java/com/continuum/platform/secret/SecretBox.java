package com.continuum.platform.secret;

import java.nio.ByteBuffer;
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
 * Seals small secrets and evidence at rest (TOTP seeds, AI provider credentials, evidence content,
 * subject identifiers) with AES-256-GCM under a versioned key from the secret store.
 *
 * <p>Format: {@code version (4 bytes) | nonce (12 bytes) | ciphertext and tag}. The key version is
 * inside the blob, so a key rotation (a new version under the same reference) never breaks the
 * values sealed earlier: they open with their own version while new values use the current one. The
 * associated data binds a value to its owner (for example a tenant and provider), so a sealed value
 * copied to another row does not open.
 *
 * <p>Tenant data is sealed with {@link #seal(String, UUID, byte[], String)} under that tenant's own
 * key, derived from the master key (see {@link TenantKeys}); its recorded version carries the
 * derived marker. Values sealed before per-tenant keys, and values that belong to no tenant (a
 * person's sign-in factor), use the master key directly and open as before.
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

  /** Seals a value that belongs to no tenant, under the master key. */
  public byte[] seal(String keyRef, byte[] plaintext, String associatedData) {
    SecretVersion key = current(keyRef);
    return seal(key.version(), master(key), plaintext, associatedData);
  }

  /** Seals a tenant's value under the tenant's own derived key. */
  public byte[] seal(String keyRef, UUID tenantId, byte[] plaintext, String associatedData) {
    SecretVersion key = current(keyRef);
    byte[] derived = TenantKeys.derive(key.value(), keyRef, tenantId);
    try {
      return seal(TenantKeys.derivedVersion(key.version()), derived, plaintext, associatedData);
    } finally {
      Arrays.fill(derived, (byte) 0);
    }
  }

  /** Opens a value that belongs to no tenant. A tenant-sealed value needs its tenant. */
  public byte[] open(String keyRef, byte[] blob, String associatedData) {
    return open(keyRef, null, blob, associatedData);
  }

  /**
   * Opens a tenant's value, whichever key it was sealed with: the tenant's derived key, or (for a
   * value sealed before per-tenant keys) the master key of its recorded version.
   */
  public byte[] open(String keyRef, UUID tenantId, byte[] blob, String associatedData) {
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
            .version(keyRef, TenantKeys.masterVersion(version))
            .orElseThrow(() -> new IllegalStateException("Key version is unavailable"));
    boolean derived = TenantKeys.isDerived(version);
    byte[] raw;
    if (derived) {
      if (tenantId == null) {
        throw new IllegalStateException("A tenant-sealed value needs its tenant to open");
      }
      raw = TenantKeys.derive(key.value(), keyRef, tenantId);
    } else {
      raw = master(key);
    }
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(
          Cipher.DECRYPT_MODE,
          new SecretKeySpec(raw, "AES"),
          new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
      return cipher.doFinal(sealed);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Sealed value cannot be opened", e);
    } finally {
      if (derived) {
        Arrays.fill(raw, (byte) 0);
      }
    }
  }

  /** The key version a sealed value was written with (derived versions carry the marker). */
  public static int versionOf(byte[] blob) {
    return ByteBuffer.wrap(blob).getInt();
  }

  private SecretVersion current(String keyRef) {
    return secrets
        .current(keyRef)
        .orElseThrow(() -> new IllegalStateException("No encryption key under " + keyRef));
  }

  private byte[] seal(int version, byte[] rawKey, byte[] plaintext, String associatedData) {
    byte[] nonce = new byte[NONCE_BYTES];
    random.nextBytes(nonce);
    try {
      Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
      cipher.init(
          Cipher.ENCRYPT_MODE,
          new SecretKeySpec(rawKey, "AES"),
          new GCMParameterSpec(TAG_BITS, nonce));
      cipher.updateAAD(associatedData.getBytes(StandardCharsets.UTF_8));
      byte[] sealed = cipher.doFinal(plaintext);
      return ByteBuffer.allocate(4 + NONCE_BYTES + sealed.length)
          .putInt(version)
          .put(nonce)
          .put(sealed)
          .array();
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Encryption failed", e);
    }
  }

  private static byte[] master(SecretVersion key) {
    if (key.value().length != 32) {
      throw new IllegalStateException("The encryption key must be 256 bits");
    }
    return key.value();
  }
}
