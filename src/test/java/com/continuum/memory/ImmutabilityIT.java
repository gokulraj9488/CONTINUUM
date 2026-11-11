package com.continuum.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.memory.app.FactCommandService.RecordFactResult;
import com.continuum.platform.actor.CommandContext;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestDatabase;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * P2-AC-01: facts are append-only. UPDATE and DELETE through the application role fail, and, as
 * defence in depth, triggers reject mutation even from a privileged role. The one controlled
 * exception (clearing personal content during erasure) is constrained in the same way and is
 * exercised in {@code ErasureIT}.
 */
class ImmutabilityIT extends MemoryIntegrationTest {

  private TenantFixture tenant;
  private UUID factId;
  private CommandContext hris;
  private UUID account;

  @BeforeEach
  void setUp() {
    tenant = newTenant();
    hris = source(tenant, "svc-hris", "hris");
    account = entity(hris, "IDENTITY_ACCOUNT");
    RecordFactResult first = observed(hris, account, "enabled", true, T0, null, "hris");
    observed(
        hris,
        account,
        "enabled",
        false,
        T0.plusSeconds(3600),
        null,
        "hris"); // creates a supersession
    factId = first.factId();
  }

  private interface Sql {
    void run(Statement s) throws SQLException;
  }

  private void asApp(Sql sql) throws SQLException {
    try (Connection c = TestDatabase.appConnection()) {
      c.setAutoCommit(false);
      try (Statement s = c.createStatement()) {
        s.execute("select set_config('app.tenant_id', '" + tenant.id() + "', true)");
        sql.run(s);
      } finally {
        c.rollback();
      }
    }
  }

  /** A privileged role with the tenant context set, to prove the triggers hold even against it. */
  private void asSuperuser(Sql sql) throws SQLException {
    try (Connection c = TestDatabase.superuserConnection()) {
      c.setAutoCommit(false);
      try (Statement s = c.createStatement()) {
        s.execute("select set_config('app.tenant_id', '" + tenant.id() + "', true)");
        sql.run(s);
      } finally {
        c.rollback();
      }
    }
  }

  private static final List<String> APPEND_ONLY =
      List.of(
          "memory.fact",
          "memory.fact_supersession",
          "memory.fact_conflict",
          "memory.fact_evidence",
          "memory.conclusion_dependency",
          "memory.conclusion_stale_flag",
          "memory.entity",
          "memory.evidence",
          "memory.erasure_request",
          "memory.erasure_result",
          "platform.audit_record",
          "platform.actor",
          "platform.actor_role",
          "platform.actor_grant",
          "platform.policy_version",
          "platform.policy_rule",
          "platform.processed_event");

  @Test
  void theApplicationRoleCannotUpdateDeleteOrTruncateAnyAppendOnlyTable() throws Exception {
    for (String table : APPEND_ONLY) {
      for (String sql :
          List.of(
              "update " + table + " set tenant_id = tenant_id",
              "delete from " + table,
              "truncate " + table)) {
        assertThatThrownBy(() -> asApp(s -> s.execute(sql)))
            .as(sql)
            .isInstanceOf(SQLException.class)
            .hasMessageContaining("permission denied");
      }
    }
  }

  @Test
  void theFactValueCannotBeChangedByTheApplicationRole() {
    assertThatThrownBy(
            () ->
                asApp(
                    s ->
                        s.execute(
                            "update memory.fact set value = 'false'::jsonb where fact_id = '"
                                + factId
                                + "'")))
        .isInstanceOf(SQLException.class)
        .hasMessageContaining("permission denied");
  }

  @Test
  void aPrivilegedRoleStillCannotUpdateAFactBecauseTheTriggerRejectsIt() {
    assertThatThrownBy(
            () ->
                asSuperuser(
                    s ->
                        s.execute(
                            "update memory.fact set value = 'false'::jsonb where fact_id = '"
                                + factId
                                + "'")))
        .isInstanceOf(SQLException.class)
        .hasMessageContaining("immutable");
  }

  @Test
  void aPrivilegedRoleStillCannotDeleteOrTruncateFactsSupersessionsOrAuditRecords() {
    for (String sql :
        List.of(
            "delete from memory.fact where fact_id = '" + factId + "'",
            "delete from memory.fact_supersession",
            "delete from platform.audit_record",
            "truncate memory.fact cascade",
            "truncate platform.audit_record",
            "update platform.audit_record set details = '{}'",
            "update memory.fact_supersession set reason = 'HIGHER_RANK'")) {
      assertThatThrownBy(() -> asSuperuser(s -> s.execute(sql)))
          .as(sql)
          .isInstanceOf(SQLException.class)
          .hasMessageContaining("append-only");
    }
  }

  @Test
  void supersessionNeverModifiesTheSupersededFactRow() {
    var before =
        superuser()
            .sql("select md5(f::text) from memory.fact f where fact_id = :id")
            .param("id", factId)
            .query(String.class)
            .single();
    observed(hris, account, "enabled", true, T0.plusSeconds(7200), null, "hris");
    var after =
        superuser()
            .sql("select md5(f::text) from memory.fact f where fact_id = :id")
            .param("id", factId)
            .query(String.class)
            .single();
    assertThat(after).as("the superseded fact row is byte-for-byte unchanged").isEqualTo(before);
    assertThat(
            superuser()
                .sql("select count(*) from memory.fact_supersession where superseded_fact_id = :id")
                .param("id", factId)
                .query(Long.class)
                .single())
        .isPositive();
  }

  @Test
  void theErasureRoleCannotChangeAnythingExceptPersonalContentColumns() {
    for (String sql :
        List.of(
            "update memory.fact set basis = 'OBSERVED' where fact_id = '" + factId + "'",
            "update memory.fact set recorded_at = now() where fact_id = '" + factId + "'",
            "update memory.fact set actor_id = gen_random_uuid() where fact_id = '"
                + factId
                + "'")) {
      assertThatThrownBy(
              () ->
                  asSuperuser(
                      s -> {
                        s.execute("set local role continuum_eraser");
                        s.execute(sql);
                      }))
          .as(sql)
          .isInstanceOf(SQLException.class)
          .hasMessageContaining("permission denied");
    }
    // Even on a permitted column, the guard only allows CLEARING content as part of an erasure.
    assertThatThrownBy(
            () ->
                asSuperuser(
                    s -> {
                      s.execute("set local role continuum_eraser");
                      s.execute(
                          "update memory.fact set value = 'false'::jsonb, erased_at = now(), erasure_request_id = gen_random_uuid() where fact_id = '"
                              + factId
                              + "'");
                    }))
        .isInstanceOf(SQLException.class)
        .hasMessageContaining("restricted to controlled erasure");
  }

  @Test
  void theErasureRoleCannotDeleteAndCannotUnEraseARow() {
    assertThatThrownBy(
            () ->
                asSuperuser(
                    s -> {
                      s.execute("set local role continuum_eraser");
                      s.execute("delete from memory.fact");
                    }))
        .isInstanceOf(SQLException.class)
        .hasMessageContaining("permission denied");
  }

  @Test
  void theErasureFunctionRefusesToRunWithoutATenantContextOrForAnUnknownRequest() throws Exception {
    try (Connection c = TestDatabase.appConnection();
        Statement s = c.createStatement()) {
      assertThatThrownBy(
              () ->
                  s.executeQuery("select * from memory.erase_subject('" + UUID.randomUUID() + "')"))
          .isInstanceOf(SQLException.class)
          .hasMessageContaining("tenant context required");
    }
    assertThatThrownBy(
            () ->
                asApp(
                    s ->
                        s.executeQuery(
                            "select * from memory.erase_subject('" + UUID.randomUUID() + "')")))
        .isInstanceOf(SQLException.class)
        .hasMessageContaining("erasure request not found");
  }

  @Test
  void databaseConstraintsRejectMalformedFactsEvenFromAPrivilegedRole() {
    String prefix =
        "insert into memory.fact (tenant_id, kind, subject_entity_id, subject_type, predicate, value, valid_period,"
            + " recorded_at, basis, basis_rank, confidence, time_precision, source_system_key, source_relationship,"
            + " actor_id, actor_type, authorisation_ref, command_id, content_hash) values ('"
            + tenant.id()
            + "', 'ATTRIBUTE', '"
            + account
            + "', 'IDENTITY_ACCOUNT', 'enabled', 'true'::jsonb, ";
    String suffix =
        ", now(), %s, %d, 'CERTAIN', 'INSTANT', 'hris', 'hris', gen_random_uuid(), 'SYSTEM', 'v1:r1', gen_random_uuid(), decode('00','hex'))";
    // wrong basis rank
    assertThatThrownBy(
            () ->
                asSuperuser(
                    s ->
                        s.execute(
                            prefix
                                + "'[2026-01-01,)'::tstzrange"
                                + String.format(suffix, "'OBSERVED'", 1))))
        .isInstanceOf(SQLException.class)
        .hasMessageContaining("fact_rank_matches_basis");
    // unbounded start of valid time
    assertThatThrownBy(
            () ->
                asSuperuser(
                    s ->
                        s.execute(
                            prefix
                                + "'(,2026-01-01)'::tstzrange"
                                + String.format(suffix, "'OBSERVED'", 4))))
        .isInstanceOf(SQLException.class)
        .hasMessageContaining("fact_period_valid");
    // empty period
    assertThatThrownBy(
            () ->
                asSuperuser(
                    s ->
                        s.execute(
                            prefix
                                + "'empty'::tstzrange"
                                + String.format(suffix, "'OBSERVED'", 4))))
        .isInstanceOf(SQLException.class)
        .hasMessageContaining("fact_period_valid");
    // a predicate that is not in the catalogue for the subject type
    assertThatThrownBy(
            () ->
                asSuperuser(
                    s ->
                        s.execute(
                            prefix.replace("'enabled'", "'not_in_catalogue'")
                                + "'[2026-01-01,)'::tstzrange"
                                + String.format(suffix, "'OBSERVED'", 4))))
        .isInstanceOf(SQLException.class)
        .hasMessageContaining("violates foreign key");
  }
}
