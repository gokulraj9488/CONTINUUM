package com.continuum.intelligence.domain;

import com.continuum.intelligence.domain.Rule.Clause;
import com.continuum.intelligence.domain.Rule.Direction;
import com.continuum.intelligence.domain.Rule.Escalation;
import com.continuum.intelligence.domain.Rule.FactClause;
import com.continuum.intelligence.domain.Rule.FunctionClause;
import com.continuum.intelligence.domain.Rule.Output;
import com.continuum.intelligence.domain.Rule.Quantifier;
import com.continuum.intelligence.domain.Rule.RelatedClause;
import com.continuum.intelligence.domain.Rule.RootKind;
import com.continuum.intelligence.domain.Rule.RootRef;
import com.continuum.intelligence.domain.Rule.Step;
import com.continuum.intelligence.domain.Rule.Test;
import com.continuum.intelligence.domain.Rule.TimeClause;
import com.continuum.intelligence.domain.Rule.Trigger;
import com.continuum.platform.error.ValidationException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Parses and validates a rule document. Validation is the safety boundary of the rule language: a
 * document that uses anything outside the closed vocabulary, refers to an undefined name, names an
 * unregistered function, or exceeds the size limits is refused. Nothing here executes.
 */
public final class RuleParser {

  public static final int MAX_CLAUSES = 30;
  public static final int MAX_STEPS = 12;
  private static final Pattern KEY = Pattern.compile("^[A-Za-z][A-Za-z0-9._-]{0,63}$");
  private static final Pattern NAME = Pattern.compile("^[a-z][A-Za-z0-9_]{0,63}$");
  private static final Pattern PREDICATE = Pattern.compile("^[a-z][a-z0-9_]{0,63}$");
  private static final Pattern ENTITY_TYPE = Pattern.compile("^[A-Z][A-Z_]{1,40}$");
  private static final Set<String> SEVERITIES = Set.of("LOW", "MEDIUM", "HIGH", "CRITICAL");
  private static final Set<String> TEST_OPS =
      Set.of("eq", "neq", "in", "exists", "absent", "before", "after");

  private final Set<String> knownFunctions;

  /**
   * @param knownFunctions "name:version" of every registered rule function
   */
  public RuleParser(Set<String> knownFunctions) {
    this.knownFunctions = knownFunctions;
  }

  public Rule parse(JsonNode doc) {
    object(doc, "rule");
    only(
        doc,
        "rule",
        "ruleKey",
        "title",
        "rootType",
        "triggers",
        "conditions",
        "freshness",
        "output",
        "effective");
    String key = text(doc, "ruleKey", "rule", KEY);
    String title = optText(doc, "title", 200);
    String rootType = text(doc, "rootType", "rule", ENTITY_TYPE);

    List<Trigger> triggers = new ArrayList<>();
    JsonNode tn = array(doc, "triggers", "rule", 1, 10);
    for (int i = 0; i < tn.size(); i++) {
      triggers.add(trigger(tn.get(i), "triggers[" + i + "]"));
    }

    Set<String> names = new LinkedHashSet<>();
    names.add("root");
    List<Clause> clauses = new ArrayList<>();
    JsonNode cn = array(doc, "conditions", "rule", 1, MAX_CLAUSES);
    for (int i = 0; i < cn.size(); i++) {
      clauses.add(clause(cn.get(i), "conditions[" + i + "]", names));
    }

    Map<String, Duration> freshness = new LinkedHashMap<>();
    if (doc.has("freshness")) {
      JsonNode f = doc.get("freshness");
      object(f, "freshness");
      for (String p : f.propertyNames()) {
        if (!PREDICATE.matcher(p).matches()) {
          throw bad("freshness." + p, "not a predicate name");
        }
        freshness.put(p, duration(f.get(p), "freshness." + p));
      }
    }

    Output output = output(doc.get("output"), names);

    Instant from = null;
    Instant to = null;
    if (doc.has("effective")) {
      JsonNode e = doc.get("effective");
      object(e, "effective");
      only(e, "effective", "from", "to");
      from = instant(e, "from");
      to = instant(e, "to");
      if (from != null && to != null && !to.isAfter(from)) {
        throw bad("effective", "the end must be after the start");
      }
    }
    return new Rule(key, title, rootType, triggers, clauses, freshness, output, from, to);
  }

  // ---------------------------------------------------------------- triggers

  private Trigger trigger(JsonNode n, String path) {
    object(n, path);
    only(n, path, "predicate", "root");
    String predicate = text(n, "predicate", path, null);
    if (!PREDICATE.matcher(predicate).matches() && !predicate.equals("@match-decision")) {
      throw bad(path + ".predicate", "not a predicate name");
    }
    JsonNode r = n.get("root");
    if (r == null) {
      throw bad(path, "root is required");
    }
    RootRef root;
    if (r.isString() && r.asString().equals("self")) {
      root = new RootRef(RootKind.SELF, null, null);
    } else if (r.isString() && r.asString().equals("object")) {
      root = new RootRef(RootKind.OBJECT, null, null);
    } else if (r.isObject()) {
      only(r, path + ".root", "via", "direction");
      String via = text(r, "via", path + ".root", PREDICATE);
      root = new RootRef(RootKind.VIA, via, direction(r, path + ".root"));
    } else {
      throw bad(path + ".root", "must be self, object, or an object with via and direction");
    }
    return new Trigger(predicate, root);
  }

  // ---------------------------------------------------------------- conditions

  private Clause clause(JsonNode n, String path, Set<String> names) {
    object(n, path);
    String op = text(n, "op", path, null);
    switch (op) {
      case "fact" -> {
        only(
            n, path, "op", "bind", "entity", "predicate", "test", "quantifier", "unknownIfMissing");
        String entity = known(text(n, "entity", path, null), names, path + ".entity");
        String predicate = text(n, "predicate", path, PREDICATE);
        JsonNode t = n.get("test");
        if (t == null) {
          throw bad(path, "test is required");
        }
        Test test = test(t, path + ".test");
        String bind = optName(n, "bind", path, names);
        boolean unknown = n.has("unknownIfMissing") && n.get("unknownIfMissing").asBoolean();
        Clause c = new FactClause(bind, entity, predicate, test, quantifier(n, path), unknown);
        if (bind != null) {
          names.add(bind);
        }
        return c;
      }
      case "related" -> {
        only(n, path, "op", "bind", "from", "predicate", "direction", "quantifier");
        String from = known(text(n, "from", path, null), names, path + ".from");
        String predicate = text(n, "predicate", path, PREDICATE);
        Quantifier q = quantifier(n, path);
        String bind = optName(n, "bind", path, names);
        if (bind == null && q != Quantifier.NONE) {
          throw bad(path, "bind is required unless the quantifier is none");
        }
        Clause c = new RelatedClause(bind, from, predicate, direction(n, path), q);
        if (bind != null) {
          names.add(bind);
        }
        return c;
      }
      case "time" -> {
        only(n, path, "op", "entity", "predicate", "field", "elapsedAtLeast");
        String entity = known(text(n, "entity", path, null), names, path + ".entity");
        String field = text(n, "field", path, null);
        if (!field.equals("validFrom") && !field.equals("value")) {
          throw bad(path + ".field", "must be validFrom or value");
        }
        return new TimeClause(
            entity,
            text(n, "predicate", path, PREDICATE),
            field,
            duration(n.get("elapsedAtLeast"), path + ".elapsedAtLeast"));
      }
      case "function" -> {
        only(n, path, "op", "name", "version", "args");
        String name = text(n, "name", path, NAME);
        String version = text(n, "version", path, null);
        if (!knownFunctions.contains(name + ":" + version)) {
          throw bad(path, "unknown rule function " + name + " version " + version);
        }
        Map<String, String> args = new LinkedHashMap<>();
        if (n.has("args")) {
          object(n.get("args"), path + ".args");
          for (String a : n.get("args").propertyNames()) {
            JsonNode v = n.get("args").get(a);
            if (!v.isString()) {
              throw bad(path + ".args." + a, "must be a string");
            }
            args.put(a, v.asString());
          }
        }
        return new FunctionClause(name, version, args);
      }
      default ->
          throw bad(path + ".op", "unknown operation; allowed: fact, related, time, function");
    }
  }

  private Test test(JsonNode t, String path) {
    object(t, path);
    List<String> ops = new ArrayList<>();
    for (String p : t.propertyNames()) {
      ops.add(p);
    }
    if (ops.size() != 1 || !TEST_OPS.contains(ops.get(0))) {
      throw bad(path, "exactly one of eq, neq, in, exists, absent, before, after");
    }
    String op = ops.get(0);
    JsonNode v = t.get(op);
    switch (op) {
      case "exists", "absent" -> {
        return new Test(op, null);
      }
      case "in" -> {
        if (!v.isArray() || v.size() == 0 || v.size() > 50) {
          throw bad(path + ".in", "must be a non-empty array of at most 50 values");
        }
        List<Object> values = new ArrayList<>();
        for (JsonNode x : v) {
          values.add(scalar(x, path + ".in"));
        }
        return new Test(op, values);
      }
      case "before", "after" -> {
        if (!v.isString() || !v.asString().equals("EVALUATION_TIME")) {
          throw bad(path + "." + op, "only EVALUATION_TIME is supported");
        }
        return new Test(op, "EVALUATION_TIME");
      }
      default -> {
        return new Test(op, scalar(v, path + "." + op));
      }
    }
  }

  private static Object scalar(JsonNode x, String path) {
    if (x.isString()) {
      if (x.asString().length() > 200) {
        throw bad(path, "value too long");
      }
      return x.asString();
    }
    if (x.isBoolean()) {
      return x.asBoolean();
    }
    if (x.isIntegralNumber()) {
      return x.asLong();
    }
    throw bad(path, "must be a string, boolean or integer");
  }

  // ---------------------------------------------------------------- output

  private Output output(JsonNode o, Set<String> names) {
    if (o == null) {
      throw bad("rule", "output is required");
    }
    object(o, "output");
    only(o, "output", "findingType", "severity", "affected", "consequence");
    String type = text(o, "findingType", "output", Pattern.compile("^[A-Z][A-Z_]{1,60}$"));
    JsonNode s = o.get("severity");
    if (s == null) {
      throw bad("output", "severity is required");
    }
    object(s, "output.severity");
    only(s, "output.severity", "base", "escalate");
    String base = text(s, "base", "output.severity", null);
    if (!SEVERITIES.contains(base)) {
      throw bad("output.severity.base", "must be LOW, MEDIUM, HIGH or CRITICAL");
    }
    List<Escalation> escalations = new ArrayList<>();
    if (s.has("escalate")) {
      JsonNode e = array(s, "escalate", "output.severity", 0, 10);
      for (int i = 0; i < e.size(); i++) {
        String path = "output.severity.escalate[" + i + "]";
        JsonNode x = e.get(i);
        object(x, path);
        only(x, path, "entity", "predicate", "eq", "in", "to");
        String entity = text(x, "entity", path, null);
        String to = text(x, "to", path, null);
        if (!SEVERITIES.contains(to)) {
          throw bad(path + ".to", "must be a severity");
        }
        if (x.has("eq") == x.has("in")) {
          throw bad(path, "exactly one of eq or in");
        }
        Object value;
        String op;
        if (x.has("eq")) {
          op = "eq";
          value = scalar(x.get("eq"), path + ".eq");
        } else {
          op = "in";
          List<Object> values = new ArrayList<>();
          for (JsonNode v : x.get("in")) {
            values.add(scalar(v, path + ".in"));
          }
          value = values;
        }
        escalations.add(
            new Escalation(entity, text(x, "predicate", path, PREDICATE), op, value, to));
      }
    }
    List<Step> steps = new ArrayList<>();
    Set<String> all = new HashSet<>(names);
    if (o.has("consequence")) {
      JsonNode c = array(o, "consequence", "output", 0, MAX_STEPS);
      for (int i = 0; i < c.size(); i++) {
        String path = "output.consequence[" + i + "]";
        JsonNode x = c.get(i);
        object(x, path);
        only(x, path, "name", "from", "predicate", "direction", "unknownIfEmpty");
        String name = text(x, "name", path, NAME);
        if (all.contains(name)) {
          throw bad(path + ".name", "name already defined");
        }
        String from = known(text(x, "from", path, null), all, path + ".from");
        all.add(name);
        steps.add(
            new Step(
                name,
                from,
                text(x, "predicate", path, PREDICATE),
                direction(x, path),
                optText(x, "unknownIfEmpty", 64)));
      }
    }
    List<String> affected = new ArrayList<>();
    if (o.has("affected")) {
      JsonNode a = array(o, "affected", "output", 0, 10);
      for (JsonNode x : a) {
        affected.add(known(x.asString(), all, "output.affected"));
      }
    }
    for (Escalation e : escalations) {
      known(e.entity(), all, "output.severity.escalate.entity");
    }
    names.addAll(all);
    return new Output(type, base, escalations, affected, steps);
  }

  // ---------------------------------------------------------------- helpers

  private static Quantifier quantifier(JsonNode n, String path) {
    if (!n.has("quantifier")) {
      return Quantifier.ANY;
    }
    return switch (n.get("quantifier").asString()) {
      case "any" -> Quantifier.ANY;
      case "all" -> Quantifier.ALL;
      case "none" -> Quantifier.NONE;
      default -> throw bad(path + ".quantifier", "must be any, all or none");
    };
  }

  private static Direction direction(JsonNode n, String path) {
    String d = text(n, "direction", path, null);
    return switch (d) {
      case "out" -> Direction.OUT;
      case "in" -> Direction.IN;
      default -> throw bad(path + ".direction", "must be out or in");
    };
  }

  private static String known(String name, Set<String> names, String path) {
    if (!names.contains(name)) {
      throw bad(path, "'" + name + "' is not defined before it is used");
    }
    return name;
  }

  private static String optName(JsonNode n, String field, String path, Set<String> names) {
    if (!n.has(field)) {
      return null;
    }
    String v = text(n, field, path, NAME);
    if (names.contains(v) || v.equals("root")) {
      throw bad(path + "." + field, "name already defined");
    }
    return v;
  }

  private static Duration duration(JsonNode n, String path) {
    if (n == null || !n.isString()) {
      throw bad(path, "must be an ISO-8601 duration such as PT24H");
    }
    try {
      Duration d = Duration.parse(n.asString());
      if (d.isNegative() || d.compareTo(Duration.ofDays(3650)) > 0) {
        throw bad(path, "out of range");
      }
      return d;
    } catch (DateTimeParseException e) {
      throw bad(path, "must be an ISO-8601 duration such as PT24H");
    }
  }

  private static Instant instant(JsonNode parent, String field) {
    if (!parent.has(field) || parent.get(field).isNull()) {
      return null;
    }
    try {
      return Instant.parse(parent.get(field).asString());
    } catch (DateTimeParseException e) {
      throw bad("effective." + field, "must be an RFC 3339 timestamp");
    }
  }

  private static void object(JsonNode n, String path) {
    if (n == null || !n.isObject()) {
      throw bad(path, "must be an object");
    }
  }

  private static JsonNode array(JsonNode parent, String field, String path, int min, int max) {
    JsonNode a = parent.get(field);
    if (a == null || !a.isArray() || a.size() < min || a.size() > max) {
      throw bad(path + "." + field, "must be an array of " + min + " to " + max + " items");
    }
    return a;
  }

  private static void only(JsonNode n, String path, String... allowed) {
    Set<String> ok = Set.of(allowed);
    for (String p : n.propertyNames()) {
      if (!ok.contains(p)) {
        throw bad(path, "unknown property '" + p + "'");
      }
    }
  }

  private static String text(JsonNode n, String field, String path, Pattern pattern) {
    JsonNode v = n.get(field);
    if (v == null || !v.isString() || v.asString().isBlank() || v.asString().length() > 200) {
      throw bad(path + "." + field, "is required and must be text");
    }
    if (pattern != null && !pattern.matcher(v.asString()).matches()) {
      throw bad(path + "." + field, "has an invalid format");
    }
    return v.asString();
  }

  private static String optText(JsonNode n, String field, int max) {
    JsonNode v = n.get(field);
    if (v == null || v.isNull()) {
      return null;
    }
    if (!v.isString() || v.asString().length() > max) {
      throw bad(field, "must be short text");
    }
    return v.asString();
  }

  private static ValidationException bad(String path, String message) {
    return new ValidationException("RULE_INVALID", path + ": " + message);
  }
}
