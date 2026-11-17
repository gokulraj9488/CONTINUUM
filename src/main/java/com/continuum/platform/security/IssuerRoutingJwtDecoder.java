package com.continuum.platform.security;

import com.nimbusds.jwt.JWTParser;
import java.util.function.Supplier;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;

/**
 * Sends a token to the decoder of its issuer: CONTINUUM's own access tokens (product identity) to
 * the identity decoder, which also checks the session is live; any other issuer to the configured
 * decoder (an organisation's identity provider, or the test key), if one exists. The issuer read
 * before verification only chooses the decoder; the chosen decoder verifies it again.
 */
public final class IssuerRoutingJwtDecoder implements JwtDecoder {

  private final String identityIssuer;
  private final Supplier<JwtDecoder> identity;
  private final JwtDecoder fallback;

  public IssuerRoutingJwtDecoder(
      String identityIssuer, Supplier<JwtDecoder> identity, JwtDecoder fallback) {
    this.identityIssuer = identityIssuer;
    this.identity = identity;
    this.fallback = fallback;
  }

  @Override
  public Jwt decode(String token) throws JwtException {
    String issuer;
    try {
      issuer = JWTParser.parse(token).getJWTClaimsSet().getIssuer();
    } catch (Exception e) {
      throw new BadJwtException("Malformed token");
    }
    if (identityIssuer.equals(issuer)) {
      return identity.get().decode(token);
    }
    if (fallback == null) {
      throw new BadJwtException("Token issuer is not accepted");
    }
    return fallback.decode(token);
  }
}
