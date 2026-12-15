package com.continuum.investigation.app;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.outbox.OutboxEvent;
import com.continuum.platform.outbox.OutboxHandler;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * The outbox consumers of the investigation module. They run as the tenant's internal system actor,
 * the named process that may start a verification and reopen an investigation by rule. They never
 * decide an outcome: verification records what a source reports, and reopening restores a state the
 * rules require.
 */
public final class InvestigationHandlers {

  private InvestigationHandlers() {}

  /** A claim scheduled verification: run the read-back for one requirement. */
  @Component
  public static class VerificationDue implements OutboxHandler {

    private final VerificationService verification;
    private final JsonMapper json;

    public VerificationDue(VerificationService verification, JsonMapper json) {
      this.verification = verification;
      this.json = json;
    }

    @Override
    public String consumer() {
      return "investigation.verification-due";
    }

    @Override
    public String eventType() {
      return VerificationService.DUE_EVENT;
    }

    @Override
    public String commandType() {
      return "investigation.verification.run.system";
    }

    @Override
    public Action requiredAction() {
      return Action.VERIFICATION_RUN;
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope) {
      throw new UnsupportedOperationException("A context is required");
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope, CommandContext ctx) {
      UUID requirement =
          UUID.fromString(json.readTree(event.payloadJson()).get("requirementId").asString());
      verification.attempt(ctx, scope, requirement);
    }
  }

  /** An inconclusive result scheduled a retry. */
  @Component
  public static class VerificationRetry implements OutboxHandler {

    private final VerificationService verification;
    private final JsonMapper json;

    public VerificationRetry(VerificationService verification, JsonMapper json) {
      this.verification = verification;
      this.json = json;
    }

    @Override
    public String consumer() {
      return "investigation.verification-retry";
    }

    @Override
    public String eventType() {
      return VerificationService.RETRY_EVENT;
    }

    @Override
    public String commandType() {
      return "investigation.verification.retry.system";
    }

    @Override
    public Action requiredAction() {
      return Action.VERIFICATION_RUN;
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope) {
      throw new UnsupportedOperationException("A context is required");
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope, CommandContext ctx) {
      UUID requirement =
          UUID.fromString(json.readTree(event.payloadJson()).get("requirementId").asString());
      try {
        verification.attempt(ctx, scope, requirement);
      } catch (com.continuum.platform.error.ConflictException e) {
        // The investigation has moved on (verified, reopened or closed) since the retry was
        // scheduled.
        scope.detail("skipped", e.code());
      }
    }
  }

  /** A risk acceptance reached its expiry: reopen by rule if it is still the closing outcome. */
  @Component
  public static class RiskAcceptanceExpiry implements OutboxHandler {

    private final OutcomeService outcomes;
    private final JsonMapper json;

    public RiskAcceptanceExpiry(OutcomeService outcomes, JsonMapper json) {
      this.outcomes = outcomes;
      this.json = json;
    }

    @Override
    public String consumer() {
      return "investigation.risk-acceptance-expiry";
    }

    @Override
    public String eventType() {
      return OutcomeService.RISK_EXPIRED_EVENT;
    }

    @Override
    public String commandType() {
      return "investigation.risk_acceptance.expire";
    }

    @Override
    public Action requiredAction() {
      return Action.INVESTIGATION_SYSTEM;
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope) {
      throw new UnsupportedOperationException("A context is required");
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope, CommandContext ctx) {
      var payload = json.readTree(event.payloadJson());
      outcomes.handleRiskExpiry(
          ctx,
          scope,
          UUID.fromString(payload.get("investigationId").asString()),
          UUID.fromString(payload.get("outcomeId").asString()));
    }
  }

  /**
   * FR-I-10: a finding's condition was observed again after it had cleared. Reopens by rule an
   * investigation closed as resolved and verified on the earlier episode; never closes anything.
   */
  @Component
  public static class ContradictingEvent implements OutboxHandler {

    private final OutcomeService outcomes;
    private final JsonMapper json;

    public ContradictingEvent(OutcomeService outcomes, JsonMapper json) {
      this.outcomes = outcomes;
      this.json = json;
    }

    @Override
    public String consumer() {
      return "investigation.contradicting-event";
    }

    @Override
    public String eventType() {
      return com.continuum.intelligence.app.FindingService.RECURRED_EVENT;
    }

    @Override
    public String commandType() {
      return "investigation.reopen_on_contradicting_event";
    }

    @Override
    public Action requiredAction() {
      return Action.INVESTIGATION_SYSTEM;
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope) {
      throw new UnsupportedOperationException("A context is required");
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope, CommandContext ctx) {
      var payload = json.readTree(event.payloadJson());
      outcomes.handleContradictingEvent(
          ctx,
          scope,
          UUID.fromString(payload.get("findingId").asString()),
          UUID.fromString(payload.get("predecessorId").asString()));
    }
  }

  /**
   * FR-I-13: a periodic re-check after a verified closure is due. Reopens by rule when the source
   * no longer satisfies the requirement; never closes, never decides an outcome.
   */
  @Component
  public static class PeriodicReverification implements OutboxHandler {

    private final VerificationService verification;
    private final JsonMapper json;

    public PeriodicReverification(VerificationService verification, JsonMapper json) {
      this.verification = verification;
      this.json = json;
    }

    @Override
    public String consumer() {
      return "investigation.periodic-reverification";
    }

    @Override
    public String eventType() {
      return VerificationService.REVERIFY_EVENT;
    }

    @Override
    public String commandType() {
      return "investigation.verification.reverify.system";
    }

    @Override
    public Action requiredAction() {
      return Action.INVESTIGATION_SYSTEM;
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope) {
      throw new UnsupportedOperationException("A context is required");
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope, CommandContext ctx) {
      var payload = json.readTree(event.payloadJson());
      verification.reverify(
          ctx,
          scope,
          UUID.fromString(payload.get("investigationId").asString()),
          UUID.fromString(payload.get("requirementId").asString()),
          UUID.fromString(payload.get("outcomeId").asString()),
          payload.get("occurrence").asInt(),
          payload.get("attempt").asInt());
    }
  }
}
