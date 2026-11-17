package com.continuum.demo;

import com.continuum.platform.secret.SecretProvider;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.KeyFactory;
import java.security.interfaces.RSAPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import org.springframework.stereotype.Component;

/**
 * Signs the bearer tokens of demonstration personas. The key comes from the secret provider
 * (reference {@code continuum.demo.signing-key-ref}); the API verifies them like any token, with
 * the public key it is configured to trust, and resolves the tenant from the issuer and the tenant
 * claim, so a demonstration token can only ever reach the sandbox it names.
 */
@Component
public class DemoTokenIssuer {

  private final DemoProperties properties;
  private final SecretProvider secrets;
  private final Clock clock;
  private volatile RSAPrivateKey key;

  public DemoTokenIssuer(DemoProperties properties, SecretProvider secrets, Clock clock) {
    this.properties = properties;
    this.secrets = secrets;
    this.clock = clock;
  }

  public String issue(String tenantClaim, String subject, Instant expiresAt) {
    try {
      JWTClaimsSet.Builder claims =
          new JWTClaimsSet.Builder()
              .issuer(properties.issuer())
              .subject(subject)
              .claim("tenant", tenantClaim)
              .issueTime(Date.from(clock.instant().minusSeconds(30)))
              .expirationTime(Date.from(expiresAt));
      if (properties.audience() != null && !properties.audience().isBlank()) {
        claims.audience(properties.audience());
      }
      SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims.build());
      jwt.sign(new RSASSASigner(key()));
      return jwt.serialize();
    } catch (JOSEException e) {
      throw new IllegalStateException("the demonstration token could not be signed", e);
    }
  }

  private RSAPrivateKey key() {
    RSAPrivateKey k = key;
    if (k != null) {
      return k;
    }
    var versions = secrets.versions(properties.signingKeyRef());
    if (versions.isEmpty()) {
      throw new IllegalStateException(
          "no demonstration signing key under secret reference " + properties.signingKeyRef());
    }
    try {
      k =
          (RSAPrivateKey)
              KeyFactory.getInstance("RSA")
                  .generatePrivate(new PKCS8EncodedKeySpec(versions.get(0).value()));
    } catch (Exception e) {
      throw new IllegalStateException("the demonstration signing key is not a PKCS#8 RSA key", e);
    }
    key = k;
    return k;
  }
}
