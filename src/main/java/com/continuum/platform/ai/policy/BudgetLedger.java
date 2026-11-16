package com.continuum.platform.ai.policy;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.ai.policy.internal.AiUsageRepository;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Per-tenant AI budgets (section 11 of the specification, strengthened by the design review).
 *
 * <ul>
 *   <li>Every provider call is preceded by a RESERVE of its conservative estimate, taken under a
 *       per-tenant lock and refused if it would cross a cap. Retries and fallbacks reserve again,
 *       so automatic retries can never bypass the budget.
 *   <li>A call ends with exactly one terminal entry: SETTLE with reported usage, SETTLE at the
 *       reserved amount when the provider may have charged but reported nothing (timeouts, 5xx,
 *       lost responses, crashes), or RELEASE only when the provider certainly did not process the
 *       request. Terminal entries are idempotent.
 *   <li>A reservation is never released because no response was recorded: until its terminal entry
 *       it counts at its full estimate.
 * </ul>
 */
@Component
public class BudgetLedger {

  public enum State {
    NORMAL,
    NEAR_LIMIT,
    EXHAUSTED
  }

  /** How a terminal entry was determined. */
  public enum SettleBasis {
    REPORTED,
    ESTIMATE,
    ESTIMATED_CONSERVATIVE
  }

  public record Snapshot(
      LocalDate period,
      LocalDate periodEnd,
      long tokensUsed,
      long tokenCap,
      long costMicroUsd,
      long costCapMicroUsd,
      int softThresholdPercent,
      State state,
      int openReservations,
      int conservativeCharges) {}

  private final AiUsageRepository repository;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final AiPolicyService policies;
  private final Clock clock;

  public BudgetLedger(
      AiUsageRepository repository,
      TenantTransactions transactions,
      AuthorisationService authorisation,
      AiPolicyService policies,
      Clock clock) {
    this.repository = repository;
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.policies = policies;
    this.clock = clock;
  }

  public static LocalDate periodOf(Instant at) {
    return at.atZone(ZoneOffset.UTC).toLocalDate().withDayOfMonth(1);
  }

  /** The budget as people see it (AI settings, notices). */
  public Snapshot get(CommandContext ctx) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.AI_BUDGET_READ);
          return snapshotWithinCommand(
              policies.currentWithinCommand().policy().budget(), TimeSupport.now(clock));
        });
  }

  public Snapshot snapshotWithinCommand(AiPolicy.Budget caps, Instant now) {
    LocalDate period = periodOf(now);
    AiUsageRepository.Totals t = repository.totals(period);
    long costCap = costCapMicro(caps);
    return new Snapshot(
        period,
        period.plusMonths(1),
        t.tokens(),
        caps.monthlyTokenCap(),
        t.costMicroUsd(),
        costCap,
        caps.softThresholdPercent(),
        state(
            t.tokens(),
            t.costMicroUsd(),
            caps.monthlyTokenCap(),
            costCap,
            caps.softThresholdPercent()),
        t.openReservations(),
        t.conservativeCharges());
  }

  static State state(long tokens, long cost, long tokenCap, long costCap, int softPercent) {
    if (tokens >= tokenCap || (costCap > 0 && cost >= costCap)) {
      return State.EXHAUSTED;
    }
    boolean nearTokens = tokens * 100 >= tokenCap * softPercent;
    boolean nearCost = costCap > 0 && cost * 100 >= costCap * softPercent;
    return nearTokens || nearCost ? State.NEAR_LIMIT : State.NORMAL;
  }

  private static long costCapMicro(AiPolicy.Budget caps) {
    return caps.monthlyCostCapUsd().multiply(BigDecimal.valueOf(1_000_000)).longValue();
  }

  /**
   * Reserves the conservative estimate of one call, or returns false when the reservation would
   * cross a cap. Call inside the prepare transaction; the lock is held until it commits.
   */
  public boolean reserveWithinCommand(
      UUID invocationId,
      int inputTokens,
      int outputTokens,
      long costMicroUsd,
      AiPolicy.Budget caps,
      Instant now,
      UUID commandId) {
    repository.lockTenantBudget();
    LocalDate period = periodOf(now);
    AiUsageRepository.Totals t = repository.totals(period);
    long costCap = costCapMicro(caps);
    if (t.tokens() + inputTokens + outputTokens > caps.monthlyTokenCap()) {
      return false;
    }
    if (costMicroUsd > 0 && t.costMicroUsd() + costMicroUsd > costCap) {
      return false;
    }
    return repository.insert(
        period,
        "RESERVE",
        invocationId,
        inputTokens,
        outputTokens,
        costMicroUsd,
        "ESTIMATE",
        now,
        commandId);
  }

  /** Settles a call with known (or conservatively estimated) usage. Idempotent. */
  public boolean settleWithinCommand(
      UUID invocationId,
      int inputTokens,
      int outputTokens,
      long costMicroUsd,
      SettleBasis basis,
      Instant now,
      UUID commandId) {
    AiUsageRepository.Reservation r =
        repository
            .reservation(invocationId)
            .orElseThrow(() -> new IllegalStateException("no reservation for this invocation"));
    return repository.insert(
        r.period(),
        "SETTLE",
        invocationId,
        inputTokens,
        outputTokens,
        costMicroUsd,
        basis.name(),
        now,
        commandId);
  }

  /**
   * Charges a call at its full reservation (the provider may have charged; nothing was reported).
   */
  public boolean settleAtReservationWithinCommand(UUID invocationId, Instant now, UUID commandId) {
    AiUsageRepository.Reservation r =
        repository
            .reservation(invocationId)
            .orElseThrow(() -> new IllegalStateException("no reservation for this invocation"));
    return repository.insert(
        r.period(),
        "SETTLE",
        invocationId,
        r.inputTokens(),
        r.outputTokens(),
        r.costMicroUsd(),
        SettleBasis.ESTIMATED_CONSERVATIVE.name(),
        now,
        commandId);
  }

  /** Releases a reservation of a call the provider certainly did not process. Idempotent. */
  public boolean releaseWithinCommand(UUID invocationId, Instant now, UUID commandId) {
    AiUsageRepository.Reservation r =
        repository
            .reservation(invocationId)
            .orElseThrow(() -> new IllegalStateException("no reservation for this invocation"));
    return repository.insert(
        r.period(), "RELEASE", invocationId, 0, 0, 0, "NOT_BILLED", now, commandId);
  }

  /** The reserved amounts of one invocation. */
  public record Reservation(
      LocalDate period, int inputTokens, int outputTokens, long costMicroUsd, boolean settled) {}

  /** The reserved amounts of an invocation, if any. */
  public java.util.Optional<Reservation> reservationWithinCommand(UUID invocationId) {
    return repository
        .reservation(invocationId)
        .map(
            r ->
                new Reservation(
                    r.period(), r.inputTokens(), r.outputTokens(), r.costMicroUsd(), r.terminal()));
  }
}
