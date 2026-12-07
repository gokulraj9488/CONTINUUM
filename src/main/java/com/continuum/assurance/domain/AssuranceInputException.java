package com.continuum.assurance.domain;

/**
 * Input that is refused as a whole (bad header, bad schema). The code is stable and
 * machine-readable.
 */
public final class AssuranceInputException extends RuntimeException {

  private final String code;

  public AssuranceInputException(String code, String message) {
    super(message);
    this.code = code;
  }

  public String code() {
    return code;
  }
}
