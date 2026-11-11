package com.continuum.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class LogSanitiserTest {

  @Test
  void ordinaryPathsAreUnchanged() {
    assertThat(
            LogSanitiser.path("/api/v1/memory/entities/123e4567-e89b-12d3-a456-426614174000/facts"))
        .isEqualTo("/api/v1/memory/entities/123e4567-e89b-12d3-a456-426614174000/facts");
  }

  @Test
  void lineBreaksSpacesQuotesAndBracesCannotForgeOrSplitALogLine() {
    String hostile = "/x\r\nINFO forged line {\"level\":\"ERROR\"} \u0000 é";
    String safe = LogSanitiser.path(hostile);
    assertThat(safe)
        .doesNotContain("\r")
        .doesNotContain("\n")
        .doesNotContain("\"")
        .doesNotContain("{")
        .doesNotContain(" ");
    assertThat(safe).startsWith("/x??INFO?forged");
  }

  @Test
  void overlongPathsAreTruncatedAndNullIsHandled() {
    assertThat(LogSanitiser.path("/a".repeat(500))).hasSize(200);
    assertThat(LogSanitiser.path(null)).isEqualTo("-");
  }
}
