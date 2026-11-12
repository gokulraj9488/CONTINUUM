package com.continuum.platform.security;

import java.util.List;
import java.util.Set;
import org.springframework.security.authentication.AbstractAuthenticationToken;

/** An authenticated request. The raw token is deliberately not retained. */
public class ContinuumAuthentication extends AbstractAuthenticationToken {

  private final ContinuumPrincipal principal;

  private final Set<String> scopes;

  public ContinuumAuthentication(ContinuumPrincipal principal) {
    this(principal, Set.of());
  }

  public ContinuumAuthentication(ContinuumPrincipal principal, Set<String> scopes) {
    super(List.of());
    this.principal = principal;
    this.scopes = Set.copyOf(scopes);
    setAuthenticated(true);
  }

  /** OAuth2 scopes carried by the token (space-separated "scope" claim, or "scp" list). */
  public boolean hasScope(String scope) {
    return scopes.contains(scope);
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
