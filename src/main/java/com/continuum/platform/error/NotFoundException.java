package com.continuum.platform.error;

/**
 * A referenced resource does not exist in the caller's tenant. Resources in other tenants are
 * indistinguishable from non-existent ones. Maps to HTTP 404.
 */
public class NotFoundException extends RuntimeException {

  public NotFoundException(String message) {
    super(message);
  }
}
