package com.continuum.investigation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.investigation.app.ActionService.ClaimCommand;
import com.continuum.investigation.app.ActionService.RequestActionCommand;
import com.continuum.investigation.app.ApprovalService.DecisionCommand;
import com.continuum.investigation.app.InvestigationService.CreateCommand;
import com.continuum.investigation.app.InvestigationService.DetailsCommand;
import com.continuum.investigation.app.InvestigationSupport;
import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.app.InvestigationViews.ApprovalRequestView;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.app.InvestigationViews.NotificationView;
import com.continuum.investigation.app.InvestigationViews.RequirementView;
import com.continuum.investigation.app.OutcomeService.CloseCommand;
import com.continuum.investigation.app.OutcomeService.RiskProposal;
import com.continuum.investigation.app.VerificationService.AttestCommand;
import com.continuum.investigation.app.VerificationService.DefineCommand;
import com.continuum.memory.app.EvidenceService.RegisterEvidence;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.ValidationException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * The controls of Phase 4, one test per acceptance criterion: separation of duty (P4-AC-03),
 * closure cannot bypass verification (P4-AC-02), approval packages are immutable and equal to what
 * was shown (P4-AC-07), inconclusive verification retries and escalates (P4-AC-05), a risk
 * acceptance reopens the investigation when it expires (P4-AC-06), and method preference with an
 * approved exception.
 */
class InvestigationControlsIT extends InvestigationScenario {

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
                "b".repeat(64),
                null,
                "STANDARD",
                "LOW",
                null))
        .evidenceId();
  }

  private JsonNode attestationPredicate(String sourceKey) {
    return sourceKey == null
        ? JSON.valueToTree(Map.of("description", "A second person has looked"))
        : JSON.valueToTree(
            Map.of(
                "description",
                "A second person has looked",
                "sourceKey",
                sourceKey,
                "sourceRef",
                "acct-1"));
  }

  private RequirementView attestationRequirement(World w, UUID investigationId, String sourceKey) {
    return verification.define(
        w.analyst(),
        investigationId,
        new DefineCommand(
            null,
            attestationPredicate(sourceKey),
            "INDEPENDENT_ATTESTATION",
            null,
            null,
            null,
            true));
  }

  private boolean auditHas(World w, String commandType, AuditOutcome outcome) {
    return auditRecords(w.admin()).stream()
        .anyMatch(r -> r.commandType().equals(commandType) && r.outcome() == outcome);
  }

  // ------------------------------------------------------------------ P4-AC-03

  @Test
  void theClaimantCannotVerifyTheirOwnAction() {
    World w = seed();
    CommandContext dual =
        actor(
            w.tenant(), "dual-1", ActorType.HUMAN, List.of("action_owner", "verifier"), List.of());
    UUID id = investigating(w).investigationId();
    ActionView a =
        actions.request(
            w.analyst(),
            id,
            new RequestActionCommand("Disable", dual.actor().id(), "Disabled", null, "MEDIUM"));
    RequirementView req = attestationRequirement(w, id, null);
    actions.claim(dual, a.actionId(), new ClaimCommand("done", List.of()));
    UUID ev = evidenceBy(w.analyst(), "ticket-1");

    assertThatThrownBy(
            () ->
                verification.attest(
                    dual,
                    req.requirementId(),
                    new AttestCommand("VERIFIED", "I confirm", List.of(ev))))
        .isInstanceOf(AuthorisationDeniedException.class)
        .satisfies(e -> assertThat(((AuthorisationDeniedException) e).reason()).contains("SEC-50"));
    assertThat(auditHas(w, "investigation.verification.attest", AuditOutcome.DENIED)).isTrue();
    assertThat(investigations.get(w.analyst(), id, null).state())
        .isEqualTo("AWAITING_VERIFICATION");

    RequirementView ok =
        verification.attest(
            w.verifier(),
            req.requirementId(),
            new AttestCommand("VERIFIED", "Checked independently", List.of(ev)));
    assertThat(ok.latestResult()).isEqualTo("VERIFIED");
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("VERIFIED");
  }

  @Test
  void theRequesterCannotApproveTheirOwnRequestAndAnotherApproverCan() {
    World w = seed();
    CommandContext dual =
        actor(w.tenant(), "dual-2", ActorType.HUMAN, List.of("analyst", "approver"), List.of());
    UUID id = investigating(w).investigationId();
    ActionView high =
        actions.request(
            dual,
            id,
            new RequestActionCommand(
                "Rotate keys", w.iamAdmin().actor().id(), "Rotated", null, "HIGH"));
    ApprovalRequestView request = approvals.get(dual, high.approvalRequestId());
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("AWAITING_APPROVAL");

    assertThatThrownBy(
            () ->
                approvals.decide(
                    dual,
                    request.requestId(),
                    new DecisionCommand("APPROVED", "me", request.packageHash())))
        .isInstanceOf(AuthorisationDeniedException.class)
        .satisfies(e -> assertThat(((AuthorisationDeniedException) e).reason()).contains("SEC-51"));
    assertThat(auditHas(w, "investigation.approval.decide", AuditOutcome.DENIED)).isTrue();
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("AWAITING_APPROVAL");

    approvals.decide(
        w.approver(),
        request.requestId(),
        new DecisionCommand("APPROVED", "Reviewed", request.packageHash()));
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("AWAITING_ACTION");
  }

  @Test
  void theOwnerCannotAcceptTheRiskOfTheirOwnInvestigation() {
    World w = seed();
    CommandContext owner =
        actor(
            w.tenant(),
            "owner-risk",
            ActorType.HUMAN,
            List.of("analyst", "risk_acceptor"),
            List.of());
    UUID id =
        investigations
            .create(owner, new CreateCommand(w.findingId(), null, null, null, null, null))
            .investigationId();
    investigations.start(owner, id);
    ApprovalRequestView proposal =
        outcomes.proposeRiskAcceptance(
            w.analyst(),
            id,
            new RiskProposal("Compensating control", clock.instant().plus(Duration.ofDays(30))));

    assertThatThrownBy(
            () ->
                approvals.decide(
                    owner,
                    proposal.requestId(),
                    new DecisionCommand("APPROVED", "mine", proposal.packageHash())))
        .isInstanceOf(AuthorisationDeniedException.class)
        .satisfies(e -> assertThat(((AuthorisationDeniedException) e).reason()).contains("SEC-52"));
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("AWAITING_APPROVAL");
    assertThat(investigations.get(w.analyst(), id, null).outcomes()).isEmpty();

    approvals.decide(
        w.riskAcceptor(),
        proposal.requestId(),
        new DecisionCommand("APPROVED", "Accepted", proposal.packageHash()));
    InvestigationView closed = investigations.get(w.analyst(), id, null);
    assertThat(closed.state()).isEqualTo("CLOSED");
    assertThat(closed.outcome()).isEqualTo("RISK_ACCEPTED");
    // An approver without the risk_acceptor role cannot record the outcome even when not the owner
    // or requester.
    // (Asserted on a fresh request below in the expiry test.)
  }

  @Test
  void
      aPersonWithoutTheRiskAcceptorRoleCannotDecideARiskAcceptanceAndNoOneCanProposeAnExpiryInThePast() {
    World w = seed();
    UUID id = investigating(w).investigationId();
    assertThatThrownBy(
            () ->
                outcomes.proposeRiskAcceptance(
                    w.analyst(), id, new RiskProposal("x", clock.instant().minusSeconds(5))))
        .isInstanceOf(ValidationException.class)
        .extracting(e -> ((ValidationException) e).code())
        .isEqualTo("EXPIRY_IN_PAST");
    ApprovalRequestView proposal =
        outcomes.proposeRiskAcceptance(
            w.analyst(),
            id,
            new RiskProposal("Compensating control", clock.instant().plus(Duration.ofDays(30))));
    assertThatThrownBy(
            () ->
                approvals.decide(
                    w.approver(),
                    proposal.requestId(),
                    new DecisionCommand("APPROVED", "ok", proposal.packageHash())))
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("AWAITING_APPROVAL");
  }

  // ------------------------------------------------------------------ P4-AC-02

  @Test
  void closureAsResolvedIsRefusedInEveryStateBeforeVerificationAndEveryRefusalIsAudited() {
    World w = seed();
    CloseCommand resolved = new CloseCommand("RESOLVED_VERIFIED", "Closing", null);
    UUID id = open(w).investigationId();
    String openCode = refusal(w, id, resolved);
    assertThat(openCode).isEqualTo("CLOSURE_REQUIRES_VERIFIED_STATE");

    investigations.start(w.analyst(), id);
    assertThat(refusal(w, id, resolved)).isEqualTo("CLOSURE_REQUIRES_VERIFIED_STATE");

    ActionView a = requestAction(w, id, "MEDIUM");
    assertThat(refusal(w, id, resolved)).isEqualTo("CLOSURE_REQUIRES_VERIFIED_STATE");
    // The other outcomes cannot be used to get around an open action either.
    assertThat(refusal(w, id, new CloseCommand("FALSE_POSITIVE", "Not real", null)))
        .isEqualTo("CLOSURE_REQUIRES_INVESTIGATING_STATE");

    // A claim is refused until a verification requirement covers the action.
    assertThatThrownBy(() -> claim(w, a.actionId()))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("NO_VERIFICATION_REQUIREMENT");
    // Only the assignee may claim.
    readbackRequirement(w, id, a.actionId());
    assertThatThrownBy(
            () -> actions.claim(w.analyst(), a.actionId(), new ClaimCommand("done", List.of())))
        .isInstanceOf(AuthorisationDeniedException.class);

    claim(w, a.actionId());
    assertThat(refusal(w, id, resolved)).isEqualTo("CLOSURE_REQUIRES_VERIFIED_STATE");
    assertThat(investigations.get(w.analyst(), id, null).state())
        .isEqualTo("AWAITING_VERIFICATION");

    // The same bypass through the HTTP API is a 409 and is audited.
    String token = w.tenant().tokenFor("analyst-1");
    var response =
        api()
            .post(
                token,
                "/api/v1/investigations/" + id + "/outcomes",
                Map.of("kind", "RESOLVED_VERIFIED", "summary", "Sneaking it through"));
    assertThat(response.status()).isEqualTo(409);
    assertThat(
            auditRecords(w.admin()).stream()
                .filter(
                    r ->
                        r.commandType().equals("investigation.close")
                            && r.outcome() == AuditOutcome.REJECTED)
                .count())
        .isGreaterThanOrEqualTo(6);
    assertThat(investigations.get(w.analyst(), id, null).outcomes()).isEmpty();
  }

  private String refusal(World w, UUID id, CloseCommand cmd) {
    var thrown =
        org.assertj.core.api.Assertions.catchThrowable(() -> outcomes.close(w.analyst(), id, cmd));
    assertThat(thrown).isInstanceOf(ConflictException.class);
    return ((ConflictException) thrown).code();
  }

  // ------------------------------------------------------------------ P4-AC-07

  @Test
  void anApprovalPackageIsImmutableAndTheDecisionIsBoundToTheHashOfWhatWasShown() {
    World w = seed();
    UUID id = investigating(w).investigationId();
    ActionView high = requestAction(w, id, "CRITICAL");
    ApprovalRequestView shown = approvals.get(w.approver(), high.approvalRequestId());
    assertThat(shown.subjectKind()).isEqualTo("ACTION");
    assertThat(shown.decisionPackage().get("action").get("description").asString())
        .isEqualTo("Disable the account");
    // What was rendered hashes to the stated hash.
    assertThat(
            HexFormat.of().formatHex(InvestigationSupport.canonicalHash(shown.decisionPackage())))
        .isEqualTo(shown.packageHash());

    // A decision that quotes any other hash is refused: it was not what the approver was shown.
    assertThatThrownBy(
            () ->
                approvals.decide(
                    w.approver(),
                    shown.requestId(),
                    new DecisionCommand("APPROVED", "ok", "0".repeat(64))))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("PACKAGE_CHANGED");
    assertThatThrownBy(
            () ->
                approvals.decide(
                    w.approver(),
                    shown.requestId(),
                    new DecisionCommand("MAYBE", "ok", shown.packageHash())))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(
            () ->
                approvals.decide(
                    w.approver(),
                    shown.requestId(),
                    new DecisionCommand("APPROVED", " ", shown.packageHash())))
        .isInstanceOf(ValidationException.class);

    ApprovalRequestView decided =
        approvals.decide(
            w.approver(),
            shown.requestId(),
            new DecisionCommand("APPROVED", "Reviewed the package", shown.packageHash()));
    assertThat(decided.decision()).isEqualTo("APPROVED");
    assertThat(decided.packageHash()).isEqualTo(shown.packageHash());
    assertThat(
            superuser()
                .sql(
                    "select encode(package_hash_seen, 'hex') from investigation.approval where tenant_id = :t")
                .param("t", w.tenant().id())
                .query(String.class)
                .single())
        .as("the hash the approver saw is recorded with the decision")
        .isEqualTo(shown.packageHash());
    assertThatThrownBy(
            () ->
                approvals.decide(
                    w.approver(),
                    shown.requestId(),
                    new DecisionCommand("REJECTED", "again", shown.packageHash())))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("ALREADY_DECIDED");

    // The package cannot be edited, even by the database owner path used here: the table is
    // insert-only.
    assertThatThrownBy(
            () ->
                superuser()
                    .sql(
                        "update investigation.approval_request set package = '{}'::jsonb where tenant_id = :t")
                    .param("t", w.tenant().id())
                    .update())
        .hasMessageContaining("append-only");
    ApprovalRequestView after = approvals.get(w.approver(), shown.requestId());
    assertThat(
            HexFormat.of().formatHex(InvestigationSupport.canonicalHash(after.decisionPackage())))
        .isEqualTo(shown.packageHash());

    // A rejected high-impact action is withdrawn and the investigation goes back to analysis.
    UUID id2 = id;
    ActionView second =
        actions.request(
            w.analyst(),
            id2,
            new RequestActionCommand("Another", w.iamAdmin().actor().id(), "Done", null, "HIGH"));
    ApprovalRequestView r2 = approvals.get(w.approver(), second.approvalRequestId());
    approvals.decide(
        w.approver(),
        r2.requestId(),
        new DecisionCommand("REJECTED", "Not warranted", r2.packageHash()));
    InvestigationView v = investigations.get(w.analyst(), id2, null);
    assertThat(
            v.actions().stream()
                .filter(x -> x.actionId().equals(second.actionId()))
                .findFirst()
                .orElseThrow()
                .state())
        .isEqualTo("WITHDRAWN");
    assertThat(v.state()).isEqualTo("AWAITING_ACTION");
  }

  // ------------------------------------------------------------------ P4-AC-05

  @Test
  void
      anInconclusiveVerificationRetriesOnThePolicyThenEscalatesAndAPersonCanStillRunItWhenTheSourceRecovers() {
    World w = seed();
    UUID id = investigating(w).investigationId();
    ActionView a = requestAction(w, id, "MEDIUM");
    RequirementView req = readbackRequirement(w, id, a.actionId());
    w.idp().setHealth("DOWN", null, clock.instant());
    claim(w, a.actionId());

    drain();
    RequirementView first = investigations.get(w.analyst(), id, null).requirements().get(0);
    assertThat(first.attempts()).isEqualTo(1);
    assertThat(first.latestResult()).isEqualTo("INCONCLUSIVE");
    assertThat(first.results().get(0).failureReason()).isEqualTo("SOURCE_DOWN");
    assertThat(investigations.get(w.analyst(), id, null).state())
        .isEqualTo("AWAITING_VERIFICATION");

    drain(); // nothing is due yet: the retry waits for its interval
    assertThat(investigations.get(w.analyst(), id, null).requirements().get(0).attempts())
        .isEqualTo(1);

    clock.advance(Duration.ofSeconds(61));
    drain();
    assertThat(investigations.get(w.analyst(), id, null).requirements().get(0).attempts())
        .isEqualTo(2);
    assertThat(investigations.myNotifications(w.analyst(), 10)).isEmpty();

    clock.advance(Duration.ofSeconds(61));
    drain();
    RequirementView exhausted = investigations.get(w.analyst(), id, null).requirements().get(0);
    assertThat(exhausted.attempts()).isEqualTo(3);
    List<NotificationView> escalated = investigations.myNotifications(w.analyst(), 10);
    assertThat(escalated)
        .extracting(NotificationView::kind)
        .containsExactly("VERIFICATION_ESCALATED");
    assertThat(investigations.timeline(w.analyst(), id, null))
        .extracting(e -> e.kind())
        .contains("VERIFICATION_RETRY_SCHEDULED", "VERIFICATION_ESCALATED");

    clock.advance(Duration.ofHours(1));
    drain();
    assertThat(investigations.get(w.analyst(), id, null).requirements().get(0).attempts())
        .as("no more automatic retries after escalation")
        .isEqualTo(3);

    // The source recovers and the account really is disabled: a person runs the verification.
    w.idp().setHealth("HEALTHY", 0, clock.instant());
    w.idp().disable("acct-1", clock.instant());
    RequirementView done = verification.runNow(w.analyst(), req.requirementId());
    assertThat(done.latestResult()).isEqualTo("VERIFIED");
    assertThat(done.attempts()).isEqualTo(4);
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("VERIFIED");
    // The claimant cannot run it (SEC-50).
    assertThatThrownBy(() -> verification.runNow(w.iamAdmin(), req.requirementId()))
        .isInstanceOf(AuthorisationDeniedException.class);
  }

  // ------------------------------------------------------------------ P4-AC-06

  @Test
  void aRiskAcceptanceReopensTheInvestigationWhenItExpiresAndTheEarlierClosureStaysInTheHistory() {
    World w = seed();
    UUID id = investigating(w).investigationId();
    var expiry = clock.instant().plus(Duration.ofDays(30));
    ApprovalRequestView proposal =
        outcomes.proposeRiskAcceptance(
            w.owner(), id, new RiskProposal("Compensating control in place", expiry));
    approvals.decide(
        w.riskAcceptor(),
        proposal.requestId(),
        new DecisionCommand("APPROVED", "Accepted for 30 days", proposal.packageHash()));
    InvestigationView closed = investigations.get(w.analyst(), id, null);
    assertThat(closed.state()).isEqualTo("CLOSED");
    assertThat(closed.outcomes()).hasSize(1);
    assertThat(closed.outcomes().get(0).kind()).isEqualTo("RISK_ACCEPTED");
    assertThat(closed.outcomes().get(0).expiryAt()).isEqualTo(expiry);

    clock.advance(Duration.ofDays(29));
    drain();
    assertThat(investigations.get(w.analyst(), id, null).state())
        .as("not yet expired")
        .isEqualTo("CLOSED");

    clock.advance(Duration.ofDays(2));
    drain();
    InvestigationView reopened = investigations.get(w.analyst(), id, null);
    assertThat(reopened.state()).isEqualTo("OPEN");
    assertThat(reopened.outcomes()).as("the earlier closure is preserved").hasSize(1);
    assertThat(investigations.timeline(w.analyst(), id, null))
        .extracting(e -> e.kind())
        .contains("REOPENED_BY_RULE");
    assertThat(investigations.myNotifications(w.analyst(), 10))
        .extracting(NotificationView::kind)
        .contains("INVESTIGATION_REOPENED");
    var log =
        auditRecords(w.admin()).stream()
            .filter(r -> r.commandType().equals("investigation.risk_acceptance.expire"))
            .toList();
    assertThat(log).hasSize(1);
    assertThat(log.get(0).actorType()).isEqualTo(ActorType.SYSTEM);
    // The point in time before expiry still shows it closed.
    assertThat(
            investigations.get(w.analyst(), id, clock.instant().minus(Duration.ofDays(5))).state())
        .isEqualTo("CLOSED");
    assertThat(audit.verify(w.admin()).valid()).isTrue();
  }

  @Test
  void anExpiryThatArrivesAfterAPersonAlreadyReopenedChangesNothing() {
    World w = seed();
    UUID id = investigating(w).investigationId();
    ApprovalRequestView proposal =
        outcomes.proposeRiskAcceptance(
            w.owner(),
            id,
            new RiskProposal("Compensating control", clock.instant().plus(Duration.ofDays(10))));
    approvals.decide(
        w.riskAcceptor(),
        proposal.requestId(),
        new DecisionCommand("APPROVED", "ok", proposal.packageHash()));
    investigations.reopen(w.analyst(), id, "New contradicting information");
    investigations.start(w.analyst(), id);
    clock.advance(Duration.ofDays(11));
    drain();
    InvestigationView v = investigations.get(w.analyst(), id, null);
    assertThat(v.state()).as("the stale expiry event is a no-op").isEqualTo("INVESTIGATING");
    assertThat(investigations.timeline(w.analyst(), id, null))
        .extracting(e -> e.kind())
        .doesNotContain("REOPENED_BY_RULE");
    assertThat(investigations.timeline(w.analyst(), id, null))
        .extracting(e -> e.kind())
        .contains("REOPENED_BY_PERSON");
  }

  // ------------------------------------------------------------------ method preference, reopening

  @Test
  void aPersonCannotAttestWhereAConnectorCanReadBackUnlessAnApproverRecordedAnException() {
    World w = seed();
    UUID id = investigating(w).investigationId();
    ActionView a = requestAction(w, id, "MEDIUM");
    RequirementView req = attestationRequirement(w, id, "idp");
    claim(w, a.actionId());
    UUID ev = evidenceBy(w.verifier(), "review-1");
    AttestCommand attest = new AttestCommand("VERIFIED", "I checked the console", List.of(ev));

    assertThatThrownBy(() -> verification.attest(w.verifier(), req.requirementId(), attest))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("CONNECTOR_READBACK_REQUIRED");
    assertThatThrownBy(
            () ->
                verification.attest(
                    w.verifier(),
                    req.requirementId(),
                    new AttestCommand("VERIFIED", "x", List.of())))
        .isInstanceOf(ValidationException.class)
        .extracting(e -> ((ValidationException) e).code())
        .isEqualTo("EVIDENCE_REQUIRED");

    ApprovalRequestView exception =
        approvals.requestException(
            w.analyst(),
            id,
            req.requirementId(),
            "The identity provider console is the only source available today");
    approvals.decide(
        w.approver(),
        exception.requestId(),
        new DecisionCommand("APPROVED", "Exception granted", exception.packageHash()));
    RequirementView ok = verification.attest(w.verifier(), req.requirementId(), attest);
    assertThat(ok.latestResult()).isEqualTo("VERIFIED");
    assertThat(investigations.get(w.analyst(), id, null).state()).isEqualTo("VERIFIED");
    InvestigationView closed =
        outcomes.close(
            w.analyst(),
            id,
            new CloseCommand(
                "RESOLVED_VERIFIED", "Verified by attestation under an approved exception", null));
    assertThat(closed.state()).isEqualTo("CLOSED");
  }

  @Test
  void aFalsePositiveClosesFromAnalysisAndAnAuthorisedPersonCanReopenItWithTheClosureKept() {
    World w = seed();
    UUID id = investigating(w).investigationId();
    assertThatThrownBy(
            () ->
                outcomes.close(
                    w.analyst(), id, new CloseCommand("DUPLICATE", "Same as another", null)))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("CLOSURE_REQUIRES_REFERENCE");
    InvestigationView closed =
        outcomes.close(
            w.analyst(), id, new CloseCommand("FALSE_POSITIVE", "The person was rehired", null));
    assertThat(closed.state()).isEqualTo("CLOSED");
    assertThat(closed.outcome()).isEqualTo("FALSE_POSITIVE");
    assertThatThrownBy(() -> investigations.start(w.analyst(), id))
        .isInstanceOf(ConflictException.class);
    assertThatThrownBy(() -> investigations.reopen(w.auditor(), id, "no"))
        .isInstanceOf(AuthorisationDeniedException.class);
    InvestigationView reopened = investigations.reopen(w.analyst(), id, "The rehire was cancelled");
    assertThat(reopened.state()).isEqualTo("OPEN");
    assertThat(reopened.outcomes()).hasSize(1);
    assertThatThrownBy(() -> investigations.reopen(w.analyst(), id, "again"))
        .isInstanceOf(ConflictException.class);
    assertThat(investigations.timeline(w.analyst(), id, null))
        .extracting(e -> e.kind())
        .contains("OUTCOME_RECORDED", "REOPENED_BY_PERSON");
  }

  /**
   * FR-I-09: duplicate, superseded and not-applicable closures, through the service (not only the
   * state machine). Each needs the investigating state, no open actions and a reason; duplicate and
   * superseded also need a reference to an investigation that exists. The reference is kept.
   */
  @Test
  void duplicateSupersededAndNotApplicableClosuresKeepTheirReasonAndReference() {
    World w = seed();
    UUID primary = investigating(w).investigationId();
    UUID duplicate = manual(w, "Same leaver, reported again");
    UUID superseded = manual(w, "Earlier review of the same access");
    UUID notApplicable = manual(w, "Contractor account outside scope");

    // not yet investigating
    assertThatThrownBy(
            () ->
                outcomes.close(
                    w.analyst(), duplicate, new CloseCommand("DUPLICATE", "Same", primary)))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("CLOSURE_REQUIRES_INVESTIGATING_STATE");
    investigations.start(w.analyst(), duplicate);
    investigations.start(w.analyst(), superseded);
    investigations.start(w.analyst(), notApplicable);

    // the reference must be an investigation that exists in the tenant
    assertThatThrownBy(
            () ->
                outcomes.close(
                    w.analyst(),
                    duplicate,
                    new CloseCommand("DUPLICATE", "Same", UUID.randomUUID())))
        .isInstanceOf(ValidationException.class)
        .extracting(e -> ((ValidationException) e).code())
        .isEqualTo("REFERENCE_UNKNOWN");
    assertThatThrownBy(
            () ->
                outcomes.close(
                    w.analyst(), superseded, new CloseCommand("SUPERSEDED", "Replaced", null)))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("CLOSURE_REQUIRES_REFERENCE");
    // a person with no close permission cannot record any of them
    assertThatThrownBy(
            () ->
                outcomes.close(
                    w.auditor(), notApplicable, new CloseCommand("NOT_APPLICABLE", "No", null)))
        .isInstanceOf(AuthorisationDeniedException.class);
    // requesting an action moves the investigation on; it can no longer close this way
    requestAction(w, notApplicable, "LOW");
    assertThat(investigations.get(w.analyst(), notApplicable, null).state())
        .isNotEqualTo("INVESTIGATING");
    assertThatThrownBy(
            () ->
                outcomes.close(
                    w.analyst(),
                    notApplicable,
                    new CloseCommand("NOT_APPLICABLE", "Out of scope", null)))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("CLOSURE_REQUIRES_INVESTIGATING_STATE");

    InvestigationView dup =
        outcomes.close(
            w.analyst(),
            duplicate,
            new CloseCommand("DUPLICATE", "The same leaver as the primary", primary));
    assertThat(dup.state()).isEqualTo("CLOSED");
    assertThat(dup.outcome()).isEqualTo("DUPLICATE");
    assertThat(dup.outcomes()).hasSize(1);
    assertThat(dup.outcomes().get(0).referenceId()).isEqualTo(primary);
    assertThat(dup.outcomes().get(0).summary()).isEqualTo("The same leaver as the primary");

    InvestigationView sup =
        outcomes.close(
            w.analyst(),
            superseded,
            new CloseCommand("SUPERSEDED", "Replaced by the primary", primary));
    assertThat(sup.outcome()).isEqualTo("SUPERSEDED");
    assertThat(sup.outcomes().get(0).referenceId()).isEqualTo(primary);

    UUID na = manual(w, "Shared mailbox, not a person");
    investigations.start(w.analyst(), na);
    InvestigationView notApp =
        outcomes.close(
            w.analyst(), na, new CloseCommand("NOT_APPLICABLE", "Not a person's account", null));
    assertThat(notApp.outcome()).isEqualTo("NOT_APPLICABLE");
    assertThat(notApp.outcomes().get(0).referenceId()).isNull();

    // the primary is untouched by being referenced
    assertThat(investigations.get(w.analyst(), primary, null).state()).isEqualTo("INVESTIGATING");
    assertThat(investigations.timeline(w.analyst(), duplicate, null))
        .extracting(e -> e.kind())
        .contains("OUTCOME_RECORDED");
    assertThat(
            auditRecords(w.admin()).stream()
                .filter(
                    r ->
                        r.commandType().equals("investigation.close")
                            && r.outcome() == AuditOutcome.SUCCESS)
                .count())
        .isEqualTo(3);
  }

  private UUID manual(World w, String title) {
    return investigations
        .create(
            w.analyst(), new CreateCommand(null, title, w.analyst().actor().id(), null, null, null))
        .investigationId();
  }

  @Test
  void ownershipScopeAndHypothesisAreVersionedAndEarlierVersionsRemainVisibleAsOfTheirTime() {
    World w = seed();
    at(END.plus(Duration.ofHours(1)));
    InvestigationView created = open(w);
    UUID id = created.investigationId();
    assertThat(created.ownerId()).isEqualTo(w.analyst().actor().id());
    assertThat(created.hypothesis()).isEqualTo("HR to IdP sync delay");
    assertThat(created.scopeEntityIds()).contains(w.person(), w.account());

    at(END.plus(Duration.ofHours(2)));
    investigations.updateDetails(
        w.analyst(),
        id,
        new DetailsCommand(w.owner().actor().id(), null, "The termination was not propagated"));
    at(END.plus(Duration.ofHours(3)));
    investigations.updateDetails(
        w.owner(), id, new DetailsCommand(null, List.of(w.person()), null));

    InvestigationView now = investigations.get(w.analyst(), id, null);
    assertThat(now.ownerId()).isEqualTo(w.owner().actor().id());
    assertThat(now.hypothesis()).isEqualTo("The termination was not propagated");
    assertThat(now.scopeEntityIds()).containsExactly(w.person());

    InvestigationView earlier =
        investigations.get(w.analyst(), id, END.plus(Duration.ofMinutes(90)));
    assertThat(earlier.ownerId()).isEqualTo(w.analyst().actor().id());
    assertThat(earlier.hypothesis()).isEqualTo("HR to IdP sync delay");
    assertThat(earlier.scopeEntityIds()).contains(w.person(), w.account());
    InvestigationView middle =
        investigations.get(w.analyst(), id, END.plus(Duration.ofMinutes(150)));
    assertThat(middle.ownerId()).isEqualTo(w.owner().actor().id());
    assertThat(middle.scopeEntityIds()).contains(w.person(), w.account());

    assertThat(investigations.timeline(w.analyst(), id, null))
        .extracting(e -> e.kind())
        .filteredOn(k -> k.equals("DETAILS_CHANGED"))
        .hasSize(2);
    assertThatThrownBy(
            () ->
                investigations.updateDetails(
                    w.approver(), id, new DetailsCommand(null, null, "no")))
        .isInstanceOf(AuthorisationDeniedException.class);

    investigations.start(w.owner(), id);
    outcomes.close(
        w.owner(),
        id,
        new CloseCommand(
            "NOT_APPLICABLE", "The person is a contractor under another contract", null));
    assertThatThrownBy(
            () ->
                investigations.updateDetails(
                    w.owner(), id, new DetailsCommand(null, null, "too late")))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("INVESTIGATION_CLOSED");
  }
}
