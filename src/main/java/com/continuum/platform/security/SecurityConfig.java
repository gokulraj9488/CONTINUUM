package com.continuum.platform.security;

import com.continuum.platform.config.ContinuumProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Stateless bearer-token API. Every endpoint except the health probes requires a valid JWT that
 * resolves to a tenant and a registered actor. There is no session, no form login, no CSRF surface
 * (no cookies are used for authentication), and no default user. Fine-grained authorisation is
 * decided by policy-as-data inside each command, not by URL patterns.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

  @Bean
  SecurityFilterChain apiSecurity(
      HttpSecurity http,
      ContinuumAuthenticationConverter converter,
      ApiSecurityErrorHandlers errorHandlers,
      ContinuumProperties properties,
      org.springframework.core.env.Environment env)
      throws Exception {
    boolean demo = env.getProperty("continuum.demo.enabled", Boolean.class, false);
    http.csrf(csrf -> csrf.disable())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            auth -> {
              auth.requestMatchers("/actuator/health", "/actuator/health/**").permitAll();
              if (properties.security().publicApiDocs()) {
                auth.requestMatchers("/v3/api-docs", "/v3/api-docs/**").permitAll();
              }
              // Signed webhooks carry an HMAC signature instead of a bearer token. The controller
              // verifies
              // it before anything is persisted.
              auth.requestMatchers(HttpMethod.POST, "/api/v1/integration/webhooks/*/*").permitAll();
              // Demonstration deployments only (DemoGuard): starting a sandbox, and exchanging the
              // sandbox secret for a token of one of its predefined personas. Everything else of
              // the
              // demonstration needs a token, like any other call.
              if (demo) {
                auth.requestMatchers(HttpMethod.POST, "/api/v1/demo/sandboxes").permitAll();
                auth.requestMatchers(HttpMethod.POST, "/api/v1/demo/sandboxes/*/token").permitAll();
              }
              auth.anyRequest().authenticated();
            })
        .oauth2ResourceServer(
            oauth ->
                oauth
                    .jwt(jwt -> jwt.jwtAuthenticationConverter(converter))
                    .authenticationEntryPoint(errorHandlers)
                    .accessDeniedHandler(errorHandlers))
        .exceptionHandling(
            e -> e.authenticationEntryPoint(errorHandlers).accessDeniedHandler(errorHandlers))
        .addFilterAfter(new SecurityLoggingContextFilter(), BearerTokenAuthenticationFilter.class)
        .headers(h -> h.frameOptions(f -> f.deny()).contentTypeOptions(Customizer.withDefaults()));
    return http.build();
  }
}
