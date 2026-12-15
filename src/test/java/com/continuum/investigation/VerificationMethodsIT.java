package com.continuum.investigation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.app.InvestigationViews.RequirementView;
import com.continuum.investigation.app.VerificationService.AttestCommand;
import com.continuum.investigation.app.VerificationService.DefineCommand;
import com.continuum.memory.app.EvidenceService.RegisterEvidence;
import com.continuum.memory.app.EvidenceService.RetainEvidence;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.ValidationException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * FR-I-05 verification methods beyond read-back and a person's own attestation:
 *
 * <ul>
 *   <li>DOCUMENT_EVIDENCE: verified by a person who is not the claimant, on a document that
 *       CONTINUUM itself keeps and has fingerprinted. A reference to a document elsewhere is
 *       refused.
 *   <li>EXTERNAL_ATTESTATION: an attestation by a party outside the organisation, recorded by a
 *       person who is not the claimant, naming who attested and their reference, and resting on the
 *       kept attestation document.
 * </ul>
 *
 * Both keep every existing rule: the claimant cannot record the result, and a read-back still takes
 * precedence where one is possible.
 */
class VerificationMethodsIT extends InvestigationScenario {

  private UUID reference(CommandContext ctx, String title) {
    return evidence
        .register(
            ctx,
            new RegisterEvidence(
                "DOCUMENT",
                title,
                "d",
                "grc",
                "ref-" + title,
                "c".repeat(64),
                null,
                "STANDARD",
                "LOW",
                null))
        .evidenceId();
  }

  private UUID kept(CommandContext ctx, String title, String text) {
    return evidence
        .registerWithContent(
            ctx,
            new RetainEvidence(
                new RegisterEvidence(
                    "DOCUMENT",
                    title,
                    "d",
                    "grc",
                    "file-" + title,
                    null,
                    null,
                    "STANDARD",
                    "LOW",
                    null),
                "text/plain",
                text.getBytes(StandardCharsets.UTF_8)))
        .evidenceId();
  }

  private RequirementView requirement(World w, UUID investigationId, String method) {
    return verification.define(
        w.analyst(),
        investigationId,
        new DefineCommand(
            null,
            JSON.valueToTree(Map.of("description", "The access review was signed off")),
            method,
            "SOURCE_NOT_CLAIMANT",
            null,
            null,
            true));
  }

  private record Started(UUID id, UUID actionId) {}

  private Started started(World w) {
    at(END.plus(Duration.ofHours(1)));
    UUID id = investigating(w).investigationId();
    ActionView action = requestAction(w, id, "MEDIUM");
    actions.start(w.iamAdmin(), action.actionId());
    return new Started(id, action.actionId());
  }

  private static String code(Throwable e) {
    return e instanceof ConflictException c ? c.code() : ((ValidationException) e).code();
  }

  @Test
  void documentEvidenceNeedsADocumentThatContinuumKeeps() {
    World w = seed();
    Started st = started(w);
    UUID id = st.id();
    RequirementView req = requirement(w, id, "DOCUMENT_EVIDENCE");
    claim(w, st.actionId());
    drain();

    UUID ref = reference(w.verifier(), "review-ref");
    assertThatThrownBy(
            () ->
                verification.attest(
                    w.verifier(),
                    req.requirementId(),
                    new AttestCommand("VERIFIED", "Signed off", List.of(ref))))
        .extracting(VerificationMethodsIT::code)
        .isEqualTo("DOCUMENT_NOT_RETAINED");
    assertThatThrownBy(
            () ->
                verification.attest(
                    w.verifier(),
                    req.requirementId(),
                    new AttestCommand("VERIFIED", "Signed off", List.of(ref), "Auditor", "R-1")))
        .extracting(VerificationMethodsIT::code)
        .isEqualTo("EXTERNAL_FIELDS_NOT_APPLICABLE");
    assertThat(investigations.get(w.analyst(), id, null).requirements().get(0).attempts()).isZero();

    UUID doc = kept(w.verifier(), "review-signed", "Access review Q1 signed by the owner");
    RequirementView ok =
        verification.attest(
            w.verifier(),
            req.requirementId(),
            new AttestCommand("VERIFIED", "Signed review attached", List.of(ref, doc)));
    assertThat(ok.latestResult()).isEqualTo("VERIFIED");
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("VERIFIED");
    String recorded =
        superuser()
            .sql(
                "select evidence::text from investigation.verification_result"
                    + " where requirement_id = :r")
            .param("r", req.requirementId())
            .query(String.class)
            .single();
    assertThat(recorded).contains(doc.toString()).contains("retainedDocumentIds");
    assertThat(audit.verify(w.admin()).valid()).isTrue();
  }

  @Test
  void anExternalAttestationNamesTheAttestorAndTheirReferenceAndRestsOnAKeptDocument() {
    World w = seed();
    Started st = started(w);
    UUID id = st.id();
    RequirementView req = requirement(w, id, "EXTERNAL_ATTESTATION");
    claim(w, st.actionId());
    drain();
    UUID letter = kept(w.verifier(), "auditor-letter", "We confirm the account was removed.");

    for (AttestCommand missing :
        List.of(
            new AttestCommand("VERIFIED", "Letter received", List.of(letter)),
            new AttestCommand("VERIFIED", "Letter received", List.of(letter), " ", "L-7"),
            new AttestCommand("VERIFIED", "Letter received", List.of(letter), "Ext Audit LLP", ""),
            new AttestCommand(
                "VERIFIED", "Letter received", List.of(letter), "x".repeat(201), "L-7"))) {
      assertThatThrownBy(() -> verification.attest(w.verifier(), req.requirementId(), missing))
          .extracting(VerificationMethodsIT::code)
          .isEqualTo("EXTERNAL_ATTESTATION_FIELDS_REQUIRED");
    }
    UUID ref = reference(w.verifier(), "letter-ref");
    assertThatThrownBy(
            () ->
                verification.attest(
                    w.verifier(),
                    req.requirementId(),
                    new AttestCommand(
                        "VERIFIED", "Letter received", List.of(ref), "Ext Audit LLP", "L-7")))
        .extracting(VerificationMethodsIT::code)
        .isEqualTo("DOCUMENT_NOT_RETAINED");

    // The claimant cannot record it, whatever the method.
    assertThatThrownBy(
            () ->
                verification.attest(
                    w.iamAdmin(),
                    req.requirementId(),
                    new AttestCommand(
                        "VERIFIED", "Letter received", List.of(letter), "Ext Audit LLP", "L-7")))
        .isInstanceOf(com.continuum.platform.error.AuthorisationDeniedException.class);

    RequirementView ok =
        verification.attest(
            w.verifier(),
            req.requirementId(),
            new AttestCommand(
                "VERIFIED", "Letter received", List.of(letter), " Ext Audit LLP ", "L-7"));
    assertThat(ok.latestResult()).isEqualTo("VERIFIED");
    String recorded =
        superuser()
            .sql(
                "select evidence::text from investigation.verification_result"
                    + " where requirement_id = :r")
            .param("r", req.requirementId())
            .query(String.class)
            .single();
    assertThat(recorded).contains("\"attestedBy\": \"Ext Audit LLP\"").contains("L-7");
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("VERIFIED");
  }

  @Test
  void anIndependentAttestationStillAcceptsAReference() {
    World w = seed();
    Started st = started(w);
    RequirementView req = requirement(w, st.id(), "INDEPENDENT_ATTESTATION");
    claim(w, st.actionId());
    drain();
    UUID ref = reference(w.verifier(), "looked");
    RequirementView ok =
        verification.attest(
            w.verifier(),
            req.requirementId(),
            new AttestCommand("VERIFIED", "I looked myself", List.of(ref)));
    assertThat(ok.latestResult()).isEqualTo("VERIFIED");
  }
}
