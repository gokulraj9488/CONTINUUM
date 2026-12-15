package com.continuum.platform.ai;

/**
 * The four bounded AI capabilities of Phase 5 (no others exist; there is no conversational or
 * agentic capability). The priority decides which capabilities still run when a tenant's budget is
 * nearly used (only priorities 1 and 2). Automatic capabilities run when a finding is recorded; the
 * draft narrative runs only on a person's request.
 */
public enum AiCapability {
  CONSEQUENCE_ANALYSIS(1, true),
  SIMILAR_CASES(2, true),
  SCOPE_SUGGESTION(3, true),
  DRAFT_NARRATIVE(4, false),
  /**
   * FR-I-12: drafts descriptions of remediation actions for one investigation, labelled as a draft.
   * Only on a person's request; a person creates (or not) each action, the AI never does.
   */
  DRAFT_ACTIONS(4, false),
  /**
   * AP-3: explains one finished assurance run in plain language, from its stored results and
   * evidence references. Only on a person's request; it can never change the run (ADR-033).
   */
  ASSURANCE_EXPLANATION(4, false);

  private final int priority;
  private final boolean automatic;

  AiCapability(int priority, boolean automatic) {
    this.priority = priority;
    this.automatic = automatic;
  }

  /** The kind of subject this capability works on. */
  public String subjectKind() {
    return switch (this) {
      case DRAFT_NARRATIVE, DRAFT_ACTIONS -> "INVESTIGATION";
      case ASSURANCE_EXPLANATION -> "ASSURANCE_RUN";
      default -> "FINDING";
    };
  }

  public int priority() {
    return priority;
  }

  public boolean automatic() {
    return automatic;
  }

  /** Capabilities that still run when the budget is nearly used. */
  public boolean runsNearBudgetLimit() {
    return priority <= 2;
  }
}
