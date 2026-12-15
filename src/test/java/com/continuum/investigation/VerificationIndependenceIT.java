package com.continuum.investigation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.investigation.app.ActionService.ClaimCommand;
import com.continuum.investigation.app.ActionService.RequestActionCommand;
import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.app.InvestigationViews.RequirementView;
import com.continuum.investigation.app.VerificationService.AttestCommand;
import com.continuum.investigation.app.VerificationService.DefineCommand;
import com.continuum.memory.app.EvidenceService.RegisterEvidence;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ValidationException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Verification independence (SEC-50, FR-I-06, DOMAIN_MODEL 7), after the release-readiness audit
 * found that the stored independence rule was never applied and that the claimant check of a
 * person-triggered read-back was untested (the role check refused first).
 *
 * <p>The rules as implemented: SEC-50 is a floor under every rule (a claimant never verifies their
 * own action, whatever roles they hold); SOURCE_NOT_CLAIMANT also refuses an attestation that cites
 * evidence registered by a claimant; SOURCE_IS_SYSTEM_OF_RECORD accepts only connector read-back;
 * NONE (low-impact actions only) adds nothing above the floor; TWO_PERSON (attestations only) needs
 * a VERIFIED attestation from two different people who are not claimants.
 */
class VerificationIndependenceIT extends InvestigationScenario {

  private UUID evidenceBy(CommandContext ctx, String title) {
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

  private boolean auditHas(World w, String commandType, AuditOutcome outcome) {
    return auditRecords(w.admin()).stream()
        .anyMatch(r -> r.commandType().equals(commandType) && r.outcome() == outcome);
  }

  private RequirementView requirement(World w, UUID investigationId) {
    return investigations.get(w.analyst(), investigationId, null).requirements().get(0);
  }

  private RequirementView attestation(World w, UUID investigationId, UUID actionId, String rule) {
    JsonNode predicate =
        JSON.valueToTree(Map.of("description", "A second person confirmed the change"));
    return verification.define(
        w.analyst(),
        investigationId,
        new DefineCommand(actionId, predicate, "INDEPENDENT_ATTESTATION", rule, null, null, true));
  }

  @Test
  void anActionOwnerWithoutTheAnalystRoleCannotRunAReadbackAndNothingChanges() {
    World w = seed();
    UUID id = investigating(w).investigationId();
    ActionView a = requestAction(w, id, "MEDIUM");
    RequirementView req = readbackRequirement(w, id, a.actionId());
    claim(w, a.actionId()); // the event that would run the system read-back is not delivered yet
    CommandContext otherOwner = humanWithRole(w.tenant(), "owner-2", "action_owner");

    assertThatThrownBy(() -> verification.runNow(otherOwner, req.requirementId()))
        .isInstanceOf(AuthorisationDeniedException.class)
        .satisfies(
            e -> assertThat(((AuthorisationDeniedException) e).reason()).doesNotContain("SEC-50"));
    assertThat(auditHas(w, "investigation.verification.run", AuditOutcome.DENIED)).isTrue();
    assertThat(requirement(w, id).attempts()).isZero();
    assertThat(investigations.get(w.analyst(), id, null).state())
        .isEqualTo("AWAITING_VERIFICATION");
  }

  @Test
  void aClaimantWhoAlsoHoldsTheAnalystRoleCannotRunTheReadbackOfTheirOwnClaim() {
    World w = seed();
    CommandContext analystOwner =
        actor(
            w.tenant(),
            "analyst-owner-1",
            ActorType.HUMAN,
            List.of("analyst", "action_owner"),
            List.of());
    UUID id = investigating(w).investigationId();
    ActionView a =
        actions.request(
            w.analyst(),
            id,
            new RequestActionCommand(
                "Disable the account",
                analystOwner.actor().id(),
                "The account is disabled in the identity provider",
                null,
                "MEDIUM"));
    RequirementView req = readbackRequirement(w, id, a.actionId());
    w.idp().disable("acct-1", clock.instant());
    actions.claim(analystOwner, a.actionId(), new ClaimCommand("I disabled it", List.of()));

    // The role allows verification.run; SEC-50 still refuses, and nothing is recorded.
    assertThatThrownBy(() -> verification.runNow(analystOwner, req.requirementId()))
        .isInstanceOf(AuthorisationDeniedException.class)
        .satisfies(e -> assertThat(((AuthorisationDeniedException) e).reason()).contains("SEC-50"));
    assertThat(auditHas(w, "investigation.verification.run", AuditOutcome.DENIED)).isTrue();
    assertThat(requirement(w, id).attempts()).isZero();
    assertThat(requirement(w, id).latestResult()).isNull();
    assertThat(investigations.get(w.analyst(), id, null).state())
        .isEqualTo("AWAITING_VERIFICATION");

    // A different analyst, who claimed nothing, can.
    RequirementView done = verification.runNow(w.analyst(), req.requirementId());
    assertThat(done.latestResult()).isEqualTo("VERIFIED");
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("VERIFIED");
  }

  @Test
  void theSystemReadbackRunsOnItsOwnAfterTheClaim() {
    World w = seed();
    UUID id = investigating(w).investigationId();
    ActionView a = requestAction(w, id, "MEDIUM");
    readbackRequirement(w, id, a.actionId());
    w.idp().disable("acct-1", clock.instant());
    claim(w, a.actionId());
    drain(); // the verification_due event, delivered as the system process
    RequirementView r = requirement(w, id);
    assertThat(r.attempts()).isEqualTo(1);
    assertThat(r.latestResult()).isEqualTo("VERIFIED");
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("VERIFIED");
  }

  @Test
  void theStoredIndependenceRuleChangesWhatIsAccepted() {
    World w = seed();
    UUID id = investigating(w).investigationId();

    // SOURCE_IS_SYSTEM_OF_RECORD cannot be combined with a human method.
    assertThatThrownBy(() -> attestation(w, id, null, "SOURCE_IS_SYSTEM_OF_RECORD"))
        .isInstanceOf(ValidationException.class)
        .satisfies(
            e ->
                assertThat(((ValidationException) e).code())
                    .isEqualTo("INDEPENDENCE_RULE_INCOMPATIBLE"));

    // SOURCE_NOT_CLAIMANT: the verifier cannot rely on evidence the claimant registered.
    ActionView medium = requestAction(w, id, "MEDIUM");
    RequirementView strict = attestation(w, id, medium.actionId(), "SOURCE_NOT_CLAIMANT");
    UUID claimantEvidence = evidenceBy(w.iamAdmin(), "claimant-screenshot");
    UUID independentEvidence = evidenceBy(w.analyst(), "analyst-check");
    claim(w, medium.actionId());
    assertThatThrownBy(
            () ->
                verification.attest(
                    w.verifier(),
                    strict.requirementId(),
                    new AttestCommand("VERIFIED", "Seen", List.of(claimantEvidence))))
        .isInstanceOf(AuthorisationDeniedException.class)
        .satisfies(
            e -> assertThat(((AuthorisationDeniedException) e).reason()).contains("FR-I-06"));
    assertThat(auditHas(w, "investigation.verification.attest", AuditOutcome.DENIED)).isTrue();
    assertThat(requirement(w, id).attempts()).isZero();
    RequirementView accepted =
        verification.attest(
            w.verifier(),
            strict.requirementId(),
            new AttestCommand("VERIFIED", "Checked myself", List.of(independentEvidence)));
    assertThat(accepted.latestResult()).isEqualTo("VERIFIED");
  }

  @Test
  void underTheNoneRuleTheClaimantsEvidenceIsAcceptedButTheClaimantStillCannotVerify() {
    World w = seed();
    CommandContext ownerVerifier =
        actor(
            w.tenant(),
            "owner-verifier-1",
            ActorType.HUMAN,
            List.of("action_owner", "verifier"),
            List.of());
    UUID id = investigating(w).investigationId();
    ActionView low =
        actions.request(
            w.analyst(),
            id,
            new RequestActionCommand(
                "Update the runbook", ownerVerifier.actor().id(), "Runbook updated", null, "LOW"));
    RequirementView none = attestation(w, id, low.actionId(), "NONE");
    UUID claimantEvidence = evidenceBy(ownerVerifier, "runbook-diff");
    actions.claim(ownerVerifier, low.actionId(), new ClaimCommand("Updated", List.of()));

    // The floor holds under NONE: the claimant cannot verify their own action (SEC-50).
    assertThatThrownBy(
            () ->
                verification.attest(
                    ownerVerifier,
                    none.requirementId(),
                    new AttestCommand("VERIFIED", "Mine", List.of(claimantEvidence))))
        .isInstanceOf(AuthorisationDeniedException.class)
        .satisfies(e -> assertThat(((AuthorisationDeniedException) e).reason()).contains("SEC-50"));
    assertThat(requirement(w, id).attempts()).isZero();

    // Unlike SOURCE_NOT_CLAIMANT, another verifier may cite the claimant's evidence.
    RequirementView accepted =
        verification.attest(
            w.verifier(),
            none.requirementId(),
            new AttestCommand("VERIFIED", "Diff reviewed", List.of(claimantEvidence)));
    assertThat(accepted.latestResult()).isEqualTo("VERIFIED");
  }

  @Test
  void noneIsRefusedForAnythingButALowImpactAction() {
    World w = seed();
    UUID id = investigating(w).investigationId();
    ActionView medium = requestAction(w, id, "MEDIUM");
    assertThatThrownBy(() -> attestation(w, id, medium.actionId(), "NONE"))
        .isInstanceOf(ValidationException.class);
  }

  /**
   * FR-I-06 two-person rule: a VERIFIED attestation counts only when a second, different person
   * also attests VERIFIED. The first is recorded as INCONCLUSIVE (awaiting the second person) and
   * changes nothing; the first person cannot be the second; a read-back cannot use the rule.
   */
  @Test
  void underTheTwoPersonRuleASecondDifferentPersonMustAlsoAttest() {
    World w = seed();
    UUID id = investigating(w).investigationId();
    ActionView medium = requestAction(w, id, "MEDIUM");

    assertThatThrownBy(() -> readbackRequirementWithRule(w, id, medium.actionId(), "TWO_PERSON"))
        .isInstanceOf(ValidationException.class)
        .satisfies(
            e ->
                assertThat(((ValidationException) e).code())
                    .isEqualTo("INDEPENDENCE_RULE_INCOMPATIBLE"));

    RequirementView twoPerson = attestation(w, id, medium.actionId(), "TWO_PERSON");
    assertThat(twoPerson.independenceRule()).isEqualTo("TWO_PERSON");
    UUID claimantEvidence = evidenceBy(w.iamAdmin(), "claimant-note");
    UUID first = evidenceBy(w.verifier(), "first-check");
    claim(w, medium.actionId());

    // the claimant's own evidence is refused, as under SOURCE_NOT_CLAIMANT
    assertThatThrownBy(
            () ->
                verification.attest(
                    w.verifier(),
                    twoPerson.requirementId(),
                    new AttestCommand("VERIFIED", "Seen", List.of(claimantEvidence))))
        .isInstanceOf(AuthorisationDeniedException.class);

    RequirementView afterFirst =
        verification.attest(
            w.verifier(),
            twoPerson.requirementId(),
            new AttestCommand("VERIFIED", "I checked it", List.of(first)));
    assertThat(afterFirst.latestResult()).isEqualTo("INCONCLUSIVE");
    assertThat(afterFirst.attempts()).isEqualTo(1);
    assertThat(investigations.get(w.analyst(), id, null).state())
        .isEqualTo("AWAITING_VERIFICATION");

    // the same person again is not a second person
    assertThatThrownBy(
            () ->
                verification.attest(
                    w.verifier(),
                    twoPerson.requirementId(),
                    new AttestCommand("VERIFIED", "Again", List.of(first))))
        .isInstanceOf(AuthorisationDeniedException.class)
        .satisfies(
            e -> assertThat(((AuthorisationDeniedException) e).reason()).contains("two-person"));
    assertThat(requirement(w, id).attempts()).isEqualTo(1);

    CommandContext secondVerifier = humanWithRole(w.tenant(), "verifier-2", "verifier");
    UUID second = evidenceBy(secondVerifier, "second-check");
    RequirementView done =
        verification.attest(
            secondVerifier,
            twoPerson.requirementId(),
            new AttestCommand("VERIFIED", "I checked it too", List.of(second)));
    assertThat(done.latestResult()).isEqualTo("VERIFIED");
    assertThat(done.attempts()).isEqualTo(2);
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("VERIFIED");
  }

  @Test
  void underTheTwoPersonRuleOneFailedAttestationCountsAtOnce() {
    World w = seed();
    UUID id = investigating(w).investigationId();
    ActionView medium = requestAction(w, id, "MEDIUM");
    RequirementView twoPerson = attestation(w, id, medium.actionId(), "TWO_PERSON");
    UUID seen = evidenceBy(w.verifier(), "still-enabled");
    claim(w, medium.actionId());
    RequirementView failed =
        verification.attest(
            w.verifier(),
            twoPerson.requirementId(),
            new AttestCommand("FAILED", "Still enabled", List.of(seen)));
    assertThat(failed.latestResult()).isEqualTo("FAILED");
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("AWAITING_ACTION");
  }
}
