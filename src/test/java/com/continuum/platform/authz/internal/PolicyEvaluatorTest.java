package com.continuum.platform.authz.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.actor.ActorType;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthzContext;
import com.continuum.platform.authz.Decision;
import com.continuum.platform.authz.internal.PolicyRule.Condition;
import com.continuum.platform.authz.internal.PolicyRule.Effect;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Policy decisions are deterministic, explainable and default-deny. */
class PolicyEvaluatorTest {

  private static PolicyRule rule(int no, String role, Action a, Effect e, Condition c) {
    return new PolicyRule(no, role, a.code(), e, c);
  }

  private static Condition cond(Set<String> basis, Set<String> types, boolean grant) {
    return new Condition(basis, types, grant);
  }

  private static Decision eval(
      List<PolicyRule> rules,
      Set<String> roles,
      Set<String> grants,
      ActorType type,
      Action a,
      AuthzContext ctx) {
    return PolicyEvaluator.evaluate(7, rules, roles, grants, type, a, ctx);
  }

  @Test
  void nothingIsAllowedByDefault() {
    Decision d =
        eval(
            List.of(),
            Set.of("analyst"),
            Set.of(),
            ActorType.HUMAN,
            Action.ENTITY_READ,
            AuthzContext.NONE);
    assertThat(d.allowed()).isFalse();
    assertThat(d.reason()).contains("no applicable allow rule").contains("v7");
  }

  @Test
  void anAllowRuleForAHeldRoleAllows() {
    var rules = List.of(rule(3, "analyst", Action.ENTITY_READ, Effect.ALLOW, Condition.NONE));
    Decision d =
        eval(
            rules,
            Set.of("analyst"),
            Set.of(),
            ActorType.HUMAN,
            Action.ENTITY_READ,
            AuthzContext.NONE);
    assertThat(d.allowed()).isTrue();
    assertThat(d.policyRef()).isEqualTo("v7:r3");
  }

  @Test
  void aRoleTheActorDoesNotHoldDoesNotApply() {
    var rules = List.of(rule(1, "tenant_admin", Action.ENTITY_READ, Effect.ALLOW, Condition.NONE));
    assertThat(
            eval(
                    rules,
                    Set.of("analyst"),
                    Set.of(),
                    ActorType.HUMAN,
                    Action.ENTITY_READ,
                    AuthzContext.NONE)
                .allowed())
        .isFalse();
  }

  @Test
  void aDifferentActionDoesNotApply() {
    var rules = List.of(rule(1, "analyst", Action.ENTITY_READ, Effect.ALLOW, Condition.NONE));
    assertThat(
            eval(
                    rules,
                    Set.of("analyst"),
                    Set.of(),
                    ActorType.HUMAN,
                    Action.FACT_WRITE,
                    AuthzContext.NONE)
                .allowed())
        .isFalse();
  }

  @Test
  void denyOverridesAllowRegardlessOfRuleOrder() {
    var denyFirst =
        List.of(
            rule(
                1,
                "*",
                Action.FACT_WRITE,
                Effect.DENY,
                cond(Set.of("OBSERVED"), Set.of("HUMAN"), false)),
            rule(2, "analyst", Action.FACT_WRITE, Effect.ALLOW, Condition.NONE));
    var allowFirst = List.of(denyFirst.get(1), denyFirst.get(0));
    var ctx = AuthzContext.forFactWrite("OBSERVED", "hris");
    assertThat(
            eval(denyFirst, Set.of("analyst"), Set.of(), ActorType.HUMAN, Action.FACT_WRITE, ctx)
                .allowed())
        .isFalse();
    assertThat(
            eval(allowFirst, Set.of("analyst"), Set.of(), ActorType.HUMAN, Action.FACT_WRITE, ctx)
                .allowed())
        .isFalse();
  }

  @Test
  void aHumanCannotWriteObservedFactsEvenWithAnAllowRule() {
    var rules =
        List.of(
            rule(1, "analyst", Action.FACT_WRITE, Effect.ALLOW, Condition.NONE),
            rule(
                2,
                "*",
                Action.FACT_WRITE,
                Effect.DENY,
                cond(Set.of("OBSERVED", "DERIVED", "INFERRED"), Set.of("HUMAN"), false)));
    assertThat(
            eval(
                    rules,
                    Set.of("analyst"),
                    Set.of(),
                    ActorType.HUMAN,
                    Action.FACT_WRITE,
                    AuthzContext.forFactWrite("ASSERTED", "manual"))
                .allowed())
        .isTrue();
    for (String basis : List.of("OBSERVED", "DERIVED", "INFERRED")) {
      assertThat(
              eval(
                      rules,
                      Set.of("analyst"),
                      Set.of(),
                      ActorType.HUMAN,
                      Action.FACT_WRITE,
                      AuthzContext.forFactWrite(basis, "x"))
                  .allowed())
          .as("human writing %s", basis)
          .isFalse();
    }
  }

  @Test
  void basisConditionNeedsAMatchingBasisAndFailsWhenAbsent() {
    var rules =
        List.of(
            rule(
                1,
                "r",
                Action.FACT_WRITE,
                Effect.ALLOW,
                cond(Set.of("ASSERTED"), Set.of(), false)));
    assertThat(
            eval(
                    rules,
                    Set.of("r"),
                    Set.of(),
                    ActorType.HUMAN,
                    Action.FACT_WRITE,
                    AuthzContext.forFactWrite("ASSERTED", null))
                .allowed())
        .isTrue();
    assertThat(
            eval(
                    rules,
                    Set.of("r"),
                    Set.of(),
                    ActorType.HUMAN,
                    Action.FACT_WRITE,
                    AuthzContext.forFactWrite("OBSERVED", null))
                .allowed())
        .isFalse();
    assertThat(
            eval(
                    rules,
                    Set.of("r"),
                    Set.of(),
                    ActorType.HUMAN,
                    Action.FACT_WRITE,
                    AuthzContext.NONE)
                .allowed())
        .isFalse();
  }

  @Test
  void actorTypeConditionSeparatesHumansFromSystems() {
    var rules =
        List.of(
            rule(
                1,
                "r",
                Action.ENTITY_CREATE,
                Effect.ALLOW,
                cond(Set.of(), Set.of("SYSTEM"), false)));
    assertThat(
            eval(
                    rules,
                    Set.of("r"),
                    Set.of(),
                    ActorType.SYSTEM,
                    Action.ENTITY_CREATE,
                    AuthzContext.NONE)
                .allowed())
        .isTrue();
    assertThat(
            eval(
                    rules,
                    Set.of("r"),
                    Set.of(),
                    ActorType.HUMAN,
                    Action.ENTITY_CREATE,
                    AuthzContext.NONE)
                .allowed())
        .isFalse();
  }

  @Test
  void observedWritesRequireAGrantForTheNamedSourceSystem() {
    var rules =
        List.of(
            rule(
                1,
                "source_system",
                Action.FACT_WRITE,
                Effect.ALLOW,
                cond(Set.of("OBSERVED"), Set.of("SYSTEM"), true)));
    var roles = Set.of("source_system");
    assertThat(
            eval(
                    rules,
                    roles,
                    Set.of("hris"),
                    ActorType.SYSTEM,
                    Action.FACT_WRITE,
                    AuthzContext.forFactWrite("OBSERVED", "hris"))
                .allowed())
        .isTrue();
    assertThat(
            eval(
                    rules,
                    roles,
                    Set.of("hris"),
                    ActorType.SYSTEM,
                    Action.FACT_WRITE,
                    AuthzContext.forFactWrite("OBSERVED", "idp"))
                .allowed())
        .as("a grant for one source does not authorise another")
        .isFalse();
    assertThat(
            eval(
                    rules,
                    roles,
                    Set.of(),
                    ActorType.SYSTEM,
                    Action.FACT_WRITE,
                    AuthzContext.forFactWrite("OBSERVED", "hris"))
                .allowed())
        .isFalse();
    assertThat(
            eval(
                    rules,
                    roles,
                    Set.of("hris"),
                    ActorType.SYSTEM,
                    Action.FACT_WRITE,
                    AuthzContext.forFactWrite("OBSERVED", null))
                .allowed())
        .isFalse();
  }

  @Test
  void theLowestNumberedApplicableAllowIsReportedAsTheAuthorisingRule() {
    var rules =
        List.of(
            rule(9, "analyst", Action.ENTITY_READ, Effect.ALLOW, Condition.NONE),
            rule(2, "analyst", Action.ENTITY_READ, Effect.ALLOW, Condition.NONE));
    assertThat(
            eval(
                    rules,
                    Set.of("analyst"),
                    Set.of(),
                    ActorType.HUMAN,
                    Action.ENTITY_READ,
                    AuthzContext.NONE)
                .policyRef())
        .isEqualTo("v7:r2");
  }

  @Test
  void evaluationIsDeterministic() {
    var rules = List.of(rule(1, "analyst", Action.ENTITY_READ, Effect.ALLOW, Condition.NONE));
    Decision first =
        eval(
            rules,
            Set.of("analyst"),
            Set.of(),
            ActorType.HUMAN,
            Action.ENTITY_READ,
            AuthzContext.NONE);
    for (int i = 0; i < 50; i++) {
      assertThat(
              eval(
                  rules,
                  Set.of("analyst"),
                  Set.of(),
                  ActorType.HUMAN,
                  Action.ENTITY_READ,
                  AuthzContext.NONE))
          .isEqualTo(first);
    }
  }
}
