package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.testsupport.IntegrationTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi;
import com.continuum.testsupport.TestDatabase;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Policy rollout for existing tenants: an operator-run, versioned, insert-only change that never
 * touches an earlier version, is recorded, is idempotent, and affects only the named tenant.
 */
class PolicyRolloutIT extends IntegrationTest {

  @LocalServerPort int port;

  private static final int PROBE_RULE_NO = 9001;

  private JdbcClient superuser() {
    return JdbcClient.create(TestDatabase.superuserDataSource());
  }

  @AfterEach
  void removeProbeRule() {
    superuser()
        .sql("delete from platform.policy_template_rule where rule_no in (:a, :b)")
        .param("a", PROBE_RULE_NO)
        .param("b", PROBE_RULE_NO + 1)
        .update();
  }

  private int rollout(UUID tenant, String reason) throws Exception {
    try (Connection c = TestDatabase.provisionerConnection();
        PreparedStatement ps =
            c.prepareStatement("select platform.roll_out_policy_template(?, ?, ?)")) {
      ps.setObject(1, tenant);
      ps.setString(2, reason);
      ps.setString(3, "operator-test");
      try (ResultSet rs = ps.executeQuery()) {
        rs.next();
        return rs.getInt(1);
      }
    }
  }

  private long rules(UUID tenant, int version) {
    return superuser()
        .sql(
            "select count(*) from platform.policy_rule where tenant_id = :t and policy_version = :v")
        .param("t", tenant)
        .param("v", version)
        .query(Long.class)
        .single();
  }

  private void addProbeRuleToTemplate() {
    superuser()
        .sql(
            "insert into platform.policy_template_rule (rule_no, role, action, effect, condition)"
                + " values (:n, 'analyst', 'test.rollout.probe', 'ALLOW', '{}')")
        .param("n", PROBE_RULE_NO)
        .update();
  }

  @Test
  void aRolloutCreatesTheNextVersionWithoutTouchingTheEarlierOne() throws Exception {
    TenantFixture t = newTenant();
    TenantFixture other = newTenant();
    long before = rules(t.id(), 1);
    assertThat(rollout(t.id(), "no change needed"))
        .as("nothing missing: no new version")
        .isEqualTo(1);

    addProbeRuleToTemplate();
    assertThat(rollout(t.id(), "add the probe permission")).isEqualTo(2);
    assertThat(rules(t.id(), 1)).as("the earlier version is untouched").isEqualTo(before);
    assertThat(rules(t.id(), 2))
        .as("the new version holds every earlier rule plus the new one")
        .isEqualTo(before + 1);
    assertThat(
            superuser()
                .sql(
                    "select count(*) from platform.policy_rule where tenant_id = :t and policy_version = 2 and action = 'test.rollout.probe'")
                .param("t", t.id())
                .query(Long.class)
                .single())
        .isEqualTo(1L);

    assertThat(rollout(t.id(), "again")).as("idempotent: nothing is missing now").isEqualTo(2);
    assertThat(
            superuser()
                .sql("select count(*) from platform.policy_version where tenant_id = :t")
                .param("t", t.id())
                .query(Long.class)
                .single())
        .isEqualTo(2L);
    assertThat(rules(other.id(), 1)).as("another tenant is unaffected").isEqualTo(before);
    assertThat(
            superuser()
                .sql("select count(*) from platform.policy_version where tenant_id = :t")
                .param("t", other.id())
                .query(Long.class)
                .single())
        .isEqualTo(1L);
  }

  @Test
  void theRolloutIsRecordedAndVisibleToTheTenantAdministratorOnly() throws Exception {
    TenantFixture t = newTenant();
    TenantFixture other = newTenant();
    addProbeRuleToTemplate();
    rollout(t.id(), "recorded rollout");
    TestApi api = new TestApi(port);
    var list = api.get(t.tokenFor(t.adminSubject()), "/api/v1/platform/policy-rollouts").list();
    assertThat(list).hasSize(1);
    assertThat(list.get(0))
        .containsEntry("fromVersion", 1)
        .containsEntry("toVersion", 2)
        .containsEntry("reason", "recorded rollout");
    assertThat(((Number) list.get(0).get("rulesAdded")).intValue()).isEqualTo(1);
    assertThat(list.get(0)).containsEntry("performedBy", "operator-test");
    assertThat(
            api.get(other.tokenFor(other.adminSubject()), "/api/v1/platform/policy-rollouts")
                .list())
        .isEmpty();
    // The tenant keeps working under the new version: the administrator is still allowed to read
    // actors.
    assertThat(api.get(t.tokenFor(t.adminSubject()), "/api/v1/actors").status()).isEqualTo(200);
  }

  @Test
  void aNewTenantProvisionedAfterwardsAlreadyHasTheNewRule() throws Exception {
    addProbeRuleToTemplate();
    TenantFixture t = newTenant();
    assertThat(
            superuser()
                .sql(
                    "select count(*) from platform.policy_rule where tenant_id = :t and policy_version = 1 and action = 'test.rollout.probe'")
                .param("t", t.id())
                .query(Long.class)
                .single())
        .isEqualTo(1L);
    assertThat(rollout(t.id(), "nothing to add")).isEqualTo(1);
  }

  @Test
  void theApplicationRoleCannotRollOutAPolicyAndAnUnknownTenantIsRefused() throws Exception {
    TenantFixture t = newTenant();
    try (Connection c = TestDatabase.appConnection();
        PreparedStatement ps =
            c.prepareStatement("select platform.roll_out_policy_template(?, ?, ?)")) {
      ps.setObject(1, t.id());
      ps.setString(2, "attempt");
      ps.setString(3, "app");
      assertThatThrownBy(ps::executeQuery).hasMessageContaining("permission denied");
    }
    assertThatThrownBy(() -> rollout(UUID.randomUUID(), "unknown"))
        .hasMessageContaining("unknown tenant");
  }

  @Test
  void theRolloutRecordCannotBeChanged() {
    TenantFixture t = newTenant();
    superuser()
        .sql(
            "insert into platform.policy_rollout (tenant_id, from_version, to_version, rules_added, reason, performed_by) values (:t, 1, 2, 1, 'x', 'test')")
        .param("t", t.id())
        .update();
    assertThatThrownBy(
            () ->
                superuser()
                    .sql(
                        "update platform.policy_rollout set reason = 'changed' where tenant_id = :t")
                    .param("t", t.id())
                    .update())
        .hasMessageContaining("append-only");
  }

  @Test
  void aRolledOutPermissionTakesEffectOnTheNextRequestAndNotBefore() throws Exception {
    TenantFixture t = newTenant();
    analyst(t, "an-rollout");
    String token = t.tokenFor("an-rollout");
    TestApi api = new TestApi(port);
    assertThat(api.get(token, "/api/v1/audit/records").status())
        .as("analysts cannot read the audit log")
        .isEqualTo(403);

    superuser()
        .sql(
            "insert into platform.policy_template_rule (rule_no, role, action, effect, condition)"
                + " values (:n, 'analyst', 'audit.read', 'ALLOW', '{}')")
        .param("n", PROBE_RULE_NO + 1)
        .update();
    assertThat(api.get(token, "/api/v1/audit/records").status())
        .as("not before the rollout")
        .isEqualTo(403);
    assertThat(rollout(t.id(), "let analysts read the audit log")).isEqualTo(2);
    assertThat(api.get(token, "/api/v1/audit/records").status())
        .as("on the next request")
        .isEqualTo(200);
  }
}
