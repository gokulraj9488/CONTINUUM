package com.continuum.platform.error;

/**
 * The request was valid but could not be completed now because something it depends on failed. The
 * same request can be sent again. Maps to HTTP 503.
 */
public class ServiceUnavailableException extends RuntimeException {

  private final String code;

  public ServiceUnavailableException(String code, String message, Throwable cause) {
    super(message, cause);
    this.code = code;
  }

  public String code() {
    return code;
  }
}
