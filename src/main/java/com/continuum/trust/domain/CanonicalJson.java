package com.continuum.trust.domain;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * Canonical JSON, version {@code cjson-1}: the exact bytes that are hashed and signed.
 *
 * <ul>
 *   <li>Objects: members sorted by key (UTF-16 code units, as RFC 8785), no duplicate keys.
 *   <li>No whitespace; UTF-8.
 *   <li>Strings: JSON escaping of quote, backslash and control characters only ({@code \b \f \n \r
 *       \t}, otherwise {@code \\u00XX} lower-case hex); every other character literal.
 *   <li>Numbers: integers in their decimal form; other numbers as their shortest round-trip text.
 *   <li>true, false, null as literals. Arrays keep their order.
 * </ul>
 *
 * The record content is read from PostgreSQL as {@code to_jsonb(row)} with the session time zone
 * set to UTC, so timestamps always render the same way.
 */
public final class CanonicalJson {

  public static final String VERSION = "cjson-1";

  private CanonicalJson() {}

  public static byte[] bytes(JsonNode node) {
    StringBuilder out = new StringBuilder();
    write(node, out);
    return out.toString().getBytes(StandardCharsets.UTF_8);
  }

  public static byte[] sha256(byte[] data) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(data);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void write(JsonNode n, StringBuilder out) {
    if (n == null || n.isNull() || n.isMissingNode()) {
      out.append("null");
    } else if (n.isObject()) {
      List<String> keys = new ArrayList<>(n.propertyNames());
      Collections.sort(keys);
      out.append('{');
      boolean first = true;
      for (String k : keys) {
        if (!first) {
          out.append(',');
        }
        first = false;
        string(k, out);
        out.append(':');
        write(n.get(k), out);
      }
      out.append('}');
    } else if (n.isArray()) {
      out.append('[');
      for (int i = 0; i < n.size(); i++) {
        if (i > 0) {
          out.append(',');
        }
        write(n.get(i), out);
      }
      out.append(']');
    } else if (n.isString()) {
      string(n.asString(), out);
    } else if (n.isBoolean()) {
      out.append(n.asBoolean() ? "true" : "false");
    } else if (n.isIntegralNumber()) {
      out.append(n.bigIntegerValue().toString());
    } else if (n.isNumber()) {
      out.append(n.decimalValue().stripTrailingZeros().toPlainString());
    } else {
      string(n.asString(), out);
    }
  }

  private static void string(String s, StringBuilder out) {
    out.append('"');
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\b' -> out.append("\\b");
        case '\f' -> out.append("\\f");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20) {
            out.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    out.append('"');
  }
}
