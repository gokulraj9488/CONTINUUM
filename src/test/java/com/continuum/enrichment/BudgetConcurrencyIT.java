package com.continuum.enrichment;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.ai.policy.AiPolicy;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * P5-AC-07, concurrency (post-audit): reservations made at the same moment by many workers of one
 * tenant never overspend the cap, because each reservation takes the tenant's budget lock. Twelve
 * reservations race for room for exactly five; exactly five succeed, and another tenant's budget is
 * untouched.
 */
class BudgetConcurrencyIT extends EnrichmentScenario {

  @Test
  void concurrentReservationsOfOneTenantNeverCrossTheCap() throws Exception {
    World w = seed(true);
    World other = seed(true);
    long otherBefore = budget.get(other.admin()).tokensUsed();
    long used = budget.get(w.admin()).tokensUsed();
    int perCall = 1_000;
    AiPolicy.Budget caps = new AiPolicy.Budget(used + 5L * perCall, new BigDecimal("1000"), 80);
    int racers = 12;
    CountDownLatch start = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(racers);
    List<Future<Boolean>> results = new ArrayList<>();
    try {
      for (int i = 0; i < racers; i++) {
        results.add(
            pool.submit(
                () -> {
                  start.await();
                  return transactions.execute(
                      w.tenant().id(),
                      () ->
                          budget.reserveWithinCommand(
                              UUID.randomUUID(),
                              perCall / 2,
                              perCall / 2,
                              0,
                              caps,
                              clock.instant(),
                              UUID.randomUUID()));
                }));
      }
      start.countDown();
      int granted = 0;
      for (Future<Boolean> f : results) {
        if (f.get(60, TimeUnit.SECONDS)) {
          granted++;
        }
      }
      assertThat(granted).isEqualTo(5);
    } finally {
      pool.shutdownNow();
    }
    var after = budget.get(w.admin());
    assertThat(after.tokensUsed()).isLessThanOrEqualTo(caps.monthlyTokenCap());
    assertThat(after.tokensUsed()).isEqualTo(used + 5L * perCall);
    assertThat(budget.get(other.admin()).tokensUsed()).isEqualTo(otherBefore);
  }
}
