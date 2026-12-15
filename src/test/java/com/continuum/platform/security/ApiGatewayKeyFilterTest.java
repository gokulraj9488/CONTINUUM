package com.continuum.platform.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.platform.secret.ConfiguredSecretProvider;
import com.continuum.platform.secret.SecretProvider;
import com.continuum.platform.secret.SecretsProperties;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * The gateway key for an API whose address others can reach (Render Free has no private network).
 */
class ApiGatewayKeyFilterTest {

  /** A Base64 value, as configured secrets are (Render's generated values have this form). */
  private static final String KEY =
      Base64.getEncoder()
          .encodeToString("continuum-gateway-key-for-tests!".getBytes(StandardCharsets.US_ASCII));

  /** The real provider, so the key is decoded exactly as in a deployment. */
  private static SecretProvider holding(String value) {
    return new ConfiguredSecretProvider(
        new SecretsProperties(
            value == null
                ? Map.of()
                : Map.of("gateway", List.of(new SecretsProperties.Entry(1, value)))));
  }

  private static boolean passes(String method, String path, String key) throws Exception {
    return passes(KEY, method, path, key);
  }

  private static boolean passes(String configured, String method, String path, String key)
      throws Exception {
    ApiGatewayKeyFilter filter = new ApiGatewayKeyFilter(holding(configured), "gateway");
    MockHttpServletRequest request = new MockHttpServletRequest(method, path);
    if (key != null) {
      request.addHeader(ApiGatewayKeyFilter.HEADER, key);
    }
    MockHttpServletResponse response = new MockHttpServletResponse();
    AtomicBoolean reached = new AtomicBoolean();
    filter.doFilter(request, response, (req, res) -> reached.set(true));
    if (!reached.get()) {
      assertThat(response.getStatus()).isEqualTo(404);
      assertThat(response.getContentAsString()).doesNotContain("gateway").doesNotContain(KEY);
    }
    return reached.get();
  }

  @Test
  void everyRequestWithoutTheKeyIsAnsweredAsIfNothingWereThere() throws Exception {
    assertThat(passes("GET", "/api/v1/investigations", null)).isFalse();
    assertThat(passes("POST", "/api/v1/demo/sandboxes", null)).isFalse();
    assertThat(passes("POST", "/api/v1/identity/sign-in", "wrong")).isFalse();
    assertThat(passes("GET", "/v3/api-docs", KEY.substring(1))).isFalse();
    assertThat(passes("GET", "/actuator/info", null)).isFalse();
    assertThat(passes("GET", "/actuator/health/../../api/v1/investigations", null)).isFalse();
  }

  @Test
  void theConsoleWithTheKeyIsLetThroughToTheUsualAuthentication() throws Exception {
    assertThat(passes("GET", "/api/v1/investigations", KEY)).isTrue();
    assertThat(passes("POST", "/api/v1/demo/sandboxes", KEY)).isTrue();
  }

  @Test
  void theConsoleSendsTheConfiguredValueItselfWhateverItsBase64Form() throws Exception {
    // Render links the console's key to the API's generated value, so both hold the same string.
    String generated = Base64.getEncoder().encodeToString(new byte[32]).replace('A', 'q');
    assertThat(passes(generated, "GET", "/api/v1/investigations", generated)).isTrue();
    String hex =
        HexFormat.of()
            .formatHex("a-local-rehearsal-gateway-key-32".getBytes(StandardCharsets.US_ASCII));
    assertThat(passes(hex, "GET", "/api/v1/investigations", hex)).isTrue();
    // The decoded bytes as text are not the key (the comparison that never matched before).
    String decodedAsText = new String(Base64.getDecoder().decode(KEY), StandardCharsets.ISO_8859_1);
    assertThat(passes("GET", "/api/v1/investigations", decodedAsText)).isFalse();
    assertThat(passes("GET", "/api/v1/investigations", "not base64 at all!")).isFalse();
  }

  @Test
  void onlyTheHealthProbesAnswerWithoutTheKey() throws Exception {
    assertThat(passes("GET", "/actuator/health", null)).isTrue();
    assertThat(passes("GET", "/actuator/health/liveness", null)).isTrue();
    assertThat(passes("GET", "/actuator/health/readiness", null)).isTrue();
    assertThat(passes("POST", "/actuator/health", null)).isFalse();
  }

  @Test
  void aConfiguredReferenceWithoutAStrongKeyStopsTheApplicationStarting() {
    assertThatThrownBy(() -> new ApiGatewayKeyFilter(holding(null), "gateway"))
        .isInstanceOf(IllegalStateException.class);
    String shortKey = Base64.getEncoder().encodeToString("short".getBytes(StandardCharsets.UTF_8));
    assertThatThrownBy(() -> new ApiGatewayKeyFilter(holding(shortKey), "gateway"))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageNotContaining(shortKey);
  }
}
