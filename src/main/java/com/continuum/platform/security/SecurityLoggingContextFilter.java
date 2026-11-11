package com.continuum.platform.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.slf4j.MDC;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** Adds tenant and actor identifiers (never names, tokens or claims) to the logging context after authentication. */
public class SecurityLoggingContextFilter extends OncePerRequestFilter {

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth instanceof ContinuumAuthentication c) {
      MDC.put("tenantId", c.getPrincipal().tenantId().toString());
      MDC.put("actorId", c.getPrincipal().actor().id().toString());
    }
    try {
      chain.doFilter(request, response);
    } finally {
      MDC.remove("tenantId");
      MDC.remove("actorId");
    }
  }
}
