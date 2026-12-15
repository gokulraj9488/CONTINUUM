package com.continuum.platform.ai.gateway;

import com.continuum.platform.ai.AiCapability;
import com.continuum.platform.ai.AiProperties;
import com.continuum.platform.ai.policy.AiPolicy;
import com.continuum.platform.ai.policy.BudgetLedger;
import com.continuum.platform.ai.policy.ModelCatalogue;
import com.continuum.platform.ai.provider.ModelProvider;
import com.continuum.platform.ai.provider.ModelProviders;
import com.continuum.platform.ai.provider.ProviderFailure;
import com.continuum.platform.ai.provider.ProviderRequest;
import com.continuum.platform.ai.provider.ProviderResponse;
import com.continuum.platform.tenancy.TenantContext;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * The only entry point from domain code to AI models (ADR-021). It applies the kill switches,
 * chooses a model deterministically from the tenant's policy and the platform catalogue (recording
 * why every other candidate was passed over), reserves budget, calls the provider outside any
 * transaction, keeps provider health, and settles the budget conservatively.
 *
 * <p>Nothing here knows about findings, investigations or memory. Logs contain identifiers and
 * codes only: never prompts, outputs or keys.
 */
@Component
public class ModelGateway {

  private static final Logger log = LoggerFactory.getLogger(ModelGateway.class);

  /** Why no model was called. */
  public enum SkipReason {
    GLOBAL_DISABLED,
    TENANT_DISABLED,
    CAPABILITY_DISABLED,
    BUDGET_EXHAUSTED,
    BUDGET_RESERVE,
    RESIDENCY,
    NO_ELIGIBLE_MODEL
  }

  /** One route candidate and what happened to it. */
  public record Candidate(
      String catalogueKey, String providerId, String modelId, String decision) {}

  public sealed interface Route permits Routed, Skipped {}

  /** A model was chosen and its conservative cost reserved. */
  public record Routed(
      UUID invocationId,
      String catalogueKey,
      String providerId,
      String modelId,
      int maxOutputTokens,
      boolean nativeJsonSchema,
      boolean sendTemperature,
      String reasoningEffort,
      Duration timeout,
      List<Candidate> candidates,
      int reservedInputTokens,
      int reservedOutputTokens,
      long reservedCostMicroUsd,
      UUID tenantId)
      implements Route {}

  public record Skipped(SkipReason reason, List<Candidate> candidates) implements Route {}

  /** What a call produced. Provider failures are results, not exceptions. */
  public sealed interface CallResult permits Output, Failure {
    Duration latency();
  }

  public record Output(
      String rawText,
      String finishReason,
      int inputTokens,
      int outputTokens,
      boolean usageReported,
      String reportedModelVersion,
      String providerRequestId,
      Duration latency)
      implements CallResult {
    @Override
    public String toString() {
      return "Output[finish="
          + finishReason
          + ", in="
          + inputTokens
          + ", out="
          + outputTokens
          + "]";
    }
  }

  public enum FailureKind {
    TRANSIENT,
    REFUSED,
    PERMANENT,
    MALFORMED
  }

  public record Failure(
      FailureKind kind,
      String code,
      boolean possiblyBilled,
      Integer reportedInputTokens,
      Integer reportedOutputTokens,
      Duration latency)
      implements CallResult {}

  /** How the budget was settled for a call. */
  public record Settlement(
      String basis, int inputTokens, int outputTokens, long costMicroUsd, boolean newlyRecorded) {}

  private final AiProperties properties;
  private final ModelCatalogue catalogue;
  private final org.springframework.beans.factory.ObjectProvider<AiCredentialService> credentials;
  private final ModelProviders providers;
  private final BudgetLedger budget;
  private final CircuitBreakers circuits;

  /**
   * Permanent failures that concern the provider configuration shared by every tenant (the key, the
   * model id), and therefore open the circuit for all. Any other permanent failure (a rejected
   * request) concerns that request only.
   */
  static final java.util.Set<String> PROVIDER_WIDE_PERMANENT =
      java.util.Set.of("AUTH", "MODEL_NOT_FOUND");

  private final Clock clock;
  private final MeterRegistry meters;

  public ModelGateway(
      AiProperties properties,
      ModelCatalogue catalogue,
      ModelProviders providers,
      BudgetLedger budget,
      Clock clock,
      MeterRegistry meters,
      org.springframework.beans.factory.ObjectProvider<
              com.continuum.platform.ai.gateway.AiCredentialService>
          credentials) {
    this.credentials = credentials;
    this.properties = properties;
    this.catalogue = catalogue;
    this.providers = providers;
    this.budget = budget;
    this.circuits = new CircuitBreakers(properties.circuit());
    this.clock = clock;
    this.meters = meters;
  }

  /** Kill switches K1 (global), K2 (tenant) and K3 (capability). */
  public Optional<SkipReason> killSwitch(AiPolicy policy, AiCapability capability) {
    if (!properties.enabled()) {
      return Optional.of(SkipReason.GLOBAL_DISABLED);
    }
    if (!policy.enabled()) {
      return Optional.of(SkipReason.TENANT_DISABLED);
    }
    if (!policy.capabilityEnabled(capability)) {
      return Optional.of(SkipReason.CAPABILITY_DISABLED);
    }
    return Optional.empty();
  }

  /**
   * Chooses a model for one call and reserves its conservative cost (inside the prepare
   * transaction). Deterministic: candidates are tried in the policy's route order and every one
   * passed over is recorded with the reason (section 5.5).
   */
  public Route route(
      AiPolicy policy,
      AiCapability capability,
      int promptChars,
      Set<String> excludedProviders,
      UUID invocationId,
      Instant now,
      UUID commandId) {
    TenantContext.require();
    Optional<SkipReason> killed = killSwitch(policy, capability);
    if (killed.isPresent()) {
      skipped(killed.get());
      return new Skipped(killed.get(), List.of());
    }
    BudgetLedger.Snapshot snapshot = budget.snapshotWithinCommand(policy.budget(), now);
    if (snapshot.state() == BudgetLedger.State.EXHAUSTED) {
      skipped(SkipReason.BUDGET_EXHAUSTED);
      return new Skipped(SkipReason.BUDGET_EXHAUSTED, List.of());
    }
    if (snapshot.state() == BudgetLedger.State.NEAR_LIMIT && !capability.runsNearBudgetLimit()) {
      skipped(SkipReason.BUDGET_RESERVE);
      return new Skipped(SkipReason.BUDGET_RESERVE, List.of());
    }
    List<Candidate> candidates = new ArrayList<>();
    boolean residencyOnly = policy.residencyRegion() != null;
    boolean anyResidencyMismatch = false;
    for (String key : policy.routeFor(capability)) {
      Optional<ModelCatalogue.Entry> found = catalogue.find(key);
      if (found.isEmpty()) {
        candidates.add(new Candidate(key, null, null, "UNKNOWN_KEY"));
        continue;
      }
      ModelCatalogue.Entry e = found.get();
      String decision = eligibility(e, policy, excludedProviders, now);
      if (decision.equals("RESIDENCY")) {
        anyResidencyMismatch = true;
      }
      if (!decision.equals("ELIGIBLE")) {
        candidates.add(new Candidate(key, e.providerId(), e.modelId(), decision));
        continue;
      }
      int inputTokens = estimateInputTokens(promptChars);
      int outputTokens = e.maxOutputTokens();
      long cost = e.costMicroUsd(inputTokens, outputTokens);
      if (!budget.reserveWithinCommand(
          invocationId, inputTokens, outputTokens, cost, policy.budget(), now, commandId)) {
        // The budget is per tenant: another model would not change that. No call was made, so the
        // circuit learns nothing: a half-open circuit stays half-open.
        circuits.release(e.providerId());
        candidates.add(new Candidate(key, e.providerId(), e.modelId(), "BUDGET"));
        skipped(SkipReason.BUDGET_EXHAUSTED);
        return new Skipped(SkipReason.BUDGET_EXHAUSTED, List.copyOf(candidates));
      }
      candidates.add(new Candidate(key, e.providerId(), e.modelId(), "ROUTED"));
      return new Routed(
          invocationId,
          e.key(),
          e.providerId(),
          e.modelId(),
          e.maxOutputTokens(),
          e.nativeJsonSchema(),
          e.sendTemperature(),
          e.reasoningEffort(),
          e.requestTimeout(),
          List.copyOf(candidates),
          inputTokens,
          outputTokens,
          cost,
          com.continuum.platform.tenancy.TenantContext.require());
    }
    SkipReason reason =
        residencyOnly && anyResidencyMismatch ? SkipReason.RESIDENCY : SkipReason.NO_ELIGIBLE_MODEL;
    skipped(reason);
    return new Skipped(reason, List.copyOf(candidates));
  }

  private String eligibility(
      ModelCatalogue.Entry e, AiPolicy policy, Set<String> excluded, Instant now) {
    if (e.status() == ModelCatalogue.Status.RETIRED) {
      return "RETIRED";
    }
    if (e.status() != ModelCatalogue.Status.APPROVED && !properties.allowCandidateModels()) {
      return "NOT_APPROVED";
    }
    if (!policy.allowedProviders().contains(e.providerId())) {
      return "PROVIDER_NOT_ALLOWED";
    }
    if (policy.residencyRegion() != null && !policy.residencyRegion().equals(e.region())) {
      return "RESIDENCY";
    }
    if (providers.get(e.providerId()).isEmpty()) {
      return "PROVIDER_NOT_CONFIGURED";
    }
    if (excluded.contains(e.providerId())) {
      return "FAILED_IN_THIS_REQUEST";
    }
    if (!circuits.tryAcquire(e.providerId(), now)) {
      return "CIRCUIT_OPEN";
    }
    return "ELIGIBLE";
  }

  /** A conservative estimate: three characters per token, plus a fixed allowance. */
  static int estimateInputTokens(int promptChars) {
    return (int) Math.ceil(promptChars / 3.0) + 64;
  }

  /**
   * Calls the routed model. Runs OUTSIDE any transaction and without a tenant context; it touches
   * no database. Provider failures are returned, never thrown.
   */
  public CallResult invoke(
      Routed route,
      String systemInstructions,
      String userContent,
      JsonNode outputSchema,
      double templateTemperature) {
    if (TenantContext.isActive()) {
      throw new IllegalStateException("a model call must not run inside a tenant transaction");
    }
    ModelProvider provider =
        providers
            .get(route.providerId())
            .orElseThrow(() -> new IllegalStateException("provider not configured"));
    ProviderRequest request =
        new ProviderRequest(
            route.invocationId().toString(),
            route.modelId(),
            systemInstructions,
            userContent,
            outputSchema,
            route.nativeJsonSchema(),
            route.maxOutputTokens(),
            route.sendTemperature() ? templateTemperature : null,
            route.reasoningEffort(),
            route.timeout());
    Instant started = clock.instant();
    Timer.Sample sample = Timer.start(meters);
    try {
      // The organisation's own key for this provider, if it holds one (decrypted for this call
      // only).
      var credential =
          java.util.Optional.ofNullable(credentials.getIfAvailable())
              .flatMap(c -> c.credentialFor(route.tenantId(), route.providerId()));
      ProviderResponse r;
      try (var scope =
          com.continuum.platform.ai.provider.ProviderCallContext.open(credential.orElse(null))) {
        r = provider.generate(request);
      }
      circuits.success(route.providerId(), clock.instant());
      sample.stop(
          meters.timer(
              "continuum.ai.latency", "provider", route.providerId(), "model", route.modelId()));
      count(route, "SUCCEEDED");
      ProviderResponse.Usage u = r.usage();
      return new Output(
          r.rawText(),
          r.finishReason(),
          u == null ? 0 : u.inputTokens(),
          u == null ? 0 : u.outputTokens(),
          u != null && u.reportedByProvider(),
          r.reportedModelVersion(),
          r.providerRequestId(),
          r.latency() != null ? r.latency() : Duration.between(started, clock.instant()));
    } catch (ProviderFailure f) {
      Instant now = clock.instant();
      switch (f.kind()) {
        case TRANSIENT -> circuits.failure(route.providerId(), now, false);
        case PERMANENT -> {
          if (PROVIDER_WIDE_PERMANENT.contains(f.code())) {
            // The key or the model is shared by every tenant: open the circuit for all.
            circuits.failure(route.providerId(), now, true);
            log.error(
                "Model provider {} failed permanently ({}); its circuit is open. Check its configuration and key.",
                route.providerId(),
                f.code());
          } else {
            // The provider answered and refused this one request (D7): that says nothing about its
            // health for other requests or other tenants.
            circuits.neutral(route.providerId());
          }
        }
        default -> circuits.neutral(route.providerId());
      }
      count(route, "FAILED_" + f.kind().name());
      ProviderResponse.Usage u = f.reportedUsage();
      return new Failure(
          FailureKind.valueOf(f.kind().name()),
          f.code(),
          f.billing() == ProviderFailure.Billing.POSSIBLY_BILLED,
          u == null ? null : u.inputTokens(),
          u == null ? null : u.outputTokens(),
          Duration.between(started, now));
    } catch (RuntimeException e) {
      // An adapter defect: treated as a transient failure that may have been billed.
      circuits.failure(route.providerId(), clock.instant(), false);
      count(route, "FAILED_INTERNAL");
      log.error(
          "Model provider adapter {} failed unexpectedly: {}",
          route.providerId(),
          e.getClass().getSimpleName());
      return new Failure(
          FailureKind.TRANSIENT,
          "ADAPTER_ERROR",
          true,
          null,
          null,
          Duration.between(started, clock.instant()));
    }
  }

  /**
   * Settles the reservation of a finished call (inside the completion transaction). Idempotent: the
   * first terminal entry wins.
   */
  public Settlement settle(Routed route, CallResult result, Instant now, UUID commandId) {
    ModelCatalogue.Entry e = catalogue.find(route.catalogueKey()).orElse(null);
    if (result instanceof Output o) {
      // Without reported usage, both sides are charged at their reservation (the conservative
      // input estimate and the model's maximum output): never less than the call could have cost
      // (reviewer finding D8; it used to charge one output token).
      int in = o.usageReported() ? o.inputTokens() : route.reservedInputTokens();
      int out = o.usageReported() ? o.outputTokens() : route.reservedOutputTokens();
      long cost = e == null ? route.reservedCostMicroUsd() : e.costMicroUsd(in, out);
      BudgetLedger.SettleBasis basis =
          o.usageReported() ? BudgetLedger.SettleBasis.REPORTED : BudgetLedger.SettleBasis.ESTIMATE;
      boolean fresh =
          budget.settleWithinCommand(route.invocationId(), in, out, cost, basis, now, commandId);
      record(route, in, out, cost);
      return new Settlement(basis.name(), in, out, cost, fresh);
    }
    Failure f = (Failure) result;
    if (!f.possiblyBilled()) {
      boolean fresh = budget.releaseWithinCommand(route.invocationId(), now, commandId);
      return new Settlement("NOT_BILLED", 0, 0, 0, fresh);
    }
    if (f.reportedInputTokens() != null) {
      int in = f.reportedInputTokens();
      int out = f.reportedOutputTokens() == null ? 0 : f.reportedOutputTokens();
      long cost = e == null ? route.reservedCostMicroUsd() : e.costMicroUsd(in, out);
      boolean fresh =
          budget.settleWithinCommand(
              route.invocationId(),
              in,
              out,
              cost,
              BudgetLedger.SettleBasis.REPORTED,
              now,
              commandId);
      record(route, in, out, cost);
      return new Settlement("REPORTED", in, out, cost, fresh);
    }
    return settleConservatively(
        route.invocationId(),
        route.reservedInputTokens(),
        route.reservedOutputTokens(),
        route.reservedCostMicroUsd(),
        now,
        commandId);
  }

  /**
   * Charges an invocation whose outcome cannot be established (a crash, a lost response) at its
   * full reservation. The provider may have charged for it; it is never assumed free.
   */
  public Settlement settleUnknown(UUID invocationId, Instant now, UUID commandId) {
    var r = budget.reservationWithinCommand(invocationId);
    if (r.isEmpty()) {
      return new Settlement("NONE", 0, 0, 0, false);
    }
    return settleConservatively(
        invocationId,
        r.get().inputTokens(),
        r.get().outputTokens(),
        r.get().costMicroUsd(),
        now,
        commandId);
  }

  private Settlement settleConservatively(
      UUID invocationId, int in, int out, long cost, Instant now, UUID commandId) {
    boolean fresh = budget.settleAtReservationWithinCommand(invocationId, now, commandId);
    meters.counter("continuum.ai.budget.conservative.charges").increment();
    return new Settlement(
        BudgetLedger.SettleBasis.ESTIMATED_CONSERVATIVE.name(), in, out, cost, fresh);
  }

  /** Provider health as the router sees it (for the AI settings page and metrics). */
  public String circuitState(String providerId) {
    return circuits.state(providerId, clock.instant()).name();
  }

  /** Test support: forget provider health. */
  public void resetCircuits() {
    circuits.reset();
  }

  public Set<String> configuredProviders() {
    return providers.ids();
  }

  private void count(Routed route, String outcome) {
    meters
        .counter(
            "continuum.ai.invocations",
            "provider",
            route.providerId(),
            "model",
            route.modelId(),
            "outcome",
            outcome,
            "tenant",
            String.valueOf(route.tenantId()))
        .increment();
  }

  private void record(Routed route, int in, int out, long cost) {
    meters.counter("continuum.ai.tokens", "direction", "input").increment(in);
    meters.counter("continuum.ai.tokens", "direction", "output").increment(out);
    meters
        .counter(
            "continuum.ai.cost.micro.usd",
            "provider",
            route.providerId(),
            "tenant",
            String.valueOf(route.tenantId()))
        .increment(cost);
  }

  private void skipped(SkipReason reason) {
    meters.counter("continuum.ai.skipped", "reason", reason.name()).increment();
  }
}
