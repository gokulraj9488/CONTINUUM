package com.continuum.testsupport;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.time.Instant;
import java.util.Date;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * Locally signed test tokens. No identity provider exists or is assumed: a fresh RSA key is
 * generated per run and the application is given only the public key, which is exactly how it
 * verifies real tokens.
 */
public final class TestTokens {

  private static final KeyPair KEYS = generate();
  private static final KeyPair OTHER_KEYS = generate();

  private TestTokens() {}

  /**
   * The trusted verification key as a PEM public key, for tests that run the real packaged
   * application.
   */
  public static String publicKeyPem() {
    String base64 =
        java.util.Base64.getMimeEncoder(
                64, "\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII))
            .encodeToString(KEYS.getPublic().getEncoded());
    return "-----BEGIN PUBLIC KEY-----\n" + base64 + "\n-----END PUBLIC KEY-----\n";
  }

  /** The trusted verification key as a JSON Web Key Set, as an identity provider would publish. */
  public static String publicJwkSet() {
    return new com.nimbusds.jose.jwk.JWKSet(
            new com.nimbusds.jose.jwk.RSAKey.Builder((RSAPublicKey) KEYS.getPublic()).build())
        .toString();
  }

  /**
   * The private key, PKCS#8 encoded: the demonstration tests give it to the demonstration token
   * issuer, whose tokens the test API must trust (as a demonstration deployment trusts its own
   * key).
   */
  public static byte[] privateKeyPkcs8() {
    return KEYS.getPrivate().getEncoded();
  }

  public static JwtDecoder decoder() {
    return NimbusJwtDecoder.withPublicKey((RSAPublicKey) KEYS.getPublic()).build();
  }

  public static String token(String issuer, String tenantClaim, String subject) {
    return sign(KEYS, issuer, tenantClaim, subject, Instant.now().plusSeconds(600), null);
  }

  /** A token that stays valid for a long time, for a hosted usability session only. */
  public static String longLived(
      String issuer, String tenantClaim, String subject, java.time.Duration validFor) {
    return sign(KEYS, issuer, tenantClaim, subject, Instant.now().plus(validFor), null);
  }

  /** A signed token with a space-separated scope claim, as a client-credentials grant issues. */
  public static String tokenWithScope(
      String issuer, String tenantClaim, String subject, String scope) {
    return sign(KEYS, issuer, tenantClaim, subject, Instant.now().plusSeconds(600), null, scope);
  }

  /** A correctly signed, unexpired token that names an audience (or none, when null). */
  public static String tokenWithAudience(
      String issuer, String tenantClaim, String subject, String audience) {
    return sign(KEYS, issuer, tenantClaim, subject, Instant.now().plusSeconds(600), audience);
  }

  public static String expired(String issuer, String tenantClaim, String subject) {
    return sign(KEYS, issuer, tenantClaim, subject, Instant.now().minusSeconds(600), null);
  }

  /** Signed with a key the application does not trust. */
  public static String forged(String issuer, String tenantClaim, String subject) {
    return sign(OTHER_KEYS, issuer, tenantClaim, subject, Instant.now().plusSeconds(600), null);
  }

  private static String sign(
      KeyPair keys,
      String issuer,
      String tenantClaim,
      String subject,
      Instant exp,
      String audience) {
    return sign(keys, issuer, tenantClaim, subject, exp, audience, null);
  }

  private static String sign(
      KeyPair keys,
      String issuer,
      String tenantClaim,
      String subject,
      Instant exp,
      String audience,
      String scope) {
    try {
      JWTClaimsSet.Builder claims =
          new JWTClaimsSet.Builder()
              .issuer(issuer)
              .subject(subject)
              .issueTime(Date.from(Instant.now().minusSeconds(60)))
              .expirationTime(Date.from(exp));
      if (audience != null) {
        claims.audience(audience);
      }
      if (scope != null) {
        claims.claim("scope", scope);
      }
      if (tenantClaim != null) {
        claims.claim("tenant", tenantClaim);
      }
      SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims.build());
      jwt.sign(new RSASSASigner((RSAPrivateKey) keys.getPrivate()));
      return jwt.serialize();
    } catch (JOSEException e) {
      throw new IllegalStateException(e);
    }
  }

  private static KeyPair generate() {
    try {
      KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
      g.initialize(2048);
      return g.generateKeyPair();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }
}
