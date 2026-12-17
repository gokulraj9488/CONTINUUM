package com.continuum.testsupport;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * One real PostgreSQL 16 server shared by every integration test in the JVM (no H2, no in-memory
 * substitute).
 *
 * <p>The roles are created by running the SAME {@code ops/db/00-roles.sql} that a real deployment
 * uses, with random passwords generated per run. Tests then connect exactly as the application
 * does: as {@code continuum_app}, a non-owner, non-superuser role without BYPASSRLS. The superuser
 * connection exists only to simulate a privileged attacker or to inspect physical storage, and is
 * never used by application code.
 */
public final class TestDatabase {

  public static final String IMAGE = "postgres:16.4-alpine";
  public static final String DATABASE = "continuum";
  private static final int MAX_CONNECTIONS = 300;

  private static final PostgreSQLContainer POSTGRES;
  private static final String JDBC_URL;

  /**
   * Benchmark use only: when this environment variable holds a JDBC URL the tests attach to that
   * existing server instead of starting a container, and no history is loaded by the harness. The
   * superuser password comes from {@code BENCH_EXTERNAL_DB_SUPERUSER_PASSWORD}. It exists so a
   * 9,000,000-event history that took hours to load survives an interrupted run.
   */
  public static final String EXTERNAL_URL = System.getenv("BENCH_EXTERNAL_DB_URL");

  public static final String OWNER_PASSWORD = random();
  public static final String APP_PASSWORD = random();
  public static final String WORKER_PASSWORD = random();
  public static final String PROVISIONER_PASSWORD = random();
  public static final String PAYLOAD_PASSWORD = random();
  public static final String IDENTITY_PASSWORD = random();
  private static final String SUPERUSER_PASSWORD =
      EXTERNAL_URL != null ? System.getenv("BENCH_EXTERNAL_DB_SUPERUSER_PASSWORD") : random();

  static {
    if (EXTERNAL_URL != null) {
      POSTGRES = null;
      JDBC_URL = EXTERNAL_URL;
      try (Connection c = superuserConnection();
          Statement s = c.createStatement()) {
        // The roles exist from the run that loaded the history; their passwords were random and
        // died with that JVM. Give them this run's passwords (nothing else about them changes).
        s.execute("alter role continuum_owner password '" + OWNER_PASSWORD + "'");
        s.execute("alter role continuum_app password '" + APP_PASSWORD + "'");
        s.execute("alter role continuum_worker password '" + WORKER_PASSWORD + "'");
        s.execute("alter role continuum_provisioner password '" + PROVISIONER_PASSWORD + "'");
        // A database loaded before migration V020 has no payload role; one loaded after has it.
        s.execute(
            "do $$ begin if exists (select 1 from pg_roles where rolname = 'continuum_payload') then"
                + " alter role continuum_payload password '"
                + PAYLOAD_PASSWORD
                + "'; end if; end $$");
      } catch (Exception e) {
        throw new IllegalStateException("Could not attach to the external benchmark database", e);
      }
    } else {
      POSTGRES = startContainer();
      JDBC_URL = POSTGRES.getJdbcUrl();
      createRoles();
    }
  }

  private static PostgreSQLContainer startContainer() {
    PostgreSQLContainer postgres =
        new PostgreSQLContainer(IMAGE)
            .withDatabaseName(DATABASE)
            .withUsername("postgres")
            .withPassword(SUPERUSER_PASSWORD)
            // The default 60 s is too short on a loaded developer machine, where the first start
            // of the database alone can take longer; waiting longer changes no check.
            .withStartupTimeout(java.time.Duration.ofMinutes(5));
    // Spring keeps every test context of the run cached, each with its own connection pools, so the
    // suite together needs more than PostgreSQL's default of 100 connections. Which tests run
    // shortly before one that opens a new connection depends on the file order of the machine.
    List<String> command =
        new ArrayList<>(
            List.of("postgres", "-c", "fsync=off", "-c", "max_connections=" + MAX_CONNECTIONS));
    if (Boolean.getBoolean("bench.profile")) {
      // Benchmark profiling only: statement statistics for the performance investigation.
      command.addAll(List.of("-c", "shared_preload_libraries=pg_stat_statements"));
    }
    postgres.withCommand(command.toArray(String[]::new));
    postgres.start();
    return postgres;
  }

  private static void createRoles() {
    try (Connection c = superuserConnection();
        Statement s = c.createStatement()) {
      String sql =
          Files.readString(Path.of("ops", "db", "00-roles.sql"))
              .replace("__OWNER_PASSWORD__", OWNER_PASSWORD)
              .replace("__APP_PASSWORD__", APP_PASSWORD)
              .replace("__WORKER_PASSWORD__", WORKER_PASSWORD)
              .replace("__PROVISIONER_PASSWORD__", PROVISIONER_PASSWORD)
              .replace("__PAYLOAD_PASSWORD__", PAYLOAD_PASSWORD)
              .replace("__IDENTITY_PASSWORD__", IDENTITY_PASSWORD);
      s.execute(sql);
    } catch (Exception e) {
      throw new IllegalStateException("Could not create database roles for tests", e);
    }
  }

  private TestDatabase() {}

  public static String jdbcUrl() {
    return JDBC_URL;
  }

  /** For tests of the startup self-check, which must connect as a superuser on purpose. */
  public static String superuserPassword() {
    return SUPERUSER_PASSWORD;
  }

  public static String serverVersion() {
    try (Connection c = superuserConnection();
        Statement s = c.createStatement()) {
      var rs = s.executeQuery("select version()");
      rs.next();
      return rs.getString(1);
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  /** A privileged connection for tamper simulation and physical-storage inspection ONLY. */
  public static Connection superuserConnection() throws SQLException {
    return DriverManager.getConnection(JDBC_URL, "postgres", SUPERUSER_PASSWORD);
  }

  public static DataSource superuserDataSource() {
    return new DriverManagerDataSource(JDBC_URL, "postgres", SUPERUSER_PASSWORD);
  }

  /** Connects as the application role, bypassing the application, for raw adversarial SQL. */
  public static Connection appConnection() throws SQLException {
    return DriverManager.getConnection(JDBC_URL, "continuum_app", APP_PASSWORD);
  }

  public static Connection workerConnection() throws SQLException {
    return DriverManager.getConnection(JDBC_URL, "continuum_worker", WORKER_PASSWORD);
  }

  /** The only role that can read raw payloads (V020). */
  public static Connection payloadConnection() throws SQLException {
    return DriverManager.getConnection(JDBC_URL, "continuum_payload", PAYLOAD_PASSWORD);
  }

  public static Connection identityConnection() throws java.sql.SQLException {
    return DriverManager.getConnection(JDBC_URL, "continuum_identity", IDENTITY_PASSWORD);
  }

  public static Connection provisionerConnection() throws SQLException {
    return DriverManager.getConnection(JDBC_URL, "continuum_provisioner", PROVISIONER_PASSWORD);
  }

  public static DataSource appDataSource() {
    return new DriverManagerDataSource(JDBC_URL, "continuum_app", APP_PASSWORD);
  }

  private static String random() {
    byte[] bytes = new byte[18];
    new SecureRandom().nextBytes(bytes);
    return HexFormat.of().formatHex(bytes);
  }
}
