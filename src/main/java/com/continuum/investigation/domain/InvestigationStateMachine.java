package com.continuum.investigation.domain;

import com.continuum.investigation.domain.Lifecycle.InvestigationState;
import com.continuum.investigation.domain.Lifecycle.OutcomeKind;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The investigation state machine of DOMAIN_MODEL 6 and its transition guards (6.1), as pure code.
 * Nothing here reads a clock, a database or an actor: given the same inputs it gives the same
 * answer, which is what lets the guards be tested exhaustively. Authorisation and separation of
 * duty are checked by the application services around it; this class decides only whether a
 * transition is lawful.
 */
public final class InvestigationStateMachine {

  private InvestigationStateMachine() {}

  private static final Map<InvestigationState, Set<InvestigationState>> EDGES =
      new EnumMap<>(InvestigationState.class);

  static {
    for (InvestigationState s : InvestigationState.values()) {
      EDGES.put(s, EnumSet.noneOf(InvestigationState.class));
    }
    edge(InvestigationState.PROPOSED, InvestigationState.OPEN);
    edge(InvestigationState.OPEN, InvestigationState.INVESTIGATING);
    edge(InvestigationState.INVESTIGATING, InvestigationState.AWAITING_APPROVAL);
    edge(InvestigationState.AWAITING_APPROVAL, InvestigationState.AWAITING_ACTION);
    edge(InvestigationState.AWAITING_APPROVAL, InvestigationState.INVESTIGATING);
    edge(InvestigationState.INVESTIGATING, InvestigationState.AWAITING_ACTION);
    edge(InvestigationState.AWAITING_ACTION, InvestigationState.ACTION_CLAIMED);
    edge(InvestigationState.ACTION_CLAIMED, InvestigationState.AWAITING_VERIFICATION);
    edge(InvestigationState.AWAITING_VERIFICATION, InvestigationState.VERIFIED);
    edge(InvestigationState.AWAITING_VERIFICATION, InvestigationState.AWAITING_ACTION);
    edge(InvestigationState.AWAITING_VERIFICATION, InvestigationState.AWAITING_VERIFICATION);
    edge(InvestigationState.VERIFIED, InvestigationState.CLOSED);
    edge(InvestigationState.INVESTIGATING, InvestigationState.CLOSED);
    edge(InvestigationState.AWAITING_ACTION, InvestigationState.AWAITING_APPROVAL);
    edge(InvestigationState.AWAITING_APPROVAL, InvestigationState.CLOSED);
    edge(InvestigationState.CLOSED, InvestigationState.OPEN);
    // Not drawn in DOMAIN_MODEL 6, needed by 6.2 ("any action state to withdrawn"): when the last
    // open action is
    // withdrawn the investigation goes back to analysis. Recorded as an addition in
    // PHASE4_IMPLEMENTATION_PLAN.
    edge(InvestigationState.AWAITING_ACTION, InvestigationState.INVESTIGATING);
  }

  private static void edge(InvestigationState from, InvestigationState to) {
    EDGES.get(from).add(to);
  }

  /** True when the diagram has an edge from {@code from} to {@code to}. */
  public static boolean allowed(InvestigationState from, InvestigationState to) {
    return EDGES.get(from).contains(to);
  }

  /** The states reachable in one step. */
  public static Set<InvestigationState> next(InvestigationState from) {
    return Set.copyOf(EDGES.get(from));
  }

  /** What the closure guards need to know about one verification requirement. */
  public record RequirementStatus(
      UUID requirementId, boolean required, boolean verifiedSinceReopen) {}

  /** What the closure guards need to know about the investigation when an outcome is proposed. */
  public record ClosureFacts(
      InvestigationState state,
      List<RequirementStatus> requirements,
      int openActions,
      boolean approvedByRiskAcceptor,
      boolean hasExpiry,
      boolean hasReason,
      boolean hasReference) {}

  /**
   * DOMAIN_MODEL 6.1. Returns the code of the first guard that fails, or empty when the closure is
   * lawful. The codes are stable API values.
   */
  public static Optional<String> closureViolation(OutcomeKind kind, ClosureFacts f) {
    switch (kind) {
      case RESOLVED_VERIFIED -> {
        if (f.state() != InvestigationState.VERIFIED) {
          return Optional.of("CLOSURE_REQUIRES_VERIFIED_STATE");
        }
        if (f.openActions() > 0) {
          return Optional.of("CLOSURE_HAS_OPEN_ACTIONS");
        }
        boolean anyRequired = f.requirements().stream().anyMatch(RequirementStatus::required);
        if (!anyRequired) {
          return Optional.of("CLOSURE_REQUIRES_A_VERIFICATION_REQUIREMENT");
        }
        for (RequirementStatus r : f.requirements()) {
          if (r.required() && !r.verifiedSinceReopen()) {
            return Optional.of("CLOSURE_REQUIREMENT_NOT_VERIFIED");
          }
        }
        return Optional.empty();
      }
      case RISK_ACCEPTED -> {
        if (f.state() != InvestigationState.AWAITING_APPROVAL) {
          return Optional.of("RISK_ACCEPTANCE_REQUIRES_APPROVAL_STATE");
        }
        if (!f.approvedByRiskAcceptor()) {
          return Optional.of("RISK_ACCEPTANCE_REQUIRES_APPROVAL");
        }
        if (!f.hasExpiry()) {
          return Optional.of("RISK_ACCEPTANCE_REQUIRES_EXPIRY");
        }
        if (!f.hasReason()) {
          return Optional.of("RISK_ACCEPTANCE_REQUIRES_JUSTIFICATION");
        }
        return Optional.empty();
      }
      case FALSE_POSITIVE, DUPLICATE, SUPERSEDED, NOT_APPLICABLE -> {
        if (f.state() != InvestigationState.INVESTIGATING) {
          return Optional.of("CLOSURE_REQUIRES_INVESTIGATING_STATE");
        }
        if (f.openActions() > 0) {
          return Optional.of("CLOSURE_HAS_OPEN_ACTIONS");
        }
        if (!f.hasReason()) {
          return Optional.of("CLOSURE_REQUIRES_REASON");
        }
        if ((kind == OutcomeKind.DUPLICATE || kind == OutcomeKind.SUPERSEDED)
            && !f.hasReference()) {
          return Optional.of("CLOSURE_REQUIRES_REFERENCE");
        }
        return Optional.empty();
      }
      default -> throw new IllegalStateException("unreachable");
    }
  }
}
