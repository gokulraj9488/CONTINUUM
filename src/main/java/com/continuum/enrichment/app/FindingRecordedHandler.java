package com.continuum.enrichment.app;

import com.continuum.enrichment.persistence.EnrichmentRepository;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.ai.AiCapability;
import com.continuum.platform.ai.gateway.ModelGateway;
import com.continuum.platform.ai.policy.AiPolicy;
import com.continuum.platform.ai.policy.AiPolicyService;
import com.continuum.platform.ai.policy.BudgetLedger;
import com.continuum.platform.authz.Action;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.outbox.OutboxEvent;
import com.continuum.platform.outbox.OutboxHandler;
import com.continuum.platform.outbox.OutboxPublisher;
import com.continuum.platform.time.TimeSupport;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Decides which automatic capabilities run for a recorded finding version (section 8.1), as the AI
 * actor. It only writes enrichment requests and publishes invoke events: it calls no model, and the
 * finding's own transaction never waited for it.
 *
 * <ul>
 *   <li>Only an {@code OPEN_ASSESSED} version is enriched, at most once per episode (a finding id),
 *       unless its bindings changed or the earlier enrichment is potentially outdated (a cited fact
 *       was superseded). Re-observed evidence that only adds a version therefore does not re-run
 *       AI.
 *   <li>With AI off for the installation (K1) or the tenant (K2) nothing is recorded per finding:
 *       the enrichment API reports the switch instead. A disabled capability (K3) or a budget skip
 *       leaves a visible request status.
 * </ul>
 */
@Component
public class FindingRecordedHandler implements OutboxHandler {

  private final EnrichmentRepository repository;
  private final AiPolicyService policies;
  private final ModelGateway gateway;
  private final BudgetLedger budget;
  private final StalenessService staleness;
  private final OutboxPublisher outbox;
  private final JsonMapper json;
  private final Clock clock;

  public FindingRecordedHandler(
      EnrichmentRepository repository,
      AiPolicyService policies,
      ModelGateway gateway,
      BudgetLedger budget,
      StalenessService staleness,
      OutboxPublisher outbox,
      JsonMapper json,
      Clock clock) {
    this.repository = repository;
    this.policies = policies;
    this.gateway = gateway;
    this.budget = budget;
    this.staleness = staleness;
    this.outbox = outbox;
    this.json = json;
    this.clock = clock;
  }

  @Override
  public String consumer() {
    return "enrichment.trigger";
  }

  @Override
  public String eventType() {
    return EnrichmentStates.EVENT_FINDING_RECORDED;
  }

  @Override
  public String commandType() {
    return "enrichment.finding.trigger";
  }

  @Override
  public Action requiredAction() {
    return Action.ENRICHMENT_SYSTEM;
  }

  @Override
  public String actorSubject() {
    return EnrichmentStates.AI_SUBJECT;
  }

  @Override
  public void handle(OutboxEvent event, CommandScope scope) {
    throw new UnsupportedOperationException("needs the command context");
  }

  @Override
  public void handle(OutboxEvent event, CommandScope scope, CommandContext ctx) {
    JsonNode p = json.readTree(event.payloadJson());
    UUID findingId = UUID.fromString(p.path("findingId").asString());
    int version = p.path("version").asInt();
    String assessment = p.path("assessment").asString("");
    String bindingsHash = p.path("bindingsHash").asString("");
    scope.detail("findingId", findingId);
    scope.detail("findingVersion", version);
    if (!"OPEN_ASSESSED".equals(assessment)) {
      scope.detail("skipped", "NOT_OPEN_ASSESSED");
      return;
    }
    AiPolicy policy = policies.currentWithinCommand().policy();
    Optional<ModelGateway.SkipReason> off =
        gateway
            .killSwitch(policy, AiCapability.CONSEQUENCE_ANALYSIS)
            .filter(r -> r != ModelGateway.SkipReason.CAPABILITY_DISABLED);
    if (off.isPresent()) {
      scope.detail("skipped", off.get().name());
      return;
    }
    repository.lockSubject(findingId);
    Instant now = TimeSupport.now(clock);
    BudgetLedger.Snapshot snapshot = budget.snapshotWithinCommand(policy.budget(), now);
    List<String> queued = new ArrayList<>();
    Map<String, String> skipped = new LinkedHashMap<>();
    for (AiCapability capability : AiCapability.values()) {
      if (!capability.automatic()) {
        continue;
      }
      Optional<String> reason = alreadyEnriched(ctx, findingId, capability, bindingsHash);
      if (reason.isPresent()) {
        skipped.put(capability.name(), reason.get());
        continue;
      }
      UUID requestId = UUID.randomUUID();
      boolean created =
          repository.insertRequest(
              new EnrichmentRepository.RequestRow(
                  requestId,
                  "FINDING",
                  findingId,
                  version,
                  capability.name(),
                  "AUTOMATIC",
                  bindingsHash,
                  ctx.actor().id(),
                  now,
                  event.correlationId()),
              scope.commandId());
      if (!created) {
        skipped.put(capability.name(), "DUPLICATE");
        continue;
      }
      String state;
      String why = null;
      Optional<ModelGateway.SkipReason> k = gateway.killSwitch(policy, capability);
      if (k.isPresent()) {
        state = EnrichmentStates.SKIPPED_DISABLED;
        why = k.get().name();
      } else if (snapshot.state() == BudgetLedger.State.EXHAUSTED) {
        state = EnrichmentStates.SKIPPED_BUDGET;
        why = "BUDGET_EXHAUSTED";
      } else if (snapshot.state() == BudgetLedger.State.NEAR_LIMIT
          && !capability.runsNearBudgetLimit()) {
        state = EnrichmentStates.SKIPPED_BUDGET_RESERVE;
        why = "BUDGET_NEAR_LIMIT";
      } else {
        state = EnrichmentStates.QUEUED;
      }
      repository.appendState(requestId, state, why, null, now, scope.commandId());
      if (state.equals(EnrichmentStates.QUEUED)) {
        publishInvoke(event.correlationId(), requestId, now);
        queued.add(capability.name());
      } else {
        skipped.put(capability.name(), why);
      }
    }
    scope.detail("queued", queued);
    scope.detail("skipped", skipped);
  }

  /**
   * Why the capability need not run again for this episode: an earlier automatic request with the
   * same bindings exists and is in progress, completed and not potentially outdated, or ended in
   * any other way (skipped, rejected or failed after its own retries). A new version with unchanged
   * bindings never re-runs AI by itself (section 8.1; no automatic back-fill, section 11): a person
   * can always re-request. Only changed bindings or a potentially outdated enrichment run it again.
   */
  private Optional<String> alreadyEnriched(
      CommandContext ctx, UUID findingId, AiCapability capability, String bindingsHash) {
    for (EnrichmentRepository.RequestRow r :
        repository.requestsOfSubject("FINDING", findingId, 50)) {
      if (!r.capability().equals(capability.name()) || !"AUTOMATIC".equals(r.origin())) {
        continue;
      }
      if (!bindingsHash.equals(r.bindingsHash())) {
        return Optional.empty();
      }
      String state =
          repository
              .latestState(r.requestId())
              .map(EnrichmentRepository.StateRow::state)
              .orElse("");
      if (EnrichmentStates.IN_PROGRESS.contains(state)) {
        return Optional.of("IN_PROGRESS");
      }
      if (state.equals(EnrichmentStates.COMPLETED_NO_CASES)) {
        return Optional.of("ALREADY_ENRICHED");
      }
      if (state.equals(EnrichmentStates.COMPLETED)) {
        boolean outdated =
            repository
                .enrichmentOfRequest(r.requestId())
                .map(e -> staleness.citedFactsSuperseded(ctx, e))
                .orElse(false);
        return outdated ? Optional.empty() : Optional.of("ALREADY_ENRICHED");
      }
      return Optional.of("ALREADY_ATTEMPTED");
    }
    return Optional.empty();
  }

  private void publishInvoke(String correlationId, UUID requestId, Instant now) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("requestId", requestId.toString());
    payload.put("round", 0);
    payload.put("excluded", List.of());
    payload.put("transientInRound", false);
    payload.put("firstAttemptAt", now.toString());
    outbox.publish(
        correlationId,
        "enrichment_request",
        requestId.toString(),
        EnrichmentStates.EVENT_INVOKE,
        "enrichment:" + requestId,
        payload,
        null);
  }
}
