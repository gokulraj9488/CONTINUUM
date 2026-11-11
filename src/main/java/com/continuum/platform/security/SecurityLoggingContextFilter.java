package com.continuum.platform.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Adds tenant and actor identifiers (never names, tokens or claims) to the logging context after
 * authentication, and logs one line per authenticated request: method, sanitised path, status and
 * duration. Query strings, headers and bodies are never logged.
 */
public class SecurityLoggingContextFilter extends OncePerRequestFilter {

  private static final Logger log = LoggerFactory.getLogger("continuum.request");

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth instanceof ContinuumAuthentication c) {
      MDC.put("tenantId", c.principal().tenantId().toString());
      MDC.put("actorId", c.principal().actor().id().toString());
    }
    long start = System.nanoTime();
    try {
      chain.doFilter(request, response);
    } finally {
      log.info(
          "request completed method={} path={} status={} durationMs={}",
          request.getMethod(),
          LogSanitiser.path(request.getRequestURI()),
          response.getStatus(),
          (System.nanoTime() - start) / 1_000_000);
      MDC.remove("tenantId");
      MDC.remove("actorId");
    }
  }
}
