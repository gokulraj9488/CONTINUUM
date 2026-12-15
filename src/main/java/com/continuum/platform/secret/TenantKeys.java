package com.continuum.platform.secret;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Per-tenant encryption keys derived from a master key (NFR-09).
 *
 * <p>A value sealed for a tenant is encrypted under {@code HKDF-SHA256(master, salt, info)} (RFC
 * 5869) where {@code info} names the key reference and the tenant. Every tenant therefore has its
 * own data key without a key per tenant in the secret store, and a key derived for one tenant opens
 * nothing of another tenant's, independently of the associated data that already binds each value
 * to its owner.
 *
 * <p>Which key a value was sealed with is recorded in its key version: a derived key is recorded as
 * {@code DERIVED | masterVersion}. Values sealed before derivation existed carry the plain master
 * version and keep opening under it; nothing already sealed is rewritten. Master key versions must
 * stay below {@link #DERIVED}, so the two kinds can never be confused.
 */
public final class TenantKeys {

  /** Marks a key version as a per-tenant key derived from the master key of that version. */
  public static final int DERIVED = 0x4000_0000;

  private static final byte[] SALT =
      "continuum/tenant-data-key/v1".getBytes(StandardCharsets.US_ASCII);

  private TenantKeys() {}

  public static boolean isDerived(int version) {
    return (version & DERIVED) != 0;
  }

  /** The master key version a recorded version was derived from (itself for a master version). */
  public static int masterVersion(int version) {
    return version & ~DERIVED;
  }

  /** The recorded version for a key derived from the master key of {@code masterVersion}. */
  public static int derivedVersion(int masterVersion) {
    if (masterVersion <= 0 || isDerived(masterVersion)) {
      throw new IllegalStateException("Master key versions must be between 1 and " + (DERIVED - 1));
    }
    return DERIVED | masterVersion;
  }

  /** The 256-bit data key of one tenant under one master key. */
  public static byte[] derive(byte[] masterKey, String keyRef, UUID tenantId) {
    if (masterKey == null || masterKey.length != 32) {
      throw new IllegalStateException("The encryption key must be 256 bits");
    }
    if (tenantId == null) {
      throw new IllegalStateException("A tenant data key needs a tenant");
    }
    byte[] info =
        ("continuum:" + keyRef + ":tenant:" + tenantId).getBytes(StandardCharsets.US_ASCII);
    return hkdfSha256(masterKey, SALT, info);
  }

  /** RFC 5869 HKDF-SHA256 with a 32-byte output (a single expand block). */
  static byte[] hkdfSha256(byte[] ikm, byte[] salt, byte[] info) {
    try {
      Mac extract = Mac.getInstance("HmacSHA256");
      extract.init(new SecretKeySpec(salt, "HmacSHA256"));
      byte[] prk = extract.doFinal(ikm);
      Mac expand = Mac.getInstance("HmacSHA256");
      expand.init(new SecretKeySpec(prk, "HmacSHA256"));
      expand.update(info);
      expand.update((byte) 1);
      byte[] okm = expand.doFinal();
      Arrays.fill(prk, (byte) 0);
      return okm;
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException("Key derivation failed", e);
    }
  }
}
