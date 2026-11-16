package com.continuum.enrichment.app;

import java.util.Set;

/** Request states (section 13) and the AI actor (SEC-54). */
public final class EnrichmentStates {

  /** The named system actor every AI step runs as. It holds only the role ai_system. */
  public static final String AI_SUBJECT = "system:continuum-ai";

  public static final String EVENT_INVOKE = "enrichment.invoke";
  public static final String EVENT_FINDING_RECORDED = "intelligence.finding.recorded";

  public static final String QUEUED = "QUEUED";
  public static final String RUNNING = "RUNNING";
  public static final String RETRY_SCHEDULED = "RETRY_SCHEDULED";
  public static final String COMPLETED = "COMPLETED";
  public static final String COMPLETED_NO_CASES = "COMPLETED_NO_CASES";
  public static final String SKIPPED_DISABLED = "SKIPPED_DISABLED";
  public static final String SKIPPED_POLICY = "SKIPPED_POLICY";
  public static final String SKIPPED_BUDGET = "SKIPPED_BUDGET";
  public static final String SKIPPED_BUDGET_RESERVE = "SKIPPED_BUDGET_RESERVE";
  public static final String REJECTED = "REJECTED";
  public static final String FAILED = "FAILED";
  public static final String DISCARDED_KILLED = "DISCARDED_KILLED";

  public static final Set<String> IN_PROGRESS = Set.of(QUEUED, RUNNING, RETRY_SCHEDULED);

  /** At most this many provider attempts per request, across fallbacks and retry rounds. */
  public static final int MAX_ATTEMPTS = 12;

  private EnrichmentStates() {}

  public static boolean terminal(String state) {
    return !IN_PROGRESS.contains(state);
  }
}
