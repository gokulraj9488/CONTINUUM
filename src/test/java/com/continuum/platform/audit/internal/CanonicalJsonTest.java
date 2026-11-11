package com.continuum.platform.audit.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CanonicalJsonTest {

  @Test
  void keysAreSortedRegardlessOfInsertionOrder() {
    Map<String, Object> a = new LinkedHashMap<>();
    a.put("b", 1);
    a.put("a", 2);
    Map<String, Object> b = new LinkedHashMap<>();
    b.put("a", 2);
    b.put("b", 1);
    assertThat(CanonicalJson.write(a))
        .isEqualTo("{\"a\":2,\"b\":1}")
        .isEqualTo(CanonicalJson.write(b));
  }

  @Test
  void outputIsAsciiOnlyAndEscapesControlAndNonAsciiCharacters() {
    String out = CanonicalJson.write(Map.of("k", "é\n\"\\€"));
    assertThat(out).isEqualTo("{\"k\":\"\\u00e9\\u000a\\\"\\\\\\u20ac\"}");
    assertThat(out.chars().allMatch(c -> c < 0x80)).isTrue();
  }

  @Test
  void supportedScalarTypesHaveASingleForm() {
    assertThat(CanonicalJson.write(null)).isEqualTo("null");
    assertThat(CanonicalJson.write(true)).isEqualTo("true");
    assertThat(CanonicalJson.write(42)).isEqualTo("42");
    assertThat(CanonicalJson.write(42L)).isEqualTo("42");
    assertThat(CanonicalJson.write(new BigDecimal("1.50"))).isEqualTo("\"1.50\"");
    UUID id = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
    assertThat(CanonicalJson.write(id)).isEqualTo("\"123e4567-e89b-12d3-a456-426614174000\"");
    assertThat(CanonicalJson.write(Instant.parse("2026-03-10T14:30:00Z")))
        .isEqualTo("\"2026-03-10T14:30:00.000000Z\"");
    assertThat(CanonicalJson.write(Instant.parse("2026-03-10T14:30:00.123456789Z")))
        .as("sub-microsecond digits are carried by the formatter's six-digit pattern")
        .isEqualTo("\"2026-03-10T14:30:00.123456Z\"");
  }

  @Test
  void nestedStructuresAreCanonical() {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("z", List.of(3, Map.of("y", 1, "x", 2)));
    m.put("a", false);
    assertThat(CanonicalJson.write(m)).isEqualTo("{\"a\":false,\"z\":[3,{\"x\":2,\"y\":1}]}");
  }

  @Test
  void floatingPointIsRejectedBecauseItHasNoSingleTextForm() {
    assertThatThrownBy(() -> CanonicalJson.write(1.5)).isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> CanonicalJson.write(1.5f))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void unsupportedTypesAndNonStringKeysAreRejected() {
    assertThatThrownBy(() -> CanonicalJson.write(new Object()))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> CanonicalJson.write(Map.of(1, "x")))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void identicalInputProducesIdenticalOutputAcrossCalls() {
    Map<String, Object> m = Map.of("actor", UUID.randomUUID(), "n", 7);
    assertThat(CanonicalJson.write(m)).isEqualTo(CanonicalJson.write(m));
  }
}
