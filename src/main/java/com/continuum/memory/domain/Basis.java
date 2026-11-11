package com.continuum.memory.domain;

/**
 * The epistemic basis of a fact (ADR-014). Rank decides supersession: observed (4) > derived (3) >
 * asserted (2) > inferred (1). A claim is never an observation, and an AI inference never outranks
 * anything else.
 */
public enum Basis {
  OBSERVED(4),
  DERIVED(3),
  ASSERTED(2),
  INFERRED(1);

  private final int rank;

  Basis(int rank) {
    this.rank = rank;
  }

  public int rank() {
    return rank;
  }
}
