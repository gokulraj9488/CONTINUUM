package com.continuum.platform.error;

/**
 * The actor is not authorised for the action under the tenant's active policy. Maps to HTTP 403.
 */
public class AuthorisationDeniedException extends RuntimeException {

  private final String action;
  private final String reason;

  public AuthorisationDeniedException(String action, String reason) {
    super("Not authorised for " + action);
    this.action = action;
    this.reason = reason;
  }

  public String action() {
    return action;
  }

  /** Internal reason for audit; not echoed to clients beyond the action name. */
  public String reason() {
    return reason;
  }
}
