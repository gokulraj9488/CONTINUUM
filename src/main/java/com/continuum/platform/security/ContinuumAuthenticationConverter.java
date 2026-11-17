package com.continuum.platform.security;

import com.continuum.platform.actor.Actor;
import com.continuum.platform.actor.ActorDirectory;
import com.continuum.platform.config.ContinuumProperties;
import com.continuum.platform.tenancy.TenantResolver;
import java.util.UUID;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * Turns an already signature-validated JWT into a tenant-scoped principal.
 *
 * <p>The tenant is resolved from a validated claim (SEC-01, decision B10): {@code iss} plus the
 * configured tenant claim must map to exactly one active tenant, and {@code sub} must be a
 * registered actor of that tenant. Anything else is rejected with the same generic 401, so a caller
 * learns nothing about which part failed.
 */
@Component
public class ContinuumAuthenticationConverter
    implements Converter<Jwt, AbstractAuthenticationToken> {

  private final TenantResolver tenantResolver;
  private final ActorDirectory actorDirectory;
  private final String tenantClaim;

  public ContinuumAuthenticationConverter(
      TenantResolver tenantResolver,
      ActorDirectory actorDirectory,
      ContinuumProperties properties) {
    this.tenantResolver = tenantResolver;
    this.actorDirectory = actorDirectory;
    this.tenantClaim = properties.security().tenantClaim();
  }

  @Override
  public AbstractAuthenticationToken convert(Jwt jwt) {
    String issuer = jwt.getClaimAsString("iss");
    Object claim = jwt.getClaims().get(tenantClaim);
    String subject = jwt.getSubject();
    if (issuer == null || !(claim instanceof String claimValue) || subject == null) {
      throw new BadCredentialsException("Token is not acceptable");
    }
    UUID tenantId =
        tenantResolver
            .resolve(issuer, claimValue)
            .orElseThrow(() -> new BadCredentialsException("Token is not acceptable"));
    Actor actor =
        actorDirectory
            .findActiveBySubject(tenantId, subject)
            .orElseThrow(() -> new BadCredentialsException("Token is not acceptable"));
    return new ContinuumAuthentication(new ContinuumPrincipal(tenantId, actor), scopesOf(jwt));
  }

  private static java.util.Set<String> scopesOf(Jwt jwt) {
    java.util.Set<String> scopes = new java.util.HashSet<>();
    Object scope = jwt.getClaims().get("scope");
    if (scope instanceof String s && !s.isBlank()) {
      scopes.addAll(java.util.Arrays.asList(s.trim().split(" +")));
    }
    Object scp = jwt.getClaims().get("scp");
    if (scp instanceof java.util.Collection<?> c) {
      c.stream().filter(String.class::isInstance).map(String.class::cast).forEach(scopes::add);
    }
    return scopes;
  }
}
