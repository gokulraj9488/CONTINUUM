package com.continuum.memory.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FactContentHashTest {

  private static final UUID T = new UUID(0, 1);
  private static final UUID S = new UUID(0, 2);
  private static final ValidPeriod P = new ValidPeriod(Instant.parse("2026-01-01T00:00:00Z"), null);

  private static byte[] h(String predicate, String value, Basis basis, String source, String ref) {
    return FactContentHash.compute(
        T,
        S,
        predicate,
        null,
        value,
        P,
        basis,
        source,
        ref,
        Confidence.CERTAIN,
        TimePrecision.INSTANT);
  }

  @Test
  void identicalContentHashesIdentically() {
    assertThat(h("enabled", "true", Basis.OBSERVED, "hris", "r1"))
        .isEqualTo(h("enabled", "true", Basis.OBSERVED, "hris", "r1"));
  }

  @Test
  void anyMaterialDifferenceChangesTheHash() {
    byte[] ref = h("enabled", "true", Basis.OBSERVED, "hris", "r1");
    assertThat(h("privileged", "true", Basis.OBSERVED, "hris", "r1")).isNotEqualTo(ref);
    assertThat(h("enabled", "false", Basis.OBSERVED, "hris", "r1")).isNotEqualTo(ref);
    assertThat(h("enabled", "true", Basis.ASSERTED, "hris", "r1")).isNotEqualTo(ref);
    assertThat(h("enabled", "true", Basis.OBSERVED, "idp", "r1")).isNotEqualTo(ref);
    assertThat(h("enabled", "true", Basis.OBSERVED, "hris", "r2")).isNotEqualTo(ref);
    assertThat(h("enabled", "true", Basis.OBSERVED, "hris", null)).isNotEqualTo(ref);
  }

  @Test
  void fieldBoundariesAreUnambiguous() {
    assertThat(h("ab", "c", Basis.OBSERVED, "x", null))
        .isNotEqualTo(h("a", "bc", Basis.OBSERVED, "x", null));
  }
}
