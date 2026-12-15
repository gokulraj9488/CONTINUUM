package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.memory.persistence.EntityRepository;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.tenancy.MissingTenantContextException;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestDatabase;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * WP3: adversarial tenant-isolation tests. Raw SQL tests connect as the real application role
 * ({@code continuum_app}: non-owner, non-superuser, no BYPASSRLS), never as an owner or superuser.
 */
class TenantIsolationIT extends MemoryIntegrationTest {

  @Autowired TenantTransactions transactions;
  @Autowired EntityRepository entityRepository;

  /**
   * Tables the application role may not read at all: the identity mapping, and the sealed memory
   * evidence bytes (V038, like assurance.evidence_content: the application role may insert them,
   * only the payload role reads them). Each has its own test below.
   */
  private static final java.util.Set<String> NOT_READABLE_BY_APP =
      java.util.Set.of("platform.tenant_identity_mapping", "memory.evidence_content");

  /** Every table in the application schemas that carries tenant_id. */
  private static List<String> tenantTables() throws SQLException {
    List<String> tables = new ArrayList<>();
    try (Connection c = TestDatabase.superuserConnection();
        Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery(
                """
                select n.nspname || '.' || c.relname
                  from pg_class c join pg_namespace n on n.oid = c.relnamespace
                 where n.nspname in ('platform','memory') and c.relkind = 'r'
                   and exists (select 1 from pg_attribute a where a.attrelid = c.oid
                                and a.attname = 'tenant_id' and not a.attisdropped)
                 order by 1
                """)) {
      while (rs.next()) {
        tables.add(rs.getString(1));
      }
    }
    return tables;
  }

  /** Runs raw SQL as the application role inside a transaction with the given tenant context. */
  private interface SqlWork {
    void run(Connection c) throws SQLException;
  }

  private static void asTenant(UUID tenant, SqlWork work) throws SQLException {
    try (Connection c = TestDatabase.appConnection()) {
      c.setAutoCommit(false);
      try {
        try (PreparedStatement ps =
            c.prepareStatement("select set_config('app.tenant_id', ?, true)")) {
          ps.setString(1, tenant.toString());
          ps.execute();
        }
        work.run(c);
      } finally {
        c.rollback();
      }
    }
  }

  private static long count(Connection c, String sql) throws SQLException {
    try (Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1);
    }
  }

  private void seed(TenantFixture t) {
    CommandContext analyst = analyst(t, "analyst-" + t.slug());
    UUID person = entity(analyst, "PERSON");
    asserted(analyst, person, "employment_status", "ACTIVE", T0, null);
    evidence.register(
        analyst,
        new com.continuum.memory.app.EvidenceService.RegisterEvidence(
            "DOCUMENT", "t", "d", "manual-upload", "ref", null, null, "STANDARD", "LOW", null));
  }

  @Test
  void withoutTenantContextEveryTenantTableIsInvisibleToTheApplicationRole() throws Exception {
    seed(newTenant());
    List<String> tables = tenantTables();
    assertThat(tables).as("tenant tables discovered from the catalog").hasSizeGreaterThan(15);
    try (Connection c = TestDatabase.appConnection()) {
      for (String table : tables) {
        if (NOT_READABLE_BY_APP.contains(table)) {
          continue; // the application role cannot read this table at all (see the tests below)
        }
        assertThat(count(c, "select count(*) from " + table)).as(table).isZero();
      }
    }
  }

  @Test
  void aMalformedTenantContextFailsLoudlyInsteadOfReturningEmptyData() throws Exception {
    try (Connection c = TestDatabase.appConnection()) {
      c.setAutoCommit(false);
      try (Statement s = c.createStatement()) {
        s.execute(
            "select set_config('app.tenant_id', 'not-a-uuid; drop table platform.actor', true)");
        assertThatThrownBy(() -> s.executeQuery("select count(*) from platform.actor"))
            .isInstanceOf(SQLException.class)
            .hasMessageContaining("invalid input syntax for type uuid");
      } finally {
        c.rollback();
      }
    }
  }

  @Test
  void anEmptyTenantContextMatchesNothing() throws Exception {
    seed(newTenant());
    try (Connection c = TestDatabase.appConnection()) {
      c.setAutoCommit(false);
      try (Statement s = c.createStatement()) {
        s.execute("select set_config('app.tenant_id', '', true)");
        assertThat(count(c, "select count(*) from platform.actor")).isZero();
      } finally {
        c.rollback();
      }
    }
  }

  @Test
  void tenantAContextNeverSeesTenantBRowsInAnyTable() throws Exception {
    TenantFixture a = newTenant();
    TenantFixture b = newTenant();
    seed(a);
    seed(b);
    List<String> tables = tenantTables();
    asTenant(
        a.id(),
        c -> {
          for (String table : tables) {
            if (NOT_READABLE_BY_APP.contains(table)) {
              continue;
            }
            String tenantColumn = table.equals("platform.tenant") ? "id" : "tenant_id";
            assertThat(
                    count(
                        c,
                        "select count(*) from "
                            + table
                            + " where "
                            + tenantColumn
                            + " = '"
                            + b.id()
                            + "'"))
                .as("rows of tenant B visible from tenant A in %s", table)
                .isZero();
            assertThat(
                    count(
                        c,
                        "select count(*) from "
                            + table
                            + " where "
                            + tenantColumn
                            + " <> '"
                            + a.id()
                            + "'"))
                .as("rows of other tenants visible from tenant A in %s", table)
                .isZero();
          }
          assertThat(count(c, "select count(*) from platform.actor")).isPositive();
          assertThat(count(c, "select count(*) from memory.fact")).isPositive();
        });
  }

  @Test
  void tenantAContextCannotInsertRowsForTenantB() throws Exception {
    TenantFixture a = newTenant();
    TenantFixture b = newTenant();
    asTenant(
        a.id(),
        c -> {
          assertThatThrownBy(
                  () -> {
                    try (Statement s = c.createStatement()) {
                      s.execute(
                          "insert into memory.entity (tenant_id, id, entity_type, created_at, created_by, command_id) "
                              + "values ('"
                              + b.id()
                              + "', gen_random_uuid(), 'PERSON', now(), gen_random_uuid(), gen_random_uuid())");
                    }
                  })
              .isInstanceOf(SQLException.class)
              .hasMessageContaining("row-level security");
        });
  }

  @Test
  void tenantAContextCannotInsertOutboxEventsForTenantB() throws Exception {
    TenantFixture a = newTenant();
    TenantFixture b = newTenant();
    asTenant(
        a.id(),
        c -> {
          assertThatThrownBy(
                  () -> {
                    try (Statement s = c.createStatement()) {
                      s.execute(
                          "insert into platform.outbox (tenant_id, aggregate_type, aggregate_id, event_type, partition_key, payload, created_at, available_at) values ('"
                              + b.id()
                              + "','x','x','x','x','{}', now(), now())");
                    }
                  })
              .isInstanceOf(SQLException.class)
              .hasMessageContaining("row-level security");
        });
  }

  @Test
  void tenantAContextCannotForgeAuditRecordsForTenantB() throws Exception {
    TenantFixture a = newTenant();
    TenantFixture b = newTenant();
    asTenant(
        a.id(),
        c -> {
          assertThatThrownBy(
                  () -> {
                    try (Statement s = c.createStatement()) {
                      s.execute(
                          "insert into platform.audit_record (tenant_id, sequence, id, occurred_at, actor_id, actor_type, command_type, outcome, details, previous_hash, record_hash) values ('"
                              + b.id()
                              + "', 1, gen_random_uuid(), now(), gen_random_uuid(), 'HUMAN', 'forged', 'SUCCESS', '{}', null, decode('"
                              + "00".repeat(32)
                              + "', 'hex'))");
                    }
                  })
              .isInstanceOf(SQLException.class)
              .hasMessageContaining("row-level security");
        });
  }

  @Test
  void theApplicationRoleCannotUpdateDeleteOrTruncateAnyTenantTable() throws Exception {
    TenantFixture a = newTenant();
    seed(a);
    for (String table : tenantTables()) {
      for (String statement :
          List.of(
              "update " + table + " set tenant_id = tenant_id",
              "delete from " + table,
              "truncate " + table)) {
        try (Connection c = TestDatabase.appConnection()) {
          c.setAutoCommit(false);
          try (Statement s = c.createStatement()) {
            s.execute("select set_config('app.tenant_id', '" + a.id() + "', true)");
            assertThatThrownBy(() -> s.execute(statement))
                .as(statement)
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("permission denied");
          } finally {
            c.rollback();
          }
        }
      }
    }
  }

  @Test
  void theTenantIdentityMappingIsNotReadableByTheApplicationRole() throws Exception {
    newTenant();
    try (Connection c = TestDatabase.appConnection();
        Statement s = c.createStatement()) {
      assertThatThrownBy(() -> s.executeQuery("select * from platform.tenant_identity_mapping"))
          .isInstanceOf(SQLException.class)
          .hasMessageContaining("permission denied");
    }
  }

  /**
   * FR-M-11 (V038): the sealed bytes of retained memory evidence cannot be read by the application
   * role at all, and the payload role, which reads them, sees only the current tenant's rows.
   */
  @Test
  void retainedMemoryEvidenceBytesAreUnreadableByTheAppRoleAndIsolatedForThePayloadRole()
      throws Exception {
    TenantFixture a = newTenant();
    TenantFixture b = newTenant();
    for (TenantFixture t : List.of(a, b)) {
      evidence.registerWithContent(
          analyst(t, "retainer-" + t.slug()),
          new com.continuum.memory.app.EvidenceService.RetainEvidence(
              new com.continuum.memory.app.EvidenceService.RegisterEvidence(
                  "DOCUMENT",
                  "note",
                  "d",
                  "manual-upload",
                  "ref",
                  null,
                  null,
                  "STANDARD",
                  "LOW",
                  null),
              "text/plain",
              ("retained for " + t.slug()).getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
    try (Connection c = TestDatabase.appConnection();
        Statement s = c.createStatement()) {
      assertThatThrownBy(() -> s.executeQuery("select count(*) from memory.evidence_content"))
          .isInstanceOf(SQLException.class)
          .hasMessageContaining("permission denied");
    }
    try (Connection c = TestDatabase.payloadConnection()) {
      c.setAutoCommit(false);
      try (Statement s = c.createStatement()) {
        s.execute("select set_config('app.tenant_id', '" + a.id() + "', true)");
        assertThat(
                count(
                    c,
                    "select count(*) from memory.evidence_content where tenant_id = '"
                        + b.id()
                        + "'"))
            .isZero();
        assertThat(count(c, "select count(*) from memory.evidence_content")).isEqualTo(1);
      } finally {
        c.rollback();
      }
    }
  }

  @Test
  void theApplicationRoleCannotProvisionTenants() throws Exception {
    try (Connection c = TestDatabase.appConnection();
        Statement s = c.createStatement()) {
      assertThatThrownBy(
              () ->
                  s.executeQuery(
                      "select platform.provision_tenant('x-evil','Evil','i','c','a','A')"))
          .isInstanceOf(SQLException.class)
          .hasMessageContaining("permission denied");
    }
  }

  @Test
  void tenantContextDoesNotLeakAcrossPooledConnections() {
    TenantFixture a = newTenant();
    seed(a);
    // Run tenant work, then probe many pooled connections WITHOUT a tenant transaction.
    for (int i = 0; i < 30; i++) {
      transactions.execute(
          a.id(), () -> jdbc.sql("select count(*) from platform.actor").query(Long.class).single());
      String leaked =
          jdbc.sql("select coalesce(current_setting('app.tenant_id', true), '')")
              .query(String.class)
              .single();
      assertThat(leaked).as("tenant context after a transaction ended").isEmpty();
      Long visible = jdbc.sql("select count(*) from platform.actor").query(Long.class).single();
      assertThat(visible).as("rows visible outside any tenant transaction").isZero();
    }
  }

  @Test
  void concurrentTenantsNeverObserveEachOthersRows() throws Exception {
    List<TenantFixture> tenants = List.of(newTenant(), newTenant(), newTenant(), newTenant());
    tenants.forEach(this::seed);
    ExecutorService pool = Executors.newFixedThreadPool(8);
    try {
      List<Future<Boolean>> futures = new ArrayList<>();
      for (int round = 0; round < 40; round++) {
        for (TenantFixture t : tenants) {
          Callable<Boolean> task =
              () ->
                  transactions.executeReadOnly(
                      t.id(),
                      () ->
                          jdbc
                              .sql("select distinct tenant_id from memory.fact")
                              .query((rs, i) -> rs.getObject(1, UUID.class))
                              .list()
                              .stream()
                              .allMatch(t.id()::equals));
          futures.add(pool.submit(task));
        }
      }
      for (Future<Boolean> f : futures) {
        assertThat(f.get()).isTrue();
      }
    } finally {
      pool.shutdownNow();
    }
  }

  @Test
  void repositoriesRefuseToRunWithoutATenantTransaction() {
    assertThatThrownBy(() -> entityRepository.find(UUID.randomUUID()))
        .isInstanceOf(MissingTenantContextException.class);
  }

  @Test
  void aNullTenantIsRejectedBeforeAnyTransactionStarts() {
    assertThatThrownBy(() -> transactions.execute(null, () -> 1))
        .isInstanceOf(MissingTenantContextException.class);
  }

  @Test
  void nestedTenantTransactionsAreForbidden() {
    TenantFixture a = newTenant();
    assertThatThrownBy(
            () -> transactions.execute(a.id(), () -> transactions.execute(a.id(), () -> 1)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Nested");
  }

  @Test
  void aTenantCannotReadAnotherTenantsEntityThroughTheApplicationLayer() {
    TenantFixture a = newTenant();
    TenantFixture b = newTenant();
    CommandContext ca = analyst(a, "an-a");
    CommandContext cb = analyst(b, "an-b");
    UUID personOfA = entity(ca, "PERSON");
    assertThatThrownBy(() -> entities.get(cb, personOfA))
        .isInstanceOf(com.continuum.platform.error.NotFoundException.class);
    assertThatThrownBy(
            () ->
                facts.record(
                    cb,
                    attribute(
                        personOfA,
                        "employment_status",
                        "X",
                        T0,
                        null,
                        com.continuum.memory.domain.Basis.ASSERTED,
                        null)))
        .isInstanceOf(com.continuum.platform.error.NotFoundException.class);
  }
}
