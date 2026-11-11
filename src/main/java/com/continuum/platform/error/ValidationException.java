package com.continuum.platform.error;

/** The request is well-formed but violates a domain rule. Maps to HTTP 400. */
public class ValidationException extends RuntimeException {

  private final String code;

  public ValidationException(String code, String message) {
    super(message);
    this.code = code;
  }

  public String code() {
    return code;
  }
}
