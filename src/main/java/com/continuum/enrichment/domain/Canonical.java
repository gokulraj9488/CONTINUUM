package com.continuum.enrichment.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Canonical JSON (object keys sorted recursively, compact) and SHA-256. The package hash in the
 * trace and the audit record is the SHA-256 of the canonical model view, so the same memory state
 * gives the same hash.
 */
public final class Canonical {

  private Canonical() {}

  public static JsonNode sorted(JsonMapper json, JsonNode node) {
    if (node instanceof ObjectNode o) {
      ObjectNode out = json.createObjectNode();
      List<String> names = new ArrayList<>();
      o.propertyNames().forEach(names::add);
      Collections.sort(names);
      for (String n : names) {
        out.set(n, sorted(json, o.get(n)));
      }
      return out;
    }
    if (node instanceof ArrayNode a) {
      ArrayNode out = json.createArrayNode();
      for (JsonNode e : a) {
        out.add(sorted(json, e));
      }
      return out;
    }
    return node;
  }

  public static String canonical(JsonMapper json, JsonNode node) {
    return json.writeValueAsString(sorted(json, node));
  }

  public static String sha256(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  public static String sha256(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
