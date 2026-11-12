package com.continuum.intelligence.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * A parsed rule (ADR-015). A rule is data: a closed vocabulary of conditions over memory, not code.
 * It cannot loop, define variables beyond named bindings, or call anything except a registered,
 * versioned rule function. Parsing and validation live in {@link RuleParser}.
 */
public record Rule(
    String ruleKey,
    String title,
    String rootType,
    List<Trigger> triggers,
    List<Clause> conditions,
    Map<String, Duration> freshness,
    Output output,
    Instant effectiveFrom,
    Instant effectiveTo) {

  public enum Direction {
    OUT,
    IN
  }

  public enum Quantifier {
    ANY,
    ALL,
    NONE
  }

  /** Where the root entity of an evaluation comes from, given the fact that triggered it. */
  public enum RootKind {
    /** The subject of the recorded fact. */
    SELF,
    /** The object of the recorded relationship fact. */
    OBJECT,
    /** An entity reached from the fact's subject through one relationship. */
    VIA
  }

  public record RootRef(RootKind kind, String predicate, Direction direction) {}

  /**
   * A recorded fact with this predicate (or the pseudo trigger "match-decision") evaluates the
   * rule.
   */
  public record Trigger(String predicate, RootRef root) {}

  public sealed interface Clause permits FactClause, RelatedClause, TimeClause, FunctionClause {}

  /** Test applied to an attribute value: eq, neq, in, exists, absent, before, after. */
  public record Test(String op, Object value) {}

  public record FactClause(
      String bind,
      String entity,
      String predicate,
      Test test,
      Quantifier quantifier,
      boolean unknownIfMissing)
      implements Clause {}

  public record RelatedClause(
      String bind, String from, String predicate, Direction direction, Quantifier quantifier)
      implements Clause {}

  /** True once {@code elapsedAtLeast} has passed since a fact's valid time or timestamp value. */
  public record TimeClause(String entity, String predicate, String field, Duration elapsedAtLeast)
      implements Clause {}

  public record FunctionClause(String name, String version, Map<String, String> args)
      implements Clause {}

  public record Escalation(String entity, String predicate, String op, Object value, String to) {}

  /** One step of consequence analysis: follow a relationship from a bound set. */
  public record Step(
      String name, String from, String predicate, Direction direction, String unknownIfEmpty) {}

  public record Output(
      String findingType,
      String baseSeverity,
      List<Escalation> escalations,
      List<String> affected,
      List<Step> consequence) {}
}
