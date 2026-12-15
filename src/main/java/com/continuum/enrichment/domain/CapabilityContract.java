package com.continuum.enrichment.domain;

import com.continuum.platform.ai.AiCapability;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * The output contract of each capability (section 9.2): the closed list of topics, the alias kinds
 * a CLAIM of each topic must cite (at least one valid citation of an allowed kind), and the
 * capability's structural field. A HYPOTHESIS may cite nothing, but any citation it carries must be
 * valid.
 *
 * <p>Which capabilities need at least one valid CLAIM: consequence analysis, similar cases and the
 * draft narrative. A draft narrative made only of hypotheses is rejected (post-audit fix): it could
 * otherwise be used as the starting point of a closing summary that rests on nothing established.
 * Scope suggestions do not need a claim, because each suggestion is a separate proposal that a
 * person applies (or not) one by one, and every suggestion must still cite its entity.
 */
public enum CapabilityContract {
  CONSEQUENCE_ANALYSIS(
      AiCapability.CONSEQUENCE_ANALYSIS,
      null,
      true,
      topics(
          "ACCESS_REACH", EnumSet.of(AliasKind.F),
          "PRIVILEGE", EnumSet.of(AliasKind.F),
          "EXPOSURE_WINDOW", EnumSet.of(AliasKind.F),
          "CONTROL_IMPACT", EnumSet.of(AliasKind.F, AliasKind.X),
          "OBLIGATION_IMPACT", EnumSet.of(AliasKind.F, AliasKind.X),
          "RISK_IMPACT", EnumSet.of(AliasKind.F, AliasKind.X),
          "RECURRENCE", EnumSet.of(AliasKind.N, AliasKind.F),
          "CAUSE", EnumSet.of(AliasKind.F, AliasKind.E, AliasKind.N))),
  SIMILAR_CASES(
      AiCapability.SIMILAR_CASES,
      "comparisons",
      true,
      topics(
          "PRECEDENT", EnumSet.of(AliasKind.N, AliasKind.I),
          "OUTCOME_PATTERN", EnumSet.of(AliasKind.N, AliasKind.I),
          "DIFFERENCE", EnumSet.of(AliasKind.N, AliasKind.I, AliasKind.F))),
  SCOPE_SUGGESTION(
      AiCapability.SCOPE_SUGGESTION,
      "suggestions",
      false,
      topics(
          "ADDITIONAL_ENTITY", EnumSet.of(AliasKind.F),
          "EXCLUSION_NOTE", EnumSet.of(AliasKind.F, AliasKind.X))),
  DRAFT_NARRATIVE(
      AiCapability.DRAFT_NARRATIVE,
      "sections",
      true,
      topics(
          "SUMMARY", EnumSet.of(AliasKind.I, AliasKind.N, AliasKind.F),
          "ACTION", EnumSet.of(AliasKind.A),
          "VERIFICATION", EnumSet.of(AliasKind.R, AliasKind.V),
          "OUTCOME", EnumSet.of(AliasKind.O, AliasKind.I),
          "OPEN_POINT", EnumSet.allOf(AliasKind.class))),
  /**
   * Draft action descriptions (FR-I-12): each proposed action, as a claim, cites the finding, fact,
   * entity or investigation that makes it necessary; a completion check cites a finding, fact or
   * verification requirement. At least one claim must be valid, so a list of unfounded proposals is
   * rejected. Nothing here creates an action: a person does, after editing.
   */
  DRAFT_ACTIONS(
      AiCapability.DRAFT_ACTIONS,
      null,
      true,
      topics(
          "PROPOSED_ACTION", EnumSet.of(AliasKind.N, AliasKind.F, AliasKind.X, AliasKind.I),
          "COMPLETION_CHECK", EnumSet.of(AliasKind.N, AliasKind.F, AliasKind.R),
          "OPEN_POINT", EnumSet.allOf(AliasKind.class))),
  /**
   * An explanation of a finished assurance run: every statement cites items of that run (T). A
   * claim restates a stored result; interpretation and suggestions are hypotheses, which is what
   * keeps verified facts, AI interpretation and human action apart. At least one claim must be
   * valid, so an explanation made only of guesses is rejected.
   */
  ASSURANCE_EXPLANATION(
      AiCapability.ASSURANCE_EXPLANATION,
      null,
      true,
      topics(
          "VERDICT_BASIS", EnumSet.of(AliasKind.T),
          "TEST_RESULT", EnumSet.of(AliasKind.T),
          "EVIDENCE_SUPPORT", EnumSet.of(AliasKind.T),
          "MISSING_EVIDENCE", EnumSet.of(AliasKind.T),
          "REASSESSMENT_TRIGGER", EnumSet.of(AliasKind.T),
          "NEXT_STEP", EnumSet.of(AliasKind.T)));

  public static final Set<String> SECTION_HEADINGS =
      Set.of("SUMMARY", "ACTIONS", "VERIFICATION", "OUTCOME");

  private final AiCapability capability;
  private final String structureField;
  private final boolean requiresClaim;
  private final Map<String, Set<AliasKind>> topics;

  CapabilityContract(
      AiCapability capability,
      String structureField,
      boolean requiresClaim,
      Map<String, Set<AliasKind>> topics) {
    this.capability = capability;
    this.structureField = structureField;
    this.requiresClaim = requiresClaim;
    this.topics = topics;
  }

  public static CapabilityContract of(AiCapability c) {
    return valueOf(c.name());
  }

  public AiCapability capability() {
    return capability;
  }

  /**
   * The capability's structural field ({@code comparisons}, {@code suggestions}, {@code sections}),
   * or null.
   */
  public String structureField() {
    return structureField;
  }

  /** Whether at least one valid CLAIM must survive validation. */
  public boolean requiresClaim() {
    return requiresClaim;
  }

  public Set<String> topics() {
    return topics.keySet();
  }

  public Set<AliasKind> allowedKinds(String topic) {
    return topics.getOrDefault(topic, Set.of());
  }

  private static Map<String, Set<AliasKind>> topics(Object... kv) {
    Map<String, Set<AliasKind>> m = new LinkedHashMap<>();
    for (int i = 0; i < kv.length; i += 2) {
      @SuppressWarnings("unchecked")
      Set<AliasKind> kinds = (Set<AliasKind>) kv[i + 1];
      m.put((String) kv[i], Set.copyOf(kinds));
    }
    return java.util.Collections.unmodifiableMap(m);
  }
}
