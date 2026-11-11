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

  public static JwtDecoder decoder() {
    return NimbusJwtDecoder.withPublicKey((RSAPublicKey) KEYS.getPublic()).build();
  }

  public static String token(String issuer, String tenantClaim, String subject) {
    return sign(KEYS, issuer, tenantClaim, subject, Instant.now().plusSeconds(600));
  }

  public static String expired(String issuer, String tenantClaim, String subject) {
    return sign(KEYS, issuer, tenantClaim, subject, Instant.now().minusSeconds(600));
  }

  /** Signed with a key the application does not trust. */
  public static String forged(String issuer, String tenantClaim, String subject) {
    return sign(OTHER_KEYS, issuer, tenantClaim, subject, Instant.now().plusSeconds(600));
  }

  private static String sign(
      KeyPair keys, String issuer, String tenantClaim, String subject, Instant exp) {
    try {
      JWTClaimsSet.Builder claims =
          new JWTClaimsSet.Builder()
              .issuer(issuer)
              .subject(subject)
              .issueTime(Date.from(Instant.now().minusSeconds(60)))
              .expirationTime(Date.from(exp));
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
