package com.continuum.platform.authz;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.actor.Actor;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.internal.PolicyRepository;
import com.continuum.platform.authz.internal.PolicyRule;
import com.continuum.platform.authz.internal.PolicyRule.Condition;
import com.continuum.platform.authz.internal.PolicyRule.Effect;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The organisation's "what may I do" answer asks about every action. It must read the policy once,
 * not once per action (hosted: that cost made GET /organisation/me time out), and must decide
 * exactly as asking one action at a time does.
 */
class DecideAllTest {

  /** Counts every read; the decisions come from a fixed policy. */
  private static final class CountingRepository extends PolicyRepository {
    int policyReads;
    int roleReads;
    int grantReads;
    private final List<PolicyRule> rules;

    CountingRepository(List<PolicyRule> rules) {
      super(null, null);
      this.rules = rules;
    }

    @Override
    public ActivePolicy activePolicy() {
      policyReads++;
      return new ActivePolicy(3, rules);
    }

    @Override
    public Set<String> roles(UUID actorId) {
      roleReads++;
      return Set.of("analyst");
    }

    @Override
    public Set<String> sourceGrants(UUID actorId) {
      grantReads++;
      return Set.of();
    }
  }

  private static List<PolicyRule> policy() {
    List<PolicyRule> rules = new ArrayList<>();
    int n = 1;
    rules.add(
        new PolicyRule(
            n++,
            "analyst",
            Action.INVESTIGATION_CREATE.code(),
            Effect.ALLOW,
            new Condition(Set.of(), Set.of("HUMAN"), false)));
    rules.add(
        new PolicyRule(
            n++,
            "analyst",
            Action.INVESTIGATION_READ.code(),
            Effect.ALLOW,
            new Condition(Set.of(), Set.of(), false)));
    rules.add(
        new PolicyRule(
            n,
            "analyst",
            Action.INVESTIGATION_READ.code(),
            Effect.DENY,
            new Condition(Set.of(), Set.of("SYSTEM"), false)));
    return rules;
  }

  private static CommandContext human() {
    return new CommandContext(
        UUID.randomUUID(), new Actor(UUID.randomUUID(), ActorType.HUMAN, "someone"), "c");
  }

  @Test
  void readsThePolicyRolesAndGrantsOnceForEveryAction() {
    CountingRepository repo = new CountingRepository(policy());
    new AuthorisationService(repo)
        .decideAll(human(), EnumSet.allOf(Action.class), AuthzContext.NONE);
    assertThat(repo.policyReads).isEqualTo(1);
    assertThat(repo.roleReads).isEqualTo(1);
    assertThat(repo.grantReads).isEqualTo(1);
  }

  @Test
  void decidesExactlyAsAskingOneActionAtATimeDoes() {
    CommandContext ctx = human();
    CountingRepository one = new CountingRepository(policy());
    CountingRepository all = new CountingRepository(policy());
    var asked =
        new AuthorisationService(all)
            .decideAll(ctx, EnumSet.allOf(Action.class), AuthzContext.NONE);
    AuthorisationService single = new AuthorisationService(one);
    for (Action a : Action.values()) {
      assertThat(asked.get(a)).as(a.code()).isEqualTo(single.decide(ctx, a, AuthzContext.NONE));
    }
    // The single-action path is the one the cost came from: it reads again for each action.
    assertThat(one.policyReads).isEqualTo(Action.values().length);
    assertThat(asked.get(Action.INVESTIGATION_CREATE).allowed()).isTrue();
    assertThat(asked.get(Action.INVESTIGATION_READ).allowed()).isTrue();
    assertThat(asked.get(Action.APPROVAL_DECIDE).allowed()).isFalse();
  }
}
