package com.continuum.platform.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.ai.gateway.AiCredentialService;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestDatabase;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Organisation-held AI provider keys: write-only, sealed at rest, bound to their organisation, used
 * only for that organisation's calls, revocable, and managed by administrators only.
 */
class AiCredentialIT extends IntegrationFlowTest {

  static final String KEY = "sk-test-0123456789abcdefWXYZ";

  @DynamicPropertySource
  static void ai(DynamicPropertyRegistry r) {
    r.add("continuum.ai.tenant-credentials", () -> "true");
    r.add("continuum.ai.providers.openai.base-url", () -> "https://api.openai.invalid");
    r.add("continuum.ai.providers.anthropic.base-url", () -> "https://api.anthropic.invalid");
  }

  @Autowired AiCredentialService credentials;

  @Test
  @SuppressWarnings("unchecked")
  void anOrganisationsKeyIsWriteOnlySealedAndItsOwn() throws Exception {
    TenantFixture a = newTenant();
    TenantFixture b = newTenant();
    String adminA = a.tokenFor(a.adminSubject());
    var set = api().put(adminA, "/api/v1/ai/providers/openai/credential", Map.of("apiKey", KEY));
    assertThat(set.status()).as(set.body()).isEqualTo(200);
    assertThat(set.body()).doesNotContain(KEY).contains("WXYZ");

    var list = api().get(adminA, "/api/v1/ai/providers").list();
    Map<String, Object> openai =
        list.stream().filter(p -> "openai".equals(p.get("providerId"))).findFirst().orElseThrow();
    assertThat(openai.get("tenantCredential")).isEqualTo(true);
    assertThat(openai.get("lastFour")).isEqualTo("WXYZ");
    assertThat(list.toString()).doesNotContain(KEY);

    // At rest: ciphertext only.
    try (Connection c = TestDatabase.superuserConnection();
        Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery(
                "SELECT ciphertext FROM platform.ai_credential_event WHERE action = 'SET'")) {
      assertThat(rs.next()).isTrue();
      assertThat(new String(rs.getBytes(1), java.nio.charset.StandardCharsets.ISO_8859_1))
          .doesNotContain("0123456789abcdef");
    }

    // Used for A's calls only.
    assertThat(credentials.credentialFor(a.id(), "openai"))
        .hasValueSatisfying(k -> assertThat(k.apiKey()).isEqualTo(KEY));
    assertThat(credentials.credentialFor(b.id(), "openai")).isEmpty();
    var listB = api().get(b.tokenFor(b.adminSubject()), "/api/v1/ai/providers").list();
    assertThat(
            listB.stream()
                .filter(p -> "openai".equals(p.get("providerId")))
                .findFirst()
                .orElseThrow()
                .get("tenantCredential"))
        .isEqualTo(false);

    // A ciphertext copied to another organisation does not open there.
    try (Connection c = TestDatabase.superuserConnection();
        Statement s = c.createStatement()) {
      s.executeUpdate(
          "INSERT INTO platform.ai_credential_event (tenant_id, provider_id, action, ciphertext, fingerprint, last_four)"
              + " SELECT '"
              + b.id()
              + "', provider_id, 'SET', ciphertext, fingerprint, last_four FROM platform.ai_credential_event"
              + " WHERE tenant_id = '"
              + a.id()
              + "' AND action = 'SET'");
    }
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> credentials.credentialFor(b.id(), "openai"))
        .isInstanceOf(IllegalStateException.class);

    // Only administrators manage keys.
    String analyst = a.tokenFor("analyst@" + a.slug());
    humanWithRole(a, "analyst@" + a.slug(), "analyst");
    assertThat(
            api()
                .put(analyst, "/api/v1/ai/providers/openai/credential", Map.of("apiKey", KEY))
                .status())
        .isEqualTo(403);
    assertThat(api().get(analyst, "/api/v1/ai/providers").status()).isEqualTo(200);

    // Revocation.
    assertThat(
            api().post(adminA, "/api/v1/ai/providers/openai/credential/revoke", Map.of()).status())
        .isEqualTo(204);
    assertThat(credentials.credentialFor(a.id(), "openai")).isEmpty();

    // The deterministic test model needs no key and is labelled as such.
    var test = api().post(adminA, "/api/v1/ai/providers/stub/test", Map.of());
    assertThat(test.status()).as(test.body()).isEqualTo(200);
    assertThat(test.map().get("deterministicTestModel")).isEqualTo(true);
    // Keys are refused for providers that take none, and for unknown providers.
    assertThat(
            api()
                .put(adminA, "/api/v1/ai/providers/stub/credential", Map.of("apiKey", KEY))
                .status())
        .isEqualTo(400);
    assertThat(
            api()
                .put(adminA, "/api/v1/ai/providers/nonesuch/credential", Map.of("apiKey", KEY))
                .status())
        .isEqualTo(400);
    List<Map<String, Object>> usage = api().get(adminA, "/api/v1/ai/providers/usage").list();
    assertThat(usage).isNotNull();
  }
}
