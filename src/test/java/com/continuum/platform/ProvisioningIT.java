package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestDatabase;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;

/**
 * Tenant provisioning is the most powerful operation in the system. It is a database function,
 * executable only by the provisioner role, and it cannot be used to take over an existing tenant's
 * identity mapping.
 */
class ProvisioningIT extends MemoryIntegrationTest {

  private static void provision(String slug, String issuer, String claim) throws SQLException {
    try (Connection c = TestDatabase.provisionerConnection();
        PreparedStatement ps =
            c.prepareStatement("select platform.provision_tenant(?,?,?,?,?,?)")) {
      ps.setString(1, slug);
      ps.setString(2, "Name");
      ps.setString(3, issuer);
      ps.setString(4, claim);
      ps.setString(5, "admin@" + slug);
      ps.setString(6, "Admin");
      ps.executeQuery();
    }
  }

  @Test
  void aNewTenantGetsItsMappingAdministratorSystemActorAndDefaultPolicy() throws Exception {
    TenantFixture t = newTenant();
    var jdbc = superuser();
    assertThat(
            jdbc.sql("select count(*) from platform.tenant_identity_mapping where tenant_id = :t")
                .param("t", t.id())
                .query(Long.class)
                .single())
        .isEqualTo(1);
    assertThat(
            jdbc.sql(
                    "select string_agg(a.actor_type || ':' || r.role, ',' order by a.actor_type, r.role) from platform.actor a join platform.actor_role r using (tenant_id) where a.tenant_id = :t and a.id = r.actor_id")
                .param("t", t.id())
                .query(String.class)
                .single())
        .isEqualTo("HUMAN:tenant_admin,SYSTEM:ai_system,SYSTEM:platform_system");
    assertThat(
            jdbc.sql(
                    "select count(*) from platform.policy_rule where tenant_id = :t and policy_version = 1")
                .param("t", t.id())
                .query(Long.class)
                .single())
        // 290 + V036: approver may verify signatures; + V037: 7 template rules; + V038: 6 memory
        // evidence content rules; + V039: tenant_admin may manage policy, ai_system may not;
        // + V042: 3 system-actor rules for scheduled Entra sync; + V043: 11 scenario rules and 2
        // explicit AI denies.
        .isEqualTo(322);
  }

  @Test
  void aSecondTenantCannotClaimAnExistingIssuerAndClaim() throws Exception {
    TenantFixture t = newTenant();
    assertThatThrownBy(() -> provision("hijack-" + t.slug(), t.issuer(), t.claim()))
        .isInstanceOf(SQLException.class)
        .hasMessageContaining("duplicate key");
  }

  @Test
  void aDuplicateSlugIsRejected() throws Exception {
    TenantFixture t = newTenant();
    assertThatThrownBy(() -> provision(t.slug(), "https://other.issuer", "other-claim"))
        .isInstanceOf(SQLException.class)
        .hasMessageContaining("duplicate key");
  }

  @Test
  void malformedSlugsAreRejected() {
    for (String bad :
        new String[] {"UPPER", "has space", "-leading", "x", "a;drop table platform.tenant"}) {
      assertThatThrownBy(() -> provision(bad, "https://i", "c-" + bad.hashCode()))
          .as(bad)
          .isInstanceOf(SQLException.class);
    }
  }

  @Test
  void aFailedProvisioningLeavesNothingBehind() throws Exception {
    TenantFixture t = newTenant();
    long before =
        superuser().sql("select count(*) from platform.tenant").query(Long.class).single();
    assertThatThrownBy(() -> provision("partial-" + t.slug(), t.issuer(), t.claim()))
        .isInstanceOf(SQLException.class);
    assertThat(superuser().sql("select count(*) from platform.tenant").query(Long.class).single())
        .isEqualTo(before);
  }

  @Test
  void theProvisionerRoleCanDoNothingExceptCallTheFunction() throws Exception {
    for (String sql :
        java.util.List.of(
            "select * from platform.tenant",
            "select * from platform.actor",
            "select * from memory.fact",
            "select * from platform.audit_record",
            "insert into platform.tenant (id, slug, name) values (gen_random_uuid(), 'sneaky-tenant', 'x')",
            "update platform.tenant set status = 'SUSPENDED'",
            "delete from platform.tenant_identity_mapping")) {
      try (Connection c = TestDatabase.provisionerConnection();
          Statement s = c.createStatement()) {
        assertThatThrownBy(() -> s.execute(sql))
            .as(sql)
            .isInstanceOf(SQLException.class)
            .hasMessageContaining("permission denied");
      }
    }
  }

  @Test
  void provisioningDoesNotLeaveATenantContextBehindOnTheCallersConnection() throws Exception {
    try (Connection c = TestDatabase.provisionerConnection();
        Statement s = c.createStatement()) {
      c.setAutoCommit(false);
      s.execute(
          "select platform.provision_tenant('ctx-"
              + System.nanoTime()
              + "','N','https://i','c-"
              + System.nanoTime()
              + "','a','A')");
      var rs = s.executeQuery("select coalesce(current_setting('app.tenant_id', true), '')");
      rs.next();
      assertThat(rs.getString(1)).as("the function restores the previous tenant setting").isEmpty();
      c.rollback();
    }
  }
}
