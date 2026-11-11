package com.continuum.platform.error;

/**
 * The request conflicts with existing state (for example a reused idempotency key). Maps to HTTP
 * 409.
 */
public class ConflictException extends RuntimeException {

  private final String code;

  public ConflictException(String code, String message) {
    super(message);
    this.code = code;
  }

  public String code() {
    return code;
  }
}
