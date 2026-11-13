package com.continuum.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.platform.security.DatabaseSecurityVerifier;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestDatabase;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;

/**
 * P3-AC-08 and SEC-24 as a database boundary, not a package convention. The encrypted payload is in
 * {@code integration.raw_payload}: the application role (which every outbox handler, rule
 * evaluation included, runs as) can INSERT into it but PostgreSQL refuses it any SELECT; only the
 * separate role {@code continuum_payload} can read it, one tenant at a time, and can do nothing
 * else. These are adversarial tests: raw SQL on real connections, bypassing the application.
 */
class RawPayloadIsolationIT extends IntegrationFlowTest {

  private static final String PERMISSION_DENIED = "42501";
  private static final String UNDEFINED_COLUMN = "42703";

  @Autowired TenantTransactions transactions;
  @Autowired DatabaseSecurityVerifier verifier;

  private UUID ingest(TenantFixture t, String dedup) {
    Src hris = registerSource(t, "hris", "HRIS");
    Instant at = Instant.parse("2026-03-01T09:00:00Z");
    var r =
        send(
            hris,
            envelope(
                hris,
                "person.employment.started",
                dedup,
                at,
                of(
                    "personRef",
                    "E-" + dedup,
                    "effectiveAt",
                    at.toString(),
                    "displayName",
                    "Alice Example",
                    "email",
                    "alice@example.test")));
    assertThat(r.status()).isEqualTo(202);
    return eventIdOf(r);
  }

  private static String sqlState(Connection c, String sql) {
    try (PreparedStatement ps = c.prepareStatement(sql)) {
      ps.execute();
      return "OK";
    } catch (SQLException e) {
      return e.getSQLState();
    }
  }

  private static void useTenant(Connection c, UUID tenant) throws SQLException {
    try (PreparedStatement ps =
        c.prepareStatement("select set_config('app.tenant_id', ?, false)")) {
      ps.setString(1, tenant.toString());
      ps.executeQuery().close();
    }
  }

  @Test
  void theApplicationRoleCanAddAPayloadButNeverReadOne() throws Exception {
    TenantFixture t = newTenant();
    UUID event = ingest(t, "e1");
    try (Connection app = TestDatabase.appConnection()) {
      useTenant(app, t.id());
      assertThat(sqlState(app, "select payload_ciphertext from integration.raw_payload"))
          .as("SELECT on the payload table")
          .isEqualTo(PERMISSION_DENIED);
      assertThat(sqlState(app, "select count(*) from integration.raw_payload"))
          .as("even a count is a read")
          .isEqualTo(PERMISSION_DENIED);
      assertThat(
              sqlState(
                  app, "select * from integration.raw_payload where event_id = '" + event + "'"))
          .isEqualTo(PERMISSION_DENIED);
      assertThat(sqlState(app, "select payload_ciphertext from integration.raw_event"))
          .as("the payload columns no longer exist on the event table")
          .isEqualTo(UNDEFINED_COLUMN);
      assertThat(sqlState(app, "select event_id, canonical_type from integration.raw_event"))
          .as("event metadata is still readable")
          .isEqualTo("OK");
      // Append-only: no UPDATE or DELETE either.
      assertThat(sqlState(app, "update integration.raw_payload set key_ref = 'x'"))
          .isEqualTo(PERMISSION_DENIED);
      assertThat(sqlState(app, "delete from integration.raw_payload")).isEqualTo(PERMISSION_DENIED);
    }
  }

  @Test
  void codeRunningInAnApplicationTransactionSuchAsRuleEvaluationIsRefusedByTheDatabase() {
    TenantFixture t = newTenant();
    ingest(t, "e2");
    // This is the connection and role every outbox handler, rule evaluation included, runs on.
    assertThatThrownBy(
            () ->
                transactions.executeReadOnly(
                    t.id(),
                    () ->
                        jdbc.sql("select payload_ciphertext from integration.raw_payload")
                            .query((rs, i) -> rs.getBytes(1))
                            .list()))
        .isInstanceOf(DataAccessException.class)
        .hasStackTraceContaining("permission denied for table raw_payload");
  }

  @Test
  void thePayloadRoleReadsOneTenantAtATimeAndHasNoOtherPrivilege() throws Exception {
    TenantFixture a = newTenant();
    TenantFixture b = newTenant();
    UUID eventA = ingest(a, "ea");
    ingest(b, "eb");
    try (Connection payload = TestDatabase.payloadConnection()) {
      useTenant(payload, a.id());
      assertThat(count(payload, "select count(*) from integration.raw_payload")).isEqualTo(1);
      assertThat(
              count(
                  payload,
                  "select count(*) from integration.raw_payload where event_id = '" + eventA + "'"))
          .isEqualTo(1);
      useTenant(payload, b.id());
      assertThat(
              count(
                  payload,
                  "select count(*) from integration.raw_payload where event_id = '" + eventA + "'"))
          .as("another tenant's payload is invisible under row-level security")
          .isZero();
      // Nothing else is readable or writable.
      for (String table :
          List.of(
              "memory.fact",
              "memory.entity",
              "platform.outbox",
              "platform.audit_record",
              "integration.raw_event",
              "integration.source_system",
              "intelligence.finding")) {
        assertThat(sqlState(payload, "select 1 from " + table + " limit 1"))
            .as("payload role reads " + table)
            .isEqualTo(PERMISSION_DENIED);
      }
      for (String write :
          List.of(
              "insert into integration.raw_payload (tenant_id, event_id, payload_ciphertext, payload_nonce, key_ref, key_version)"
                  + " values ('"
                  + b.id()
                  + "', gen_random_uuid(), '\\x00', '\\x000000000000000000000000', 'k', 1)",
              "update integration.raw_payload set key_ref = 'x'",
              "delete from integration.raw_payload",
              "truncate integration.raw_payload")) {
        assertThat(sqlState(payload, write)).as(write).isEqualTo(PERMISSION_DENIED);
      }
    }
  }

  @Test
  void ruleVersionsAndFindingsCannotBeChangedByTheApplicationRole() throws Exception {
    TenantFixture t = newTenant();
    try (Connection app = TestDatabase.appConnection()) {
      useTenant(app, t.id());
      for (String table :
          List.of(
              "intelligence.rule_version",
              "intelligence.rule_activation",
              "intelligence.evaluation",
              "intelligence.finding",
              "intelligence.finding_version")) {
        assertThat(sqlState(app, "update " + table + " set tenant_id = tenant_id"))
            .as("UPDATE " + table)
            .isEqualTo(PERMISSION_DENIED);
        assertThat(sqlState(app, "delete from " + table))
            .as("DELETE " + table)
            .isEqualTo(PERMISSION_DENIED);
      }
    }
  }

  @Test
  void theWorkerAndProvisionerRolesCannotReadPayloadsEither() throws Exception {
    TenantFixture t = newTenant();
    ingest(t, "e3");
    try (Connection worker = TestDatabase.workerConnection()) {
      assertThat(sqlState(worker, "select count(*) from integration.raw_payload"))
          .isEqualTo(PERMISSION_DENIED);
    }
    try (Connection provisioner = TestDatabase.provisionerConnection()) {
      assertThat(sqlState(provisioner, "select count(*) from integration.raw_payload"))
          .isEqualTo(PERMISSION_DENIED);
    }
  }

  @Test
  void theAuthorisedRawReadStillWorksThroughThePayloadConnection() {
    TenantFixture t = newTenant();
    UUID event = ingest(t, "e4");
    var raw = integration.readRaw(humanWithRole(t, "auditor", "auditor_readonly"), event);
    assertThat(raw)
        .as("the audited raw-access path decrypts the payload")
        .contains("Alice Example");
  }

  @Test
  void theStartupVerifierRefusesAnApplicationRoleThatCanReadPayloads() {
    assertThat(verifier.verify()).as("the shipped privilege model").isEmpty();
    superuser().sql("grant select on integration.raw_payload to continuum_app").update();
    try {
      assertThat(verifier.verify())
          .anyMatch(v -> v.contains("application role can read integration.raw_payload"));
    } finally {
      superuser().sql("revoke select on integration.raw_payload from continuum_app").update();
    }
    assertThat(verifier.verify()).isEmpty();
  }

  @Test
  void theStartupVerifierRefusesAPayloadRoleWithAnyOtherPrivilege() {
    superuser().sql("grant select on memory.fact to continuum_payload").update();
    try {
      assertThat(verifier.verify())
          .anyMatch(
              v ->
                  v.contains("payload role has more than read access")
                      && v.contains("memory.fact"));
    } finally {
      superuser().sql("revoke select on memory.fact from continuum_payload").update();
    }
    superuser().sql("grant insert on integration.raw_payload to continuum_payload").update();
    try {
      assertThat(verifier.verify())
          .anyMatch(
              v ->
                  v.contains("payload role has more than read access")
                      && v.contains("raw_payload"));
    } finally {
      superuser().sql("revoke insert on integration.raw_payload from continuum_payload").update();
    }
    assertThat(verifier.verify()).isEmpty();
  }

  private static long count(Connection c, String sql) throws SQLException {
    try (PreparedStatement ps = c.prepareStatement(sql);
        ResultSet rs = ps.executeQuery()) {
      rs.next();
      return rs.getLong(1);
    }
  }
}
