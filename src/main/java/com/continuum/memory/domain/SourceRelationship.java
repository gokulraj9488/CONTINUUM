package com.continuum.memory.domain;

import java.util.UUID;

/**
 * Identifies "the same source" for equal-rank supersession and for idempotency. For observed,
 * derived and inferred facts it is the source system key. For human assertions it is the asserting
 * person, so two people who disagree produce a preserved conflict instead of one silently
 * overwriting the other.
 */
public final class SourceRelationship {

  public static final String MANUAL = "manual";
  public static final String DERIVATION = "continuum.derivation";
  public static final String INFERENCE = "continuum.inference";

  private SourceRelationship() {}

  public static String of(Basis basis, String sourceSystemKey, UUID actorId) {
    return basis == Basis.ASSERTED ? MANUAL + ":" + actorId : sourceSystemKey;
  }
}
