package com.continuum.demo;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.platform.error.ConflictException;
import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

/** The demonstration can never run inside a real deployment, and its limits hold. */
class DemoGuardAndLimitsTest {

  private static DemoProperties props(boolean enabled, int max, int perHour) {
    return new DemoProperties(
        enabled,
        "continuum-demo",
        null,
        "demo-signing",
        Duration.ofHours(2),
        max,
        perHour,
        2,
        0,
        new DemoProperties.Provisioner("jdbc:postgresql://db/x", "continuum_provisioner", "p"));
  }

  @Test
  void theDemonstrationRefusesTheProductionProfileAndARealIdentityProvider() {
    MockEnvironment prod = new MockEnvironment();
    prod.setActiveProfiles("prod");
    assertThatThrownBy(() -> new DemoGuard(props(true, 10, 10), prod))
        .hasMessageContaining("prod profile");
    MockEnvironment withIssuer =
        new MockEnvironment()
            .withProperty(
                "spring.security.oauth2.resourceserver.jwt.issuer-uri", "https://login.example");
    assertThatThrownBy(() -> new DemoGuard(props(true, 10, 10), withIssuer))
        .hasMessageContaining("identity provider");
    assertThatCode(() -> new DemoGuard(props(false, 10, 10), prod)).doesNotThrowAnyException();
    assertThatCode(() -> new DemoGuard(props(true, 10, 10), new MockEnvironment()))
        .doesNotThrowAnyException();
  }

  @Test
  void capacityAndRateLimitsRefuseFurtherSandboxes() {
    DemoSandboxService capped =
        new DemoSandboxService(props(true, 2, 100), null, null, Clock.systemUTC());
    capped.admit();
    capped.admit();
    assertThatThrownBy(capped::admit)
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("capacity");
    DemoSandboxService rated =
        new DemoSandboxService(props(true, 100, 3), null, null, Clock.systemUTC());
    rated.admit();
    rated.admit();
    rated.admit();
    assertThatThrownBy(rated::admit)
        .isInstanceOf(ConflictException.class)
        .hasMessageContaining("Too many");
  }
}
