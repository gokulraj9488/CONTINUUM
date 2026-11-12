package com.continuum.intelligence.domain;

import java.util.List;

/**
 * True when a proposed identity match about the root entity still awaits a human decision. The rule
 * that uses it reports "an identity could not be confirmed", never a conclusion about a person.
 */
public final class EntityResolutionReviewFunction implements RuleFunction {

  @Override
  public String name() {
    return "entity_resolution_review_required";
  }

  @Override
  public String version() {
    return "1";
  }

  @Override
  public Output apply(Input input) {
    int pending = input.snapshot().pendingReviews(input.root());
    return new Output(
        pending > 0, List.of(), pending > 0 ? List.of("IDENTITY_UNCONFIRMED") : List.of());
  }
}
