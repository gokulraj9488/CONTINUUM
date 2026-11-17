package com.continuum.platform.error;

/**
 * A request that carries no valid identity session or credentials (HTTP 401). The message is always
 * generic, so that it never tells an attacker which part of a credential was wrong.
 */
public class UnauthenticatedException extends RuntimeException {

  private final String code;

  public UnauthenticatedException(String code) {
    super("Authentication failed");
    this.code = code;
  }

  public String code() {
    return code;
  }
}
