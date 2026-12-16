package com.continuum.investigation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.app.InvestigationViews.NotificationView;
import com.continuum.investigation.app.InvestigationViews.RequirementView;
import com.continuum.investigation.app.OutcomeService.CloseCommand;
import com.continuum.investigation.app.VerificationService.DefineCommand;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.error.ValidationException;
import com.continuum.testsupport.TestDatabase;
import com.continuum.trust.app.TrustService;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * FR-I-13: periodic re-verification after closure, for controls that need ongoing assurance ("the
 * account remains disabled after 30 days"). The requirement is verified like any other before
 * closure; after a verified closure the named system process re-reads the source on a schedule. A
 * source that still satisfies the requirement leaves the investigation closed; one that no longer
 * does reopens it by rule (FR-I-10), keeps the earlier closure in the history and tells the owner.
 * Nothing is overwritten: every re-check is an insert-only result.
 */
class PeriodicReverificationIT extends InvestigationScenario {

  private static final long THIRTY_DAYS = Duration.ofDays(30).toSeconds();

  @Autowired private TrustService trust;

  private JsonNode disabledPredicate(World w) {
    return JSON.valueToTree(
        Map.of(
            "entityId",
            w.account().toString(),
            "sourceKey",
            "idp",
            "sourceRef",
            "acct-1",
            "attribute",
            "enabled",
            "expected",
            false,
            "maxAgeSeconds",
            3600));
  }

  private RequirementView periodic(World w, UUID investigationId, UUID actionId, int occurrences) {
    return verification.define(
        w.analyst(),
        investigationId,
        new DefineCommand(
            actionId,
            disabledPredicate(w),
            "CONNECTOR_READBACK",
            "SOURCE_NOT_CLAIMANT",
            JSON.valueToTree(
                Map.of(
                    "kind",
                    "periodic",
                    "intervalSeconds",
                    THIRTY_DAYS,
                    "occurrences",
                    occurrences)),
            null,
            true));
  }

  /** Investigation verified (the account really disabled) and closed as RESOLVED_VERIFIED. */
  private UUID closedVerified(World w, int occurrences) {
    at(END.plus(Duration.ofHours(1)));
    UUID id = investigating(w).investigationId();
    ActionView action = requestAction(w, id, "MEDIUM");
    periodic(w, id, action.actionId(), occurrences);
    actions.start(w.iamAdmin(), action.actionId());
    at(END.plus(Duration.ofHours(2)));
    w.idp().disable("acct-1", clock.instant());
    at(END.plus(Duration.ofHours(2)).plus(Duration.ofMinutes(5)));
    claim(w, action.actionId());
    drain();
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("VERIFIED");
    InvestigationView closed =
        outcomes.close(
            w.analyst(), id, new CloseCommand("RESOLVED_VERIFIED", "Disabled and verified", null));
    assertThat(closed.state()).isEqualTo("CLOSED");
    return id;
  }

  /**
   * Signs the records whose signature is still requested, as the outbox worker does right after
   * they are written. The V027 trigger makes a request due at the database's wall clock, while this
   * scenario runs on a simulated clock months earlier, so the worker would not consider it due yet;
   * in a deployment the two clocks agree. Only the request's due time is moved (a column the worker
   * itself reschedules) and only for this scenario's tenant, so requests left pending by other
   * tests sharing the database are neither touched nor relied on; the record and its signature are
   * produced by the product code.
   */
  private void signRequestedRecords(World w) {
    try (Connection c = TestDatabase.superuserConnection();
        PreparedStatement ps =
            c.prepareStatement(
                "UPDATE platform.outbox SET available_at = ? WHERE status = 'PENDING'"
                    + " AND event_type = 'trust.signature.requested' AND available_at > ?"
                    + " AND tenant_id = ?")) {
      Timestamp now = Timestamp.from(clock.instant());
      ps.setTimestamp(1, now);
      ps.setTimestamp(2, now);
      ps.setObject(3, w.tenant().id());
      ps.executeUpdate();
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
    drain();
  }

  private TrustService.Verification closureSignature(World w, UUID outcomeId) {
    return trust.verify(w.admin(), "investigation.outcome", outcomeId.toString());
  }

  private long eventsOfKind(World w, UUID id, String kind) {
    return investigations.timeline(w.analyst(), id, null).stream()
        .filter(e -> e.kind().equals(kind))
        .count();
  }

  @Test
  void aStillSatisfiedRequirementStaysClosedAndADriftedOneReopensByRuleKeepingTheClosure() {
    World w = seed();
    UUID id = closedVerified(w, 3);
    assertThat(eventsOfKind(w, id, "REVERIFICATION_SCHEDULED")).isEqualTo(1);
    UUID closure = investigations.get(w.analyst(), id, null).outcomes().get(0).outcomeId();
    signRequestedRecords(w);
    TrustService.Verification signedAtClosure = closureSignature(w, closure);
    assertThat(signedAtClosure.status()).isEqualTo(TrustService.Status.VALID);
    int resultsAtClosure =
        investigations.get(w.analyst(), id, null).requirements().get(0).attempts();

    // Not yet due: nothing runs.
    after(Duration.ofDays(29));
    drain();
    assertThat(investigations.get(w.analyst(), id, null).requirements().get(0).attempts())
        .isEqualTo(resultsAtClosure);

    // First occurrence: the account is still disabled. A new result, still closed.
    after(Duration.ofDays(2));
    drain();
    InvestigationView first = investigations.get(w.analyst(), id, null);
    assertThat(first.state()).isEqualTo("CLOSED");
    RequirementView req = first.requirements().get(0);
    assertThat(req.attempts()).isEqualTo(resultsAtClosure + 1);
    assertThat(req.latestResult()).isEqualTo("VERIFIED");
    assertThat(eventsOfKind(w, id, "REVERIFICATION_VERIFIED")).isEqualTo(1);

    // Someone re-enables the account outside CONTINUUM. The next occurrence finds it.
    w.idp().enable("acct-1", clock.instant());
    after(Duration.ofDays(31));
    drain();
    InvestigationView reopened = investigations.get(w.analyst(), id, null);
    assertThat(reopened.state()).isEqualTo("OPEN");
    assertThat(reopened.requirements().get(0).latestResult()).isEqualTo("FAILED");
    assertThat(reopened.outcomes()).as("the earlier closure is kept").hasSize(1);
    assertThat(reopened.outcomes().get(0).kind()).isEqualTo("RESOLVED_VERIFIED");
    // The original signed closure is the same record, unchanged: its signature still verifies.
    assertThat(reopened.outcomes().get(0).outcomeId()).isEqualTo(closure);
    TrustService.Verification afterReopen = closureSignature(w, closure);
    assertThat(afterReopen.status()).isEqualTo(TrustService.Status.VALID);
    assertThat(afterReopen.digest()).isEqualTo(signedAtClosure.digest());
    assertThat(afterReopen.signedAt()).isEqualTo(signedAtClosure.signedAt());
    assertThat(eventsOfKind(w, id, "REOPENED_BY_RULE")).isEqualTo(1);
    assertThat(investigations.myNotifications(w.analyst(), 10))
        .extracting(NotificationView::kind)
        .contains("INVESTIGATION_REOPENED");

    // No further re-check runs once the investigation is no longer closed by that outcome.
    int attempts = reopened.requirements().get(0).attempts();
    after(Duration.ofDays(31));
    drain();
    assertThat(investigations.get(w.analyst(), id, null).requirements().get(0).attempts())
        .isEqualTo(attempts);

    // Attributable to the named system process, and the audit chain still verifies.
    var log =
        auditRecords(w.admin()).stream()
            .filter(r -> r.commandType().equals("investigation.verification.reverify.system"))
            .toList();
    assertThat(log).hasSizeGreaterThanOrEqualTo(2);
    assertThat(log).allSatisfy(r -> assertThat(r.actorType()).isEqualTo(ActorType.SYSTEM));
    assertThat(audit.verify(w.admin()).valid()).isTrue();

    // As of the day after closure the investigation was closed.
    assertThat(investigations.get(w.analyst(), id, END.plus(Duration.ofDays(1))).state())
        .isEqualTo("CLOSED");
  }

  @Test
  void theScheduleEndsAfterTheStatedNumberOfOccurrences() {
    World w = seed();
    UUID id = closedVerified(w, 1);
    after(Duration.ofDays(31));
    drain();
    assertThat(eventsOfKind(w, id, "REVERIFICATION_COMPLETED")).isEqualTo(1);
    int attempts = investigations.get(w.analyst(), id, null).requirements().get(0).attempts();
    after(Duration.ofDays(62));
    drain();
    InvestigationView later = investigations.get(w.analyst(), id, null);
    assertThat(later.requirements().get(0).attempts()).isEqualTo(attempts);
    assertThat(later.state()).isEqualTo("CLOSED");
  }

  @Test
  void aReopeningByAPersonBeforeTheDueDateMakesTheReCheckANoOp() {
    World w = seed();
    UUID id = closedVerified(w, 2);
    int attempts = investigations.get(w.analyst(), id, null).requirements().get(0).attempts();
    investigations.reopen(w.analyst(), id, "New contradicting information");
    after(Duration.ofDays(31));
    drain();
    InvestigationView v = investigations.get(w.analyst(), id, null);
    assertThat(v.requirements().get(0).attempts()).isEqualTo(attempts);
    assertThat(eventsOfKind(w, id, "REOPENED_BY_RULE")).isZero();
  }

  @Test
  void periodicTimingIsValidated() {
    World w = seed();
    UUID id = investigating(w).investigationId();
    assertThatThrownBy(
            () ->
                verification.define(
                    w.analyst(),
                    id,
                    new DefineCommand(
                        null,
                        JSON.valueToTree(Map.of("description", "A second person has looked")),
                        "INDEPENDENT_ATTESTATION",
                        null,
                        JSON.valueToTree(
                            Map.of("kind", "periodic", "intervalSeconds", 3600, "occurrences", 2)),
                        null,
                        true)))
        .isInstanceOf(ValidationException.class)
        .extracting(e -> ((ValidationException) e).code())
        .isEqualTo("PERIODIC_NEEDS_READBACK");
    for (Map<String, Object> bad :
        java.util.List.<Map<String, Object>>of(
            Map.of("kind", "periodic", "intervalSeconds", 10, "occurrences", 2),
            Map.of("kind", "periodic", "intervalSeconds", 3600, "occurrences", 0),
            Map.of("kind", "periodic", "intervalSeconds", 3600, "occurrences", 25))) {
      assertThatThrownBy(
              () ->
                  verification.define(
                      w.analyst(),
                      id,
                      new DefineCommand(
                          null,
                          disabledPredicate(w),
                          "CONNECTOR_READBACK",
                          null,
                          JSON.valueToTree(bad),
                          null,
                          true)))
          .isInstanceOf(ValidationException.class)
          .extracting(e -> ((ValidationException) e).code())
          .isEqualTo("TIMING_INVALID");
    }
    assertThatThrownBy(
            () ->
                verification.define(
                    w.analyst(),
                    id,
                    new DefineCommand(
                        null,
                        disabledPredicate(w),
                        "CONNECTOR_READBACK",
                        null,
                        JSON.valueToTree(Map.of("kind", "whenever")),
                        null,
                        true)))
        .isInstanceOf(ValidationException.class)
        .extracting(e -> ((ValidationException) e).code())
        .isEqualTo("TIMING_NOT_SUPPORTED");
  }
}
