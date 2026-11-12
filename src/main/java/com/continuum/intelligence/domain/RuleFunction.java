package com.continuum.intelligence.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Complex logic that the declarative vocabulary cannot express lives in code as a named, versioned,
 * tested function, and a rule refers to it by name (ADR-015). A function is pure: it reads only the
 * snapshot it is given and returns a result.
 */
public interface RuleFunction {

  record Input(
      UUID root,
      Map<String, Set<UUID>> bindings,
      Snapshot snapshot,
      Instant evaluationTime,
      Map<String, String> args) {}

  record Output(boolean matched, List<UUID> citedFactIds, List<String> unknownCodes) {}

  String name();

  String version();

  Output apply(Input input);
}
