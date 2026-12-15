package com.continuum.investigation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.investigation.app.InvestigationService.CreateCommand;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.app.OutcomeService.CloseCommand;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.ValidationException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * FR-I-01: an investigation is created from one or more findings, or manually. A manual
 * investigation has the same lifecycle, authorisation and history as one opened from a finding;
 * findings can be linked to it later, and a finding still belongs to at most one investigation.
 */
class ManualInvestigationIT extends InvestigationScenario {

  @Test
  void aPersonCanOpenAnInvestigationWithoutAFindingAndLinkFindingsToItLater() {
    World w = seed();

    assertThatThrownBy(
            () ->
                investigations.create(
                    w.analyst(), new CreateCommand(null, "  ", null, null, null, null)))
        .isInstanceOf(ValidationException.class)
        .extracting(e -> ((ValidationException) e).code())
        .isEqualTo("TITLE_REQUIRED");

    InvestigationView manual =
        investigations.create(
            w.analyst(),
            new CreateCommand(
                null,
                "Auditor observation: shared administrator account",
                w.owner().actor().id(),
                List.of(w.account()),
                "A shared account bypasses the leaver process",
                null));
    assertThat(manual.state()).isEqualTo("OPEN");
    assertThat(manual.priority()).isEqualTo("MEDIUM");
    assertThat(manual.findingIds()).isEmpty();
    assertThat(manual.title()).isEqualTo("Auditor observation: shared administrator account");
    assertThat(investigations.timeline(w.analyst(), manual.investigationId(), null))
        .extracting(e -> e.kind())
        .contains("CREATED", "OWNER_ASSIGNED");

    // Only people who may create investigations can; the auditor cannot.
    assertThatThrownBy(
            () ->
                investigations.create(
                    w.auditor(), new CreateCommand(null, "x", null, null, null, null)))
        .isInstanceOf(AuthorisationDeniedException.class);

    // A finding is linked to it; linking it again changes nothing.
    UUID id = manual.investigationId();
    InvestigationView linked = investigations.linkFinding(w.analyst(), id, w.findingId());
    assertThat(linked.findingIds()).containsExactly(w.findingId());
    assertThat(investigations.linkFinding(w.analyst(), id, w.findingId()).findingIds())
        .containsExactly(w.findingId());
    assertThat(investigations.timeline(w.analyst(), id, null))
        .filteredOn(e -> e.kind().equals("FINDING_LINKED"))
        .hasSize(1);

    // Asking for an investigation of that finding now returns this one; nothing new is created.
    InvestigationView again =
        investigations.create(
            w.analyst(), new CreateCommand(w.findingId(), null, null, null, null, null));
    assertThat(again.alreadyExisted()).isTrue();
    assertThat(again.investigationId()).isEqualTo(id);

    // A finding already in this investigation cannot be linked to another one.
    UUID other =
        investigations
            .create(w.analyst(), new CreateCommand(null, "Another case", null, null, null, null))
            .investigationId();
    assertThatThrownBy(() -> investigations.linkFinding(w.analyst(), other, w.findingId()))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("FINDING_ALREADY_INVESTIGATED");

    // Linking needs the right to update an investigation, and an open investigation.
    assertThatThrownBy(() -> investigations.linkFinding(w.auditor(), other, w.findingId()))
        .isInstanceOf(AuthorisationDeniedException.class);
    investigations.start(w.analyst(), other);
    outcomes.close(w.analyst(), other, new CloseCommand("FALSE_POSITIVE", "Not a real case", null));
    assertThatThrownBy(() -> investigations.linkFinding(w.analyst(), other, UUID.randomUUID()))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("INVESTIGATION_CLOSED");
  }
}
