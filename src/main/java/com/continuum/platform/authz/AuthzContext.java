package com.continuum.platform.authz;

/**
 * The attributes of a request that policy conditions may reference. Both fields are optional:
 * {@code basis} is the epistemic basis of a fact write, {@code sourceKey} the source system the
 * write claims to come from.
 */
public record AuthzContext(String basis, String sourceKey) {

  public static final AuthzContext NONE = new AuthzContext(null, null);

  public static AuthzContext forFactWrite(String basis, String sourceKey) {
    return new AuthzContext(basis, sourceKey);
  }
}
