package com.continuum.testsupport;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;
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

  private static final PostgreSQLContainer POSTGRES;
  public static final String OWNER_PASSWORD = random();
  public static final String APP_PASSWORD = random();
  public static final String WORKER_PASSWORD = random();
  public static final String PROVISIONER_PASSWORD = random();
  public static final String PAYLOAD_PASSWORD = random();
  private static final String SUPERUSER_PASSWORD = random();

  static {
    POSTGRES =
        new PostgreSQLContainer(IMAGE)
            .withDatabaseName(DATABASE)
            .withUsername("postgres")
            .withPassword(SUPERUSER_PASSWORD);
    if (Boolean.getBoolean("bench.profile")) {
      // Benchmark profiling only: statement statistics for the performance investigation.
      POSTGRES.withCommand("postgres", "-c", "shared_preload_libraries=pg_stat_statements");
    }
    POSTGRES.start();
    try (Connection c = superuserConnection();
        Statement s = c.createStatement()) {
      String sql =
          Files.readString(Path.of("ops", "db", "00-roles.sql"))
              .replace("__OWNER_PASSWORD__", OWNER_PASSWORD)
              .replace("__APP_PASSWORD__", APP_PASSWORD)
              .replace("__WORKER_PASSWORD__", WORKER_PASSWORD)
              .replace("__PROVISIONER_PASSWORD__", PROVISIONER_PASSWORD)
              .replace("__PAYLOAD_PASSWORD__", PAYLOAD_PASSWORD);
      s.execute(sql);
    } catch (Exception e) {
      throw new IllegalStateException("Could not create database roles for tests", e);
    }
  }

  private TestDatabase() {}

  public static String jdbcUrl() {
    return POSTGRES.getJdbcUrl();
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
    return DriverManager.getConnection(POSTGRES.getJdbcUrl(), "postgres", SUPERUSER_PASSWORD);
  }

  public static DataSource superuserDataSource() {
    return new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "postgres", SUPERUSER_PASSWORD);
  }

  /** Connects as the application role, bypassing the application, for raw adversarial SQL. */
  public static Connection appConnection() throws SQLException {
    return DriverManager.getConnection(POSTGRES.getJdbcUrl(), "continuum_app", APP_PASSWORD);
  }

  public static Connection workerConnection() throws SQLException {
    return DriverManager.getConnection(POSTGRES.getJdbcUrl(), "continuum_worker", WORKER_PASSWORD);
  }

  /** The only role that can read raw payloads (V020). */
  public static Connection payloadConnection() throws SQLException {
    return DriverManager.getConnection(
        POSTGRES.getJdbcUrl(), "continuum_payload", PAYLOAD_PASSWORD);
  }

  public static Connection provisionerConnection() throws SQLException {
    return DriverManager.getConnection(
        POSTGRES.getJdbcUrl(), "continuum_provisioner", PROVISIONER_PASSWORD);
  }

  public static DataSource appDataSource() {
    return new DriverManagerDataSource(POSTGRES.getJdbcUrl(), "continuum_app", APP_PASSWORD);
  }

  private static String random() {
    byte[] bytes = new byte[18];
    new SecureRandom().nextBytes(bytes);
    return HexFormat.of().formatHex(bytes);
  }
}
