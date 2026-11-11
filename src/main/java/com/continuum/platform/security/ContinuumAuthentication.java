package com.continuum.platform.security;

import java.util.List;
import org.springframework.security.authentication.AbstractAuthenticationToken;

/** An authenticated request. The raw token is deliberately not retained. */
public class ContinuumAuthentication extends AbstractAuthenticationToken {

  private final ContinuumPrincipal principal;

  public ContinuumAuthentication(ContinuumPrincipal principal) {
    super(List.of());
    this.principal = principal;
    setAuthenticated(true);
  }

  @Override
  public Object getCredentials() {
    return null;
  }

  @Override
  public ContinuumPrincipal getPrincipal() {
    return principal;
  }

  /** The authenticated caller; never null. */
  public ContinuumPrincipal principal() {
    return principal;
  }

  @Override
  public String getName() {
    return principal.actor().subject();
  }
}
