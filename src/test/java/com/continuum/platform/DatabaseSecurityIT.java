package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.ContinuumApplication;
import com.continuum.platform.config.ContinuumProperties;
import com.continuum.platform.security.DatabaseSecurityVerifier;
import com.continuum.testsupport.IntegrationTest;
import com.continuum.testsupport.TestConfig;
import com.continuum.testsupport.TestDatabase;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * The startup self-check is what keeps tenant isolation from being silently disabled by a
 * misconfigured deployment. These tests prove it detects each unsafe role and that the application
 * refuses to start with one.
 */
class DatabaseSecurityIT extends IntegrationTest {

  @Autowired ContinuumProperties properties;

  private DatabaseSecurityVerifier verifierFor(String user, String password) {
    DataSource ds = new DriverManagerDataSource(TestDatabase.jdbcUrl(), user, password);
    DataSource payload =
        new DriverManagerDataSource(
            TestDatabase.jdbcUrl(), "continuum_payload", TestDatabase.PAYLOAD_PASSWORD);
    return new DatabaseSecurityVerifier(
        JdbcClient.create(ds), JdbcClient.create(payload), properties);
  }

  @Test
  void theRealApplicationRolePassesEveryCheck() {
    assertThat(verifierFor("continuum_app", TestDatabase.APP_PASSWORD).verify()).isEmpty();
  }

  @Test
  void aSuperuserIsDetected() {
    List<String> violations = verifierFor("postgres", superuserPassword()).verify();
    assertThat(violations).anyMatch(v -> v.contains("superuser"));
    assertThat(violations).anyMatch(v -> v.contains("BYPASSRLS"));
  }

  @Test
  void theSchemaOwnerIsDetectedBecauseOwnersAreExemptFromRowLevelSecurity() {
    List<String> violations = verifierFor("continuum_owner", TestDatabase.OWNER_PASSWORD).verify();
    assertThat(violations).anyMatch(v -> v.contains("owns"));
  }

  @Test
  void theWorkerRoleIsNotAcceptableAsTheApplicationRole() {
    List<String> violations =
        verifierFor("continuum_worker", TestDatabase.WORKER_PASSWORD).verify();
    assertThat(violations)
        .anyMatch(v -> v.contains("UPDATE, DELETE or TRUNCATE") && v.contains("platform.outbox"));
  }

  @Test
  void theApplicationRefusesToStartWhenConnectedAsTheSchemaOwner() {
    assertThatThrownBy(() -> start("continuum_owner", TestDatabase.OWNER_PASSWORD))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Database security model violated")
        .hasMessageContaining("owns");
  }

  @Test
  void theApplicationRefusesToStartWhenConnectedAsASuperuser() {
    assertThatThrownBy(() -> start("postgres", superuserPassword()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Database security model violated")
        .hasMessageContaining("superuser");
  }

  private void start(String appUser, String appPassword) {
    String url = TestDatabase.jdbcUrl();
    new SpringApplicationBuilder(ContinuumApplication.class, TestConfig.class)
        .web(WebApplicationType.NONE)
        .properties(
            "spring.main.allow-bean-definition-overriding=true",
            "spring.flyway.url=" + url,
            "spring.flyway.user=continuum_owner",
            "spring.flyway.password=" + TestDatabase.OWNER_PASSWORD,
            "continuum.database.app.url=" + url,
            "continuum.database.app.username=" + appUser,
            "continuum.database.app.password=" + appPassword,
            "continuum.database.worker.url=" + url,
            "continuum.database.worker.username=continuum_worker",
            "continuum.database.worker.password=" + TestDatabase.WORKER_PASSWORD,
            "continuum.database.payload.url=" + url,
            "continuum.database.payload.username=continuum_payload",
            "continuum.database.payload.password=" + TestDatabase.PAYLOAD_PASSWORD,
            "continuum.outbox.worker-enabled=false")
        .run()
        .close();
  }

  /**
   * The superuser password is private to the test harness; read it back from the running
   * container's setup.
   */
  private static String superuserPassword() {
    return TestDatabase.superuserPassword();
  }
}
