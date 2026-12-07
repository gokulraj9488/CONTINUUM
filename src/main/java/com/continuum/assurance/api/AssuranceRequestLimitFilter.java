package com.continuum.assurance.api;

import com.continuum.assurance.AssuranceProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Bounds the request body of the assurance endpoints before anything is read: evidence arrives as
 * base64 inside JSON, so the limit is the evidence limit plus the base64 expansion and a fixed
 * allowance. A body without a declared length is refused (411), so a request cannot stream past the
 * limit.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public final class AssuranceRequestLimitFilter extends OncePerRequestFilter {

  private static final String PREFIX = "/api/v1/assurance/";
  private static final long ALLOWANCE = 64 * 1024;

  private final long limit;

  public AssuranceRequestLimitFilter(AssuranceProperties properties) {
    this.limit = (properties.maxEvidenceBytes() * 4 + 2) / 3 + ALLOWANCE;
  }

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    String method = request.getMethod();
    return !request.getRequestURI().startsWith(PREFIX)
        || !(method.equals("POST") || method.equals("PUT"));
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    long length = request.getContentLengthLong();
    if (length < 0) {
      reject(response, 411, "LENGTH_REQUIRED", "The request must declare its length");
      return;
    }
    if (length > limit) {
      reject(response, 413, "REQUEST_TOO_LARGE", "The request exceeds the allowed size");
      return;
    }
    chain.doFilter(request, response);
  }

  private static void reject(HttpServletResponse response, int status, String code, String detail)
      throws IOException {
    response.setStatus(status);
    response.setContentType("application/problem+json");
    response
        .getOutputStream()
        .write(
            ("{\"type\":\"urn:continuum:problem:"
                    + code.toLowerCase().replace('_', '-')
                    + "\",\"title\":\"Request rejected\",\"status\":"
                    + status
                    + ",\"detail\":\""
                    + detail
                    + "\",\"code\":\""
                    + code
                    + "\"}")
                .getBytes(StandardCharsets.UTF_8));
  }
}
