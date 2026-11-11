package com.continuum.platform.tenancy;

/**
 * Raised when tenant-scoped work is attempted without a tenant context. This is a programming or
 * wiring error, never an expected condition, and it must fail the operation rather than return
 * empty data.
 */
public class MissingTenantContextException extends RuntimeException {

  public MissingTenantContextException() {
    super("Tenant context is required for this operation");
  }

  public MissingTenantContextException(String message) {
    super(message);
  }
}
