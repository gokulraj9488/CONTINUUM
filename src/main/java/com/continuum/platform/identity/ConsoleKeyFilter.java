package com.continuum.platform.identity;

import com.continuum.platform.identity.internal.Secrets;
import com.continuum.platform.secret.SecretProvider;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The identity endpoints (/api/v1/identity/**) answer only the console: every call must carry the
 * shared console key. Sign-in, MFA and session calls are therefore never reachable by a browser
 * directly, even if the API were exposed, and the console's CSRF and address checks cannot be
 * bypassed.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
@ConditionalOnProperty(prefix = "continuum.identity", name = "enabled", havingValue = "true")
public final class ConsoleKeyFilter extends OncePerRequestFilter {

  public static final String HEADER = "X-Continuum-Console-Key";

  private final SecretProvider secrets;
  private final IdentityProperties properties;

  public ConsoleKeyFilter(SecretProvider secrets, IdentityProperties properties) {
    this.secrets = secrets;
    this.properties = properties;
    if (secrets.current(properties.consoleKeyRef()).isEmpty()) {
      throw new IllegalStateException(
          "continuum.identity requires a console key under the secret reference "
              + properties.consoleKeyRef());
    }
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return !request.getRequestURI().startsWith("/api/v1/identity/");
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String expected =
        secrets
            .current(properties.consoleKeyRef())
            .map(v -> new String(v.value(), StandardCharsets.UTF_8).trim())
            .orElse(null);
    if (expected == null || !Secrets.constantTimeEquals(expected, request.getHeader(HEADER))) {
      response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
      response.setContentType("application/problem+json");
      response
          .getWriter()
          .write(
              "{\"type\":\"about:blank\",\"title\":\"Unauthorized\",\"status\":401,\"code\":\"CONSOLE_KEY_INVALID\"}");
      return;
    }
    chain.doFilter(request, response);
  }
}
