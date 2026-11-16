package com.continuum.enrichment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.platform.actor.ActorAdminService;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.authz.AuthzContext;
import com.continuum.platform.authz.Decision;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.testsupport.IntegrationTest;
import com.continuum.testsupport.TenantFixture;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * P5-AC-03, policy half (SEC-54, SEC-44): the AI actor holds only the role ai_system; it is allowed
 * exactly five reads and its own pipeline step, and EVERY other action the application defines is
 * an explicit DENY (so a mistaken ALLOW added later cannot take effect, because DENY overrides
 * ALLOW). The role cannot be granted to anyone else, through the service or directly in SQL.
 */
class AiActorPolicyIT extends IntegrationTest {

  static final Set<Action> ALLOWED =
      EnumSet.of(
          Action.ENRICHMENT_SYSTEM,
          Action.FINDING_READ,
          Action.FACT_READ,
          Action.ENTITY_READ,
          Action.EVIDENCE_READ,
          Action.INVESTIGATION_READ);

  @Autowired AuthorisationService authorisation;
  @Autowired TenantTransactions transactions;
  @Autowired JdbcClient jdbc;

  private Decision decide(CommandContext ctx, Action a) {
    return transactions.executeReadOnly(
        ctx.tenantId(), () -> authorisation.decide(ctx, a, AuthzContext.NONE));
  }

  @Test
  void theAiActorMayReadAndRunItsStepAndEveryOtherActionIsAnExplicitDeny() {
    TenantFixture t = newTenant();
    CommandContext ai = contextFor(t, "system:continuum-ai");
    assertThat(ai.actor().type()).isEqualTo(ActorType.SYSTEM);
    for (Action a : Action.values()) {
      Decision d = decide(ai, a);
      if (ALLOWED.contains(a)) {
        assertThat(d.allowed()).as(a.code() + " must be allowed").isTrue();
      } else {
        assertThat(d.allowed()).as(a.code() + " must be denied").isFalse();
        assertThat(d.reason())
            .as(a.code() + " must be an explicit deny")
            .startsWith("explicit deny");
      }
    }
  }

  @Test
  void theAiActorHoldsOnlyItsReservedRoleAndNobodyElseCanHoldIt() {
    TenantFixture t = newTenant();
    UUID ai = contextFor(t, "system:continuum-ai").actor().id();
    List<String> roles =
        transactions.executeReadOnly(
            t.id(),
            () ->
                jdbc.sql(
                        "SELECT role FROM platform.actor_role WHERE tenant_id = :t AND actor_id = :a")
                    .param("t", t.id())
                    .param("a", ai)
                    .query(String.class)
                    .list());
    assertThat(roles).containsExactly("ai_system");

    // Not through the administration service, for a person or a system actor ...
    assertThatThrownBy(
            () ->
                actorAdmin.create(
                    admin(t),
                    new ActorAdminService.CreateActor(
                        ActorType.HUMAN, "eve", "Eve", List.of("ai_system"), List.of())))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(
            () ->
                actorAdmin.create(
                    admin(t),
                    new ActorAdminService.CreateActor(
                        ActorType.SYSTEM, "svc-x", "Svc", List.of("ai_system"), List.of())))
        .isInstanceOf(ValidationException.class);

    // ... nor directly in the database: a trigger reserves the role for system:continuum-ai.
    UUID adminId = admin(t).actor().id();
    assertThatThrownBy(
            () ->
                transactions.executeVoid(
                    t.id(),
                    () ->
                        jdbc.sql(
                                "INSERT INTO platform.actor_role (tenant_id, actor_id, role) VALUES (:t, :a, 'ai_system')")
                            .param("t", t.id())
                            .param("a", adminId)
                            .update()))
        .rootCause()
        .hasMessageContaining("reserved");
    // and the AI actor cannot be given any other role.
    assertThatThrownBy(
            () ->
                transactions.executeVoid(
                    t.id(),
                    () ->
                        jdbc.sql(
                                "INSERT INTO platform.actor_role (tenant_id, actor_id, role) VALUES (:t, :a, 'analyst')")
                            .param("t", t.id())
                            .param("a", ai)
                            .update()))
        .rootCause()
        .hasMessageContaining("only the ai_system role");
  }

  @Test
  void noPersonMayRunTheAiPipelineStepWhateverTheirRoles() {
    TenantFixture t = newTenant();
    CommandContext human =
        actor(
            t,
            "lead",
            ActorType.HUMAN,
            List.of("analyst", "tenant_admin", "auditor_readonly", "approver"),
            List.of());
    Decision d = decide(human, Action.ENRICHMENT_SYSTEM);
    assertThat(d.allowed()).isFalse();
    assertThat(d.reason()).startsWith("explicit deny");
  }
}
