package com.continuum.integration.connector.synthetic;

import java.time.Instant;
import java.util.Optional;

/** A scripted synthetic HR system. It reports hires, changes and terminations. */
public final class SyntheticHris extends SyntheticSource {

  public SyntheticHris(String sourceKey) {
    super(sourceKey);
  }

  public String hire(String personRef, String displayName, String email, Instant at) {
    return emit(
        "person.employment.started",
        at,
        data(
            "personRef",
            personRef,
            "effectiveAt",
            at.toString(),
            "displayName",
            displayName,
            "email",
            email));
  }

  public String terminate(String personRef, Instant at) {
    return emit(
        "person.employment.terminated",
        at,
        data("personRef", personRef, "effectiveAt", at.toString(), "reason", "scripted"));
  }

  @Override
  public Optional<ReadbackResult> readBack(String entityType, String externalRef) {
    return Optional.empty();
  }
}
