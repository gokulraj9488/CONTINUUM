package com.continuum.assurance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.assurance.app.SubjectVault;
import com.continuum.platform.secret.SecretBox;
import com.continuum.platform.secret.SecretProvider;
import com.continuum.platform.secret.SecretVersion;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The personal-data boundary without a database: it fails closed and replaces whole identifiers
 * only.
 */
class SubjectVaultTest {

  private static SubjectVault vault(List<SecretVersion> keys) {
    SecretProvider provider = ref -> keys;
    return new SubjectVault(
        null,
        new SecretBox(provider),
        provider,
        new AssuranceProperties("assuranceevidence", 5_242_880, 35, 35, 365),
        Clock.systemUTC());
  }

  @Test
  void withoutTheEvidenceKeyNothingIsTokenisedOrHashed() {
    SubjectVault v = vault(List.of());
    UUID tenant = UUID.randomUUID();
    assertThatThrownBy(() -> v.tokensFor(tenant, List.of("alice-1")))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("not configured");
    assertThatThrownBy(() -> v.contentHash(tenant, "{}")).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> v.lookups(tenant, "alice-1"))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void theContentHashIsKeyedAndTenantBound() {
    byte[] k1 = new byte[32];
    byte[] k2 = new byte[32];
    k2[0] = 1;
    UUID a = UUID.randomUUID();
    UUID b = UUID.randomUUID();
    byte[] h = vault(List.of(new SecretVersion(1, k1))).contentHash(a, "doc");
    assertThat(vault(List.of(new SecretVersion(1, k1))).contentHash(a, "doc")).isEqualTo(h);
    assertThat(vault(List.of(new SecretVersion(1, k2))).contentHash(a, "doc")).isNotEqualTo(h);
    assertThat(vault(List.of(new SecretVersion(1, k1))).contentHash(b, "doc")).isNotEqualTo(h);
    assertThat(h).hasSize(32);
  }

  @Test
  void lookupsCoverEveryKeyVersionSoRotationLosesNoSubject() {
    UUID t = UUID.randomUUID();
    byte[] k1 = new byte[32];
    byte[] k2 = new byte[32];
    k2[1] = 7;
    List<byte[]> both =
        vault(List.of(new SecretVersion(2, k2), new SecretVersion(1, k1))).lookups(t, "x");
    assertThat(both).hasSize(2);
    assertThat(both.get(1))
        .isEqualTo(vault(List.of(new SecretVersion(1, k1))).lookups(t, "x").get(0));
  }

  @Test
  void onlyWholeIdentifiersAreReplacedAndTheLongestWins() {
    Map<String, String> tokens =
        Map.of("ops-1", "AAAAAAAAAAAAAAAAAAAAAAAAAA", "ops-10", "BBBBBBBBBBBBBBBBBBBBBBBBBB");
    assertThat(SubjectVault.protect("check ops-10 and ops-1.", tokens))
        .isEqualTo("check ~S:BBBBBBBBBBBBBBBBBBBBBBBBBB~ and ~S:AAAAAAAAAAAAAAAAAAAAAAAAAA~.");
    assertThat(SubjectVault.protect("xops-1y a-ops-1", tokens)).doesNotContain("~S:");
    // A full stop ends a sentence but continues an address.
    Map<String, String> jo = Map.of("jo", "DDDDDDDDDDDDDDDDDDDDDDDDDD");
    assertThat(SubjectVault.protect("jo.smith@x.test and then jo.", jo))
        .isEqualTo("jo.smith@x.test and then ~S:DDDDDDDDDDDDDDDDDDDDDDDDDD~.");
  }

  @Test
  void identifiersWithJsonSpecialCharactersAreReplacedInsideJson() {
    Map<String, String> tokens = Map.of("a\"b", "CCCCCCCCCCCCCCCCCCCCCCCCCC");
    String json = "{\"id\":\"a\\\"b\"}";
    assertThat(SubjectVault.protect(json, tokens))
        .isEqualTo("{\"id\":\"~S:CCCCCCCCCCCCCCCCCCCCCCCCCC~\"}")
        .doesNotContain("a\\\"b");
  }

  @Test
  void storedTokensHaveTheDocumentedShape() {
    assertThat(SubjectVault.stored("AAAAAAAAAAAAAAAAAAAAAAAAAA"))
        .isEqualTo("~S:AAAAAAAAAAAAAAAAAAAAAAAAAA~");
    assertThat(SubjectVault.ERASED).isEqualTo("[erased subject]");
  }
}
