package com.continuum.investigation;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.investigation.domain.InvestigationStateMachine;
import com.continuum.investigation.domain.InvestigationStateMachine.ClosureFacts;
import com.continuum.investigation.domain.InvestigationStateMachine.RequirementStatus;
import com.continuum.investigation.domain.Lifecycle.InvestigationState;
import com.continuum.investigation.domain.Lifecycle.OutcomeKind;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * DOMAIN_MODEL 6 and 6.1 as executable specification. The expected edges are written out here
 * independently of the implementation, and every ordered pair of states is checked, so an added or
 * a missing transition fails the test.
 */
class InvestigationStateMachineTest {

  private static final Map<InvestigationState, Set<InvestigationState>> EXPECTED =
      Map.of(
          InvestigationState.PROPOSED, EnumSet.of(InvestigationState.OPEN),
          InvestigationState.OPEN, EnumSet.of(InvestigationState.INVESTIGATING),
          InvestigationState.INVESTIGATING,
              EnumSet.of(
                  InvestigationState.AWAITING_APPROVAL,
                  InvestigationState.AWAITING_ACTION,
                  InvestigationState.CLOSED),
          InvestigationState.AWAITING_APPROVAL,
              EnumSet.of(
                  InvestigationState.AWAITING_ACTION,
                  InvestigationState.INVESTIGATING,
                  InvestigationState.CLOSED),
          InvestigationState.AWAITING_ACTION,
              EnumSet.of(
                  InvestigationState.ACTION_CLAIMED,
                  InvestigationState.AWAITING_APPROVAL,
                  // not in the diagram: the last open action was withdrawn (documented addition)
                  InvestigationState.INVESTIGATING),
          InvestigationState.ACTION_CLAIMED, EnumSet.of(InvestigationState.AWAITING_VERIFICATION),
          InvestigationState.AWAITING_VERIFICATION,
              EnumSet.of(
                  InvestigationState.VERIFIED,
                  InvestigationState.AWAITING_ACTION,
                  InvestigationState.AWAITING_VERIFICATION),
          InvestigationState.VERIFIED, EnumSet.of(InvestigationState.CLOSED),
          InvestigationState.CLOSED, EnumSet.of(InvestigationState.OPEN));

  @Test
  void everyOrderedPairOfStatesIsAllowedExactlyWhenTheSpecificationSaysSo() {
    for (InvestigationState from : InvestigationState.values()) {
      for (InvestigationState to : InvestigationState.values()) {
        boolean expected = EXPECTED.get(from).contains(to);
        assertThat(InvestigationStateMachine.allowed(from, to))
            .as("%s -> %s", from, to)
            .isEqualTo(expected);
      }
    }
  }

  @Test
  void aClosedInvestigationCanOnlyBeReopenedAndNothingSkipsVerification() {
    assertThat(InvestigationStateMachine.next(InvestigationState.CLOSED))
        .containsExactly(InvestigationState.OPEN);
    // The only way to VERIFIED is from AWAITING_VERIFICATION.
    for (InvestigationState from : InvestigationState.values()) {
      assertThat(InvestigationStateMachine.allowed(from, InvestigationState.VERIFIED))
          .isEqualTo(from == InvestigationState.AWAITING_VERIFICATION);
    }
    // resolved_verified can only follow VERIFIED: the only ways into CLOSED are from VERIFIED
    // (resolved),
    // INVESTIGATING (the no-action outcomes) and AWAITING_APPROVAL (risk accepted).
    for (InvestigationState from : InvestigationState.values()) {
      boolean intoClosed = InvestigationStateMachine.allowed(from, InvestigationState.CLOSED);
      assertThat(intoClosed)
          .isEqualTo(
              from == InvestigationState.VERIFIED
                  || from == InvestigationState.INVESTIGATING
                  || from == InvestigationState.AWAITING_APPROVAL);
    }
  }

  private static ClosureFacts facts(
      InvestigationState state, List<RequirementStatus> reqs, int openActions) {
    return new ClosureFacts(state, reqs, openActions, false, false, true, false);
  }

  private static RequirementStatus req(boolean required, boolean verified) {
    return new RequirementStatus(UUID.randomUUID(), required, verified);
  }

  @Test
  void resolvedVerifiedNeedsTheVerifiedStateEveryRequiredVerificationAndNoOpenAction() {
    var ok = facts(InvestigationState.VERIFIED, List.of(req(true, true)), 0);
    assertThat(InvestigationStateMachine.closureViolation(OutcomeKind.RESOLVED_VERIFIED, ok))
        .isEmpty();

    for (InvestigationState wrong : InvestigationState.values()) {
      if (wrong == InvestigationState.VERIFIED) {
        continue;
      }
      assertThat(
              InvestigationStateMachine.closureViolation(
                  OutcomeKind.RESOLVED_VERIFIED, facts(wrong, List.of(req(true, true)), 0)))
          .contains("CLOSURE_REQUIRES_VERIFIED_STATE");
    }
    assertThat(
            InvestigationStateMachine.closureViolation(
                OutcomeKind.RESOLVED_VERIFIED,
                facts(InvestigationState.VERIFIED, List.of(req(true, true)), 1)))
        .contains("CLOSURE_HAS_OPEN_ACTIONS");
    assertThat(
            InvestigationStateMachine.closureViolation(
                OutcomeKind.RESOLVED_VERIFIED,
                facts(InvestigationState.VERIFIED, List.of(req(true, true), req(true, false)), 0)))
        .contains("CLOSURE_REQUIREMENT_NOT_VERIFIED");
    // A requirement that is not required does not block; but at least one required requirement must
    // exist.
    assertThat(
            InvestigationStateMachine.closureViolation(
                OutcomeKind.RESOLVED_VERIFIED,
                facts(InvestigationState.VERIFIED, List.of(req(true, true), req(false, false)), 0)))
        .isEmpty();
    assertThat(
            InvestigationStateMachine.closureViolation(
                OutcomeKind.RESOLVED_VERIFIED,
                facts(InvestigationState.VERIFIED, List.of(req(false, true)), 0)))
        .contains("CLOSURE_REQUIRES_A_VERIFICATION_REQUIREMENT");
    assertThat(
            InvestigationStateMachine.closureViolation(
                OutcomeKind.RESOLVED_VERIFIED, facts(InvestigationState.VERIFIED, List.of(), 0)))
        .contains("CLOSURE_REQUIRES_A_VERIFICATION_REQUIREMENT");
  }

  @Test
  void riskAcceptanceNeedsAnApprovalByARiskAcceptorAnExpiryAndAJustification() {
    var base =
        new ClosureFacts(
            InvestigationState.AWAITING_APPROVAL, List.of(), 0, true, true, true, false);
    assertThat(InvestigationStateMachine.closureViolation(OutcomeKind.RISK_ACCEPTED, base))
        .isEmpty();
    assertThat(
            InvestigationStateMachine.closureViolation(
                OutcomeKind.RISK_ACCEPTED,
                new ClosureFacts(
                    InvestigationState.INVESTIGATING, List.of(), 0, true, true, true, false)))
        .contains("RISK_ACCEPTANCE_REQUIRES_APPROVAL_STATE");
    assertThat(
            InvestigationStateMachine.closureViolation(
                OutcomeKind.RISK_ACCEPTED,
                new ClosureFacts(
                    InvestigationState.AWAITING_APPROVAL, List.of(), 0, false, true, true, false)))
        .contains("RISK_ACCEPTANCE_REQUIRES_APPROVAL");
    assertThat(
            InvestigationStateMachine.closureViolation(
                OutcomeKind.RISK_ACCEPTED,
                new ClosureFacts(
                    InvestigationState.AWAITING_APPROVAL, List.of(), 0, true, false, true, false)))
        .contains("RISK_ACCEPTANCE_REQUIRES_EXPIRY");
    assertThat(
            InvestigationStateMachine.closureViolation(
                OutcomeKind.RISK_ACCEPTED,
                new ClosureFacts(
                    InvestigationState.AWAITING_APPROVAL, List.of(), 0, true, true, false, false)))
        .contains("RISK_ACCEPTANCE_REQUIRES_JUSTIFICATION");
  }

  @Test
  void theOtherOutcomesNeedAReasonAndTheInvestigatingStateAndSomeNeedAReference() {
    for (OutcomeKind kind :
        List.of(
            OutcomeKind.FALSE_POSITIVE,
            OutcomeKind.NOT_APPLICABLE,
            OutcomeKind.DUPLICATE,
            OutcomeKind.SUPERSEDED)) {
      boolean needsReference = kind == OutcomeKind.DUPLICATE || kind == OutcomeKind.SUPERSEDED;
      var ok =
          new ClosureFacts(
              InvestigationState.INVESTIGATING, List.of(), 0, false, false, true, needsReference);
      assertThat(InvestigationStateMachine.closureViolation(kind, ok)).as("%s", kind).isEmpty();
      assertThat(
              InvestigationStateMachine.closureViolation(
                  kind,
                  new ClosureFacts(
                      InvestigationState.OPEN, List.of(), 0, false, false, true, needsReference)))
          .contains("CLOSURE_REQUIRES_INVESTIGATING_STATE");
      assertThat(
              InvestigationStateMachine.closureViolation(
                  kind,
                  new ClosureFacts(
                      InvestigationState.INVESTIGATING,
                      List.of(),
                      0,
                      false,
                      false,
                      false,
                      needsReference)))
          .contains("CLOSURE_REQUIRES_REASON");
      if (needsReference) {
        assertThat(
                InvestigationStateMachine.closureViolation(
                    kind,
                    new ClosureFacts(
                        InvestigationState.INVESTIGATING, List.of(), 0, false, false, true, false)))
            .contains("CLOSURE_REQUIRES_REFERENCE");
      }
    }
  }
}
