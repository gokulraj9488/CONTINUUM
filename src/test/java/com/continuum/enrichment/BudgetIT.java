package com.continuum.enrichment;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.enrichment.app.EnrichmentService;
import com.continuum.platform.ai.policy.BudgetLedger;
import com.continuum.platform.ai.provider.StubModelProvider;
import com.continuum.testsupport.CrashPoints;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

/**
 * P5-AC-07 and the budget requirements of the design review: a tenant's AI budget degrades
 * gracefully with a visible notice; a provider call whose outcome cannot be established is charged
 * conservatively and never released; recovery after a crash at any point is idempotent and keeps
 * the budget conservative; automatic retries can never bypass the budget.
 */
class BudgetIT extends EnrichmentScenario {

  private static final String INVOKE = "enrichment.invoke";

  private ObjectNode budgetPolicy(long tokenCap, int softPercent) {
    ObjectNode p = policy(true, "stub-a");
    ObjectNode b = (ObjectNode) p.path("budget");
    b.put("monthlyTokenCap", tokenCap);
    b.put("monthlyCostCapUsd", 1000);
    b.put("softThresholdPercent", softPercent);
    return p;
  }

  private UUID newLeaver(World w, String employee, String account) {
    w.hris()
        .hire(
            employee,
            "Leaver " + employee,
            employee.toLowerCase() + "@example.test",
            clock.instant());
    w.idp().createAccount(account, account, employee, true, false, clock.instant());
    connectors.pollNow(w.tenant().id(), "hris");
    connectors.pollNow(w.tenant().id(), "idp");
    drainAll();
    clock.advance(Duration.ofHours(1));
    w.hris().terminate(employee, clock.instant());
    connectors.pollNow(w.tenant().id(), "hris");
    drainAll();
    return findings.list(w.admin(), null, "R-ACCESS-001", 50).stream()
        .filter(f -> f.rootEntityId() != null && !f.rootEntityId().equals(w.person()))
        .reduce((x, y) -> x.createdAt().isAfter(y.createdAt()) ? x : y)
        .orElseThrow()
        .findingId();
  }

  private String state(World w, UUID finding, String capability) {
    var r = status(list(w.analyst(), finding), capability).latestRequest();
    return r == null ? null : r.state();
  }

  @Test
  void aNearlyUsedBudgetKeepsOnlyPriorityCapabilitiesAndAUsedUpBudgetStopsAiWithAVisibleNotice() {
    World w = seed(budgetPolicy(10_000_000L, 80), () -> {});
    long used = budget.get(w.admin()).tokensUsed();
    assertThat(used).isPositive();

    // Nearly used: the soft threshold is far below current usage, with room for one more call.
    setPolicy(w.admin(), budgetPolicy(used + 50_000, 1));
    var notice = api().get(w.tenant().tokenFor("analyst-1"), "/api/v1/ai/budget");
    assertThat(notice.status()).isEqualTo(200);
    assertThat(notice.map().get("state")).isEqualTo("NEAR_LIMIT");
    assertThat(notice.map().get("notice")).isEqualTo("AI budget nearly used");
    UUID second = newLeaver(w, "E2", "acct-2");
    assertThat(state(w, second, "CONSEQUENCE_ANALYSIS")).isEqualTo("COMPLETED");
    assertThat(state(w, second, "SCOPE_SUGGESTION")).isEqualTo("SKIPPED_BUDGET_RESERVE");

    // Used up: nothing new is called; findings are created exactly as before.
    long now = budget.get(w.admin()).tokensUsed();
    setPolicy(w.admin(), budgetPolicy(now, 80));
    int calls = stubA().callCount();
    UUID third = newLeaver(w, "E3", "acct-3");
    assertThat(findings.get(w.admin(), third).versions()).isNotEmpty();
    assertThat(state(w, third, "CONSEQUENCE_ANALYSIS")).isEqualTo("SKIPPED_BUDGET");
    assertThat(stubA().callCount()).isEqualTo(calls);
    var exhausted = api().get(w.tenant().tokenFor("analyst-1"), "/api/v1/ai/budget");
    assertThat(exhausted.map().get("state")).isEqualTo("EXHAUSTED");
    assertThat((String) exhausted.map().get("notice"))
        .startsWith("AI budget used up until 2026-04-01");

    // Raising the cap is an audited policy change; an analyst can then ask again.
    setPolicy(w.admin(), budgetPolicy(now + 1_000_000, 80));
    clock.advance(Duration.ofMinutes(1)); // the human request is recorded later than the skip
    enrichments.request(
        w.analyst(),
        new EnrichmentService.RequestCommand("FINDING", third, "CONSEQUENCE_ANALYSIS"));
    drainAll();
    assertThat(state(w, third, "CONSEQUENCE_ANALYSIS")).isEqualTo("COMPLETED");
  }

  // ------------------------------------------------------------------ crash recovery

  private EnrichmentService.RequestSummary consequence(World w) {
    return status(list(w.analyst(), w.findingId()), "CONSEQUENCE_ANALYSIS").latestRequest();
  }

  private void recover() {
    clock.advance(Duration.ofMinutes(6)); // past the outbox lease of the crashed delivery
    drainCatchingCrash();
  }

  private void assertRecoveredConservatively(World w, int expectedProviderCalls) {
    var r = consequence(w);
    assertThat(r.state()).isEqualTo("COMPLETED");
    assertThat(r.attempts()).hasSize(2);
    assertThat(r.attempts().get(0).outcome()).isEqualTo("OUTCOME_UNKNOWN");
    assertThat(r.attempts().get(1).outcome()).isEqualTo("ACCEPTED");
    assertThat(r.attempts().get(1).duplicateCallRisk()).isTrue();
    BudgetLedger.Snapshot s = budget.get(w.admin());
    assertThat(s.openReservations()).isZero();
    assertThat(s.conservativeCharges()).isEqualTo(1);
    assertThat(stubA().callCount()).isEqualTo(expectedProviderCalls);
    assertThat(audit.verify(w.admin()).valid()).isTrue();
  }

  @Test
  void aCrashAfterTheReservationBeforeTheCallIsChargedConservativelyAndRecovered() {
    World w =
        seed(
            consequenceOnly(policy(true, "stub-a")),
            () -> crashes.arm(CrashPoints.Point.AFTER_PREPARE_COMMITTED, INVOKE));
    assertThat(lastCrash).isInstanceOf(CrashPoints.Crash.class);
    var before = consequence(w);
    assertThat(before.state()).isEqualTo("RUNNING");
    assertThat(before.attempts())
        .singleElement()
        .satisfies(a -> assertThat(a.outcome()).isEqualTo("IN_PROGRESS"));
    BudgetLedger.Snapshot open = budget.get(w.admin());
    assertThat(open.openReservations()).isEqualTo(1);
    assertThat(open.tokensUsed()).isPositive();
    assertThat(stubA().callCount()).isZero();
    recover();
    assertRecoveredConservatively(w, 1);
  }

  @Test
  void aCrashAfterTheProviderAcceptedTheRequestIsChargedConservativelyAndRecovered() {
    World w =
        seed(
            consequenceOnly(policy(true, "stub-a")),
            () -> stubA().script(StubModelProvider.Fault.CRASH_AFTER_ACCEPT));
    assertThat(lastCrash).isInstanceOf(StubModelProvider.Crash.class);
    assertThat(budget.get(w.admin()).openReservations()).isEqualTo(1);
    recover();
    assertRecoveredConservatively(w, 2);
  }

  @Test
  void aCrashAfterTheResponseBeforeCompletionLosesTheResponseButNotTheCharge() {
    World w =
        seed(
            consequenceOnly(policy(true, "stub-a")),
            () -> crashes.arm(CrashPoints.Point.AFTER_CALL_RETURNED, INVOKE));
    assertThat(lastCrash).isInstanceOf(CrashPoints.Crash.class);
    assertThat(stubA().callCount()).isEqualTo(1);
    recover();
    assertRecoveredConservatively(w, 2);
  }

  @Test
  void aCrashAfterCompletionBeforeAcknowledgementIsRecognisedAndNothingIsCalledOrChargedTwice() {
    World w =
        seed(
            consequenceOnly(policy(true, "stub-a")),
            () -> crashes.arm(CrashPoints.Point.AFTER_COMPLETE_COMMITTED, INVOKE));
    assertThat(lastCrash).isInstanceOf(CrashPoints.Crash.class);
    long used = budget.get(w.admin()).tokensUsed();
    recover();
    var r = consequence(w);
    assertThat(r.state()).isEqualTo("COMPLETED");
    assertThat(r.attempts())
        .singleElement()
        .satisfies(a -> assertThat(a.outcome()).isEqualTo("ACCEPTED"));
    assertThat(stubA().callCount()).isEqualTo(1);
    assertThat(budget.get(w.admin()).tokensUsed()).isEqualTo(used);
    assertThat(budget.get(w.admin()).conservativeCharges()).isZero();
    assertThat(
            auditRecords(w.admin()).stream()
                .filter(x -> x.commandType().equals("enrichment.invoke.prepare"))
                .map(x -> x.outcome().name())
                .toList())
        .contains("DUPLICATE");
  }

  @Test
  void automaticRetriesNeverBypassTheBudget() {
    World w =
        seed(
            consequenceOnly(policy(true, "stub-a")),
            () -> stubA().script(StubModelProvider.Fault.CRASH_AFTER_ACCEPT));
    long reserved = budget.get(w.admin()).tokensUsed();
    assertThat(reserved).isPositive();
    // The budget now leaves room for half a call: the retry after the unknown outcome must not run.
    ObjectNode tight = consequenceOnly(policy(true, "stub-a"));
    ((ObjectNode) tight.path("budget")).put("monthlyTokenCap", reserved + reserved / 2);
    setPolicy(w.admin(), tight);
    recover();
    var r = consequence(w);
    assertThat(r.state()).isEqualTo("SKIPPED_BUDGET");
    assertThat(r.attempts())
        .singleElement()
        .satisfies(a -> assertThat(a.outcome()).isEqualTo("OUTCOME_UNKNOWN"));
    BudgetLedger.Snapshot s = budget.get(w.admin());
    assertThat(s.tokensUsed()).isEqualTo(reserved).isLessThanOrEqualTo(s.tokenCap());
    assertThat(stubA().callCount()).isEqualTo(1);
    assertThat(List.of(s.conservativeCharges())).containsExactly(1);
  }

  /** Reviewer finding D8: a response without usage is charged at its reservation, not one token. */
  @Test
  void aResponseWithoutReportedUsageIsChargedAtItsFullReservation() {
    World w = seed(true, "stub-a");
    long before = budget.get(w.admin()).tokensUsed();
    clock.advance(java.time.Duration.ofMinutes(1)); // so that "latest" is unambiguous
    stubA().script(StubModelProvider.Fault.NO_USAGE);
    enrichments.request(
        w.analyst(),
        new com.continuum.enrichment.app.EnrichmentService.RequestCommand(
            "FINDING", w.findingId(), "CONSEQUENCE_ANALYSIS"));
    drainAll();
    var done = status(list(w.analyst(), w.findingId()), "CONSEQUENCE_ANALYSIS");
    assertThat(done.latestRequest().state()).isEqualTo("COMPLETED");
    var inv = enrichments.trace(w.auditor(), done.latestEnrichment().enrichmentId()).invocations();
    var last = inv.get(inv.size() - 1);
    assertThat(last.usageBasis()).isEqualTo("ESTIMATED_CONSERVATIVE");
    // The model's maximum output (2048 for the stub catalogue entry or more), never a single token.
    assertThat(last.outputTokens()).isGreaterThan(100);
    assertThat(budget.get(w.admin()).tokensUsed() - before)
        .isEqualTo((long) last.inputTokens() + last.outputTokens());
  }
}
