package com.continuum.integration.domain;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Versioned declarative mappings from canonical event payloads to attribute facts (FR-C-02). The
 * mapping version is recorded with every event-to-fact link, so a later mapping change never
 * rewrites what an old event produced. Mappings are built in; tenants do not author them.
 */
public final class MappingCatalog {

  /** One attribute fact: a literal or a payload field, optionally converted. */
  public record FactMapping(
      String predicate, Object literal, String field, String as, boolean optional) {}

  public record Mapping(String canonicalType, String mappingVersion, List<FactMapping> facts) {}

  private final Map<String, Mapping> byType = new HashMap<>();

  public MappingCatalog(JsonMapper json) {
    try (InputStream in = getClass().getResourceAsStream("/integration/mappings.json")) {
      if (in == null) {
        throw new IllegalStateException("integration/mappings.json is missing");
      }
      JsonNode root = json.readTree(in);
      for (JsonNode m : root) {
        List<FactMapping> facts = new ArrayList<>();
        for (JsonNode f : m.get("facts")) {
          Object literal = null;
          if (f.has("literal")) {
            JsonNode l = f.get("literal");
            literal = l.isBoolean() ? (Object) l.asBoolean() : l.asString();
          }
          facts.add(
              new FactMapping(
                  f.get("predicate").asString(),
                  literal,
                  f.has("field") ? f.get("field").asString() : null,
                  f.has("as") ? f.get("as").asString() : null,
                  f.has("optional") && f.get("optional").asBoolean()));
        }
        byType.put(
            m.get("canonicalType").asString(),
            new Mapping(
                m.get("canonicalType").asString(), m.get("mappingVersion").asString(), facts));
      }
    } catch (IOException e) {
      throw new IllegalStateException("Cannot read the mapping catalogue", e);
    }
  }

  public Optional<Mapping> find(String canonicalType) {
    return Optional.ofNullable(byType.get(canonicalType));
  }
}
