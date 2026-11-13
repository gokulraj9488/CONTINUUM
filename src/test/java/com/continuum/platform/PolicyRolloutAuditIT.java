package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.actor.CommandContext;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestDatabase;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.HexFormat;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * P3-8 and SR-19: a policy rollout is a record in the hash-chained audit log, not only a row in the
 * insert-only rollout table. The rollout is run the way an operator runs it (the provisioning role,
 * the database function), the outbox worker handles the event it published, and the chain then
 * contains the rollout and still verifies.
 */
class PolicyRolloutAuditIT extends MemoryIntegrationTest {

  private static final int PROBE_RULE_NO = 9101;

  @AfterEach
  void removeProbeRule() {
    superuser()
        .sql("delete from platform.policy_template_rule where rule_no = :n")
        .param("n", PROBE_RULE_NO)
        .update();
  }

  private int rollout(UUID tenant, String reason, String operator) throws Exception {
    try (Connection c = TestDatabase.provisionerConnection();
        PreparedStatement ps =
            c.prepareStatement("select platform.roll_out_policy_template(?, ?, ?)")) {
      ps.setObject(1, tenant);
      ps.setString(2, reason);
      ps.setString(3, operator);
      try (var rs = ps.executeQuery()) {
        rs.next();
        return rs.getInt(1);
      }
    }
  }

  private void addProbeRule() {
    superuser()
        .sql(
            "insert into platform.policy_template_rule (rule_no, role, action, effect, condition)"
                + " values (:n, 'analyst', 'test.rollout.audit.probe', 'ALLOW', '{}')")
        .param("n", PROBE_RULE_NO)
        .update();
  }

  private void drainOutbox() {
    for (int i = 0; i < 40 && worker.pollOnce() > 0; i++) {
      // keep going until the pipeline is quiet
    }
  }

  @Test
  void aRolloutIsRecordedInTheAuditChainByTheSystemActorAndTheChainStillVerifies()
      throws Exception {
    TenantFixture t = newTenant();
    CommandContext admin = admin(t);
    addProbeRule();
    String reason = "add the audit probe permission";
    int version = rollout(t.id(), reason, "operator-audit-test");
    assertThat(version).as("a new policy version was created").isGreaterThan(1);

    drainOutbox();

    var records = auditRecords(admin);
    var rollouts =
        records.stream()
            .filter(r -> r.commandType().equals("platform.policy.rollout.record"))
            .toList();
    assertThat(rollouts).as("one audit record for the rollout").hasSize(1);
    var record = rollouts.get(0);
    assertThat(record.outcome().name()).isEqualTo("SUCCESS");
    assertThat(record.actorType().name())
        .as("recorded by the internal system actor")
        .isEqualTo("SYSTEM");
    var details = new tools.jackson.databind.json.JsonMapper().readTree(record.details());
    assertThat(details.get("toVersion").asInt()).isEqualTo(version);
    assertThat(details.get("fromVersion").asInt()).isEqualTo(version - 1);
    assertThat(details.get("rulesAdded").asInt()).isEqualTo(1);
    assertThat(details.get("performedBy").asString()).isEqualTo("operator-audit-test");
    assertThat(details.get("reasonSha256").asString())
        .isEqualTo(
            HexFormat.of()
                .formatHex(
                    MessageDigest.getInstance("SHA-256")
                        .digest(reason.getBytes(StandardCharsets.UTF_8))));
    assertThat(record.details())
        .as("the free-text reason is not stored, only its hash")
        .doesNotContain(reason);
    assertThat(audit.verify(admin).valid())
        .as("the chain, including the rollout record, verifies")
        .isTrue();

    // Redelivery and a repeated rollout add nothing.
    drainOutbox();
    assertThat(rollout(t.id(), "again", "operator-audit-test")).isEqualTo(version);
    drainOutbox();
    assertThat(
            auditRecords(admin).stream()
                .filter(r -> r.commandType().equals("platform.policy.rollout.record")))
        .hasSize(1);
  }

  @Test
  void aTenantProvisionedBeforeTheAuditPermissionExistedObtainsItThroughTheRolloutItself()
      throws Exception {
    // Reproduce a tenant created before V021: provision it while the template lacks rule 81, then
    // restore the template. The tenant's policy has no permission for the audit handler yet.
    var rule =
        superuser()
            .sql(
                "select role, action, effect, condition::text from platform.policy_template_rule where rule_no = 81")
            .query(
                (rs, i) ->
                    new String[] {
                      rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4)
                    })
            .single();
    superuser().sql("delete from platform.policy_template_rule where rule_no = 81").update();
    TenantFixture t;
    try {
      t = newTenant();
    } finally {
      superuser()
          .sql(
              "insert into platform.policy_template_rule (rule_no, role, action, effect, condition)"
                  + " values (81, :r, :a, :e, cast(:c as jsonb))")
          .param("r", rule[0])
          .param("a", rule[1])
          .param("e", rule[2])
          .param("c", rule[3])
          .update();
    }
    CommandContext admin = admin(t);
    int version = rollout(t.id(), "obtain the audit permission", "operator-audit-test");
    assertThat(version).isGreaterThan(1);
    drainOutbox();
    assertThat(
            auditRecords(admin).stream()
                .filter(r -> r.commandType().equals("platform.policy.rollout.record")))
        .as("the new version carries the permission the handler needs, so the rollout is audited")
        .hasSize(1);
  }
}
