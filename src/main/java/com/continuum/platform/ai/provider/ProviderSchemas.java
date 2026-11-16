package com.continuum.platform.ai.provider;

import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Derives the schema handed to a provider's constrained-output feature from the template's full
 * output schema. Providers support different JSON Schema subsets (and reject or silently drop some
 * keywords), so only widely supported keywords are kept. This is a help to the model, never the
 * guarantee: CONTINUUM validates every output against the full schema and the citation rules
 * itself, whatever the provider enforced.
 */
final class ProviderSchemas {

  /**
   * Gemini {@code responseJsonSchema}: type, properties, required, additionalProperties, items,
   * enum, min/maxItems.
   */
  private static final Set<String> GEMINI =
      Set.of(
          "type",
          "properties",
          "required",
          "additionalProperties",
          "items",
          "enum",
          "minItems",
          "maxItems",
          "description");

  /** Groq strict structured outputs: every property required, additionalProperties false. */
  private static final Set<String> GROQ_STRICT =
      Set.of(
          "type", "properties", "required", "additionalProperties", "items", "enum", "description");

  /** Ollama {@code format}: converted to a grammar; keep the structural subset. */
  private static final Set<String> OLLAMA =
      Set.of(
          "type",
          "properties",
          "required",
          "additionalProperties",
          "items",
          "enum",
          "minItems",
          "maxItems");

  private ProviderSchemas() {}

  static JsonNode forGemini(JsonNode schema) {
    return filter(schema, GEMINI);
  }

  static JsonNode forGroqStrict(JsonNode schema) {
    return filter(schema, GROQ_STRICT);
  }

  static JsonNode forOllama(JsonNode schema) {
    return filter(schema, OLLAMA);
  }

  /**
   * Copies the schema keeping only the allowed keywords, recursively through properties and items.
   */
  static JsonNode filter(JsonNode schema, Set<String> allowed) {
    if (schema == null || !schema.isObject()) {
      return schema;
    }
    ObjectNode in = (ObjectNode) schema;
    ObjectNode out = in.objectNode();
    for (String name : in.propertyNames()) {
      if (!allowed.contains(name)) {
        continue;
      }
      JsonNode v = in.get(name);
      switch (name) {
        case "properties" -> {
          ObjectNode props = out.putObject("properties");
          for (String p : v.propertyNames()) {
            props.set(p, filter(v.get(p), allowed));
          }
        }
        case "items", "additionalProperties" ->
            out.set(name, v.isObject() ? filter(v, allowed) : v.deepCopy());
        default -> {
          if (v instanceof ArrayNode a) {
            out.set(name, a.deepCopy());
          } else {
            out.set(name, v.deepCopy());
          }
        }
      }
    }
    return out;
  }
}
