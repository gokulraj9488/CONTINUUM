package com.continuum.assurance.app;

import com.continuum.assurance.domain.AssuranceModel.AssessedAccount;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * The family-specific part of a submitted assessment. {@link AssessmentParser} reads and validates
 * the shared envelope (source, claims, evidence references, strict unknown-field rejection); the
 * codec of the assessment's family reads and validates the rest and writes it into the canonical
 * content, in a fixed key order, so the same submission always hashes the same (ADR-031).
 */
interface AssessmentCodec {

  /**
   * The family section of an assessment: a declared count, the accounts the producer says it
   * reviewed (privileged access review) and a campaign description (recertification). Parts a
   * family does not use are empty.
   */
  record Section(int declaredCount, List<AssessedAccount> accounts, Map<String, Object> campaign) {
    Section(int declaredCount, List<AssessedAccount> accounts) {
      this(declaredCount, accounts, Map.of());
    }
  }

  /** The {@code controlFamily} value this codec handles. */
  String family();

  /** Top-level field names this family adds to the envelope. */
  Set<String> fields();

  /** Reads and validates the family-specific fields; throws a validation error when invalid. */
  Section parse(JsonNode root);

  /** Adds the family-specific fields to the canonical content (a sorted map). */
  void writeCanonical(Map<String, Object> content, AssessmentParser.Parsed parsed);
}
