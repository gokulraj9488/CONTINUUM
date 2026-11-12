package com.continuum.integration.domain;

import com.continuum.platform.error.ValidationException;

/** An envelope that cannot be accepted. The code is stable and safe to return and to record. */
public class EnvelopeException extends ValidationException {

  public EnvelopeException(String code, String message) {
    super(code, message);
  }
}
