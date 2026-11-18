package com.continuum.platform.identity;

import com.continuum.platform.identity.internal.IdentityRepository;
import com.continuum.platform.secret.SecretProvider;
import com.continuum.platform.secret.SecretVersion;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtIssuerValidator;
import org.springframework.security.oauth2.jwt.JwtTimestampValidator;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.stereotype.Service;

/**
 * CONTINUUM access tokens: ES256 JWTs that live five minutes, bound to one server-side session
 * ({@code sid}) and one organisation membership ({@code tenant}, {@code sub}).
 *
 * <p>Every request re-checks that the session is still live, through a cache that holds a result
 * for at most {@code revocation-cache-ttl} (15 s). Revoking a session therefore stops its tokens
 * within 15 s, although they are not yet expired. Signing keys are versioned secrets: every version
 * stays valid for verification, the highest version signs, so a rotation never invalidates the
 * tokens in flight.
 */
@Service
@ConditionalOnProperty(prefix = "continuum.identity", name = "enabled", havingValue = "true")
public final class AccessTokenService {

  public record Minted(String token, Instant expiresAt) {}

  private final IdentityProperties properties;
  private final SecretProvider secrets;
  private final IdentityRepository repository;
  private final Clock clock;
  private final Map<UUID, Instant[]> liveness = new ConcurrentHashMap<>();
  private volatile JwtDecoder decoder;
  private volatile int decoderKeyVersion = -1;

  public AccessTokenService(
      IdentityProperties properties,
      SecretProvider secrets,
      IdentityRepository repository,
      Clock clock) {
    this.properties = properties;
    this.secrets = secrets;
    this.repository = repository;
    this.clock = clock;
    if (secrets.current(properties.tokenSigningKeyRef()).isEmpty()) {
      throw new IllegalStateException(
          "continuum.identity requires an ES256 token signing key under the secret reference "
              + properties.tokenSigningKeyRef());
    }
  }

  public String issuer() {
    return properties.issuer();
  }

  public Minted mint(UUID sessionId, UUID membershipId, String tenantClaim, String subject) {
    SecretVersion key = secrets.current(properties.tokenSigningKeyRef()).orElseThrow();
    Instant now = clock.instant();
    Instant expires = now.plus(properties.accessTokenTtl());
    JWTClaimsSet claims =
        new JWTClaimsSet.Builder()
            .issuer(properties.issuer())
            .audience(properties.audience())
            .subject(subject)
            .claim("tenant", tenantClaim)
            .claim("sid", sessionId.toString())
            .claim("mid", membershipId.toString())
            .jwtID(UUID.randomUUID().toString())
            .issueTime(Date.from(now))
            .notBeforeTime(Date.from(now.minusSeconds(5)))
            .expirationTime(Date.from(expires))
            .build();
    try {
      SignedJWT jwt =
          new SignedJWT(
              new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(kid(key.version())).build(), claims);
      jwt.sign(new ECDSASigner(privateKey(key)));
      return new Minted(jwt.serialize(), expires);
    } catch (JOSEException e) {
      throw new IllegalStateException("The access token could not be signed", e);
    }
  }

  /** Public keys of every signing-key version, as a JWK set (for verifiers and the console). */
  public JWKSet publicKeys() {
    List<JWK> keys = new ArrayList<>();
    for (SecretVersion v : secrets.versions(properties.tokenSigningKeyRef())) {
      ECPrivateKey pk = privateKey(v);
      keys.add(new ECKey.Builder(Curve.P_256, publicOf(pk)).keyID(kid(v.version())).build());
    }
    return new JWKSet(keys);
  }

  /** The decoder for tokens of this issuer: signature, issuer, audience, lifetime, live session. */
  public JwtDecoder decoder() {
    int current =
        secrets.current(properties.tokenSigningKeyRef()).map(SecretVersion::version).orElse(-1);
    JwtDecoder d = decoder;
    if (d != null && current == decoderKeyVersion) {
      return d;
    }
    NimbusJwtDecoder nimbus =
        NimbusJwtDecoder.withJwkSource(new ImmutableJWKSet<SecurityContext>(publicKeys()))
            .jwsAlgorithm(SignatureAlgorithm.ES256)
            .build();
    OAuth2TokenValidator<Jwt> audience =
        jwt -> {
          java.util.List<String> aud = jwt.getAudience();
          return aud != null && aud.contains(properties.audience())
              ? OAuth2TokenValidatorResult.success()
              : OAuth2TokenValidatorResult.failure(
                  new OAuth2Error("invalid_token", "audience", null));
        };
    OAuth2TokenValidator<Jwt> session =
        jwt -> {
          String sid = jwt.getClaimAsString("sid");
          try {
            if (sid != null && sessionLive(UUID.fromString(sid))) {
              return OAuth2TokenValidatorResult.success();
            }
          } catch (IllegalArgumentException ignored) {
            // falls through to failure
          }
          return OAuth2TokenValidatorResult.failure(
              new OAuth2Error("invalid_token", "session", null));
        };
    nimbus.setJwtValidator(
        new DelegatingOAuth2TokenValidator<>(
            timestamps(), new JwtIssuerValidator(properties.issuer()), audience, session));
    decoder = nimbus;
    decoderKeyVersion = current;
    return nimbus;
  }

  /** Whether the session is live, cached for at most revocation-cache-ttl. */
  public boolean sessionLive(UUID sessionId) {
    Instant now = clock.instant();
    Instant[] cached = liveness.get(sessionId);
    if (cached != null && now.isBefore(cached[0])) {
      return cached[1] != null;
    }
    boolean live = repository.sessionById(sessionId).map(s -> s.liveAt(now)).orElse(false);
    liveness.put(
        sessionId, new Instant[] {now.plus(properties.revocationCacheTtl()), live ? now : null});
    if (liveness.size() > 50_000) {
      liveness.entrySet().removeIf(e -> now.isAfter(e.getValue()[0]));
    }
    return live;
  }

  /** Forgets a cached result at once in this process (the revoking request's own process). */
  public void forget(UUID sessionId) {
    liveness.remove(sessionId);
  }

  /** Lifetime checks on the application clock (the same clock that minted the token). */
  private OAuth2TokenValidator<Jwt> timestamps() {
    JwtTimestampValidator v = new JwtTimestampValidator(java.time.Duration.ofSeconds(30));
    v.setClock(clock);
    return v;
  }

  private String kid(int version) {
    return properties.tokenSigningKeyRef() + "-v" + version;
  }

  private static ECPrivateKey privateKey(SecretVersion v) {
    return com.continuum.platform.secret.EcKeys.privateKey(v.value());
  }

  private static ECPublicKey publicOf(ECPrivateKey key) {
    return com.continuum.platform.secret.EcKeys.publicOf(key);
  }
}
