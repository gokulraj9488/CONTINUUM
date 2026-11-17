package com.continuum.trust.app;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** A reader that keeps every number exact (BigDecimal), so canonical bytes never lose precision. */
final class TrustJson {

  private TrustJson() {}

  static JsonMapper reader() {
    return JsonMapper.builder()
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .enable(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS)
        .build();
  }
}
