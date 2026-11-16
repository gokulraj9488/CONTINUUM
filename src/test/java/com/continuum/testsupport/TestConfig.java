package com.continuum.testsupport;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.JwtDecoder;

/**
 * Test-only beans: the trusted test public key, a controllable clock (a {@link MutableClock} is a
 * {@code java.time.Clock}, so it replaces the production system clock bean), and observable outbox
 * handlers. Production wiring is unchanged.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestConfig {

  @Bean
  JwtDecoder jwtDecoder() {
    return TestTokens.decoder();
  }

  /** Secrets for tests: a random payload key, and per-source webhook secrets added by tests. */
  @Bean
  @org.springframework.context.annotation.Primary
  TestSecretProvider testSecretProvider() {
    return new TestSecretProvider();
  }

  @Bean
  MutableClock clock() {
    return new MutableClock();
  }

  @Bean
  TestOutboxHandlers.Recording recordingHandler() {
    return new TestOutboxHandlers.Recording();
  }

  @Bean
  TestOutboxHandlers.Failing failingHandler() {
    return new TestOutboxHandlers.Failing();
  }

  /** A second deterministic model provider, so routing and provider switching can be tested. */
  @Bean
  com.continuum.platform.ai.provider.StubModelProvider stubB() {
    return new com.continuum.platform.ai.provider.StubModelProvider("stub-b");
  }

  /** Crash points between the steps of a two-phase outbox handler (no-op unless armed). */
  @Bean
  CrashPoints crashPoints() {
    return new CrashPoints();
  }
}
