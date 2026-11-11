package com.continuum.memory.app;

import com.continuum.memory.domain.ValueType;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.time.TimeSupport;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Validates a fact value against its catalogue value type and returns its normalised JSON text.
 * Error messages never echo the value, which may be personal data.
 */
@Component
public class ValueCodec {

  private static final int MAX_STRING = 4_000;

  private final JsonMapper json;

  public ValueCodec(JsonMapper json) {
    this.json = json;
  }

  public String normalise(ValueType type, Object raw) {
    if (raw == null) {
      throw new ValidationException("VALUE_REQUIRED", "A value is required for this predicate");
    }
    try {
      return switch (type) {
        case STRING -> {
          String s = (String) raw;
          if (s.isBlank() || s.length() > MAX_STRING) {
            throw mismatch(type);
          }
          yield json.writeValueAsString(s);
        }
        case BOOLEAN -> json.writeValueAsString((Boolean) raw);
        case INTEGER -> {
          if (raw instanceof Integer
              || raw instanceof Long
              || raw instanceof Short
              || raw instanceof Byte) {
            yield json.writeValueAsString(((Number) raw).longValue());
          }
          if (raw instanceof BigInteger b) {
            yield b.toString();
          }
          throw mismatch(type);
        }
        case DECIMAL -> {
          if (!(raw instanceof Number n)) {
            throw mismatch(type);
          }
          if (n instanceof Double d && (d.isNaN() || d.isInfinite())) {
            throw mismatch(type);
          }
          yield new BigDecimal(n.toString()).toPlainString();
        }
        case DATE -> json.writeValueAsString(LocalDate.parse((String) raw).toString());
        case TIMESTAMP ->
            json.writeValueAsString(TimeSupport.truncate(Instant.parse((String) raw)).toString());
      };
    } catch (ClassCastException | DateTimeParseException | NumberFormatException e) {
      throw mismatch(type);
    }
  }

  private static ValidationException mismatch(ValueType type) {
    return new ValidationException(
        "VALUE_TYPE_MISMATCH", "The value does not match the predicate's value type " + type);
  }
}
