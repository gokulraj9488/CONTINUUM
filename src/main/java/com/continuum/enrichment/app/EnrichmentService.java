package com.continuum.enrichment.app;

import com.continuum.enrichment.domain.Canonical;
import com.continuum.enrichment.persistence.EnrichmentRepository;
import com.continuum.intelligence.app.FindingQueryService;
import com.continuum.investigation.app.InvestigationReadService;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.ai.AiCapability;
import com.continuum.platform.ai.AiProperties;
import com.continuum.platform.ai.gateway.ModelGateway;
import com.continuum.platform.ai.policy.AiPolicy;
import com.continuum.platform.ai.policy.AiPolicyService;
import com.continuum.platform.ai.policy.BudgetLedger;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.explain.ExplanationSource;
import com.continuum.platform.outbox.OutboxPublisher;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What people do with enrichments: read them (with provenance and staleness), read the
 * explainability trace (FR-E-01), ask for one (an analyst, 4.2), and rate or correct one (FR-E-03,
 * human-asserted, never used to change a model or template automatically).
 */
@Service
public class EnrichmentService {

  public record AiStatus(boolean globallyEnabled, boolean tenantEnabled, String budgetState) {}

  public record AttemptSummary(
      int attempt,
      int round,
      String provider,
      String model,
      String outcome,
      String failureCode,
      boolean duplicateCallRisk,
      Instant startedAt) {}

  public record RequestSummary(
      UUID requestId,
      String subjectKind,
      UUID subjectId,
      int subjectVersion,
      String capability,
      String origin,
      String state,
      String reason,
      Instant requestedAt,
      Instant updatedAt,
      List<AttemptSummary> attempts) {}

  public record Provenance(
      UUID invocationId,
      int attempt,
      String provider,
      String model,
      String reportedModelVersion,
      String catalogueKey,
      String templateId,
      int templateVersion,
      String packageSha256,
      Instant generatedAt) {}

  public record FeedbackView(
      UUID feedbackId,
      String statementId,
      String rating,
      String correctionText,
      UUID raterId,
      Instant ratedAt) {}

  public record EnrichmentView(
      UUID enrichmentId,
      UUID requestId,
      String subjectKind,
      UUID subjectId,
      int subjectVersion,
      String capability,
      String label,
      JsonNode content,
      Provenance provenance,
      StalenessService.Staleness staleness,
      int statementsTotal,
      int statementsValid,
      int statementsRejected,
      Instant createdAt,
      List<FeedbackView> feedback) {}

  public record CapabilityStatus(
      String capability, RequestSummary latestRequest, EnrichmentView latestEnrichment) {}

  public record EnrichmentList(
      String subjectKind, UUID subjectId, AiStatus ai, List<CapabilityStatus> capabilities) {}

  public record InvocationTrace(
      UUID invocationId,
      int attempt,
      int round,
      String provider,
      String model,
      String catalogueKey,
      String templateId,
      int templateVersion,
      String templateSha256,
      String renderedRequestSha256,
      JsonNode routing,
      JsonNode parameters,
      boolean duplicateCallRisk,
      Instant startedAt,
      String outcome,
      String outcomeCertainty,
      String failureCode,
      String finishReason,
      String reportedModelVersion,
      Integer inputTokens,
      Integer outputTokens,
      String usageBasis,
      BigDecimal costUsd,
      Long latencyMs,
      JsonNode validationReport,
      Instant completedAt,
      String rawOutput) {}

  public record Trace(
      UUID enrichmentId,
      UUID requestId,
      String capability,
      UUID packageId,
      String packageSchema,
      String retrievalVersion,
      String packageSha256,
      int packageSizeChars,
      Instant builtAt,
      Instant validAt,
      Instant knownAt,
      JsonNode modelView,
      JsonNode aliasMap,
      JsonNode redactionReport,
      List<JsonNode> truncation,
      boolean rawOutputVisible,
      List<InvocationTrace> invocations) {}

  public record RequestCommand(String subjectKind, UUID subjectId, String capability) {}

  public record FeedbackCommand(String statementId, String rating, String correctionText) {}

  static final Set<String> RATINGS =
      Set.of("USEFUL_CORRECT", "USEFUL_WITH_ERRORS", "CORRECT_NOT_USEFUL", "NOT_USEFUL_INCORRECT");

  private final TenantTransactions transactions;
  private final CommandRunner runner;
  private final AuthorisationService authorisation;
  private final EnrichmentRepository repository;
  private final StalenessService staleness;
  private final FindingQueryService findings;
  private final InvestigationReadService investigations;
  private final AiPolicyService policies;
  private final BudgetLedger budget;
  private final ModelGateway gateway;
  private final AiProperties properties;
  private final OutboxPublisher outbox;
  private final JsonMapper json;
  private final Clock clock;

  private final java.util.Map<String, ExplanationSource> explanationSources =
      new java.util.LinkedHashMap<>();

  public EnrichmentService(
      TenantTransactions transactions,
      CommandRunner runner,
      AuthorisationService authorisation,
      EnrichmentRepository repository,
      StalenessService staleness,
      FindingQueryService findings,
      InvestigationReadService investigations,
      AiPolicyService policies,
      BudgetLedger budget,
      ModelGateway gateway,
      AiProperties properties,
      OutboxPublisher outbox,
      JsonMapper json,
      Clock clock,
      java.util.List<ExplanationSource> sources) {
    sources.forEach(s -> this.explanationSources.put(s.subjectKind(), s));
    this.transactions = transactions;
    this.runner = runner;
    this.authorisation = authorisation;
    this.repository = repository;
    this.staleness = staleness;
    this.findings = findings;
    this.investigations = investigations;
    this.policies = policies;
    this.budget = budget;
    this.gateway = gateway;
    this.properties = properties;
    this.outbox = outbox;
    this.json = json;
    this.clock = clock;
  }

  // =================================================================== reads

  /** One AI recommendation in the organisation-wide list, with the model that produced it. */
  public record RecentEnrichment(
      UUID enrichmentId,
      String subjectKind,
      UUID subjectId,
      String capability,
      String providerId,
      String modelId,
      String templateId,
      int templateVersion,
      int statementsTotal,
      int statementsValid,
      int statementsRejected,
      int feedbackCount,
      Instant createdAt) {}

  /** The organisation's AI recommendations, newest first (at most 500). */
  public List<RecentEnrichment> recent(CommandContext ctx, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ENRICHMENT_READ);
          return repository.recent(Math.min(Math.max(limit, 1), 500)).stream()
              .map(
                  r ->
                      new RecentEnrichment(
                          r.enrichmentId(),
                          r.subjectKind(),
                          r.subjectId(),
                          r.capability(),
                          r.providerId(),
                          r.modelId(),
                          r.templateId(),
                          r.templateVersion(),
                          r.statementsTotal(),
                          r.statementsValid(),
                          r.statementsRejected(),
                          r.feedbackCount(),
                          r.createdAt()))
              .toList();
        });
  }

  public EnrichmentList list(CommandContext ctx, String subjectKind, UUID subjectId) {
    String kind = subjectKind(subjectKind);
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ENRICHMENT_READ);
          if (explanationSources.containsKey(kind)) {
            // An explanation never reveals more than the person may read directly.
            explanationSource(kind).requireReadable(ctx, subjectId);
          }
          AiPolicy policy = policies.currentWithinCommand().policy();
          BudgetLedger.Snapshot snapshot =
              budget.snapshotWithinCommand(policy.budget(), TimeSupport.now(clock));
          AiStatus status =
              new AiStatus(properties.enabled(), policy.enabled(), snapshot.state().name());
          List<EnrichmentRepository.RequestRow> requests =
              repository.requestsOfSubject(kind, subjectId, 200);
          List<CapabilityStatus> out = new ArrayList<>();
          for (AiCapability c : AiCapability.values()) {
            if (!c.subjectKind().equals(kind)) {
              continue;
            }
            RequestSummary latest = null;
            EnrichmentView latestEnrichment = null;
            for (EnrichmentRepository.RequestRow r : requests) {
              if (!r.capability().equals(c.name())) {
                continue;
              }
              if (latest == null) {
                latest = summary(r);
              }
              Optional<EnrichmentRepository.EnrichmentRow> e =
                  repository.enrichmentOfRequest(r.requestId());
              if (e.isPresent()) {
                latestEnrichment = view(ctx, e.get());
                break;
              }
            }
            out.add(new CapabilityStatus(c.name(), latest, latestEnrichment));
          }
          return new EnrichmentList(kind, subjectId, status, out);
        });
  }

  public EnrichmentView get(CommandContext ctx, UUID enrichmentId) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ENRICHMENT_READ);
          EnrichmentRepository.EnrichmentRow found = find(enrichmentId);
          if (explanationSources.containsKey(found.subjectKind())) {
            explanationSource(found.subjectKind()).requireReadable(ctx, found.subjectId());
          }
          return view(ctx, found);
        });
  }

  public Trace trace(CommandContext ctx, UUID enrichmentId) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ENRICHMENT_TRACE_READ);
          boolean raw =
              authorisation
                  .decide(
                      ctx,
                      Action.ENRICHMENT_RAW_READ,
                      com.continuum.platform.authz.AuthzContext.NONE)
                  .allowed();
          EnrichmentRepository.EnrichmentRow e = find(enrichmentId);
          EnrichmentRepository.PackageRow p = repository.findPackage(e.packageId()).orElseThrow();
          List<InvocationTrace> invocations = new ArrayList<>();
          for (EnrichmentRepository.InvocationRow inv : repository.invocations(e.requestId())) {
            Optional<EnrichmentRepository.ResultRow> res = repository.result(inv.invocationId());
            invocations.add(
                new InvocationTrace(
                    inv.invocationId(),
                    inv.attempt(),
                    inv.round(),
                    inv.providerId(),
                    inv.modelId(),
                    inv.catalogueKey(),
                    inv.templateId(),
                    inv.templateVersion(),
                    inv.templateSha256(),
                    inv.renderedRequestSha256(),
                    json.readTree(inv.routingJson()),
                    json.readTree(inv.parametersJson()),
                    inv.duplicateCallRisk(),
                    inv.startedAt(),
                    res.map(EnrichmentRepository.ResultRow::outcome).orElse(null),
                    res.map(EnrichmentRepository.ResultRow::outcomeCertainty).orElse(null),
                    res.map(EnrichmentRepository.ResultRow::failureCode).orElse(null),
                    res.map(EnrichmentRepository.ResultRow::finishReason).orElse(null),
                    res.map(EnrichmentRepository.ResultRow::reportedModelVersion).orElse(null),
                    res.map(EnrichmentRepository.ResultRow::inputTokens).orElse(null),
                    res.map(EnrichmentRepository.ResultRow::outputTokens).orElse(null),
                    res.map(EnrichmentRepository.ResultRow::usageBasis).orElse(null),
                    res.map(r -> usd(r.costMicroUsd())).orElse(null),
                    res.map(EnrichmentRepository.ResultRow::latencyMs).orElse(null),
                    res.map(
                            r ->
                                r.validationReportJson() == null
                                    ? null
                                    : json.readTree(r.validationReportJson()))
                        .orElse(null),
                    res.map(EnrichmentRepository.ResultRow::completedAt).orElse(null),
                    raw ? res.map(EnrichmentRepository.ResultRow::rawOutput).orElse(null) : null));
          }
          return new Trace(
              e.enrichmentId(),
              e.requestId(),
              e.capability(),
              p.packageId(),
              p.schemaVersion(),
              p.retrievalVersion(),
              p.contentSha256(),
              p.sizeChars(),
              p.builtAt(),
              p.validAt(),
              p.knownAt(),
              json.readTree(p.modelViewJson()),
              json.readTree(p.aliasMapJson()),
              json.readTree(p.redactionReportJson()),
              truncationList(p.truncationJson()),
              raw,
              invocations);
        });
  }

  private List<JsonNode> truncationList(String truncationJson) {
    List<JsonNode> out = new ArrayList<>();
    json.readTree(truncationJson).forEach(out::add);
    return out;
  }

  private EnrichmentRepository.EnrichmentRow find(UUID enrichmentId) {
    return repository
        .findEnrichment(enrichmentId)
        .orElseThrow(() -> new NotFoundException("Enrichment not found"));
  }

  private RequestSummary summary(EnrichmentRepository.RequestRow r) {
    Optional<EnrichmentRepository.StateRow> s = repository.latestState(r.requestId());
    List<AttemptSummary> attempts = new ArrayList<>();
    for (EnrichmentRepository.InvocationRow inv : repository.invocations(r.requestId())) {
      Optional<EnrichmentRepository.ResultRow> res = repository.result(inv.invocationId());
      attempts.add(
          new AttemptSummary(
              inv.attempt(),
              inv.round(),
              inv.providerId(),
              inv.modelId(),
              res.map(EnrichmentRepository.ResultRow::outcome).orElse("IN_PROGRESS"),
              res.map(EnrichmentRepository.ResultRow::failureCode).orElse(null),
              inv.duplicateCallRisk(),
              inv.startedAt()));
    }
    return new RequestSummary(
        r.requestId(),
        r.subjectKind(),
        r.subjectId(),
        r.subjectVersion(),
        r.capability(),
        r.origin(),
        s.map(EnrichmentRepository.StateRow::state).orElse(EnrichmentStates.QUEUED),
        s.map(EnrichmentRepository.StateRow::reason).orElse(null),
        r.requestedAt(),
        s.map(EnrichmentRepository.StateRow::recordedAt).orElse(r.requestedAt()),
        attempts);
  }

  private EnrichmentView view(CommandContext ctx, EnrichmentRepository.EnrichmentRow e) {
    EnrichmentRepository.InvocationRow inv =
        repository.findInvocation(e.invocationId()).orElseThrow();
    EnrichmentRepository.PackageRow p = repository.findPackage(e.packageId()).orElseThrow();
    String version =
        repository
            .result(e.invocationId())
            .map(EnrichmentRepository.ResultRow::reportedModelVersion)
            .orElse(null);
    Provenance provenance =
        new Provenance(
            inv.invocationId(),
            inv.attempt(),
            inv.providerId(),
            inv.modelId(),
            version,
            inv.catalogueKey(),
            inv.templateId(),
            inv.templateVersion(),
            p.contentSha256(),
            e.createdAt());
    List<FeedbackView> feedback =
        repository.feedbackOf(e.enrichmentId()).stream()
            .map(
                f ->
                    new FeedbackView(
                        f.feedbackId(),
                        f.statementId(),
                        f.rating(),
                        f.correctionText(),
                        f.raterId(),
                        f.ratedAt()))
            .toList();
    return new EnrichmentView(
        e.enrichmentId(),
        e.requestId(),
        e.subjectKind(),
        e.subjectId(),
        e.subjectVersion(),
        e.capability(),
        "AI-generated, advisory",
        json.readTree(e.contentJson()),
        provenance,
        staleness.compute(ctx, e, json.readTree(p.modelViewJson())),
        e.statementsTotal(),
        e.statementsValid(),
        e.statementsRejected(),
        e.createdAt(),
        feedback);
  }

  // =================================================================== commands

  /** An analyst asks for an enrichment (a re-run, or a draft narrative). Answered with 202. */
  public RequestSummary request(CommandContext ctx, RequestCommand cmd) {
    String kind = subjectKind(cmd.subjectKind());
    if (cmd.subjectId() == null) {
      throw new ValidationException("ENRICHMENT_SUBJECT_REQUIRED", "subjectId is required");
    }
    if (cmd.capability() == null) {
      throw new ValidationException("ENRICHMENT_CAPABILITY_INVALID", "Unknown capability");
    }
    AiCapability capability;
    try {
      capability = AiCapability.valueOf(cmd.capability());
    } catch (IllegalArgumentException e) {
      throw new ValidationException("ENRICHMENT_CAPABILITY_INVALID", "Unknown capability");
    }
    if (!capability.subjectKind().equals(kind)) {
      throw new ValidationException(
          "ENRICHMENT_CAPABILITY_SUBJECT",
          "A draft narrative or draft actions are for an investigation, an assurance explanation"
              + " for an assurance run; the other capabilities are for a finding");
    }
    return runner.execute(
        ctx,
        "enrichment.request",
        scope -> {
          authorisation.require(ctx, Action.ENRICHMENT_REQUEST);
          if (ctx.actor().type() != ActorType.HUMAN) {
            throw new ValidationException(
                "ENRICHMENT_HUMAN_ONLY", "Only a person can request an enrichment");
          }
          scope.detail("subjectKind", kind);
          scope.detail("subjectId", cmd.subjectId());
          scope.detail("capability", capability.name());
          int version;
          if ("FINDING".equals(kind)) {
            version = findings.getWithinCommand(ctx, cmd.subjectId()).summary().version();
          } else if ("INVESTIGATION".equals(kind)) {
            version = subjectVersionOfInvestigation(ctx, cmd.subjectId());
          } else {
            // An assurance run is immutable: the person must be able to read it themselves.
            explanationSource(kind).requireReadable(ctx, cmd.subjectId());
            version = 0;
          }
          repository.lockSubject(cmd.subjectId());
          for (EnrichmentRepository.RequestRow r :
              repository.requestsOfSubject(kind, cmd.subjectId(), 50)) {
            if (r.capability().equals(capability.name())) {
              String state =
                  repository
                      .latestState(r.requestId())
                      .map(EnrichmentRepository.StateRow::state)
                      .orElse("");
              if (EnrichmentStates.IN_PROGRESS.contains(state)) {
                scope.detail("existingRequestId", r.requestId());
                return summary(r);
              }
            }
          }
          Instant now = TimeSupport.now(clock);
          UUID requestId = UUID.randomUUID();
          EnrichmentRepository.RequestRow row =
              new EnrichmentRepository.RequestRow(
                  requestId,
                  kind,
                  cmd.subjectId(),
                  version,
                  capability.name(),
                  "HUMAN",
                  null,
                  ctx.actor().id(),
                  now,
                  ctx.correlationId());
          repository.insertRequest(row, scope.commandId());
          scope.detail("requestId", requestId);
          AiPolicy policy = policies.currentWithinCommand().policy();
          Optional<ModelGateway.SkipReason> killed = gateway.killSwitch(policy, capability);
          if (killed.isPresent()) {
            repository.appendState(
                requestId,
                EnrichmentStates.SKIPPED_DISABLED,
                killed.get().name(),
                null,
                now,
                scope.commandId());
            scope.detail("state", EnrichmentStates.SKIPPED_DISABLED);
          } else {
            repository.appendState(
                requestId, EnrichmentStates.QUEUED, null, null, now, scope.commandId());
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("requestId", requestId.toString());
            payload.put("round", 0);
            payload.put("excluded", List.of());
            payload.put("transientInRound", false);
            payload.put("firstAttemptAt", now.toString());
            outbox.publish(
                ctx.correlationId(),
                "enrichment_request",
                requestId.toString(),
                EnrichmentStates.EVENT_INVOKE,
                "enrichment:" + requestId,
                payload,
                null);
            scope.detail("state", EnrichmentStates.QUEUED);
          }
          return summary(row);
        });
  }

  private int subjectVersionOfInvestigation(CommandContext ctx, UUID investigationId) {
    investigations.viewWithinCommand(ctx, investigationId);
    return 0;
  }

  /** A person rates an enrichment or one statement, optionally with a correction. */
  public FeedbackView feedback(CommandContext ctx, UUID enrichmentId, FeedbackCommand cmd) {
    if (cmd.rating() == null || !RATINGS.contains(cmd.rating())) {
      throw new ValidationException("FEEDBACK_RATING_INVALID", "Unknown rating");
    }
    String correction =
        cmd.correctionText() == null || cmd.correctionText().isBlank()
            ? null
            : cmd.correctionText().strip();
    if (correction != null && correction.length() > 2000) {
      throw new ValidationException(
          "FEEDBACK_CORRECTION_TOO_LONG", "A correction is at most 2000 characters");
    }
    return runner.execute(
        ctx,
        "enrichment.feedback",
        scope -> {
          authorisation.require(ctx, Action.ENRICHMENT_FEEDBACK);
          if (ctx.actor().type() != ActorType.HUMAN) {
            throw new ValidationException(
                "FEEDBACK_HUMAN_ONLY", "Only a person can rate an enrichment");
          }
          EnrichmentRepository.EnrichmentRow e = find(enrichmentId);
          if (cmd.statementId() != null) {
            boolean known = false;
            for (JsonNode s : json.readTree(e.contentJson()).path("statements")) {
              known |= cmd.statementId().equals(s.path("id").asString(""));
            }
            if (!known) {
              throw new ValidationException(
                  "FEEDBACK_STATEMENT_UNKNOWN", "No such statement in this enrichment");
            }
          }
          Instant now = TimeSupport.now(clock);
          UUID id = UUID.randomUUID();
          repository.insertFeedback(
              new EnrichmentRepository.FeedbackRow(
                  id,
                  enrichmentId,
                  cmd.statementId(),
                  cmd.rating(),
                  correction,
                  ctx.actor().id(),
                  now,
                  null),
              scope.commandId());
          scope.detail("enrichmentId", enrichmentId);
          scope.detail("feedbackId", id);
          scope.detail("rating", cmd.rating());
          if (cmd.statementId() != null) {
            scope.detail("statementId", cmd.statementId());
          }
          if (correction != null) {
            scope.detail("correctionSha256", Canonical.sha256(correction));
          }
          return new FeedbackView(
              id, cmd.statementId(), cmd.rating(), correction, ctx.actor().id(), now);
        });
  }

  private static String subjectKind(String kind) {
    if (!"FINDING".equals(kind) && !"INVESTIGATION".equals(kind) && !"ASSURANCE_RUN".equals(kind)) {
      throw new ValidationException(
          "ENRICHMENT_SUBJECT_KIND", "subjectKind must be FINDING, INVESTIGATION or ASSURANCE_RUN");
    }
    return kind;
  }

  private ExplanationSource explanationSource(String kind) {
    ExplanationSource s = explanationSources.get(kind);
    if (s == null) {
      throw new ValidationException("ENRICHMENT_SUBJECT_KIND", "No explanation for " + kind);
    }
    return s;
  }

  private static BigDecimal usd(long micro) {
    return BigDecimal.valueOf(micro)
        .divide(BigDecimal.valueOf(1_000_000), 6, RoundingMode.UNNECESSARY);
  }
}
