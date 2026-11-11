package com.continuum.platform.security;

import com.continuum.platform.web.Problems;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** 401 and 403 responses in the same problem-details shape as the rest of the API. */
@Component
public class ApiSecurityErrorHandlers implements AuthenticationEntryPoint, AccessDeniedHandler {

  private final JsonMapper json;

  public ApiSecurityErrorHandlers(JsonMapper json) {
    this.json = json;
  }

  @Override
  public void commence(
      HttpServletRequest request, HttpServletResponse response, AuthenticationException e)
      throws IOException {
    write(
        response,
        Problems.of(
            HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Unauthenticated", "Authentication is required"));
    response.setHeader("WWW-Authenticate", "Bearer");
  }

  @Override
  public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException e)
      throws IOException {
    write(response, Problems.of(HttpStatus.FORBIDDEN, "FORBIDDEN", "Forbidden", "Access is denied"));
  }

  private void write(HttpServletResponse response, ProblemDetail p) throws IOException {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("type", p.getType().toString());
    body.put("title", p.getTitle());
    body.put("status", p.getStatus());
    body.put("detail", p.getDetail());
    if (p.getProperties() != null) {
      body.putAll(p.getProperties());
    }
    response.setStatus(p.getStatus());
    response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
    response.getWriter().write(json.writeValueAsString(body));
  }
}
