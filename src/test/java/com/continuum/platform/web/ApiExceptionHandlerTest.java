package com.continuum.platform.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;

class ApiExceptionHandlerTest {

  @Test
  void anUnexpectedErrorIsLoggedWithItsCausesAndSqlStateButNoMessage() {
    var e =
        new IllegalStateException(
            "could not provision secret-name", new SQLException("row secret-value", "53300"));
    assertThat(ApiExceptionHandler.causes(e))
        .isEqualTo("java.lang.IllegalStateException <- java.sql.SQLException sqlstate=53300")
        .doesNotContain("secret");
  }
}
