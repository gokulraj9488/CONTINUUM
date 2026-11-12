package com.continuum.intelligence.app;

import com.continuum.intelligence.domain.EntityResolutionReviewFunction;
import com.continuum.intelligence.domain.Rule;
import com.continuum.intelligence.domain.RuleFunction;
import com.continuum.intelligence.domain.RuleParser;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** The registered rule functions and the parser that validates documents against them. */
@Component
public class RuleCatalog {

  private final Map<String, RuleFunction> functions;
  private final RuleParser parser;
  private final JsonMapper json;

  public RuleCatalog(JsonMapper json) {
    List<RuleFunction> all = List.of(new EntityResolutionReviewFunction());
    this.functions =
        all.stream()
            .collect(Collectors.toUnmodifiableMap(f -> f.name() + ":" + f.version(), f -> f));
    Set<String> names = new HashSet<>(functions.keySet());
    this.parser = new RuleParser(names);
    this.json = json;
  }

  public Map<String, RuleFunction> functions() {
    return functions;
  }

  /** Parses and validates; throws a validation error naming the first problem. */
  public Rule parse(String documentJson) {
    return parser.parse(json.readTree(documentJson));
  }
}
