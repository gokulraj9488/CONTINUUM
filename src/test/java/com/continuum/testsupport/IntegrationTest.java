package com.continuum.testsupport;

import com.continuum.platform.actor.Actor;
import com.continuum.platform.actor.ActorAdminService;
import com.continuum.platform.actor.ActorDirectory;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Base for integration tests. Starts the full application against real PostgreSQL. The application
 * connects as {@code continuum_app}; Flyway migrates as {@code continuum_owner}; the outbox worker
 * uses {@code continuum_worker}. The worker does not start automatically, so tests drive it
 * deterministically.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestConfig.class)
public abstract class IntegrationTest {

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry r) {
    String url = TestDatabase.jdbcUrl();
    r.add("spring.flyway.url", () -> url);
    r.add("spring.flyway.user", () -> "continuum_owner");
    r.add("spring.flyway.password", () -> TestDatabase.OWNER_PASSWORD);
    r.add("continuum.database.app.url", () -> url);
    r.add("continuum.database.app.username", () -> "continuum_app");
    r.add("continuum.database.app.password", () -> TestDatabase.APP_PASSWORD);
    r.add("continuum.database.worker.url", () -> url);
    r.add("continuum.database.worker.username", () -> "continuum_worker");
    r.add("continuum.database.worker.password", () -> TestDatabase.WORKER_PASSWORD);
    r.add("continuum.database.payload.url", () -> url);
    r.add("continuum.database.payload.username", () -> "continuum_payload");
    r.add("continuum.database.payload.password", () -> TestDatabase.PAYLOAD_PASSWORD);
    r.add(
        "spring.main.allow-bean-definition-overriding",
        () -> "true"); // the test clock replaces the system clock
    r.add("continuum.outbox.worker-enabled", () -> "false");
    r.add("continuum.outbox.poll-interval", () -> "100ms");
    r.add("continuum.outbox.retry-backoff-base", () -> "1s");
    r.add("continuum.security.public-api-docs", () -> "true");
  }

  @Autowired protected ActorDirectory actorDirectory;
  @Autowired protected ActorAdminService actorAdmin;
  @Autowired protected MutableClock clock;

  @AfterEach
  void resetClock() {
    clock.useSystemTime();
  }

  protected TenantFixture newTenant() {
    return TenantFixture.provision("t");
  }

  /** The bootstrap administrator of a tenant. */
  protected CommandContext admin(TenantFixture t) {
    return contextFor(t, t.adminSubject());
  }

  protected CommandContext contextFor(TenantFixture t, String subject) {
    Actor actor =
        actorDirectory
            .findBySubject(t.id(), subject)
            .orElseThrow(() -> new IllegalStateException(subject));
    return new CommandContext(t.id(), actor, "test-" + UUID.randomUUID());
  }

  /** Registers an actor through the real admin path and returns its command context. */
  protected CommandContext actor(
      TenantFixture t,
      String subject,
      ActorType type,
      List<String> roles,
      List<String> sourceGrants) {
    actorAdmin.create(
        admin(t),
        new ActorAdminService.CreateActor(type, subject, "Actor " + subject, roles, sourceGrants));
    return contextFor(t, subject);
  }

  protected CommandContext analyst(TenantFixture t, String subject) {
    return actor(t, subject, ActorType.HUMAN, List.of("analyst"), List.of());
  }

  protected CommandContext source(TenantFixture t, String subject, String sourceKey) {
    return actor(t, subject, ActorType.SYSTEM, List.of("source_system"), List.of(sourceKey));
  }
}
