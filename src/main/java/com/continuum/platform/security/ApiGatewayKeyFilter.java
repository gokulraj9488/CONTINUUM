package com.continuum.platform.security;

import com.continuum.platform.secret.SecretProvider;
import com.continuum.platform.secret.SecretVersion;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * For deployments where the API's address is reachable by others, because the platform offers no
 * private network between the console and the API (for example two Render Free web services): every
 * request must carry the shared gateway key that only the console's server holds, so the API
 * answers only the console, exactly as on a private network. Only the health probes are answered
 * without it (they reveal a status and nothing else). Off unless {@code
 * continuum.security.gateway-key-ref} is set; it adds a check and relaxes none, so authentication,
 * authorisation and the console's CSRF and address checks still apply to every request it lets
 * through.
 *
 * <p>Like every configured secret, the key is a Base64 value ({@code ConfiguredSecretProvider}
 * decodes it). The console sends that same value, so the header is decoded the same way and the
 * bytes are compared in constant time. (Until 2026-12-13 the header was compared with the decoded
 * bytes as text, which never matched a real configuration.)
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
@ConditionalOnProperty(prefix = "continuum.security", name = "gateway-key-ref")
public final class ApiGatewayKeyFilter extends OncePerRequestFilter {

  public static final String HEADER = "X-Continuum-Gateway-Key";

  /** 24 bytes, that is 32 Base64 characters. */
  static final int MIN_KEY_BYTES = 24;

  private static final Set<String> OPEN =
      Set.of("/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness");

  private final SecretProvider secrets;
  private final String keyRef;

  public ApiGatewayKeyFilter(
      SecretProvider secrets, @Value("${continuum.security.gateway-key-ref}") String keyRef) {
    this.secrets = secrets;
    this.keyRef = keyRef;
    byte[] key = expected();
    if (key == null || key.length < MIN_KEY_BYTES) {
      throw new IllegalStateException(
          "continuum.security.gateway-key-ref is set, but the secret reference "
              + keyRef
              + " holds no key of at least "
              + MIN_KEY_BYTES
              + " bytes (a Base64 value of at least 32 characters)");
    }
  }

  private byte[] expected() {
    return secrets.current(keyRef).map(SecretVersion::value).orElse(null);
  }

  /** The header decoded exactly as the configured secret is; null when absent or not Base64. */
  static byte[] decode(String header) {
    if (header == null) {
      return null;
    }
    try {
      return Base64.getDecoder().decode(header.trim().getBytes(StandardCharsets.US_ASCII));
    } catch (IllegalArgumentException notBase64) {
      return null;
    }
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return "GET".equals(request.getMethod()) && OPEN.contains(request.getRequestURI());
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    byte[] expected = expected();
    byte[] given = decode(request.getHeader(HEADER));
    if (expected == null || given == null || !MessageDigest.isEqual(expected, given)) {
      response.setStatus(HttpServletResponse.SC_NOT_FOUND);
      response.setContentType("application/problem+json");
      response
          .getWriter()
          .write("{\"type\":\"about:blank\",\"title\":\"Not Found\",\"status\":404}");
      return;
    }
    chain.doFilter(request, response);
  }
}
