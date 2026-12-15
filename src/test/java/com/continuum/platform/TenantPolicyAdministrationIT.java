package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.platform.actor.ActorMembershipService;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.authz.TenantPolicyService;
import com.continuum.platform.authz.TenantPolicyService.ChangeCommand;
import com.continuum.platform.authz.TenantPolicyService.PolicyView;
import com.continuum.platform.authz.TenantPolicyService.RoleAction;
import com.continuum.platform.authz.TenantPolicyService.RoleView;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * FR-A-02: roles and permissions are configurable per tenant, with least-privilege defaults and
 * guards. A tenant administrator grants and revokes permissions of people's roles, defines custom
 * roles and assigns them; each change is a new, audited policy version; nothing reaches system or
 * AI actors; DENY rules and the administrator's own administration rights cannot be removed; a
 * later template rollout does not undo a revocation; other tenants are unaffected.
 */
class TenantPolicyAdministrationIT extends MemoryIntegrationTest {

  @Autowired TenantPolicyService policies;
  @Autowired ActorMembershipService members;
  @Autowired AuthorisationService authorisation;
  @Autowired TenantTransactions transactions;

  private boolean allowed(CommandContext ctx, Action action) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () ->
            authorisation
                .decide(ctx, action, com.continuum.platform.authz.AuthzContext.NONE)
                .allowed());
  }

  private static ChangeCommand grant(String role, String action) {
    return new ChangeCommand("test", List.of(new RoleAction(role, action)), List.of());
  }

  private static ChangeCommand revoke(String role, String action) {
    return new ChangeCommand("test", List.of(), List.of(new RoleAction(role, action)));
  }

  private static String code(Throwable e) {
    if (e instanceof ConflictException c) {
      return c.code();
    }
    return ((ValidationException) e).code();
  }

  private RoleView role(PolicyView view, String name) {
    return view.roles().stream().filter(r -> r.role().equals(name)).findFirst().orElseThrow();
  }

  private long denyRules(TenantFixture t, int version) {
    return superuser()
        .sql(
            "select count(*) from platform.policy_rule where tenant_id = :t"
                + " and policy_version = :v and effect = 'DENY'")
        .param("t", t.id())
        .param("v", version)
        .query(Long.class)
        .single();
  }

  @Test
  void anAdministratorDefinesAndAssignsACustomRoleAndRevokesAPermissionAsNewPolicyVersions() {
    TenantFixture t = newTenant();
    CommandContext admin = admin(t);
    CommandContext analyst = analyst(t, "ana");
    CommandContext reviewer = actor(t, "rev", ActorType.HUMAN, List.of("action_owner"), List.of());

    PolicyView before = policies.view(admin);
    assertThat(role(before, "analyst").allowed()).contains("investigation.create");
    assertThat(before.delegableActions()).contains("audit.read", "investigation.create");
    assertThat(before.delegableActions())
        .as("permissions only system processes hold cannot be handed out")
        .doesNotContain("trust.sign", "enrichment.system");
    assertThat(before.lockedForTenantAdmin()).contains("platform.policy.manage");

    // A custom role, defined by giving it permissions, then assigned to a person.
    assertThat(allowed(reviewer, Action.AUDIT_READ)).isFalse();
    PolicyView defined =
        policies.change(
            admin,
            new ChangeCommand(
                "Access reviewers read the audit log",
                List.of(
                    new RoleAction("custom_access_reviewer", "audit.read"),
                    new RoleAction("custom_access_reviewer", "audit.verify")),
                List.of()));
    assertThat(defined.version()).isEqualTo(before.version() + 1);
    assertThat(role(defined, "custom_access_reviewer").allowed())
        .containsExactly("audit.read", "audit.verify");
    assertThat(role(defined, "custom_access_reviewer").custom()).isTrue();
    assertThat(allowed(reviewer, Action.AUDIT_READ)).as("defined, not yet assigned").isFalse();
    Set<String> roles =
        members.setCustomRoles(
            admin, reviewer.actor().id(), Set.of("custom_access_reviewer"), "Q1 review");
    assertThat(roles).containsExactlyInAnyOrder("action_owner", "custom_access_reviewer");
    assertThat(allowed(reviewer, Action.AUDIT_READ)).isTrue();
    // A product-role change keeps the custom role.
    members.setRoles(admin, reviewer.actor().id(), Set.of("verifier"), "moved team");
    assertThat(members.effectiveRoles(t.id(), reviewer.actor().id()))
        .containsExactlyInAnyOrder("verifier", "custom_access_reviewer");

    // Least privilege: a permission is taken away from a built-in role.
    assertThat(allowed(analyst, Action.INVESTIGATION_CREATE)).isTrue();
    PolicyView revoked =
        policies.change(
            admin,
            new ChangeCommand(
                "Only leads open investigations",
                List.of(),
                List.of(new RoleAction("analyst", "investigation.create"))));
    assertThat(revoked.version()).isEqualTo(defined.version() + 1);
    assertThat(allowed(analyst, Action.INVESTIGATION_CREATE)).isFalse();
    assertThat(role(revoked, "analyst").allowed()).doesNotContain("investigation.create");
    assertThat(revoked.changes())
        .extracting(c -> c.change() + ":" + c.role() + ":" + c.action())
        .contains(
            "REVOKE:analyst:investigation.create",
            "GRANT:custom_access_reviewer:audit.read",
            "GRANT:custom_access_reviewer:audit.verify");

    // Every DENY rule survives every change; earlier versions are untouched.
    assertThat(denyRules(t, revoked.version())).isEqualTo(denyRules(t, before.version()));
    assertThat(denyRules(t, before.version())).isPositive();
    CommandContext ai = contextFor(t, "system:continuum-ai");
    assertThat(allowed(ai, Action.INVESTIGATION_CREATE)).isFalse();
    assertThat(allowed(ai, Action.POLICY_MANAGE)).isFalse();

    // A template rollout does not give the revoked permission back.
    Integer after =
        superuser()
            .sql("select platform.roll_out_policy_template(:t, 'later rollout', 'test')")
            .param("t", t.id())
            .query(Integer.class)
            .single();
    assertThat(after).isEqualTo(revoked.version());
    assertThat(allowed(analyst, Action.INVESTIGATION_CREATE)).isFalse();

    // Granting it back is a further version; the history keeps both.
    policies.change(admin, grant("analyst", "investigation.create"));
    assertThat(allowed(analyst, Action.INVESTIGATION_CREATE)).isTrue();

    // Each change is one audited command; the chain verifies.
    assertThat(
            auditRecords(admin).stream()
                .filter(r -> r.commandType().equals("platform.policy.change"))
                .count())
        .isEqualTo(3);
    assertThat(audit.verify(admin).valid()).isTrue();

    // Another tenant is unaffected.
    TenantFixture other = newTenant();
    CommandContext otherAnalyst = analyst(other, "ana");
    assertThat(allowed(otherAnalyst, Action.INVESTIGATION_CREATE)).isTrue();
    assertThat(policies.view(admin(other)).roles())
        .extracting(RoleView::role)
        .doesNotContain("custom_access_reviewer");
  }

  @Test
  void theGuardsHold() {
    TenantFixture t = newTenant();
    CommandContext admin = admin(t);
    CommandContext analyst = analyst(t, "ana");

    for (String role :
        List.of("ai_system", "source_system", "platform_system", "custom_X", "boss")) {
      assertThatThrownBy(() -> policies.change(admin, grant(role, "audit.read")))
          .as(role)
          .extracting(TenantPolicyAdministrationIT::code)
          .isEqualTo("ROLE_NOT_CONFIGURABLE");
    }
    assertThatThrownBy(() -> policies.change(admin, grant("analyst", "trust.sign")))
        .extracting(TenantPolicyAdministrationIT::code)
        .isEqualTo("ACTION_NOT_DELEGABLE");
    assertThatThrownBy(() -> policies.change(admin, grant("analyst", "no.such.action")))
        .extracting(TenantPolicyAdministrationIT::code)
        .isEqualTo("ACTION_NOT_DELEGABLE");
    assertThatThrownBy(
            () -> policies.change(admin, revoke("tenant_admin", "platform.policy.manage")))
        .extracting(TenantPolicyAdministrationIT::code)
        .isEqualTo("PERMISSION_LOCKED");
    assertThatThrownBy(() -> policies.change(admin, grant("analyst", "investigation.create")))
        .extracting(TenantPolicyAdministrationIT::code)
        .isEqualTo("ALREADY_GRANTED");
    assertThatThrownBy(() -> policies.change(admin, revoke("analyst", "audit.verify")))
        .extracting(TenantPolicyAdministrationIT::code)
        .isEqualTo("NOT_GRANTED");
    assertThatThrownBy(() -> policies.change(admin, new ChangeCommand("x", List.of(), List.of())))
        .extracting(TenantPolicyAdministrationIT::code)
        .isEqualTo("NO_CHANGE");
    assertThatThrownBy(
            () ->
                policies.change(
                    admin,
                    new ChangeCommand(
                        " ", List.of(new RoleAction("analyst", "audit.read")), List.of())))
        .extracting(TenantPolicyAdministrationIT::code)
        .isEqualTo("REASON_REQUIRED");

    // Only a tenant administrator who is a person may change policy.
    assertThatThrownBy(() -> policies.change(analyst, grant("analyst", "audit.read")))
        .isInstanceOf(AuthorisationDeniedException.class);
    CommandContext ai = contextFor(t, "system:continuum-ai");
    assertThatThrownBy(() -> policies.change(ai, grant("analyst", "audit.read")))
        .isInstanceOf(AuthorisationDeniedException.class);

    // A custom role must exist before it is assigned, and only a person can hold one.
    assertThatThrownBy(
            () ->
                members.setCustomRoles(
                    admin, analyst.actor().id(), Set.of("custom_ghost"), "assign"))
        .extracting(TenantPolicyAdministrationIT::code)
        .isEqualTo("CUSTOM_ROLE_UNKNOWN");
    policies.change(admin, grant("custom_readers", "audit.read"));
    assertThatThrownBy(
            () ->
                members.setCustomRoles(admin, ai.actor().id(), Set.of("custom_readers"), "assign"))
        .extracting(TenantPolicyAdministrationIT::code)
        .isEqualTo("ROLE_NOT_ALLOWED");
    assertThatThrownBy(
            () ->
                superuser()
                    .sql(
                        "insert into platform.actor_role (tenant_id, actor_id, role)"
                            + " select tenant_id, id, 'custom_readers' from platform.actor"
                            + " where tenant_id = :t and actor_type = 'SYSTEM'"
                            + " and id <> :ai limit 1")
                    .param("t", t.id())
                    .param("ai", ai.actor().id())
                    .update())
        .as("the database refuses a custom role for the platform system actor too")
        .rootCause()
        .hasMessageContaining("person only");
    assertThatThrownBy(
            () ->
                members.setCustomRoles(
                    analyst, analyst.actor().id(), Set.of("custom_readers"), "self"))
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThat(allowed(analyst, Action.AUDIT_READ)).isFalse();

    // Refusals change nothing: still only the one successful change.
    assertThat(policies.view(admin).changes()).hasSize(1);
  }
}
