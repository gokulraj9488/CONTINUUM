package com.continuum.platform.audit.internal;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Deterministic JSON serialisation for audit details (hash input must be reproducible byte for
 * byte).
 *
 * <p>Rules: object keys sorted by UTF-16 code unit order; no insignificant whitespace; output is
 * pure ASCII (every character above 0x7E and every control character is written as a {@code
 * \}{@code uXXXX} escape); integers as plain decimal; {@code BigDecimal} as plain strings; floating
 * point numbers are rejected because they have no single canonical text form; instants are
 * fixed-width UTC with six fractional digits.
 */
public final class CanonicalJson {

  private static final DateTimeFormatter INSTANT =
      DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSS'Z'").withZone(ZoneOffset.UTC);

  private CanonicalJson() {}

  public static String write(Object value) {
    StringBuilder out = new StringBuilder(128);
    append(value, out);
    return out.toString();
  }

  private static void append(Object v, StringBuilder out) {
    switch (v) {
      case null -> out.append("null");
      case Boolean b -> out.append(b ? "true" : "false");
      case Byte n -> out.append(n.longValue());
      case Short n -> out.append(n.longValue());
      case Integer n -> out.append(n.longValue());
      case Long n -> out.append(n.longValue());
      case BigInteger n -> out.append(n.toString());
      case BigDecimal n -> string(n.toPlainString(), out);
      case Float f -> throw new IllegalArgumentException("floating point is not canonical: " + f);
      case Double d -> throw new IllegalArgumentException("floating point is not canonical: " + d);
      case CharSequence s -> string(s.toString(), out);
      case UUID u -> string(u.toString(), out);
      case Enum<?> e -> string(e.name(), out);
      case Instant i -> string(INSTANT.format(i), out);
      case byte[] bytes -> string(HexFormat.of().formatHex(bytes), out);
      case Map<?, ?> m -> object(m, out);
      case Collection<?> c -> array(c, out);
      case Object[] arr -> array(java.util.Arrays.asList(arr), out);
      default ->
          throw new IllegalArgumentException("unsupported canonical JSON type: " + v.getClass());
    }
  }

  private static void object(Map<?, ?> map, StringBuilder out) {
    List<String> keys = new ArrayList<>(map.size());
    for (Object k : map.keySet()) {
      if (!(k instanceof String s)) {
        throw new IllegalArgumentException("canonical JSON object keys must be strings");
      }
      keys.add(s);
    }
    keys.sort(String::compareTo);
    out.append('{');
    boolean first = true;
    for (String key : keys) {
      if (!first) {
        out.append(',');
      }
      first = false;
      string(key, out);
      out.append(':');
      append(map.get(key), out);
    }
    out.append('}');
  }

  private static void array(Collection<?> items, StringBuilder out) {
    out.append('[');
    boolean first = true;
    for (Object item : items) {
      if (!first) {
        out.append(',');
      }
      first = false;
      append(item, out);
    }
    out.append(']');
  }

  private static void string(String s, StringBuilder out) {
    out.append('"');
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        default -> {
          if (c < 0x20 || c > 0x7E) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    out.append('"');
  }
}
