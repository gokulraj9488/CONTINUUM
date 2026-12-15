package com.continuum.investigation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.app.InvestigationViews.RequirementView;
import com.continuum.investigation.app.VerificationService.AttestCommand;
import com.continuum.investigation.app.VerificationService.DefineCommand;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.ValidationException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * FR-I-05 "timing (immediate, scheduled, periodic)": a scheduled requirement is checked at a stated
 * time T and not before. A read-back runs by itself at T (or when every action is claimed, if that
 * is later); nobody can run it early, and an attestation is refused before T. Closure as "resolved,
 * verified" therefore cannot happen before T. A template cannot carry a fixed date.
 */
class ScheduledVerificationIT extends InvestigationScenario {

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

  private JsonNode scheduled(Instant at) {
    return JSON.valueToTree(Map.of("kind", "scheduled", "at", at.toString()));
  }

  private long eventsOfKind(World w, UUID id, String kind) {
    return investigations.timeline(w.analyst(), id, null).stream()
        .filter(e -> e.kind().equals(kind))
        .count();
  }

  @Test
  void aScheduledReadBackRunsAtItsTimeAndNotBefore() {
    World w = seed();
    at(END.plus(Duration.ofHours(1)));
    UUID id = investigating(w).investigationId();
    ActionView action = requestAction(w, id, "MEDIUM");
    Instant t = END.plus(Duration.ofDays(3));
    RequirementView req =
        verification.define(
            w.analyst(),
            id,
            new DefineCommand(
                action.actionId(),
                disabledPredicate(w),
                "CONNECTOR_READBACK",
                "SOURCE_NOT_CLAIMANT",
                scheduled(t),
                null,
                true));
    assertThat(req.timing().path("kind").asString()).isEqualTo("scheduled");
    assertThat(req.timing().path("at").asString()).isEqualTo(t.toString());

    actions.start(w.iamAdmin(), action.actionId());
    w.idp().disable("acct-1", clock.instant());
    after(Duration.ofMinutes(5));
    claim(w, action.actionId());
    drain();

    // Claimed, but nothing is checked before T; the timeline says when it will be.
    var v = investigations.get(w.analyst(), id, null);
    assertThat(v.state()).isEqualTo("AWAITING_VERIFICATION");
    assertThat(v.requirements().get(0).attempts()).isZero();
    assertThat(eventsOfKind(w, id, "VERIFICATION_DUE_AT")).isEqualTo(1);
    assertThatThrownBy(() -> verification.runNow(w.analyst(), req.requirementId()))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("VERIFICATION_NOT_DUE");

    // A day before T: still nothing.
    at(t.minus(Duration.ofDays(1)));
    drain();
    assertThat(investigations.get(w.analyst(), id, null).requirements().get(0).attempts()).isZero();

    // At T the named system process reads the source; the account is disabled, so it verifies.
    at(t.plus(Duration.ofMinutes(1)));
    drain();
    var after = investigations.get(w.analyst(), id, null);
    assertThat(after.requirements().get(0).attempts()).isEqualTo(1);
    assertThat(after.requirements().get(0).latestResult()).isEqualTo("VERIFIED");
    assertThat(after.state()).isEqualTo("VERIFIED");
    assertThat(audit.verify(w.admin()).valid()).isTrue();
  }

  @Test
  void anAttestationIsRefusedBeforeItsScheduledTime() {
    World w = seed();
    at(END.plus(Duration.ofHours(1)));
    UUID id = investigating(w).investigationId();
    ActionView action = requestAction(w, id, "MEDIUM");
    Instant t = END.plus(Duration.ofDays(2));
    RequirementView req =
        verification.define(
            w.analyst(),
            id,
            new DefineCommand(
                null,
                JSON.valueToTree(Map.of("description", "A second person reviewed the change")),
                "INDEPENDENT_ATTESTATION",
                "SOURCE_NOT_CLAIMANT",
                scheduled(t),
                null,
                true));
    actions.start(w.iamAdmin(), action.actionId());
    claim(w, action.actionId());
    drain();
    AttestCommand attest = new AttestCommand("VERIFIED", "Reviewed", List.of(UUID.randomUUID()));
    assertThatThrownBy(() -> verification.attest(w.verifier(), req.requirementId(), attest))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("VERIFICATION_NOT_DUE");
    assertThat(investigations.get(w.analyst(), id, null).requirements().get(0).attempts()).isZero();
  }

  @Test
  void scheduledTimingIsValidated() {
    World w = seed();
    at(END.plus(Duration.ofHours(1)));
    UUID id = investigating(w).investigationId();
    for (JsonNode timing :
        List.of(
            JSON.valueToTree(Map.of("kind", "scheduled")),
            JSON.valueToTree(Map.of("kind", "scheduled", "at", "next tuesday")),
            scheduled(clock.instant().minus(Duration.ofMinutes(1))),
            scheduled(clock.instant().plus(Duration.ofDays(367))),
            JSON.valueToTree(Map.of("kind", "whenever")))) {
      assertThatThrownBy(
              () ->
                  verification.define(
                      w.analyst(),
                      id,
                      new DefineCommand(
                          null,
                          disabledPredicate(w),
                          "CONNECTOR_READBACK",
                          "SOURCE_NOT_CLAIMANT",
                          timing,
                          null,
                          true)))
          .as(timing.toString())
          .isInstanceOf(ValidationException.class)
          .extracting(e -> ((ValidationException) e).code())
          .isIn("TIMING_INVALID", "TIMING_NOT_SUPPORTED");
    }
  }
}
