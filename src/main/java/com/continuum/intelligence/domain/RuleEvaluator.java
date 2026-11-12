package com.continuum.intelligence.domain;

import com.continuum.intelligence.domain.EvaluationResult.Freshness;
import com.continuum.intelligence.domain.EvaluationResult.Outcome;
import com.continuum.intelligence.domain.EvaluationResult.PathStep;
import com.continuum.intelligence.domain.EvaluationResult.Unknown;
import com.continuum.intelligence.domain.Rule.Clause;
import com.continuum.intelligence.domain.Rule.Direction;
import com.continuum.intelligence.domain.Rule.Escalation;
import com.continuum.intelligence.domain.Rule.FactClause;
import com.continuum.intelligence.domain.Rule.FunctionClause;
import com.continuum.intelligence.domain.Rule.Quantifier;
import com.continuum.intelligence.domain.Rule.RelatedClause;
import com.continuum.intelligence.domain.Rule.Step;
import com.continuum.intelligence.domain.Rule.Test;
import com.continuum.intelligence.domain.Rule.TimeClause;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.FactView;
import com.continuum.memory.domain.ResolvedEntry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Pure, deterministic rule evaluation. The result is a function of (rule, root, snapshot,
 * evaluation time) and nothing else: no clock, no randomness, no I/O, and inputs are visited in a
 * stable order. Running it twice on the same inputs gives the same result and the same hash.
 *
 * <p>Relationship traversal reports linkage (these things are connected through these facts). It
 * never claims that one thing caused another.
 */
public final class RuleEvaluator {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final int MAX_SET = 500;
  private static final List<String> SEVERITY_ORDER = List.of("LOW", "MEDIUM", "HIGH", "CRITICAL");

  private RuleEvaluator() {}

  public static EvaluationResult evaluate(
      Rule rule,
      UUID root,
      Snapshot snapshot,
      Instant evaluationTime,
      Map<String, RuleFunction> functions) {
    Run run = new Run(rule, root, snapshot, evaluationTime, functions);
    return run.execute();
  }

  private static final class Run {
    private final Rule rule;
    private final UUID root;
    private final Snapshot snap;
    private final Instant now;
    private final Map<String, RuleFunction> functions;
    private final Map<String, Set<UUID>> bindings = new LinkedHashMap<>();
    private final Map<UUID, FactView> cited = new LinkedHashMap<>();
    private final List<PathStep> paths = new ArrayList<>();
    private final List<Unknown> unknowns = new ArrayList<>();
    private final List<Freshness> freshness = new ArrayList<>();
    private final List<String> trace = new ArrayList<>();
    private Instant dueAt;

    Run(Rule rule, UUID root, Snapshot snap, Instant now, Map<String, RuleFunction> functions) {
      this.rule = rule;
      this.root = root;
      this.snap = snap;
      this.now = now;
      this.functions = functions;
      bindings.put("root", new LinkedHashSet<>(List.of(root)));
    }

    EvaluationResult execute() {
      Outcome outcome = Outcome.MATCH;
      for (int i = 0; i < rule.conditions().size(); i++) {
        Clause c = rule.conditions().get(i);
        Tri t = evaluate(c, i);
        if (t == Tri.FALSE) {
          outcome = Outcome.NO_MATCH;
          break;
        }
        if (t == Tri.UNKNOWN) {
          outcome = Outcome.INDETERMINATE;
          break;
        }
      }
      String severity = null;
      if (outcome == Outcome.MATCH) {
        for (Step s : rule.output().consequence()) {
          step(s);
        }
        severity = severity();
        degradedSources();
      }
      return build(outcome, severity);
    }

    // ------------------------------------------------------------ clauses

    private enum Tri {
      TRUE,
      FALSE,
      UNKNOWN
    }

    private Tri evaluate(Clause c, int index) {
      String at = "conditions[" + index + "]";
      return switch (c) {
        case FactClause f -> fact(f, at);
        case RelatedClause r -> related(r, at);
        case TimeClause t -> time(t, at);
        case FunctionClause f -> function(f, at);
      };
    }

    private Tri fact(FactClause c, String at) {
      Set<UUID> matched = new LinkedHashSet<>();
      boolean indeterminate = false;
      List<UUID> entities = sorted(bindings.get(c.entity()));
      for (UUID e : entities) {
        List<ResolvedEntry> entries = entriesOf(e, c.predicate(), false);
        if (entries.isEmpty()) {
          if (c.test().op().equals("absent")) {
            matched.add(e);
          } else if (c.unknownIfMissing()) {
            unknowns.add(new Unknown("NO_FACT", e, c.predicate()));
            indeterminate = true;
          }
          continue;
        }
        if (c.test().op().equals("absent")) {
          continue;
        }
        boolean any = false;
        for (ResolvedEntry en : entries) {
          if (en.status() == ResolvedEntry.Status.DISPUTED) {
            unknowns.add(new Unknown("DISPUTED_FACT", e, c.predicate()));
            indeterminate = true;
            continue;
          }
          FactView f = en.effective();
          if (f == null || f.erased()) {
            continue;
          }
          cite(f);
          fresh(e, c.predicate(), en);
          if (test(c.test(), f)) {
            any = true;
          }
        }
        if (any) {
          matched.add(e);
        }
      }
      boolean ok =
          switch (c.quantifier()) {
            case ANY -> !matched.isEmpty();
            case ALL -> !entities.isEmpty() && matched.size() == entities.size();
            case NONE -> matched.isEmpty();
          };
      trace.add(
          at + " fact " + c.predicate() + " " + c.test().op() + " -> " + (ok ? "true" : "false"));
      if (!ok && indeterminate) {
        return Tri.UNKNOWN;
      }
      if (ok && c.bind() != null) {
        bindings.put(c.bind(), c.quantifier() == Quantifier.NONE ? new LinkedHashSet<>() : matched);
      }
      return ok ? Tri.TRUE : Tri.FALSE;
    }

    private Tri related(RelatedClause c, String at) {
      Set<UUID> targets =
          traverse(c.bind() == null ? "check" : c.bind(), c.from(), c.predicate(), c.direction());
      boolean ok = c.quantifier() == Quantifier.NONE ? targets.isEmpty() : !targets.isEmpty();
      trace.add(
          at
              + " related "
              + c.predicate()
              + " "
              + c.direction()
              + " -> "
              + (ok ? "true" : "false"));
      if (ok && c.bind() != null) {
        bindings.put(c.bind(), c.quantifier() == Quantifier.NONE ? new LinkedHashSet<>() : targets);
      }
      return ok ? Tri.TRUE : Tri.FALSE;
    }

    private Tri time(TimeClause c, String at) {
      boolean ok = false;
      for (UUID e : sorted(bindings.get(c.entity()))) {
        for (ResolvedEntry en : entriesOf(e, c.predicate(), false)) {
          if (en.status() == ResolvedEntry.Status.DISPUTED || en.effective() == null) {
            continue;
          }
          FactView f = en.effective();
          cite(f);
          Instant base = c.field().equals("validFrom") ? f.validFrom() : instantOf(f.valueJson());
          if (base == null) {
            continue;
          }
          Instant due = base.plus(c.elapsedAtLeast());
          if (!due.isAfter(now)) {
            ok = true;
          } else {
            dueAt = earliest(dueAt, due);
          }
        }
      }
      trace.add(at + " time " + c.predicate() + " -> " + (ok ? "true" : "false"));
      return ok ? Tri.TRUE : Tri.FALSE;
    }

    private Tri function(FunctionClause c, String at) {
      RuleFunction fn = functions.get(c.name() + ":" + c.version());
      if (fn == null) {
        unknowns.add(new Unknown("FUNCTION_UNAVAILABLE", root, null));
        trace.add(at + " function " + c.name() + " -> unavailable");
        return Tri.UNKNOWN;
      }
      RuleFunction.Output out =
          fn.apply(
              new RuleFunction.Input(root, new LinkedHashMap<>(bindings), snap, now, c.args()));
      for (UUID id : out.citedFactIds()) {
        // cited by id only; the function returns no view, so confidence ignores them
        cited.putIfAbsent(id, null);
      }
      for (String code : out.unknownCodes()) {
        unknowns.add(new Unknown(code, root, null));
      }
      trace.add(at + " function " + c.name() + " v" + c.version() + " -> " + out.matched());
      return out.matched() ? Tri.TRUE : Tri.FALSE;
    }

    // ------------------------------------------------------------ traversal and tests

    private Set<UUID> traverse(String name, String from, String predicate, Direction dir) {
      Set<UUID> targets = new LinkedHashSet<>();
      for (UUID e : sorted(bindings.get(from))) {
        for (ResolvedEntry en : entriesOf(e, predicate, dir == Direction.IN)) {
          if (en.status() == ResolvedEntry.Status.DISPUTED) {
            unknowns.add(new Unknown("DISPUTED_FACT", e, predicate));
            continue;
          }
          FactView f = en.effective();
          if (f == null || f.erased()) {
            continue;
          }
          UUID to = dir == Direction.OUT ? f.objectEntityId() : f.subjectEntityId();
          if (to == null) {
            continue;
          }
          if (targets.size() >= MAX_SET) {
            unknowns.add(new Unknown("TRUNCATED", e, predicate));
            continue;
          }
          targets.add(to);
          cite(f);
          paths.add(
              new PathStep(
                  name, e, predicate, dir == Direction.OUT ? "out" : "in", to, f.factId()));
        }
      }
      return targets;
    }

    private void step(Step s) {
      Set<UUID> targets = traverse(s.name(), s.from(), s.predicate(), s.direction());
      bindings.put(s.name(), targets);
      if (targets.isEmpty() && s.unknownIfEmpty() != null) {
        unknowns.add(new Unknown(s.unknownIfEmpty(), root, s.predicate()));
      }
      trace.add("consequence " + s.name() + " -> " + targets.size());
    }

    private boolean test(Test t, FactView f) {
      String op = t.op();
      switch (op) {
        case "exists" -> {
          return true;
        }
        case "eq" -> {
          return sameValue(f.valueJson(), t.value());
        }
        case "neq" -> {
          return !sameValue(f.valueJson(), t.value());
        }
        case "in" -> {
          for (Object v : (List<?>) t.value()) {
            if (sameValue(f.valueJson(), v)) {
              return true;
            }
          }
          return false;
        }
        case "before", "after" -> {
          Instant value = instantOf(f.valueJson());
          if (value == null) {
            return false;
          }
          boolean ok = op.equals("before") ? value.isBefore(now) : value.isAfter(now);
          if (!ok && op.equals("before")) {
            dueAt = earliest(dueAt, value);
          }
          return ok;
        }
        default -> {
          return false;
        }
      }
    }

    private static boolean sameValue(String valueJson, Object expected) {
      if (valueJson == null) {
        return false;
      }
      JsonNode actual = JSON.readTree(valueJson);
      return actual.equals(JSON.valueToTree(expected));
    }

    private static Instant instantOf(String valueJson) {
      if (valueJson == null) {
        return null;
      }
      try {
        String text = JSON.readTree(valueJson).asString();
        if (text == null) {
          return null;
        }
        return text.length() == 10
            ? LocalDate.parse(text).atStartOfDay().toInstant(ZoneOffset.UTC)
            : Instant.parse(text);
      } catch (RuntimeException e) {
        return null;
      }
    }

    private List<ResolvedEntry> entriesOf(UUID entity, String predicate, boolean incoming) {
      return snap.entries(entity, incoming).stream()
          .filter(e -> e.predicate().equals(predicate))
          .toList();
    }

    private void cite(FactView f) {
      cited.put(f.factId(), f);
    }

    private void fresh(UUID entity, String predicate, ResolvedEntry entry) {
      Duration max = rule.freshness().get(predicate);
      if (max == null) {
        return;
      }
      Instant observed = entry.effective().recordedAt();
      for (FactView c : entry.corroborating()) {
        if (c.recordedAt().isAfter(observed)) {
          observed = c.recordedAt();
        }
      }
      long age = Math.max(0, Duration.between(observed, now).toSeconds());
      freshness.add(
          new Freshness(
              entity,
              predicate,
              entry.effective().factId(),
              observed,
              age,
              max.toSeconds(),
              age > max.toSeconds()));
    }

    private static Instant earliest(Instant a, Instant b) {
      return a == null || b.isBefore(a) ? b : a;
    }

    private static List<UUID> sorted(Set<UUID> ids) {
      List<UUID> l = new ArrayList<>(ids);
      l.sort(Comparator.comparing(UUID::toString));
      return l;
    }

    /** A finding that relies on a source whose health is degraded says so. */
    private void degradedSources() {
      Set<String> keys = new java.util.TreeSet<>();
      for (FactView f : cited.values()) {
        if (f != null && f.basis() == Basis.OBSERVED && f.sourceSystemKey() != null) {
          keys.add(f.sourceSystemKey());
        }
      }
      for (String key : keys) {
        String health = snap.sourceHealth(key);
        if (health.equals("DEGRADED") || health.equals("DOWN")) {
          unknowns.add(new Unknown("SOURCE_DEGRADED", root, key));
        }
      }
    }

    // ------------------------------------------------------------ severity, confidence, result

    private String severity() {
      String severity = rule.output().baseSeverity();
      for (Escalation e : rule.output().escalations()) {
        for (UUID entity : sorted(bindings.getOrDefault(e.entity(), Set.of()))) {
          for (ResolvedEntry en : entriesOf(entity, e.predicate(), false)) {
            if (en.status() != ResolvedEntry.Status.RESOLVED || en.effective() == null) {
              continue;
            }
            cite(en.effective());
            boolean hit =
                e.op().equals("eq")
                    ? sameValue(en.effective().valueJson(), e.value())
                    : ((List<?>) e.value())
                        .stream().anyMatch(v -> sameValue(en.effective().valueJson(), v));
            if (hit && SEVERITY_ORDER.indexOf(e.to()) > SEVERITY_ORDER.indexOf(severity)) {
              severity = e.to();
            }
          }
        }
      }
      return severity;
    }

    private double confidence(Outcome outcome) {
      if (outcome != Outcome.MATCH) {
        return 0.0;
      }
      double floor = 1.0;
      boolean any = false;
      for (FactView f : cited.values()) {
        if (f == null) {
          continue;
        }
        any = true;
        double basis =
            switch (f.basis()) {
              case OBSERVED -> 1.0;
              case DERIVED -> 0.9;
              case ASSERTED -> 0.7;
              case INFERRED -> 0.5;
            };
        double conf =
            switch (f.confidence()) {
              case CERTAIN -> 1.0;
              case HIGH -> 0.9;
              case MEDIUM -> 0.7;
              case LOW -> 0.5;
            };
        floor = Math.min(floor, basis * conf);
      }
      double score = any ? 0.95 * floor : 0.5;
      if (freshness.stream().anyMatch(Freshness::stale)) {
        score *= 0.8;
      }
      if (!unknowns.isEmpty()) {
        score *= 0.7;
      }
      return Math.round(score * 1000.0) / 1000.0;
    }

    private EvaluationResult build(Outcome outcome, String severity) {
      double confidence = confidence(outcome);
      String confidenceClass = confidence >= 0.8 ? "HIGH" : confidence >= 0.5 ? "MEDIUM" : "LOW";
      List<UUID> citedIds = sorted(cited.keySet());
      Map<String, List<UUID>> boundSorted = new TreeMap<>();
      bindings.forEach((k, v) -> boundSorted.put(k, sorted(v)));
      List<PathStep> pathsSorted =
          paths.stream()
              .distinct()
              .sorted(
                  Comparator.comparing(PathStep::name)
                      .thenComparing(p -> p.from().toString())
                      .thenComparing(PathStep::predicate)
                      .thenComparing(p -> p.to().toString())
                      .thenComparing(p -> p.factId().toString()))
              .toList();
      List<Unknown> unknownsSorted =
          unknowns.stream()
              .distinct()
              .sorted(
                  Comparator.comparing(Unknown::code)
                      .thenComparing(u -> String.valueOf(u.entityId()))
                      .thenComparing(u -> String.valueOf(u.predicate())))
              .toList();
      List<Freshness> freshSorted =
          freshness.stream()
              .distinct()
              .sorted(
                  Comparator.comparing((Freshness f) -> f.entityId().toString())
                      .thenComparing(Freshness::predicate)
                      .thenComparing(f -> f.factId().toString()))
              .toList();
      List<UUID> affected = new ArrayList<>();
      if (outcome == Outcome.MATCH) {
        Set<UUID> a = new LinkedHashSet<>();
        for (String name : rule.output().affected()) {
          a.addAll(sorted(bindings.getOrDefault(name, Set.of())));
        }
        affected = sorted(a);
      }
      EvaluationResult unhashed =
          new EvaluationResult(
              rule.ruleKey(),
              outcome,
              root,
              severity,
              confidence,
              confidenceClass,
              boundSorted,
              citedIds,
              pathsSorted,
              unknownsSorted,
              freshSorted,
              List.copyOf(trace),
              dueAt,
              affected,
              rule.output().findingType(),
              null);
      return new EvaluationResult(
          unhashed.ruleKey(),
          unhashed.outcome(),
          unhashed.rootEntityId(),
          unhashed.severity(),
          unhashed.confidence(),
          unhashed.confidenceClass(),
          unhashed.bindings(),
          unhashed.citedFactIds(),
          unhashed.paths(),
          unhashed.unknowns(),
          unhashed.freshness(),
          unhashed.trace(),
          unhashed.dueAt(),
          unhashed.affected(),
          unhashed.findingType(),
          hash(unhashed));
    }
  }

  /** SHA-256 over a canonical, sorted rendering of the business content. */
  public static String hash(EvaluationResult r) {
    Map<String, Object> m = new TreeMap<>();
    m.put("ruleKey", r.ruleKey());
    m.put("outcome", r.outcome().name());
    m.put("root", r.rootEntityId().toString());
    m.put("severity", String.valueOf(r.severity()));
    m.put("confidence", r.confidence());
    m.put("findingType", String.valueOf(r.findingType()));
    m.put("dueAt", String.valueOf(r.dueAt()));
    m.put("cited", r.citedFactIds().stream().map(UUID::toString).toList());
    m.put("affected", r.affected().stream().map(UUID::toString).toList());
    Map<String, Object> b = new TreeMap<>();
    r.bindings().forEach((k, v) -> b.put(k, v.stream().map(UUID::toString).toList()));
    m.put("bindings", b);
    m.put(
        "paths",
        r.paths().stream()
            .map(
                p ->
                    p.name()
                        + "|"
                        + p.from()
                        + "|"
                        + p.predicate()
                        + "|"
                        + p.direction()
                        + "|"
                        + p.to()
                        + "|"
                        + p.factId())
            .toList());
    m.put(
        "unknowns",
        r.unknowns().stream()
            .map(u -> u.code() + "|" + u.entityId() + "|" + u.predicate())
            .toList());
    m.put(
        "freshness",
        r.freshness().stream()
            .map(
                f ->
                    f.entityId()
                        + "|"
                        + f.predicate()
                        + "|"
                        + f.factId()
                        + "|"
                        + f.observedAt()
                        + "|"
                        + f.ageSeconds()
                        + "|"
                        + f.stale())
            .toList());
    m.put("trace", r.trace());
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-256")
              .digest(JSON.writeValueAsString(m).getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
