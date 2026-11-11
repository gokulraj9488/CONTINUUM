package com.continuum.platform.authz;

/**
 * An explainable authorisation decision. {@code policyRef} identifies the policy version and rule
 * that allowed the action (stored on facts as authorisation information); {@code reason} explains a
 * denial for the audit log.
 */
public record Decision(boolean allowed, String policyRef, String reason) {

  public static Decision allow(String policyRef) {
    return new Decision(true, policyRef, "allowed");
  }

  public static Decision deny(String reason) {
    return new Decision(false, null, reason);
  }
}
