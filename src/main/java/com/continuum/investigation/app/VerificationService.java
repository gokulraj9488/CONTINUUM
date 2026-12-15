package com.continuum.investigation.app;

import com.continuum.integration.app.ConnectorService;
import com.continuum.integration.app.ConnectorService.ReadbackOutcome;
import com.continuum.investigation.app.InvestigationViews.RequirementView;
import com.continuum.investigation.domain.Lifecycle.ActionState;
import com.continuum.investigation.domain.Lifecycle.IndependenceRule;
import com.continuum.investigation.domain.Lifecycle.InvestigationState;
import com.continuum.investigation.domain.Lifecycle.ResultKind;
import com.continuum.investigation.domain.Lifecycle.VerificationMethod;
import com.continuum.investigation.persistence.InvestigationRepository;
import com.continuum.investigation.persistence.InvestigationRepository.ActionRow;
import com.continuum.investigation.persistence.InvestigationRepository.ClaimRow;
import com.continuum.investigation.persistence.InvestigationRepository.RequirementRow;
import com.continuum.investigation.persistence.InvestigationRepository.ResultRow;
import com.continuum.memory.app.EvidenceService;
import com.continuum.memory.domain.EvidenceView;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.outbox.OutboxPublisher;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;

/**
 * Independent outcome verification (DOMAIN_MODEL 7). A requirement says what must be true, by which
 * method, and who may supply the evidence. Verification is where CONTINUUM differs from a task
 * tracker: closing as resolved needs a verified result, and a claim alone never counts.
 *
 * <ul>
 *   <li>A connector read-back asks the source what it reports now and records the answer as an
 *       OBSERVED fact. It is VERIFIED when the observation is fresh and matches, FAILED when it
 *       does not (the action is reopened and the assignee told), INCONCLUSIVE when the source
 *       cannot answer or the answer is stale (retry on the policy, then escalate).
 *   <li>A person may attest only when no read-back is possible for the predicate, unless an
 *       approver recorded an exception; they must not be the claimant (SEC-50) and must cite
 *       evidence.
 * </ul>
 */
@Service
public class VerificationService {

  public static final String DUE_EVENT = "investigation.verification_due";
  public static final String RETRY_EVENT = "investigation.verification_retry_due";

  /** FR-I-13: a re-check after a verified closure is due. */
  public static final String REVERIFY_EVENT = "investigation.reverification_due";

  static final String PERIODIC = "periodic";
  static final String SCHEDULED = "scheduled";
  static final long MIN_PERIODIC_INTERVAL_SECONDS = 60;
  static final long MAX_PERIODIC_INTERVAL_SECONDS = 366L * 24 * 3600;
  static final int MAX_PERIODIC_OCCURRENCES = 24;
  private static final long DEFAULT_MAX_AGE_SECONDS = 3600;

  /** What one read-back found, before anything is decided from it. */
  private record ReadbackResult(ResultKind kind, int attempt) {}

  public record DefineCommand(
      UUID actionId,
      JsonNode predicate,
      String method,
      String independenceRule,
      JsonNode timing,
      JsonNode retryPolicy,
      Boolean required) {}

  /**
   * A person records a verification result. {@code attestedBy} and {@code externalReference} are
   * for the EXTERNAL_ATTESTATION method only (FR-I-05): who outside the organisation attested, and
   * their reference (for example a letter or report number).
   */
  public record AttestCommand(
      String result,
      String statement,
      List<UUID> evidenceIds,
      String attestedBy,
      String externalReference) {

    public AttestCommand(String result, String statement, List<UUID> evidenceIds) {
      this(result, statement, evidenceIds, null, null);
    }
  }

  static final int MAX_EXTERNAL_FIELD = 200;

  private final InvestigationRepository repository;
  private final InvestigationSupport support;
  private final ConnectorService connectors;
  private final CommandRunner runner;
  private final AuthorisationService authorisation;
  private final OutboxPublisher outbox;
  private final EvidenceService evidenceService;

  public VerificationService(
      InvestigationRepository repository,
      InvestigationSupport support,
      ConnectorService connectors,
      CommandRunner runner,
      AuthorisationService authorisation,
      OutboxPublisher outbox,
      EvidenceService evidenceService) {
    this.evidenceService = evidenceService;
    this.repository = repository;
    this.support = support;
    this.connectors = connectors;
    this.runner = runner;
    this.authorisation = authorisation;
    this.outbox = outbox;
  }

  // ------------------------------------------------------------------ define

  public RequirementView define(CommandContext ctx, UUID investigationId, DefineCommand cmd) {
    Prepared p = prepare(cmd);
    return runner.execute(
        ctx,
        "investigation.verification.define",
        scope -> {
          scope.detail("investigationId", investigationId);
          return defineWithin(ctx, scope, investigationId, cmd, p);
        });
  }

  /** A requirement whose fields have been checked and normalised. */
  record Prepared(
      VerificationMethod method,
      IndependenceRule rule,
      JsonNode timing,
      JsonNode retry,
      boolean required) {}

  /**
   * The checks a requirement must pass before anything is read, and its normalised timing and retry
   * policy. Also used to validate a template's requirements when the template is written.
   */
  Prepared prepare(DefineCommand cmd) {
    if (cmd == null || cmd.predicate() == null || cmd.method() == null) {
      throw new ValidationException(
          "REQUIREMENT_FIELDS_REQUIRED", "predicate and method are required");
    }
    VerificationMethod method = parse(VerificationMethod.class, cmd.method(), "METHOD_INVALID");
    IndependenceRule rule =
        cmd.independenceRule() == null
            ? IndependenceRule.SOURCE_NOT_CLAIMANT
            : parse(IndependenceRule.class, cmd.independenceRule(), "INDEPENDENCE_RULE_INVALID");
    if (rule == IndependenceRule.TWO_PERSON && method == VerificationMethod.CONNECTOR_READBACK) {
      throw new ValidationException(
          "INDEPENDENCE_RULE_INCOMPATIBLE",
          "The two-person rule applies to attestations; a read-back has no person to pair");
    }
    if (rule == IndependenceRule.SOURCE_IS_SYSTEM_OF_RECORD
        && method != VerificationMethod.CONNECTOR_READBACK) {
      throw new ValidationException(
          "INDEPENDENCE_RULE_INCOMPATIBLE",
          "Evidence from the system of record needs the connector read-back method");
    }
    if (method == VerificationMethod.CONNECTOR_READBACK) {
      if (!cmd.predicate().hasNonNull("sourceKey")
          || !cmd.predicate().hasNonNull("sourceRef")
          || !"enabled".equals(cmd.predicate().path("attribute").asString())
          || !cmd.predicate().path("expected").isBoolean()) {
        throw new ValidationException(
            "PREDICATE_INVALID",
            "A connector read-back predicate needs sourceKey, sourceRef, attribute \"enabled\" and a boolean expected");
      }
    }
    JsonNode requestedTiming =
        cmd.timing() != null ? cmd.timing() : support.treeOf(Map.of("kind", "immediate"));
    String timingKind = requestedTiming.path("kind").asString();
    JsonNode timing = requestedTiming;
    if (timingKind.equals(PERIODIC)) {
      // FR-I-13: verified like "immediate" before closure, then re-checked after a verified
      // closure, every intervalSeconds, for a stated number of occurrences. Only a source can be
      // re-read on a schedule; a person's attestation cannot.
      if (method != VerificationMethod.CONNECTOR_READBACK) {
        throw new ValidationException(
            "PERIODIC_NEEDS_READBACK",
            "Periodic re-verification needs the connector read-back method");
      }
      long interval = requestedTiming.path("intervalSeconds").asLong(0);
      int occurrences = requestedTiming.path("occurrences").asInt(0);
      if (interval < MIN_PERIODIC_INTERVAL_SECONDS
          || interval > MAX_PERIODIC_INTERVAL_SECONDS
          || occurrences < 1
          || occurrences > MAX_PERIODIC_OCCURRENCES) {
        throw new ValidationException(
            "TIMING_INVALID",
            "Periodic timing needs intervalSeconds between "
                + MIN_PERIODIC_INTERVAL_SECONDS
                + " and "
                + MAX_PERIODIC_INTERVAL_SECONDS
                + " and occurrences between 1 and "
                + MAX_PERIODIC_OCCURRENCES);
      }
      timing =
          support.treeOf(
              Map.of("kind", PERIODIC, "intervalSeconds", interval, "occurrences", occurrences));
    } else if (timingKind.equals(SCHEDULED)) {
      // FR-I-05 "scheduled (at T)": nothing is checked before T. A read-back runs at T, or when
      // every action is claimed if that is later; an attestation is refused before T.
      Instant at;
      try {
        at = Instant.parse(requestedTiming.path("at").asString(""));
      } catch (DateTimeParseException e) {
        throw new ValidationException(
            "TIMING_INVALID", "Scheduled timing needs \"at\", an ISO-8601 instant");
      }
      Instant now = support.now();
      if (!at.isAfter(now) || at.isAfter(now.plusSeconds(MAX_PERIODIC_INTERVAL_SECONDS))) {
        throw new ValidationException(
            "TIMING_INVALID", "Scheduled timing must be in the future and at most 366 days ahead");
      }
      timing = support.treeOf(Map.of("kind", SCHEDULED, "at", at.toString()));
    } else if (!timingKind.equals("immediate")) {
      throw new ValidationException(
          "TIMING_NOT_SUPPORTED",
          "Verification timing is \"immediate\", \"scheduled\" or \"periodic\"");
    }
    final JsonNode storedTiming = timing;
    JsonNode retry =
        cmd.retryPolicy() != null
            ? cmd.retryPolicy()
            : support.treeOf(Map.of("intervalSeconds", 60, "maxAttempts", 3));
    if (retry.path("intervalSeconds").asLong(0) < 1 || retry.path("maxAttempts").asInt(0) < 1) {
      throw new ValidationException(
          "RETRY_POLICY_INVALID", "retryPolicy needs intervalSeconds >= 1 and maxAttempts >= 1");
    }
    boolean required = cmd.required() == null || cmd.required();
    return new Prepared(method, rule, storedTiming, retry, required);
  }

  /**
   * Defines a requirement inside a command that is already running: the same authorisation, state
   * and independence rules as {@link #define}. Used when a template is applied.
   */
  RequirementView defineWithin(
      CommandContext ctx, CommandScope scope, UUID investigationId, DefineCommand cmd, Prepared p) {
    VerificationMethod method = p.method();
    IndependenceRule rule = p.rule();
    JsonNode storedTiming = p.timing();
    JsonNode retry = p.retry();
    boolean required = p.required();
    authorisation.require(ctx, Action.VERIFICATION_DEFINE);
    support.requireInvestigation(investigationId);
    InvestigationState state = support.currentState(investigationId);
    if (state == InvestigationState.CLOSED) {
      throw new ConflictException(
          "INVESTIGATION_CLOSED", "A closed investigation must be reopened first");
    }
    if (cmd.actionId() != null) {
      ActionRow action =
          repository
              .findAction(cmd.actionId())
              .filter(a -> a.investigationId().equals(investigationId))
              .orElseThrow(() -> new NotFoundException("Action not found in this investigation"));
      if (rule == IndependenceRule.NONE && !action.impactClass().equals("LOW")) {
        throw new ValidationException(
            "INDEPENDENCE_NONE_ONLY_FOR_LOW_IMPACT",
            "No independence is allowed only for low-impact actions");
      }
    } else if (rule == IndependenceRule.NONE) {
      throw new ValidationException(
          "INDEPENDENCE_NONE_ONLY_FOR_LOW_IMPACT",
          "No independence is allowed only for low-impact actions");
    }
    UUID id = UUID.randomUUID();
    repository.insertRequirement(
        new RequirementRow(
            id,
            investigationId,
            cmd.actionId(),
            support.toJson(cmd.predicate()),
            method.name(),
            rule.name(),
            support.toJson(storedTiming),
            support.toJson(retry),
            required,
            ctx.actor().id(),
            support.now()),
        scope.commandId());
    support.event(
        ctx,
        scope,
        investigationId,
        "VERIFICATION_REQUIREMENT_DEFINED",
        Map.of("requirementId", id.toString(), "method", method.name(), "required", required));
    scope.detail("requirementId", id);
    return support.requirementView(repository.findRequirement(id).orElseThrow(), null);
  }

  // ------------------------------------------------------------------ connector read-back

  /**
   * A person asks for a read-back now. Both checks apply, in this order: the role must allow {@code
   * verification.run}, and the person must not have claimed an action the requirement covers
   * (SEC-50, under every independence rule). Both refusals are audited as DENIED and change
   * nothing.
   */
  public RequirementView runNow(CommandContext ctx, UUID requirementId) {
    return runner.execute(
        ctx,
        "investigation.verification.run",
        scope -> {
          authorisation.require(ctx, Action.VERIFICATION_RUN);
          scope.detail("trigger", "PERSON");
          attempt(ctx, scope, requirementId);
          return support.requirementView(
              repository.findRequirement(requirementId).orElseThrow(), null);
        });
  }

  /**
   * One read-back attempt for a requirement, inside the caller's command. Called by the outbox
   * handlers (as the named system process) and by {@link #runNow}.
   */
  public void attempt(CommandContext ctx, CommandScope scope, UUID requirementId) {
    RequirementRow req = requireRequirement(requirementId);
    UUID investigationId = req.investigationId();
    scope.detail("investigationId", investigationId);
    scope.detail("requirementId", requirementId);
    if (!req.method().equals(VerificationMethod.CONNECTOR_READBACK.name())) {
      throw new ConflictException(
          "METHOD_NOT_READBACK", "This requirement is verified by attestation, not by read-back");
    }
    requireAwaitingVerification(investigationId);
    requireDue(req);
    scope.detail("independenceRule", req.independenceRule());
    requireNotClaimant(ctx, req);
    Optional<ResultRow> latest = repository.latestResult(requirementId);
    if (latest.isPresent()
        && latest.get().result().equals(ResultKind.VERIFIED.name())
        && !claimedAfter(req, latest.get().attemptedAt())) {
      scope.detail("skipped", "already verified");
      return;
    }
    ReadbackResult read = readBack(ctx, scope, req, "VERIFICATION_");
    apply(ctx, scope, req, read.kind(), read.attempt());
  }

  /**
   * Asks the source what it reports now, records the answer as a result (insert-only) and an
   * investigation event named {@code eventPrefix + result}. Decides nothing else.
   */
  private ReadbackResult readBack(
      CommandContext ctx, CommandScope scope, RequirementRow req, String eventPrefix) {
    UUID requirementId = req.requirementId();
    UUID investigationId = req.investigationId();
    JsonNode predicate = support.tree(req.predicateJson());
    String sourceKey = predicate.get("sourceKey").asString();
    String ref = predicate.get("sourceRef").asString();
    boolean expected = predicate.get("expected").asBoolean();
    long maxAge = predicate.path("maxAgeSeconds").asLong(DEFAULT_MAX_AGE_SECONDS);
    Instant now = support.now();
    ReadbackOutcome read = connectors.readBackWithinCommand(ctx.tenantId(), scope, sourceKey, ref);

    ResultKind kind;
    String reason = null;
    if (read.enabled() == null) {
      kind = ResultKind.INCONCLUSIVE;
      reason = "SOURCE_" + read.sourceStatus();
    } else if (Duration.between(read.observedAt(), now).compareTo(Duration.ofSeconds(maxAge)) > 0) {
      kind = ResultKind.INCONCLUSIVE;
      reason = "OBSERVATION_STALE";
    } else if (read.enabled() == expected) {
      kind = ResultKind.VERIFIED;
    } else {
      kind = ResultKind.FAILED;
      reason = "PREDICATE_NOT_SATISFIED";
    }
    Map<String, Object> evidence = new LinkedHashMap<>();
    evidence.put("sourceKey", sourceKey);
    evidence.put("sourceStatus", read.sourceStatus());
    evidence.put("attribute", "enabled");
    evidence.put("expected", expected);
    evidence.put("observed", read.enabled());
    evidence.put("observedAt", read.observedAt() == null ? null : read.observedAt().toString());
    evidence.put("factId", read.factId() == null ? null : read.factId().toString());
    int attemptNo = repository.nextAttempt(requirementId);
    UUID resultId = UUID.randomUUID();
    repository.insertResult(
        new ResultRow(
            resultId,
            requirementId,
            attemptNo,
            now,
            VerificationMethod.CONNECTOR_READBACK.name(),
            "connector:" + sourceKey,
            ctx.actor().id(),
            kind.name(),
            support.toJson(evidence),
            reason),
        scope.commandId());
    scope.detail("result", kind.name());
    scope.detail("attempt", attemptNo);
    support.event(
        ctx,
        scope,
        investigationId,
        eventPrefix + kind.name(),
        Map.of(
            "requirementId",
            requirementId.toString(),
            "attempt",
            attemptNo,
            "method",
            "CONNECTOR_READBACK"));
    return new ReadbackResult(kind, attemptNo);
  }

  /** The instant a scheduled requirement may first be checked, or empty for any other timing. */
  private Optional<Instant> scheduledAt(RequirementRow req) {
    JsonNode timing = support.tree(req.timingJson());
    if (!SCHEDULED.equals(timing.path("kind").asString())) {
      return Optional.empty();
    }
    return Optional.of(Instant.parse(timing.path("at").asString()));
  }

  /** FR-I-05: a scheduled requirement is not checked, by anyone or anything, before its time. */
  private void requireDue(RequirementRow req) {
    Optional<Instant> at = scheduledAt(req);
    if (at.isPresent() && support.now().isBefore(at.get())) {
      throw new ConflictException(
          "VERIFICATION_NOT_DUE", "This requirement is checked at " + at.get() + ", not before");
    }
  }

  // ------------------------------------------------------------------ periodic re-verification

  /**
   * FR-I-13. Called inside the closing command when an investigation closes as RESOLVED_VERIFIED:
   * schedules the first re-check of every periodic requirement.
   */
  void schedulePeriodic(
      CommandContext ctx, CommandScope scope, UUID investigationId, UUID outcomeId) {
    for (RequirementRow r : repository.requirementsOf(investigationId, null)) {
      JsonNode timing = support.tree(r.timingJson());
      if (!PERIODIC.equals(timing.path("kind").asString())) {
        continue;
      }
      Instant due = support.now().plusSeconds(timing.path("intervalSeconds").asLong());
      publishReverification(ctx, investigationId, r.requirementId(), outcomeId, 1, 1, due);
      support.event(
          ctx,
          scope,
          investigationId,
          "REVERIFICATION_SCHEDULED",
          Map.of(
              "requirementId",
              r.requirementId().toString(),
              "occurrence",
              1,
              "dueAt",
              due.toString()));
    }
  }

  /**
   * One scheduled re-check after a verified closure, run by the named system process. It records
   * what the source reports, insert-only. If the source no longer satisfies the predicate the
   * investigation is reopened by rule (FR-I-10) and its owner told; if it still does, the next
   * occurrence is scheduled; if the source cannot answer, it retries on the requirement's retry
   * policy and then tells the owner, without reopening (an unanswered question is not a failure). A
   * later outcome, or an earlier reopening, makes the event a no-op.
   */
  public void reverify(
      CommandContext ctx,
      CommandScope scope,
      UUID investigationId,
      UUID requirementId,
      UUID outcomeId,
      int occurrence,
      int attempt) {
    scope.detail("investigationId", investigationId);
    scope.detail("requirementId", requirementId);
    scope.detail("occurrence", occurrence);
    if (support.currentState(investigationId) != InvestigationState.CLOSED) {
      scope.detail("skipped", "not closed");
      return;
    }
    var outcomes = repository.outcomesOf(investigationId, null);
    if (outcomes.isEmpty()
        || !outcomes.get(outcomes.size() - 1).outcomeId().equals(outcomeId)
        || !outcomes.get(outcomes.size() - 1).kind().equals("RESOLVED_VERIFIED")) {
      scope.detail("skipped", "a later outcome exists");
      return;
    }
    RequirementRow req = requireRequirement(requirementId);
    JsonNode timing = support.tree(req.timingJson());
    long interval = timing.path("intervalSeconds").asLong();
    int occurrences = timing.path("occurrences").asInt();
    ReadbackResult read = readBack(ctx, scope, req, "REVERIFICATION_");
    scope.detail("result", read.kind().name());
    Instant now = support.now();
    switch (read.kind()) {
      case VERIFIED -> {
        if (occurrence < occurrences) {
          publishReverification(
              ctx,
              investigationId,
              requirementId,
              outcomeId,
              occurrence + 1,
              1,
              now.plusSeconds(interval));
        } else {
          support.event(
              ctx,
              scope,
              investigationId,
              "REVERIFICATION_COMPLETED",
              Map.of("requirementId", requirementId.toString(), "occurrences", occurrences));
        }
      }
      case FAILED -> {
        support.transition(
            ctx,
            scope,
            investigationId,
            InvestigationState.OPEN,
            null,
            "PERIODIC_REVERIFICATION_FAILED");
        support.event(
            ctx,
            scope,
            investigationId,
            "REOPENED_BY_RULE",
            Map.of(
                "rule",
                "PERIODIC_REVERIFICATION_FAILED",
                "requirementId",
                requirementId.toString(),
                "outcomeId",
                outcomeId.toString()));
        repository.insertNotification(
            support.currentVersion(investigationId).ownerId(),
            "INVESTIGATION_REOPENED",
            investigationId,
            requirementId,
            support.toJson(
                Map.of(
                    "reason",
                    "PERIODIC_REVERIFICATION_FAILED",
                    "requirementId",
                    requirementId.toString())),
            now,
            scope.commandId());
      }
      case INCONCLUSIVE -> {
        JsonNode retry = support.tree(req.retryPolicyJson());
        if (attempt < retry.path("maxAttempts").asInt(3)) {
          publishReverification(
              ctx,
              investigationId,
              requirementId,
              outcomeId,
              occurrence,
              attempt + 1,
              now.plusSeconds(retry.path("intervalSeconds").asLong(60)));
        } else {
          support.event(
              ctx,
              scope,
              investigationId,
              "REVERIFICATION_ESCALATED",
              Map.of("requirementId", requirementId.toString(), "occurrence", occurrence));
          repository.insertNotification(
              support.currentVersion(investigationId).ownerId(),
              "VERIFICATION_ESCALATED",
              investigationId,
              requirementId,
              support.toJson(Map.of("occurrence", occurrence, "attempts", attempt)),
              now,
              scope.commandId());
          if (occurrence < occurrences) {
            publishReverification(
                ctx,
                investigationId,
                requirementId,
                outcomeId,
                occurrence + 1,
                1,
                now.plusSeconds(interval));
          }
        }
      }
    }
  }

  private void publishReverification(
      CommandContext ctx,
      UUID investigationId,
      UUID requirementId,
      UUID outcomeId,
      int occurrence,
      int attempt,
      Instant due) {
    outbox.publish(
        ctx.correlationId(),
        "investigation",
        investigationId.toString(),
        REVERIFY_EVENT,
        investigationId.toString(),
        Map.<String, Object>of(
            "investigationId", investigationId.toString(),
            "requirementId", requirementId.toString(),
            "outcomeId", outcomeId.toString(),
            "occurrence", occurrence,
            "attempt", attempt),
        due);
  }

  // ------------------------------------------------------------------ attestation

  /** A person who is not the claimant records an independent attestation, citing evidence. */
  public RequirementView attest(CommandContext ctx, UUID requirementId, AttestCommand cmd) {
    if (cmd == null || cmd.result() == null) {
      throw new ValidationException("RESULT_REQUIRED", "result is required");
    }
    ResultKind kind = parse(ResultKind.class, cmd.result(), "RESULT_INVALID");
    if (kind == ResultKind.INCONCLUSIVE) {
      throw new ValidationException("RESULT_INVALID", "An attestation is VERIFIED or FAILED");
    }
    if (cmd.statement() == null || cmd.statement().isBlank() || cmd.statement().length() > 2000) {
      throw new ValidationException("STATEMENT_REQUIRED", "A statement is required");
    }
    if (cmd.evidenceIds() == null || cmd.evidenceIds().isEmpty()) {
      throw new ValidationException(
          "EVIDENCE_REQUIRED", "An attestation must cite at least one piece of evidence");
    }
    return runner.execute(
        ctx,
        "investigation.verification.attest",
        scope -> {
          authorisation.require(ctx, Action.VERIFICATION_ATTEST);
          if (ctx.actor().type() != ActorType.HUMAN) {
            throw new AuthorisationDeniedException(
                Action.VERIFICATION_ATTEST.code(), "Only a person can attest");
          }
          RequirementRow req = requireRequirement(requirementId);
          UUID investigationId = req.investigationId();
          scope.detail("investigationId", investigationId);
          scope.detail("requirementId", requirementId);
          if (req.method().equals(VerificationMethod.CONNECTOR_READBACK.name())) {
            throw new ConflictException(
                "METHOD_IS_READBACK",
                "This requirement is verified by read-back, not by attestation");
          }
          VerificationMethod method = VerificationMethod.valueOf(req.method());
          boolean external = method == VerificationMethod.EXTERNAL_ATTESTATION;
          if (external) {
            if (blankOrTooLong(cmd.attestedBy()) || blankOrTooLong(cmd.externalReference())) {
              throw new ValidationException(
                  "EXTERNAL_ATTESTATION_FIELDS_REQUIRED",
                  "An external attestation needs who attested (attestedBy) and their reference"
                      + " (externalReference), each at most "
                      + MAX_EXTERNAL_FIELD
                      + " characters");
            }
          } else if (cmd.attestedBy() != null || cmd.externalReference() != null) {
            throw new ValidationException(
                "EXTERNAL_FIELDS_NOT_APPLICABLE",
                "attestedBy and externalReference apply to the external attestation method only");
          }
          requireAwaitingVerification(investigationId);
          requireDue(req);
          IndependenceRule rule = IndependenceRule.valueOf(req.independenceRule());
          scope.detail("independenceRule", rule.name());
          requireNotClaimant(ctx, req);
          if (rule == IndependenceRule.SOURCE_IS_SYSTEM_OF_RECORD) {
            throw new AuthorisationDeniedException(
                Action.VERIFICATION_ATTEST.code(),
                "The independence rule requires evidence from the system of record, not an attestation");
          }
          requireNoReadbackOrException(ctx, req);
          Set<UUID> claimants = claimantsOf(req);
          List<String> retainedDocuments = new java.util.ArrayList<>();
          for (UUID evidenceId : cmd.evidenceIds()) {
            // the cited evidence must exist and be readable
            EvidenceView cited = evidenceService.getWithinCommand(ctx, evidenceId);
            if ((rule == IndependenceRule.SOURCE_NOT_CLAIMANT
                    || rule == IndependenceRule.TWO_PERSON)
                && cited.registeredBy() != null
                && claimants.contains(cited.registeredBy())) {
              throw new AuthorisationDeniedException(
                  Action.VERIFICATION_ATTEST.code(),
                  "FR-I-06: under " + rule.name() + " the evidence cannot come from the claimant");
            }
            if (cited.hashVerified()
                && !cited.erased()
                && "RETAINED".equals(cited.storageStatus())) {
              retainedDocuments.add(evidenceId.toString());
            }
          }
          // FR-I-05: the document-evidence and external-attestation methods rest on a document that
          // CONTINUUM itself holds and has fingerprinted (FR-M-11), not on a reference to one.
          if ((method == VerificationMethod.DOCUMENT_EVIDENCE || external)
              && retainedDocuments.isEmpty()) {
            throw new ConflictException(
                "DOCUMENT_NOT_RETAINED",
                "This method needs at least one cited document kept by CONTINUUM (uploaded, with a"
                    + " fingerprint computed from its content); a reference is not enough");
          }
          scope.detail("method", method.name());
          Instant now = support.now();
          int attemptNo = repository.nextAttempt(requirementId);
          ResultKind recorded = kind;
          // FR-I-06, two-person rule (DOMAIN_MODEL 7): a VERIFIED attestation counts only when a
          // second, different person (neither the claimant, checked above, nor the first attester)
          // also attests VERIFIED. The first one is recorded as INCONCLUSIVE, awaiting the second
          // person, and changes nothing else; a FAILED attestation from either person counts at
          // once.
          UUID firstAttestation = null;
          if (rule == IndependenceRule.TWO_PERSON && recorded == ResultKind.VERIFIED) {
            Optional<ResultRow> latest = repository.latestResult(requirementId);
            // A first attestation pairs only while it is the latest result and no claim came after
            // it: a re-claimed action needs two fresh attestations.
            boolean awaiting =
                latest.isPresent()
                    && AWAITING_SECOND_PERSON.equals(latest.get().failureReason())
                    && "INCONCLUSIVE".equals(latest.get().result())
                    && !claimedAfter(req, latest.get().attemptedAt());
            if (awaiting && latest.get().actorId().equals(ctx.actor().id())) {
              throw new AuthorisationDeniedException(
                  Action.VERIFICATION_ATTEST.code(),
                  "FR-I-06: under the two-person rule a second, different person must attest");
            }
            if (awaiting) {
              firstAttestation = latest.get().resultId();
            } else {
              recorded = ResultKind.INCONCLUSIVE;
            }
          }
          Map<String, Object> evidence = new LinkedHashMap<>();
          evidence.put("statement", cmd.statement());
          evidence.put("evidenceIds", cmd.evidenceIds().stream().map(UUID::toString).toList());
          if (method != VerificationMethod.INDEPENDENT_ATTESTATION) {
            evidence.put("retainedDocumentIds", retainedDocuments);
          }
          if (external) {
            evidence.put("attestedBy", cmd.attestedBy().strip());
            evidence.put("externalReference", cmd.externalReference().strip());
          }
          if (firstAttestation != null) {
            evidence.put("firstAttestationResultId", firstAttestation.toString());
          }
          String reason =
              switch (recorded) {
                case FAILED -> "ATTESTED_NOT_SATISFIED";
                case INCONCLUSIVE -> AWAITING_SECOND_PERSON;
                case VERIFIED -> null;
              };
          repository.insertResult(
              new ResultRow(
                  UUID.randomUUID(),
                  requirementId,
                  attemptNo,
                  now,
                  req.method(),
                  "attestation",
                  ctx.actor().id(),
                  recorded.name(),
                  support.toJson(evidence),
                  reason),
              scope.commandId());
          scope.detail("result", recorded.name());
          support.event(
              ctx,
              scope,
              investigationId,
              "VERIFICATION_" + recorded.name(),
              Map.of(
                  "requirementId",
                  requirementId.toString(),
                  "attempt",
                  attemptNo,
                  "method",
                  req.method()));
          if (recorded == ResultKind.INCONCLUSIVE) {
            // Only the two-person rule makes an attestation inconclusive: it waits for the second
            // person and must not start the retry or escalation of an inconclusive read-back.
            scope.detail("awaiting", "SECOND_PERSON");
          } else {
            apply(ctx, scope, req, recorded, attemptNo);
          }
          return support.requirementView(
              repository.findRequirement(requirementId).orElseThrow(), null);
        });
  }

  /** The reason recorded on a first attestation under the two-person rule. */
  public static final String AWAITING_SECOND_PERSON = "AWAITING_SECOND_PERSON";

  private static boolean blankOrTooLong(String value) {
    return value == null || value.isBlank() || value.length() > MAX_EXTERNAL_FIELD;
  }

  /**
   * Method preference (DOMAIN_MODEL 7): when a connector can read the predicate back, a person
   * cannot substitute, unless an approver recorded an exception for this requirement.
   */
  private void requireNoReadbackOrException(CommandContext ctx, RequirementRow req) {
    JsonNode predicate = support.tree(req.predicateJson());
    String sourceKey = predicate.path("sourceKey").asString(null);
    if (sourceKey == null || !connectors.canReadBack(ctx.tenantId(), sourceKey)) {
      return;
    }
    boolean exception =
        repository.requestsOf(req.investigationId()).stream()
            .filter(
                r ->
                    r.subjectKind().equals("EXCEPTION")
                        && r.subjectId().equals(req.requirementId()))
            .anyMatch(
                r ->
                    repository
                        .approvalOfRequest(r.requestId())
                        .map(a -> a.decision().equals("APPROVED"))
                        .orElse(false));
    if (!exception) {
      throw new ConflictException(
          "CONNECTOR_READBACK_REQUIRED",
          "A connector read-back is possible, so an attestation needs an approved exception");
    }
  }

  // ------------------------------------------------------------------ applying a result

  private void apply(
      CommandContext ctx, CommandScope scope, RequirementRow req, ResultKind kind, int attemptNo) {
    UUID investigationId = req.investigationId();
    switch (kind) {
      case VERIFIED -> applyVerified(ctx, scope, req);
      case FAILED -> applyFailed(ctx, scope, req);
      case INCONCLUSIVE -> applyInconclusive(ctx, scope, req, attemptNo);
    }
    scope.detail("investigationState", support.currentState(investigationId).name());
  }

  private void applyVerified(CommandContext ctx, CommandScope scope, RequirementRow req) {
    UUID investigationId = req.investigationId();
    // An action is verified when every requirement that covers it (its own, and the
    // investigation's) is.
    for (ActionRow a : support.openActions(investigationId)) {
      if (!support.actionState(a.actionId(), null).equals("COMPLETED_CLAIMED")) {
        continue;
      }
      List<RequirementRow> covering =
          repository.requirementsOf(investigationId, null).stream()
              .filter(r -> r.actionId() == null || r.actionId().equals(a.actionId()))
              .toList();
      if (!covering.isEmpty()
          && covering.stream().allMatch(r -> latestIs(r.requirementId(), "VERIFIED"))) {
        repository.insertActionState(
            a.actionId(),
            ActionState.VERIFIED.name(),
            null,
            ctx.actor().id(),
            support.now(),
            scope.commandId());
      }
    }
    boolean requiredAllVerified =
        repository.requirementsOf(investigationId, null).stream()
            .filter(RequirementRow::required)
            .allMatch(r -> latestIs(r.requirementId(), "VERIFIED"));
    boolean actionsAllVerified = support.openActions(investigationId).isEmpty();
    if (requiredAllVerified
        && actionsAllVerified
        && support.currentState(investigationId) == InvestigationState.AWAITING_VERIFICATION) {
      support.transition(
          ctx,
          scope,
          investigationId,
          InvestigationState.VERIFIED,
          null,
          "all required verifications verified");
    }
  }

  private void applyFailed(CommandContext ctx, CommandScope scope, RequirementRow req) {
    UUID investigationId = req.investigationId();
    List<ActionRow> toReopen =
        req.actionId() != null
            ? List.of(repository.findAction(req.actionId()).orElseThrow())
            : support.openActions(investigationId).stream()
                .filter(a -> support.actionState(a.actionId(), null).equals("COMPLETED_CLAIMED"))
                .toList();
    Instant now = support.now();
    for (ActionRow a : toReopen) {
      repository.insertActionState(
          a.actionId(),
          ActionState.VERIFICATION_FAILED.name(),
          "verification failed",
          ctx.actor().id(),
          now,
          scope.commandId());
      repository.insertActionState(
          a.actionId(),
          ActionState.REQUESTED.name(),
          "reopened after failed verification",
          ctx.actor().id(),
          now,
          scope.commandId());
      repository.insertNotification(
          a.assigneeId(),
          "ACTION_REOPENED",
          investigationId,
          a.actionId(),
          support.toJson(
              Map.of(
                  "reason",
                  "VERIFICATION_FAILED",
                  "requirementId",
                  req.requirementId().toString())),
          now,
          scope.commandId());
      support.event(
          ctx,
          scope,
          investigationId,
          "ACTION_REOPENED",
          Map.of("actionId", a.actionId().toString()));
    }
    if (support.currentState(investigationId) == InvestigationState.AWAITING_VERIFICATION) {
      support.transition(
          ctx,
          scope,
          investigationId,
          InvestigationState.AWAITING_ACTION,
          null,
          "verification failed; action reopened");
    }
  }

  private void applyInconclusive(
      CommandContext ctx, CommandScope scope, RequirementRow req, int attemptNo) {
    UUID investigationId = req.investigationId();
    JsonNode retry = support.tree(req.retryPolicyJson());
    int max = retry.path("maxAttempts").asInt(3);
    long interval = retry.path("intervalSeconds").asLong(60);
    Instant now = support.now();
    if (attemptNo < max) {
      if (req.method().equals(VerificationMethod.CONNECTOR_READBACK.name())) {
        outbox.publish(
            ctx.correlationId(),
            "investigation",
            investigationId.toString(),
            RETRY_EVENT,
            investigationId.toString(),
            Map.of(
                "investigationId",
                investigationId.toString(),
                "requirementId",
                req.requirementId().toString()),
            now.plusSeconds(interval));
      }
      support.event(
          ctx,
          scope,
          investigationId,
          "VERIFICATION_RETRY_SCHEDULED",
          Map.of("requirementId", req.requirementId().toString(), "afterAttempt", attemptNo));
      if (support.currentState(investigationId) == InvestigationState.AWAITING_VERIFICATION) {
        support.transition(
            ctx,
            scope,
            investigationId,
            InvestigationState.AWAITING_VERIFICATION,
            null,
            "inconclusive; retry scheduled");
      }
    } else {
      support.event(
          ctx,
          scope,
          investigationId,
          "VERIFICATION_ESCALATED",
          Map.of("requirementId", req.requirementId().toString(), "attempts", attemptNo));
      repository.insertNotification(
          support.currentVersion(investigationId).ownerId(),
          "VERIFICATION_ESCALATED",
          investigationId,
          req.requirementId(),
          support.toJson(Map.of("attempts", attemptNo)),
          now,
          scope.commandId());
    }
  }

  // ------------------------------------------------------------------ helpers

  private boolean latestIs(UUID requirementId, String result) {
    return repository.latestResult(requirementId).map(r -> r.result().equals(result)).orElse(false);
  }

  /**
   * True when a claim was recorded after {@code at}: an earlier VERIFIED no longer covers the
   * action.
   */
  private boolean claimedAfter(RequirementRow req, Instant at) {
    List<UUID> actions =
        req.actionId() != null
            ? List.of(req.actionId())
            : repository.actionsOf(req.investigationId(), null).stream()
                .map(ActionRow::actionId)
                .toList();
    for (UUID action : actions) {
      for (ClaimRow c : repository.claimsOf(action)) {
        if (c.claimedAt().isAfter(at)) {
          return true;
        }
      }
    }
    return false;
  }

  /**
   * SEC-50, the floor under every independence rule (NONE included): a person who claimed an action
   * the requirement covers cannot record or trigger its verification, whatever roles they hold. A
   * system process (the scheduled read-back) is not a claimant and is not affected.
   */
  private void requireNotClaimant(CommandContext ctx, RequirementRow req) {
    if (ctx.actor().type() != ActorType.HUMAN) {
      return;
    }
    if (claimantsOf(req).contains(ctx.actor().id())) {
      throw new AuthorisationDeniedException(
          "verification.record", "SEC-50: the claimant of an action cannot verify it");
    }
  }

  /** Everyone who claimed an action the requirement covers. */
  private Set<UUID> claimantsOf(RequirementRow req) {
    List<UUID> actions =
        req.actionId() != null
            ? List.of(req.actionId())
            : repository.actionsOf(req.investigationId(), null).stream()
                .map(ActionRow::actionId)
                .toList();
    Set<UUID> out = new java.util.HashSet<>();
    for (UUID action : actions) {
      for (ClaimRow c : repository.claimsOf(action)) {
        out.add(c.claimantId());
      }
    }
    return out;
  }

  private void requireAwaitingVerification(UUID investigationId) {
    InvestigationState state = support.currentState(investigationId);
    if (state != InvestigationState.AWAITING_VERIFICATION) {
      throw new ConflictException(
          "NOT_AWAITING_VERIFICATION",
          "The investigation is " + state + ", not awaiting verification");
    }
  }

  private RequirementRow requireRequirement(UUID requirementId) {
    return repository
        .findRequirement(requirementId)
        .orElseThrow(() -> new NotFoundException("Requirement not found"));
  }

  private static <E extends Enum<E>> E parse(Class<E> type, String value, String code) {
    try {
      return Enum.valueOf(type, value);
    } catch (IllegalArgumentException e) {
      throw new ValidationException(code, "Unknown value for " + type.getSimpleName());
    }
  }
}
