package com.continuum.memory.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.memory.domain.ValueType;
import com.continuum.platform.error.ValidationException;
import java.math.BigInteger;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ValueCodecTest {

  private final ValueCodec codec = new ValueCodec(JsonMapper.builder().build());

  @Test
  void validValuesNormaliseToJson() {
    assertThat(codec.normalise(ValueType.STRING, "terminated")).isEqualTo("\"terminated\"");
    assertThat(codec.normalise(ValueType.BOOLEAN, true)).isEqualTo("true");
    assertThat(codec.normalise(ValueType.INTEGER, 7)).isEqualTo("7");
    assertThat(codec.normalise(ValueType.INTEGER, 7L)).isEqualTo("7");
    assertThat(codec.normalise(ValueType.INTEGER, BigInteger.TEN)).isEqualTo("10");
    assertThat(codec.normalise(ValueType.DECIMAL, 12.5)).isEqualTo("12.5");
    assertThat(codec.normalise(ValueType.DATE, "2026-03-10")).isEqualTo("\"2026-03-10\"");
    assertThat(codec.normalise(ValueType.TIMESTAMP, "2026-03-10T14:30:00.123456789Z"))
        .isEqualTo("\"2026-03-10T14:30:00.123456Z\"");
  }

  @Test
  void mismatchedTypesAreRejectedWithoutEchoingTheValue() {
    assertThatThrownBy(() -> codec.normalise(ValueType.BOOLEAN, "yes"))
        .isInstanceOf(ValidationException.class)
        .hasMessageNotContaining("yes");
    assertThatThrownBy(() -> codec.normalise(ValueType.STRING, 5))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(() -> codec.normalise(ValueType.INTEGER, 1.5))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(() -> codec.normalise(ValueType.DATE, "10/03/2026"))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(() -> codec.normalise(ValueType.TIMESTAMP, "not a time"))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(() -> codec.normalise(ValueType.DECIMAL, Double.NaN))
        .isInstanceOf(ValidationException.class);
  }

  @Test
  void blankOversizedAndMissingValuesAreRejected() {
    assertThatThrownBy(() -> codec.normalise(ValueType.STRING, " "))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(() -> codec.normalise(ValueType.STRING, "x".repeat(4_001)))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(() -> codec.normalise(ValueType.STRING, null))
        .isInstanceOf(ValidationException.class);
  }
}
