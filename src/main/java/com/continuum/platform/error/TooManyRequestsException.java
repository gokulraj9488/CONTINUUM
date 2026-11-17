package com.continuum.platform.error;

/** A request refused by a rate or lockout limit (HTTP 429). */
public class TooManyRequestsException extends RuntimeException {

  private final String code;

  public TooManyRequestsException(String code, String message) {
    super(message);
    this.code = code;
  }

  public String code() {
    return code;
  }
}
