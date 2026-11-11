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
}
