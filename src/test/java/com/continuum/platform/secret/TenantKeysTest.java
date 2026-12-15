package com.continuum.platform.secret;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.testsupport.TestSecretProvider;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** NFR-09: per-tenant data keys derived from the master key, and old values staying readable. */
class TenantKeysTest {

  private final TestSecretProvider secrets = new TestSecretProvider();
  private final SecretBox box = new SecretBox(secrets);
  private final UUID tenantA = UUID.randomUUID();
  private final UUID tenantB = UUID.randomUUID();
  private final byte[] plain = "evidence bytes".getBytes(StandardCharsets.UTF_8);

  @Test
  void theDerivationIsRfc5869HkdfSha256() {
    // RFC 5869 appendix A, test case 1 (first 32 bytes of the OKM).
    HexFormat hex = HexFormat.of();
    byte[] okm =
        TenantKeys.hkdfSha256(
            hex.parseHex("0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b0b"),
            hex.parseHex("000102030405060708090a0b0c"),
            hex.parseHex("f0f1f2f3f4f5f6f7f8f9"));
    assertThat(hex.formatHex(okm))
        .isEqualTo("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf");
  }

  @Test
  void everyTenantHasItsOwnStableKeyUnderEachReference() {
    byte[] master = secrets.randomKey();
    byte[] a = TenantKeys.derive(master, "assuranceevidence", tenantA);
    assertThat(a).hasSize(32).isEqualTo(TenantKeys.derive(master, "assuranceevidence", tenantA));
    assertThat(a).isNotEqualTo(TenantKeys.derive(master, "assuranceevidence", tenantB));
    assertThat(a).isNotEqualTo(TenantKeys.derive(master, "aicredential", tenantA));
    assertThat(a).isNotEqualTo(master);
    assertThatThrownBy(() -> TenantKeys.derive(new byte[16], "k", tenantA))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("256");
    assertThatThrownBy(() -> TenantKeys.derive(master, "k", null))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void aTenantSealedValueRecordsTheDerivedVersionAndOpensOnlyForItsTenant() {
    String aad = "shared-binding";
    byte[] blob = box.seal("assuranceevidence", tenantA, plain, aad);
    int version = SecretBox.versionOf(blob);
    assertThat(TenantKeys.isDerived(version)).isTrue();
    assertThat(TenantKeys.masterVersion(version)).isEqualTo(1);
    assertThat(box.open("assuranceevidence", tenantA, blob, aad)).isEqualTo(plain);
    assertThatThrownBy(() -> box.open("assuranceevidence", tenantB, blob, aad))
        .as("another tenant's key opens nothing, even with identical associated data")
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> box.open("assuranceevidence", blob, aad))
        .as("a tenant value cannot be opened without its tenant")
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("tenant");
  }

  @Test
  void theMasterKeyAloneDoesNotOpenATenantValue() {
    byte[] blob = box.seal("assuranceevidence", tenantA, plain, "x");
    byte[] relabelled = blob.clone();
    ByteBuffer.wrap(relabelled).putInt(TenantKeys.masterVersion(SecretBox.versionOf(blob)));
    assertThatThrownBy(() -> box.open("assuranceevidence", tenantA, relabelled, "x"))
        .isInstanceOf(IllegalStateException.class)
        .hasCauseInstanceOf(java.security.GeneralSecurityException.class);
  }

  @Test
  void valuesSealedBeforePerTenantKeysStillOpenAndAreNotRewritten() {
    byte[] legacy = box.seal("assuranceevidence", plain, "x");
    assertThat(SecretBox.versionOf(legacy)).isEqualTo(1);
    assertThat(box.open("assuranceevidence", tenantA, legacy, "x")).isEqualTo(plain);
    assertThat(box.open("assuranceevidence", legacy, "x")).isEqualTo(plain);
    assertThat(SecretBox.versionOf(legacy)).as("opening rewrites nothing").isEqualTo(1);
  }

  @Test
  void rotationDerivesFromTheNewMasterAndKeepsOldTenantValuesReadable() {
    byte[] old = box.seal("assuranceevidence", tenantA, plain, "x");
    secrets.put("assuranceevidence", 2, secrets.randomKey());
    byte[] fresh = box.seal("assuranceevidence", tenantA, plain, "x");
    assertThat(SecretBox.versionOf(fresh)).isEqualTo(TenantKeys.derivedVersion(2));
    assertThat(box.open("assuranceevidence", tenantA, old, "x")).isEqualTo(plain);
    assertThat(box.open("assuranceevidence", tenantA, fresh, "x")).isEqualTo(plain);
  }

  @Test
  void masterVersionsMustStayBelowTheDerivedMarker() {
    assertThat(TenantKeys.derivedVersion(1)).isEqualTo(TenantKeys.DERIVED | 1).isPositive();
    assertThatThrownBy(() -> TenantKeys.derivedVersion(0))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> TenantKeys.derivedVersion(TenantKeys.DERIVED))
        .isInstanceOf(IllegalStateException.class);
    assertThat(TenantKeys.isDerived(7)).isFalse();
    assertThat(TenantKeys.masterVersion(7)).isEqualTo(7);
  }
}
