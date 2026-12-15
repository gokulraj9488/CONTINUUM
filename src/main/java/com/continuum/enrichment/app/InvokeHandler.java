package com.continuum.enrichment.app;

import com.continuum.enrichment.domain.AliasKind;
import com.continuum.enrichment.domain.AliasMap;
import com.continuum.enrichment.domain.Canonical;
import com.continuum.enrichment.domain.CapabilityContract;
import com.continuum.enrichment.domain.CitationValidator;
import com.continuum.enrichment.domain.OutputSchemaValidator;
import com.continuum.enrichment.persistence.EnrichmentRepository;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.ai.AiCapability;
import com.continuum.platform.ai.AiProperties;
import com.continuum.platform.ai.gateway.ModelGateway;
import com.continuum.platform.ai.policy.AiPolicy;
import com.continuum.platform.ai.policy.AiPolicyService;
import com.continuum.platform.authz.Action;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.outbox.OutboxEvent;
import com.continuum.platform.outbox.OutboxPublisher;
import com.continuum.platform.outbox.TwoPhaseOutboxHandler;
import com.continuum.platform.time.TimeSupport;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Runs one enrichment request through the model, in three steps (D5-01): prepare inside a short
 * tenant transaction, call the provider with no transaction and no connection held, complete inside
 * a new short transaction. Every step runs as the AI actor and is one audited command.
 *
 * <p>Ownership: each provider attempt is an invocation row with a lease token. A delivery that
 * finds an earlier invocation without a result knows that attempt can no longer complete (its
 * worker crashed or failed, or its lease expired): it closes it as {@code OUTCOME_UNKNOWN}, charges
 * its reservation in full (the provider may have billed it) and marks the next attempt as carrying
 * duplicate-call risk. A late completion of a closed attempt is discarded; its usage never reduces
 * the conservative charge.
 *
 * <p>Failures: the next provider of the route is tried at once (fallback); when every provider of a
 * round failed transiently, the whole route is retried at the configured offsets from the first
 * attempt (1, 3 and 6 minutes by default); rejected output is tried once on each other provider and
 * never repaired. The kill switches are checked again before anything is persisted.
 */
@Component
public class InvokeHandler
    implements TwoPhaseOutboxHandler<InvokeHandler.Prepared, ModelGateway.CallResult> {

  /**
   * Everything the call and completion steps need. Holds no connection and no tenant data access.
   */
  public record Prepared(
      UUID requestId,
      UUID invocationId,
      UUID packageId,
      AiCapability capability,
      ModelGateway.Routed route,
      PromptRenderer.Rendered rendered,
      EnrichmentTemplates.Template template,
      int round,
      List<String> excluded,
      boolean transientInRound,
      Instant firstAttemptAt,
      Instant subjectRecordedAt) {}

  private final EnrichmentRepository repository;
  private final ContextPackager packager;
  private final EnrichmentTemplates templates;
  private final ModelGateway gateway;
  private final AiPolicyService policies;
  private final AiProperties properties;
  private final OutboxPublisher outbox;
  private final JsonMapper json;
  private final Clock clock;
  private final MeterRegistry meters;

  public InvokeHandler(
      EnrichmentRepository repository,
      ContextPackager packager,
      EnrichmentTemplates templates,
      ModelGateway gateway,
      AiPolicyService policies,
      AiProperties properties,
      OutboxPublisher outbox,
      JsonMapper json,
      Clock clock,
      MeterRegistry meters) {
    this.repository = repository;
    this.packager = packager;
    this.templates = templates;
    this.gateway = gateway;
    this.policies = policies;
    this.properties = properties;
    this.outbox = outbox;
    this.json = json;
    this.clock = clock;
    this.meters = meters;
  }

  @Override
  public String consumer() {
    return "enrichment.invoke";
  }

  @Override
  public String eventType() {
    return EnrichmentStates.EVENT_INVOKE;
  }

  @Override
  public String commandType() {
    return "enrichment.invoke.prepare";
  }

  @Override
  public String completeCommandType() {
    return "enrichment.invoke.complete";
  }

  @Override
  public Action requiredAction() {
    return Action.ENRICHMENT_SYSTEM;
  }

  @Override
  public String actorSubject() {
    return EnrichmentStates.AI_SUBJECT;
  }

  // =================================================================== prepare (transaction A)

  @Override
  public Optional<Prepared> prepare(OutboxEvent event, CommandScope scope, CommandContext ctx) {
    JsonNode p = json.readTree(event.payloadJson());
    UUID requestId = UUID.fromString(p.path("requestId").asString());
    int round = p.path("round").asInt(0);
    List<String> excluded = new ArrayList<>();
    p.path("excluded").forEach(x -> excluded.add(x.asString("")));
    boolean transientInRound = p.path("transientInRound").asBoolean(false);
    String lastOutcome = p.path("lastOutcome").asString(null);
    Instant now = TimeSupport.now(clock);
    Instant firstAttemptAt =
        p.hasNonNull("firstAttemptAt") ? Instant.parse(p.path("firstAttemptAt").asString()) : now;
    scope.detail("requestId", requestId);
    scope.detail("round", round);

    repository.lockRequest(requestId);
    Optional<EnrichmentRepository.RequestRow> found = repository.findRequest(requestId);
    if (found.isEmpty()) {
      scope.detail("skipped", "REQUEST_NOT_FOUND");
      return Optional.empty();
    }
    EnrichmentRepository.RequestRow request = found.get();
    AiCapability capability = AiCapability.valueOf(request.capability());
    scope.detail("capability", capability.name());
    String current =
        repository.latestState(requestId).map(EnrichmentRepository.StateRow::state).orElse("");
    if (EnrichmentStates.terminal(current)) {
      scope.detail("skipped", "ALREADY_FINISHED");
      return Optional.empty();
    }

    // Attempts that can no longer complete are closed conservatively before anything else.
    boolean duplicateRisk = false;
    List<EnrichmentRepository.InvocationRow> invocations = repository.invocations(requestId);
    for (EnrichmentRepository.InvocationRow inv : invocations) {
      if (repository.result(inv.invocationId()).isPresent()) {
        continue;
      }
      boolean sameEventEarlierDelivery =
          event.id().equals(inv.outboxEventId())
              && inv.outboxDelivery() != null
              && inv.outboxDelivery() < event.attempts();
      if (sameEventEarlierDelivery || !now.isBefore(inv.leaseExpiresAt())) {
        closeUnknown(inv, now, scope);
        duplicateRisk = true;
      } else {
        // A live lease held by another delivery: look again when it expires.
        scope.detail("deferred", "LEASE_HELD");
        publish(
            event.correlationId(),
            requestId,
            round,
            excluded,
            transientInRound,
            lastOutcome,
            firstAttemptAt,
            inv.leaseExpiresAt());
        return Optional.empty();
      }
    }

    AiPolicy policy = policies.currentWithinCommand().policy();
    Optional<ModelGateway.SkipReason> killed = gateway.killSwitch(policy, capability);
    if (killed.isPresent()) {
      finish(requestId, EnrichmentStates.SKIPPED_DISABLED, killed.get().name(), null, now, scope);
      return Optional.empty();
    }
    EnrichmentTemplates.Template template;
    try {
      template = templates.resolve(capability, policy.templateVersions().get(capability));
    } catch (IllegalStateException e) {
      finish(
          requestId,
          EnrichmentStates.SKIPPED_POLICY,
          "TEMPLATE_VERSION_NOT_FOUND",
          null,
          now,
          scope);
      return Optional.empty();
    }

    EnrichmentRepository.PackageRow pkg = repository.packageOfRequest(requestId).orElse(null);
    Instant subjectRecordedAt = request.requestedAt();
    if (pkg == null) {
      ContextPackager.Built built =
          switch (request.subjectKind()) {
            case "INVESTIGATION" ->
                packager.buildForInvestigation(ctx, capability, request.subjectId(), policy, now);
            case "FINDING" ->
                packager.buildForFinding(
                    ctx, capability, request.subjectId(), request.subjectVersion(), policy, now);
            default ->
                packager.buildForExplainedSubject(
                    ctx, request.subjectKind(), request.subjectId(), capability, policy, now);
          };
      subjectRecordedAt = built.subjectRecordedAt();
      switch (built.status()) {
        case NO_CASES -> {
          finish(
              requestId, EnrichmentStates.COMPLETED_NO_CASES, "NO_SIMILAR_CASES", null, now, scope);
          return Optional.empty();
        }
        case NO_SCOPE_CANDIDATES -> {
          finish(
              requestId,
              EnrichmentStates.COMPLETED_NO_CASES,
              "NO_SCOPE_CANDIDATES",
              null,
              now,
              scope);
          return Optional.empty();
        }
        case PRIVACY_CHECK_FAILED -> {
          finish(requestId, EnrichmentStates.FAILED, "PACKAGE_PRIVACY_CHECK", null, now, scope);
          return Optional.empty();
        }
        case PACKAGE_TOO_LARGE -> {
          finish(requestId, EnrichmentStates.FAILED, "PACKAGE_TOO_LARGE", null, now, scope);
          return Optional.empty();
        }
        default -> {
          // READY
        }
      }
      pkg =
          new EnrichmentRepository.PackageRow(
              UUID.randomUUID(),
              requestId,
              ContextPackager.SCHEMA_VERSION,
              ContextPackager.RETRIEVAL_VERSION,
              built.builtAt(),
              built.builtAt(),
              built.builtAt(),
              built.canonical(),
              json.writeValueAsString(built.aliases().toJson(json)),
              json.writeValueAsString(built.redactionReport()),
              json.writeValueAsString(built.truncation()),
              built.sha256(),
              built.sizeChars());
      repository.insertPackage(pkg, scope.commandId());
    }
    scope.detail("packageId", pkg.packageId());
    scope.detail("packageSha256", pkg.contentSha256());

    int attempt = invocations.size() + 1;
    if (attempt > EnrichmentStates.MAX_ATTEMPTS) {
      finish(requestId, EnrichmentStates.FAILED, "ATTEMPTS_EXHAUSTED", null, now, scope);
      return Optional.empty();
    }
    PromptRenderer.Rendered rendered = PromptRenderer.render(template, pkg.modelViewJson());
    UUID invocationId = UUID.randomUUID();
    ModelGateway.Route route =
        gateway.route(
            policy,
            capability,
            rendered.chars(),
            Set.copyOf(excluded),
            invocationId,
            now,
            scope.commandId());
    if (route instanceof ModelGateway.Skipped skipped) {
      onSkipped(
          event,
          requestId,
          round,
          excluded,
          transientInRound,
          lastOutcome,
          firstAttemptAt,
          skipped,
          now,
          scope);
      return Optional.empty();
    }
    ModelGateway.Routed routed = (ModelGateway.Routed) route;
    ObjectNode routing = json.createObjectNode();
    ArrayNode candidates = routing.putArray("candidates");
    for (ModelGateway.Candidate c : routed.candidates()) {
      ObjectNode o = candidates.addObject();
      o.put("catalogueKey", c.catalogueKey());
      if (c.providerId() != null) {
        o.put("provider", c.providerId());
        o.put("model", c.modelId());
      }
      o.put("decision", c.decision());
    }
    routing.put("round", round);
    ArrayNode ex = routing.putArray("excludedProviders");
    excluded.forEach(ex::add);
    ObjectNode parameters = json.createObjectNode();
    parameters.put("maxOutputTokens", routed.maxOutputTokens());
    if (routed.sendTemperature()) {
      parameters.put("temperature", template.temperature());
    }
    if (routed.reasoningEffort() != null) {
      parameters.put("reasoningEffort", routed.reasoningEffort());
    }
    parameters.put("timeoutMs", routed.timeout().toMillis());
    parameters.put("nativeJsonSchema", routed.nativeJsonSchema());
    parameters.put("reservedInputTokens", routed.reservedInputTokens());
    parameters.put("reservedOutputTokens", routed.reservedOutputTokens());
    parameters.put("reservedCostMicroUsd", routed.reservedCostMicroUsd());
    repository.insertInvocation(
        new EnrichmentRepository.InvocationRow(
            invocationId,
            requestId,
            pkg.packageId(),
            attempt,
            round,
            routed.providerId(),
            routed.catalogueKey(),
            routed.modelId(),
            template.id(),
            template.version(),
            template.sha256(),
            rendered.sha256(),
            json.writeValueAsString(routing),
            json.writeValueAsString(parameters),
            UUID.randomUUID(),
            now.plus(routed.timeout()).plus(properties.leaseMargin()),
            event.id(),
            event.attempts(),
            duplicateRisk,
            now),
        scope.commandId());
    repository.appendState(
        requestId, EnrichmentStates.RUNNING, null, invocationId, now, scope.commandId());
    scope.detail("invocationId", invocationId);
    scope.detail("attempt", attempt);
    scope.detail("catalogueKey", routed.catalogueKey());
    scope.detail("provider", routed.providerId());
    scope.detail("model", routed.modelId());
    scope.detail("templateVersion", template.version());
    scope.detail("reservedTokens", routed.reservedInputTokens() + routed.reservedOutputTokens());
    scope.detail("duplicateCallRisk", duplicateRisk);
    return Optional.of(
        new Prepared(
            requestId,
            invocationId,
            pkg.packageId(),
            capability,
            routed,
            rendered,
            template,
            round,
            List.copyOf(excluded),
            transientInRound,
            firstAttemptAt,
            subjectRecordedAt));
  }

  /**
   * The invoke event was parked as DEAD (every delivery failed, for example on a database error in
   * prepare or complete). Without this the request would stay QUEUED or RUNNING forever, block a
   * new request for the same subject and capability, and keep its budget reservation open.
   * Unfinished attempts are closed as OUTCOME_UNKNOWN (charged in full, as the provider may have
   * billed them) and the request becomes FAILED with reason DELIVERY_FAILED. Idempotent.
   */
  @Override
  public void onDead(OutboxEvent event, CommandScope scope, CommandContext ctx) {
    JsonNode p = json.readTree(event.payloadJson());
    if (!p.hasNonNull("requestId")) {
      return;
    }
    UUID requestId = UUID.fromString(p.path("requestId").asString());
    scope.detail("requestId", requestId);
    repository.lockRequest(requestId);
    if (repository.findRequest(requestId).isEmpty()) {
      scope.detail("skipped", "REQUEST_NOT_FOUND");
      return;
    }
    String current =
        repository.latestState(requestId).map(EnrichmentRepository.StateRow::state).orElse("");
    if (EnrichmentStates.terminal(current)) {
      scope.detail("skipped", "ALREADY_FINISHED");
      return;
    }
    Instant now = TimeSupport.now(clock);
    for (EnrichmentRepository.InvocationRow inv : repository.invocations(requestId)) {
      if (repository.result(inv.invocationId()).isEmpty()) {
        closeUnknown(inv, now, scope);
      }
    }
    finish(requestId, EnrichmentStates.FAILED, "DELIVERY_FAILED", null, now, scope);
  }

  private void closeUnknown(
      EnrichmentRepository.InvocationRow inv, Instant now, CommandScope scope) {
    ModelGateway.Settlement s = gateway.settleUnknown(inv.invocationId(), now, scope.commandId());
    repository.insertResult(
        new EnrichmentRepository.ResultRow(
            inv.invocationId(),
            "OUTCOME_UNKNOWN",
            "UNKNOWN",
            "ATTEMPT_DID_NOT_COMPLETE",
            null,
            null,
            null,
            null,
            null,
            s.inputTokens(),
            s.outputTokens(),
            "ESTIMATED_CONSERVATIVE",
            s.costMicroUsd(),
            null,
            null,
            now),
        scope.commandId());
    meters.counter("continuum.ai.outcome.unknown").increment();
    scope.detail("closedUnknownInvocation", inv.invocationId());
  }

  private void onSkipped(
      OutboxEvent event,
      UUID requestId,
      int round,
      List<String> excluded,
      boolean transientInRound,
      String lastOutcome,
      Instant firstAttemptAt,
      ModelGateway.Skipped skipped,
      Instant now,
      CommandScope scope) {
    switch (skipped.reason()) {
      case GLOBAL_DISABLED, TENANT_DISABLED, CAPABILITY_DISABLED ->
          finish(
              requestId,
              EnrichmentStates.SKIPPED_DISABLED,
              skipped.reason().name(),
              null,
              now,
              scope);
      case BUDGET_EXHAUSTED ->
          finish(requestId, EnrichmentStates.SKIPPED_BUDGET, "BUDGET_EXHAUSTED", null, now, scope);
      case BUDGET_RESERVE ->
          finish(
              requestId,
              EnrichmentStates.SKIPPED_BUDGET_RESERVE,
              "BUDGET_NEAR_LIMIT",
              null,
              now,
              scope);
      case RESIDENCY ->
          finish(requestId, EnrichmentStates.SKIPPED_POLICY, "RESIDENCY", null, now, scope);
      default -> {
        boolean circuitOpen =
            skipped.candidates().stream().anyMatch(c -> "CIRCUIT_OPEN".equals(c.decision()));
        if (excluded.isEmpty() && !circuitOpen) {
          finish(requestId, EnrichmentStates.SKIPPED_POLICY, "NO_ELIGIBLE_MODEL", null, now, scope);
          return;
        }
        List<Duration> offsets = properties.retryOffsets();
        if ((transientInRound || circuitOpen) && round < offsets.size()) {
          Instant at = firstAttemptAt.plus(offsets.get(round));
          if (at.isBefore(now)) {
            at = now;
          }
          publish(
              event.correlationId(),
              requestId,
              round + 1,
              List.of(),
              false,
              lastOutcome,
              firstAttemptAt,
              at);
          repository.appendState(
              requestId,
              EnrichmentStates.RETRY_SCHEDULED,
              lastOutcome != null ? lastOutcome : "CIRCUIT_OPEN",
              null,
              now,
              scope.commandId());
          scope.detail("retryAt", at.toString());
          return;
        }
        String reason = lastOutcome != null ? lastOutcome : "NO_ELIGIBLE_MODEL";
        String state =
            reason.startsWith("REJECTED") || reason.equals("MALFORMED") || reason.equals("REFUSED")
                ? EnrichmentStates.REJECTED
                : EnrichmentStates.FAILED;
        finish(requestId, state, reason, null, now, scope);
      }
    }
  }

  // =================================================================== call (no transaction)

  @Override
  public ModelGateway.CallResult call(Prepared prepared) {
    return gateway.invoke(
        prepared.route(),
        prepared.rendered().systemInstructions(),
        prepared.rendered().userContent(),
        prepared.template().outputSchema(),
        prepared.template().temperature());
  }

  // =================================================================== complete (transaction B)

  @Override
  public void complete(
      OutboxEvent event,
      Prepared prepared,
      ModelGateway.CallResult result,
      CommandScope scope,
      CommandContext ctx) {
    Instant now = TimeSupport.now(clock);
    UUID requestId = prepared.requestId();
    UUID invocationId = prepared.invocationId();
    scope.detail("requestId", requestId);
    scope.detail("invocationId", invocationId);
    repository.lockRequest(requestId);

    // Ownership: an attempt closed by another delivery (as OUTCOME_UNKNOWN) stays closed.
    if (repository.result(invocationId).isPresent()) {
      scope.detail("lateCompletion", true);
      meters.counter("continuum.ai.late.completions").increment();
      return;
    }
    ModelGateway.Settlement settlement =
        gateway.settle(prepared.route(), result, now, scope.commandId());
    scope.detail("settledTokens", settlement.inputTokens() + settlement.outputTokens());
    scope.detail("settledCostMicroUsd", settlement.costMicroUsd());
    scope.detail("settleBasis", settlement.basis());

    // Kill switches again: a response that arrives after AI was switched off is never shown.
    AiPolicy policy = policies.currentWithinCommand().policy();
    Optional<ModelGateway.SkipReason> killed = gateway.killSwitch(policy, prepared.capability());
    if (killed.isPresent()) {
      String sha =
          result instanceof ModelGateway.Output o && o.rawText() != null
              ? Canonical.sha256(o.rawText())
              : null;
      insertResult(
          prepared, result, "DISCARDED_KILLED", null, null, sha, null, settlement, now, scope);
      finish(
          requestId,
          EnrichmentStates.DISCARDED_KILLED,
          killed.get().name(),
          invocationId,
          now,
          scope);
      return;
    }

    if (result instanceof ModelGateway.Failure f) {
      String outcome =
          switch (f.kind()) {
            case TRANSIENT -> "FAILED_TRANSIENT";
            case REFUSED -> "REFUSED";
            case PERMANENT -> "FAILED_PERMANENT";
            case MALFORMED -> "MALFORMED";
          };
      insertResult(prepared, result, outcome, f.code(), null, null, null, settlement, now, scope);
      scope.detail("outcome", outcome);
      scope.detail("failureCode", f.code());
      fallback(
          event, prepared, outcome, f.kind() == ModelGateway.FailureKind.TRANSIENT, now, scope);
      return;
    }

    ModelGateway.Output output = (ModelGateway.Output) result;
    String rawSha = Canonical.sha256(output.rawText() == null ? "" : output.rawText());
    CapabilityContract contract = CapabilityContract.of(prepared.capability());
    ObjectNode report = json.createObjectNode();
    JsonNode parsed;
    try {
      parsed = OutputSchemaValidator.parse(output.rawText());
    } catch (OutputSchemaValidator.Unparseable e) {
      report.put("parseError", e.code());
      insertResult(
          prepared,
          result,
          "REJECTED_UNPARSEABLE",
          null,
          output.rawText(),
          rawSha,
          report,
          settlement,
          now,
          scope);
      scope.detail("outcome", "REJECTED_UNPARSEABLE");
      count("REJECTED_UNPARSEABLE");
      fallback(event, prepared, "REJECTED_UNPARSEABLE", false, now, scope);
      return;
    }
    List<String> schemaErrors = OutputSchemaValidator.validate(contract, parsed);
    if (!schemaErrors.isEmpty()) {
      ArrayNode errs = report.putArray("schemaErrors");
      schemaErrors.stream().limit(50).forEach(errs::add);
      insertResult(
          prepared,
          result,
          "REJECTED_SCHEMA",
          null,
          output.rawText(),
          rawSha,
          report,
          settlement,
          now,
          scope);
      scope.detail("outcome", "REJECTED_SCHEMA");
      count("REJECTED_SCHEMA");
      fallback(event, prepared, "REJECTED_SCHEMA", false, now, scope);
      return;
    }
    EnrichmentRepository.PackageRow pkg =
        repository.findPackage(prepared.packageId()).orElseThrow();
    AliasMap aliases = AliasMap.fromJson(json.readTree(pkg.aliasMapJson()));
    java.util.Set<String> subjectAliases = new java.util.HashSet<>();
    repository
        .findRequest(prepared.requestId())
        .flatMap(r -> aliases.existing(AliasKind.N, r.subjectId()))
        .ifPresent(subjectAliases::add);
    CitationValidator.Result v =
        CitationValidator.validate(contract, parsed, aliases, json, subjectAliases);
    report(report, v);
    for (CitationValidator.Verdict verdict : v.verdicts()) {
      meters
          .counter(
              "continuum.ai.statements",
              "kind",
              verdict.kind(),
              "result",
              verdict.valid() ? "VALID" : "REJECTED")
          .increment();
      for (CitationValidator.Reason r : verdict.reasons()) {
        meters.counter("continuum.ai.citation.rejected", "reason", r.name()).increment();
      }
    }
    scope.detail("statementsTotal", v.statementsTotal());
    scope.detail("statementsValid", v.statementsValid());
    scope.detail("rejectedByReason", new java.util.TreeMap<>(v.rejectedByReason()));
    if (v.outcome() != CitationValidator.Outcome.ACCEPTED) {
      insertResult(
          prepared,
          result,
          v.outcome().name(),
          null,
          output.rawText(),
          rawSha,
          report,
          settlement,
          now,
          scope);
      scope.detail("outcome", v.outcome().name());
      count(v.outcome().name());
      fallback(event, prepared, v.outcome().name(), false, now, scope);
      return;
    }
    insertResult(
        prepared,
        result,
        "ACCEPTED",
        null,
        output.rawText(),
        rawSha,
        report,
        settlement,
        now,
        scope);
    EnrichmentRepository.RequestRow request = repository.findRequest(requestId).orElseThrow();
    ObjectNode content = v.accepted();
    content.set("resolved", resolved(content, aliases));
    UUID enrichmentId = UUID.randomUUID();
    repository.insertEnrichment(
        new EnrichmentRepository.EnrichmentRow(
            enrichmentId,
            invocationId,
            requestId,
            prepared.packageId(),
            request.subjectKind(),
            request.subjectId(),
            request.subjectVersion(),
            prepared.capability().name(),
            json.writeValueAsString(content),
            v.statementsTotal(),
            v.statementsValid(),
            v.validClaims(),
            v.validHypotheses(),
            v.statementsRejected(),
            now),
        scope.commandId());
    finish(requestId, EnrichmentStates.COMPLETED, null, invocationId, now, scope);
    scope.detail("outcome", "ACCEPTED");
    scope.detail("enrichmentId", enrichmentId);
    count("ACCEPTED");
    if (prepared.subjectRecordedAt() != null && "FINDING".equals(request.subjectKind())) {
      meters
          .timer("continuum.ai.enrichment.lag")
          .record(Duration.between(prepared.subjectRecordedAt(), now));
    }
  }

  /** After a failed or rejected attempt: the next provider now, or the retry and final decision. */
  private void fallback(
      OutboxEvent event,
      Prepared prepared,
      String outcome,
      boolean transientFailure,
      Instant now,
      CommandScope scope) {
    List<String> excluded = new ArrayList<>(prepared.excluded());
    if (!excluded.contains(prepared.route().providerId())) {
      excluded.add(prepared.route().providerId());
    }
    publish(
        event.correlationId(),
        prepared.requestId(),
        prepared.round(),
        excluded,
        prepared.transientInRound() || transientFailure,
        outcome,
        prepared.firstAttemptAt(),
        null);
    repository.appendState(
        prepared.requestId(),
        EnrichmentStates.QUEUED,
        "AFTER_" + outcome,
        null,
        now,
        scope.commandId());
  }

  private void insertResult(
      Prepared prepared,
      ModelGateway.CallResult result,
      String outcome,
      String failureCode,
      String rawOutput,
      String rawSha,
      ObjectNode report,
      ModelGateway.Settlement settlement,
      Instant now,
      CommandScope scope) {
    String finish = result instanceof ModelGateway.Output o ? o.finishReason() : null;
    String version = result instanceof ModelGateway.Output o ? o.reportedModelVersion() : null;
    String providerRequestId =
        result instanceof ModelGateway.Output o ? o.providerRequestId() : null;
    // REPORTED: the provider's own count. NOT_BILLED: nothing was charged. Anything else (no usage
    // reported, outcome unknown) was charged at the reservation, which is conservative.
    String basis =
        switch (settlement.basis()) {
          case "REPORTED" -> "REPORTED";
          case "NOT_BILLED" -> "NOT_BILLED";
          default -> "ESTIMATED_CONSERVATIVE";
        };
    repository.insertResult(
        new EnrichmentRepository.ResultRow(
            prepared.invocationId(),
            outcome,
            "KNOWN",
            failureCode,
            finish == null ? null : truncate(finish, 64),
            version == null ? null : truncate(version, 128),
            providerRequestId == null ? null : truncate(providerRequestId, 128),
            rawOutput == null ? null : truncate(rawOutput, 65_536),
            rawSha,
            settlement.inputTokens(),
            settlement.outputTokens(),
            basis,
            settlement.costMicroUsd(),
            result.latency() == null ? null : result.latency().toMillis(),
            report == null ? null : json.writeValueAsString(report),
            now),
        scope.commandId());
  }

  private static String truncate(String s, int max) {
    return s.length() <= max ? s : s.substring(0, max);
  }

  private void report(ObjectNode report, CitationValidator.Result v) {
    report.put("outcome", v.outcome().name());
    report.put("statementsTotal", v.statementsTotal());
    report.put("claims", v.claimsTotal());
    report.put("hypotheses", v.hypothesesTotal());
    report.put("validClaims", v.validClaims());
    report.put("validHypotheses", v.validHypotheses());
    ObjectNode by = report.putObject("rejectedByReason");
    new java.util.TreeMap<>(v.rejectedByReason()).forEach(by::put);
    report.put("structureEntriesDropped", v.structureEntriesDropped());
    report.put("uncertaintyItemsDropped", v.uncertaintyItemsDropped());
    ArrayNode verdicts = report.putArray("verdicts");
    for (CitationValidator.Verdict verdict : v.verdicts()) {
      ObjectNode o = verdicts.addObject();
      o.put("id", verdict.id());
      o.put("kind", verdict.kind());
      o.put("topic", verdict.topic());
      o.put("valid", verdict.valid());
      ArrayNode reasons = o.putArray("reasons");
      verdict.reasons().stream().map(Enum::name).sorted().forEach(reasons::add);
    }
  }

  /** Every alias the persisted content uses, resolved to its type and identifier. */
  private ObjectNode resolved(ObjectNode content, AliasMap aliases) {
    Set<String> used = new LinkedHashSet<>();
    for (JsonNode s : content.path("statements")) {
      s.path("citations").forEach(c -> used.add(c.asString("")));
      Matcher m = CitationValidator.ALIAS_TOKEN.matcher(s.path("text").asString(""));
      while (m.find()) {
        used.add(m.group());
      }
    }
    for (String field : List.of("comparisons", "suggestions")) {
      for (JsonNode e : content.path(field)) {
        used.add(e.path("case").asString(e.path("entity").asString("")));
      }
    }
    ObjectNode out = json.createObjectNode();
    for (String alias : used) {
      aliases
          .get(alias)
          .ifPresent(
              e -> {
                ObjectNode o = out.putObject(alias);
                o.put("type", e.kind().itemType());
                o.put("id", e.id().toString());
                if (e.kind() == AliasKind.T) {
                  o.put("ref", e.predicate());
                }
                if (e.kind() == AliasKind.F && e.entityId() != null) {
                  o.put("entityId", e.entityId().toString());
                  o.put("predicate", e.predicate());
                }
              });
    }
    return out;
  }

  private void finish(
      UUID requestId,
      String state,
      String reason,
      UUID invocationId,
      Instant now,
      CommandScope scope) {
    repository.appendState(requestId, state, reason, invocationId, now, scope.commandId());
    scope.detail("state", state);
    if (reason != null) {
      scope.detail("reason", reason);
    }
    meters.counter("continuum.ai.requests", "state", state).increment();
  }

  private void count(String outcome) {
    meters.counter("continuum.ai.validation", "outcome", outcome).increment();
  }

  private void publish(
      String correlationId,
      UUID requestId,
      int round,
      List<String> excluded,
      boolean transientInRound,
      String lastOutcome,
      Instant firstAttemptAt,
      Instant availableAt) {
    Map<String, Object> payload = new LinkedHashMap<>();
    payload.put("requestId", requestId.toString());
    payload.put("round", round);
    payload.put("excluded", excluded);
    payload.put("transientInRound", transientInRound);
    if (lastOutcome != null) {
      payload.put("lastOutcome", lastOutcome);
    }
    payload.put("firstAttemptAt", firstAttemptAt.toString());
    outbox.publish(
        correlationId,
        "enrichment_request",
        requestId.toString(),
        EnrichmentStates.EVENT_INVOKE,
        "enrichment:" + requestId,
        payload,
        availableAt);
  }
}
