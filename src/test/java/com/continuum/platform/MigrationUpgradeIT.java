package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.testsupport.TestDatabase;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

/**
 * The forward migration of a database that holds data: migrate a fresh database to V024 (the
 * deployed reviewer-demonstration schema), provision an organisation and record activity, then
 * apply V025 onwards and check that nothing was lost or changed, that the new controls are in
 * force, and that organisations provisioned afterwards receive the new policy rules.
 */
class MigrationUpgradeIT {

  private static final String DB =
      "upgrade_" + UUID.randomUUID().toString().substring(0, 8).replace('-', '_');

  @Test
  void v024DataSurvivesTheProductMigrationsAndNewControlsApply() throws Exception {
    String base = TestDatabase.jdbcUrl();
    String url =
        base.substring(0, base.lastIndexOf('/') + 1)
            + DB
            + base.substring(base.indexOf('?') > 0 ? base.indexOf('?') : base.length());
    try (Connection su = TestDatabase.superuserConnection();
        Statement s = su.createStatement()) {
      s.execute("CREATE DATABASE " + DB + " OWNER continuum_owner");
    }
    try (Connection su =
            DriverManager.getConnection(url, "postgres", TestDatabase.superuserPassword());
        Statement s = su.createStatement()) {
      s.execute("REVOKE ALL ON DATABASE " + DB + " FROM PUBLIC");
      s.execute(
          "GRANT CONNECT ON DATABASE "
              + DB
              + " TO continuum_owner, continuum_app, continuum_worker,"
              + " continuum_provisioner, continuum_payload, continuum_identity");
      s.execute("GRANT CREATE ON DATABASE " + DB + " TO continuum_owner");
    }
    Flyway.configure()
        .dataSource(url, "continuum_owner", TestDatabase.OWNER_PASSWORD)
        .locations("classpath:db/migration")
        .defaultSchema("platform")
        .schemas("platform", "memory")
        .createSchemas(true)
        .target("24")
        .load()
        .migrate();

    UUID tenant;
    int rulesBefore;
    int actorsBefore;
    long auditBefore;
    try (Connection p =
            DriverManager.getConnection(
                url, "continuum_provisioner", TestDatabase.PROVISIONER_PASSWORD);
        PreparedStatement ps =
            p.prepareStatement("SELECT platform.provision_tenant(?,?,?,?,?,?)")) {
      ps.setString(1, "before-upgrade");
      ps.setString(2, "Organisation before the upgrade");
      ps.setString(3, "https://idp.test");
      ps.setString(4, "before-upgrade");
      ps.setString(5, "admin@before");
      ps.setString(6, "Administrator");
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        tenant = rs.getObject(1, UUID.class);
      }
    }
    try (Connection su =
            DriverManager.getConnection(url, "postgres", TestDatabase.superuserPassword());
        Statement s = su.createStatement()) {
      rulesBefore =
          count(s, "SELECT count(*) FROM platform.policy_rule WHERE tenant_id = '" + tenant + "'");
      actorsBefore =
          count(s, "SELECT count(*) FROM platform.actor WHERE tenant_id = '" + tenant + "'");
      auditBefore = count(s, "SELECT count(*) FROM platform.audit_record");
    }

    var result =
        Flyway.configure()
            .dataSource(url, "continuum_owner", TestDatabase.OWNER_PASSWORD)
            .locations("classpath:db/migration")
            .defaultSchema("platform")
            .schemas("platform", "memory")
            .createSchemas(true)
            .load()
            .migrate();
    assertThat(result.migrationsExecuted).isGreaterThanOrEqualTo(4);

    try (Connection su =
            DriverManager.getConnection(url, "postgres", TestDatabase.superuserPassword());
        Statement s = su.createStatement()) {
      // Nothing that existed changed.
      assertThat(
              count(
                  s,
                  "SELECT count(*) FROM platform.policy_rule WHERE tenant_id = '" + tenant + "'"))
          .isEqualTo(rulesBefore);
      assertThat(count(s, "SELECT count(*) FROM platform.actor WHERE tenant_id = '" + tenant + "'"))
          .isEqualTo(actorsBefore);
      assertThat(count(s, "SELECT count(*) FROM platform.audit_record")).isEqualTo(auditBefore);
      // The new schemas and controls exist.
      assertThat(
              count(s, "SELECT count(*) FROM pg_namespace WHERE nspname IN ('identity', 'trust')"))
          .isEqualTo(2);
      assertThat(
              count(
                  s,
                  "SELECT count(*) FROM pg_trigger WHERE tgname IN ('evidence_sign', 'approval_sign', 'feedback_sign')"))
          .isEqualTo(3);
      assertThat(
              count(
                  s,
                  "SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'trust'"
                      + " AND c.relname IN ('signature', 'decision_record') AND c.relrowsecurity AND c.relforcerowsecurity"))
          .isEqualTo(2);
      // The application role reaches neither identity nor UPDATE on trust.
      assertThat(
              count(
                  s,
                  "SELECT count(*) FROM information_schema.role_table_grants WHERE grantee = 'continuum_app'"
                      + " AND table_schema = 'identity'"))
          .isZero();
      assertThat(
              count(
                  s,
                  "SELECT count(*) FROM information_schema.role_table_grants WHERE grantee = 'continuum_app'"
                      + " AND table_schema = 'trust' AND privilege_type IN ('UPDATE', 'DELETE', 'TRUNCATE')"))
          .isZero();
    }

    try (Connection su =
            DriverManager.getConnection(url, "postgres", TestDatabase.superuserPassword());
        Statement s = su.createStatement()) {
      // Independent assurance (V029): the schema exists, every table is under forced row-level
      // security, and the application role can neither read sealed evidence nor change or delete
      // anything in it.
      assertThat(count(s, "SELECT count(*) FROM pg_namespace WHERE nspname = 'assurance'")).isOne();
      assertThat(
              count(
                  s,
                  "SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace"
                      + " WHERE n.nspname = 'assurance' AND c.relkind = 'r'"
                      + " AND NOT (c.relrowsecurity AND c.relforcerowsecurity)"))
          .isZero();
      assertThat(
              count(
                  s,
                  "SELECT count(*) FROM information_schema.role_table_grants WHERE grantee = 'continuum_app'"
                      + " AND table_schema = 'assurance' AND privilege_type IN ('UPDATE', 'DELETE', 'TRUNCATE')"))
          .isZero();
      assertThat(
              count(
                  s,
                  "SELECT count(*) FROM information_schema.role_table_grants WHERE grantee = 'continuum_app'"
                      + " AND table_schema = 'assurance' AND table_name = 'evidence_content'"
                      + " AND privilege_type = 'SELECT'"))
          .isZero();
    }

    // An organisation provisioned after the upgrade receives the new rules; the old one keeps its
    // policy until an
    // audited roll-out (platform.roll_out_policy_template), as for every earlier phase.
    UUID after;
    try (Connection p =
            DriverManager.getConnection(
                url, "continuum_provisioner", TestDatabase.PROVISIONER_PASSWORD);
        PreparedStatement ps =
            p.prepareStatement("SELECT platform.provision_product_tenant(?,?,?,?,?,?)")) {
      ps.setString(1, "after-upgrade");
      ps.setString(2, "Organisation after the upgrade");
      ps.setString(3, "continuum-product");
      ps.setString(4, "after-upgrade");
      ps.setString(5, "user:" + UUID.randomUUID());
      ps.setString(6, "Owner");
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        after = rs.getObject(1, UUID.class);
      }
    }
    try (Connection su =
            DriverManager.getConnection(url, "postgres", TestDatabase.superuserPassword());
        Statement s = su.createStatement()) {
      assertThat(
              count(
                  s,
                  "SELECT count(*) FROM platform.policy_rule WHERE tenant_id = '"
                      + after
                      + "' AND action LIKE 'trust.%'"))
          .isGreaterThan(10);
      assertThat(
              count(
                  s,
                  "SELECT count(*) FROM platform.actor_role r JOIN platform.actor a ON a.tenant_id = r.tenant_id"
                      + " AND a.id = r.actor_id WHERE r.tenant_id = '"
                      + after
                      + "' AND a.subject LIKE 'user:%'"))
          .as("owner bundle")
          .isEqualTo(5);
    }
    try (Connection su = TestDatabase.superuserConnection();
        Statement s = su.createStatement()) {
      s.execute("DROP DATABASE " + DB + " WITH (FORCE)");
    }
  }

  private static int count(Statement s, String sql) throws Exception {
    try (ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getInt(1);
    }
  }
}
