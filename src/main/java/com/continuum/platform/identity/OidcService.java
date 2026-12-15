package com.continuum.platform.identity;

import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.UnauthenticatedException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.identity.internal.IdentityRepository;
import com.continuum.platform.identity.internal.Secrets;
import com.continuum.platform.secret.SecretProvider;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Federated sign-in with OpenID Connect: Microsoft Entra ID, Google Workspace and any standard
 * provider. Authorization Code flow with PKCE (S256), a single-use state and a nonce, all kept
 * server-side. The code is exchanged server to server; the ID token is verified against the
 * provider's published keys (issuer, audience, expiry, nonce). Providers are configured by the
 * operator only, so the server never fetches a URL a user supplied.
 *
 * <p>A federated identity signs in to the account it is linked to. On first use it links to the
 * account with the same e-mail address when the provider vouches for that address, or creates one
 * when self-service sign-up is on or an invitation is waiting for that address. Otherwise it is
 * refused.
 */
@Service
@ConditionalOnProperty(prefix = "continuum.identity", name = "enabled", havingValue = "true")
public final class OidcService {

  public record ProviderView(String id, String kind, String displayName) {}

  public record Start(String authorizationUrl, String state) {}

  private record Discovery(
      String issuer,
      String authorizationEndpoint,
      String tokenEndpoint,
      String jwksUri,
      Instant fetchedAt) {}

  private final IdentityProperties properties;
  private final IdentityRepository repository;
  private final AccountService accounts;
  private final SecretProvider secrets;
  private final JsonMapper json;
  private final Clock clock;
  private final HttpClient http =
      HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(5))
          .followRedirects(HttpClient.Redirect.NEVER)
          .build();
  private final Map<String, Discovery> discovery = new ConcurrentHashMap<>();
  private final Map<String, JWKSource<SecurityContext>> keys = new ConcurrentHashMap<>();

  public OidcService(
      IdentityProperties properties,
      IdentityRepository repository,
      AccountService accounts,
      SecretProvider secrets,
      JsonMapper json,
      Clock clock) {
    this.properties = properties;
    this.repository = repository;
    this.accounts = accounts;
    this.secrets = secrets;
    this.json = json;
    this.clock = clock;
    for (IdentityProperties.OidcProvider p : properties.oidc()) {
      if (p.id() == null || !p.id().matches("^[a-z][a-z0-9-]{1,30}$")) {
        throw new IllegalStateException(
            "Each continuum.identity.oidc provider needs an id like 'entra'");
      }
      if (p.issuer() == null || p.clientId() == null) {
        throw new IllegalStateException("OIDC provider " + p.id() + " needs issuer and client-id");
      }
      if (!p.issuer().startsWith("https://")
          && !p.issuer().startsWith("http://localhost")
          && !p.issuer().startsWith("http://127.0.0.1")) {
        throw new IllegalStateException("OIDC provider " + p.id() + " must use https");
      }
    }
  }

  public List<ProviderView> providers() {
    List<ProviderView> out = new ArrayList<>();
    for (IdentityProperties.OidcProvider p : properties.oidc()) {
      out.add(
          new ProviderView(p.id(), p.kind(), p.displayName() == null ? p.id() : p.displayName()));
    }
    return out;
  }

  public Start start(String providerId, String redirectUri) {
    IdentityProperties.OidcProvider p = provider(providerId);
    String expected = properties.publicBaseUrl() + "/auth/callback/" + p.id();
    if (!expected.equals(redirectUri)) {
      throw new ValidationException("REDIRECT_INVALID", "The redirect address is not registered");
    }
    Discovery d = discover(p);
    String state = Secrets.newToken();
    String nonce = Secrets.newToken();
    String verifier = Secrets.newToken() + Secrets.newToken().substring(0, 20);
    repository.insertOidcState(
        Secrets.sha256(state),
        p.id(),
        nonce,
        verifier,
        redirectUri,
        clock.instant().plusSeconds(600));
    String url =
        d.authorizationEndpoint()
            + (d.authorizationEndpoint().contains("?") ? "&" : "?")
            + "response_type=code"
            + "&client_id="
            + enc(p.clientId())
            + "&redirect_uri="
            + enc(redirectUri)
            + "&scope="
            + enc(String.join(" ", p.scopes()))
            + "&state="
            + enc(state)
            + "&nonce="
            + enc(nonce)
            + "&code_challenge="
            + enc(challenge(verifier))
            + "&code_challenge_method=S256";
    return new Start(url, state);
  }

  public AccountService.SignIn callback(
      String providerId, String code, String state, String userAgent) {
    IdentityProperties.OidcProvider p = provider(providerId);
    IdentityRepository.OidcState s =
        repository
            .consumeOidcState(Secrets.sha256(state == null ? "" : state), clock.instant())
            .filter(x -> x.provider().equals(p.id()))
            .orElseThrow(() -> new UnauthenticatedException("OIDC_STATE_INVALID"));
    if (code == null || code.isBlank() || code.length() > 4096) {
      throw new UnauthenticatedException("OIDC_CODE_INVALID");
    }
    Discovery d = discover(p);
    String idToken = exchange(p, d, code, s);
    JWTClaimsSet claims = verify(p, d, idToken, s.nonce());
    String issuer = claims.getIssuer();
    String subject = claims.getSubject();
    String email = emailOf(claims);
    boolean emailVerified =
        p.trustEmail() || Boolean.TRUE.equals(claimBool(claims, "email_verified"));
    if (email != null && !p.allowedDomains().isEmpty()) {
      String domain = email.substring(email.indexOf('@') + 1);
      if (p.allowedDomains().stream().noneMatch(a -> a.equalsIgnoreCase(domain))) {
        throw new UnauthenticatedException("OIDC_DOMAIN_NOT_ALLOWED");
      }
    }
    UUID userId =
        repository
            .userForExternal(issuer, subject)
            .orElseGet(
                () ->
                    linkOrCreate(p, issuer, subject, email, emailVerified, nameOf(claims, email)));
    IdentityRepository.UserRow user =
        repository
            .userById(userId)
            .filter(u -> "ACTIVE".equals(u.status()))
            .orElseThrow(() -> new UnauthenticatedException("ACCOUNT_DISABLED"));
    boolean idpMfa = amrIncludesMfa(claims);
    boolean mfaSatisfied = !accounts.mfaEnabled(user.id()) || idpMfa;
    String token = accounts.newSession(user.id(), "OIDC", p.id(), mfaSatisfied, userAgent);
    accounts.event(
        user.id(), null, "LOGIN", Map.of("method", "OIDC", "provider", p.id(), "idpMfa", idpMfa));
    boolean enrolmentDue = !accounts.mfaEnabled(user.id()) && accounts.mfaMandatory(user, true);
    return new AccountService.SignIn(token, !mfaSatisfied, enrolmentDue);
  }

  private UUID linkOrCreate(
      IdentityProperties.OidcProvider p,
      String issuer,
      String subject,
      String email,
      boolean verified,
      String name) {
    if (email == null || !verified) {
      throw new UnauthenticatedException("OIDC_EMAIL_UNVERIFIED");
    }
    var existing = repository.userByEmail(email);
    if (existing.isPresent()) {
      repository.linkExternal(issuer, subject, p.id(), existing.get().id());
      accounts.event(existing.get().id(), null, "OIDC_LINKED", Map.of("provider", p.id()));
      return existing.get().id();
    }
    boolean invited = repository.invitationsForEmailPending(email, clock.instant());
    if (!properties.selfSignup() && !invited) {
      throw new UnauthenticatedException("OIDC_NO_ACCOUNT");
    }
    UUID id = accounts.createVerifiedAccount(email, null, name, false);
    repository.linkExternal(issuer, subject, p.id(), id);
    accounts.event(id, null, "OIDC_LINKED", Map.of("provider", p.id(), "created", true));
    return id;
  }

  private String exchange(
      IdentityProperties.OidcProvider p, Discovery d, String code, IdentityRepository.OidcState s) {
    Map<String, String> form = new LinkedHashMap<>();
    form.put("grant_type", "authorization_code");
    form.put("code", code);
    form.put("redirect_uri", s.redirectUri());
    form.put("client_id", p.clientId());
    form.put("code_verifier", s.codeVerifier());
    if (p.clientSecretRef() != null && !p.clientSecretRef().isBlank()) {
      form.put(
          "client_secret",
          secrets
              .current(p.clientSecretRef())
              .map(v -> new String(v.value(), StandardCharsets.UTF_8).trim())
              .orElseThrow(
                  () -> new IllegalStateException("OIDC client secret is not configured")));
    }
    StringBuilder body = new StringBuilder();
    form.forEach(
        (k, v) -> body.append(body.isEmpty() ? "" : "&").append(enc(k)).append('=').append(enc(v)));
    try {
      HttpResponse<String> r =
          http.send(
              HttpRequest.newBuilder(URI.create(d.tokenEndpoint()))
                  .timeout(Duration.ofSeconds(10))
                  .header("Content-Type", "application/x-www-form-urlencoded")
                  .header("Accept", "application/json")
                  .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                  .build(),
              HttpResponse.BodyHandlers.ofString());
      if (r.statusCode() != 200) {
        throw new UnauthenticatedException("OIDC_EXCHANGE_FAILED");
      }
      JsonNode node = json.readTree(r.body());
      String idToken = node.path("id_token").asString(null);
      if (idToken == null) {
        throw new UnauthenticatedException("OIDC_NO_ID_TOKEN");
      }
      return idToken;
    } catch (java.io.IOException e) {
      throw new UnauthenticatedException("OIDC_PROVIDER_UNREACHABLE");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new UnauthenticatedException("OIDC_PROVIDER_UNREACHABLE");
    }
  }

  private JWTClaimsSet verify(
      IdentityProperties.OidcProvider p, Discovery d, String idToken, String nonce) {
    try {
      DefaultJWTProcessor<SecurityContext> processor = new DefaultJWTProcessor<>();
      JWKSource<SecurityContext> source =
          keys.computeIfAbsent(
              p.id(),
              k -> {
                try {
                  return JWKSourceBuilder.create(URI.create(d.jwksUri()).toURL())
                      .retrying(true)
                      .build();
                } catch (java.net.MalformedURLException e) {
                  throw new IllegalStateException(e);
                }
              });
      processor.setJWSKeySelector(
          new JWSVerificationKeySelector<>(
              Set.of(JWSAlgorithm.RS256, JWSAlgorithm.ES256, JWSAlgorithm.PS256), source));
      JWTClaimsSet c = processor.process(idToken, null);
      Instant now = clock.instant();
      if (!d.issuer().equals(c.getIssuer())
          || c.getAudience() == null
          || !c.getAudience().contains(p.clientId())
          || c.getExpirationTime() == null
          || c.getExpirationTime().toInstant().isBefore(now.minusSeconds(60))
          || c.getIssueTime() == null
          || c.getIssueTime().toInstant().isAfter(now.plusSeconds(120))
          || !nonce.equals(c.getStringClaim("nonce"))
          || c.getSubject() == null) {
        throw new UnauthenticatedException("OIDC_TOKEN_INVALID");
      }
      return c;
    } catch (UnauthenticatedException e) {
      throw e;
    } catch (Exception e) {
      throw new UnauthenticatedException("OIDC_TOKEN_INVALID");
    }
  }

  private Discovery discover(IdentityProperties.OidcProvider p) {
    Discovery cached = discovery.get(p.id());
    if (cached != null && cached.fetchedAt().isAfter(clock.instant().minus(Duration.ofHours(6)))) {
      return cached;
    }
    String url = p.issuer().replaceAll("/+$", "") + "/.well-known/openid-configuration";
    try {
      HttpResponse<String> r =
          http.send(
              HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10)).GET().build(),
              HttpResponse.BodyHandlers.ofString());
      if (r.statusCode() != 200) {
        throw new UnauthenticatedException("OIDC_PROVIDER_UNREACHABLE");
      }
      JsonNode n = json.readTree(r.body());
      Discovery d =
          new Discovery(
              n.path("issuer").asString(""),
              n.path("authorization_endpoint").asString(""),
              n.path("token_endpoint").asString(""),
              n.path("jwks_uri").asString(""),
              clock.instant());
      if (d.issuer().isEmpty()
          || d.authorizationEndpoint().isEmpty()
          || d.tokenEndpoint().isEmpty()
          || d.jwksUri().isEmpty()) {
        throw new UnauthenticatedException("OIDC_DISCOVERY_INVALID");
      }
      if (!d.issuer().replaceAll("/+$", "").equals(p.issuer().replaceAll("/+$", ""))) {
        throw new UnauthenticatedException("OIDC_DISCOVERY_ISSUER_MISMATCH");
      }
      discovery.put(p.id(), d);
      return d;
    } catch (java.io.IOException e) {
      throw new UnauthenticatedException("OIDC_PROVIDER_UNREACHABLE");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new UnauthenticatedException("OIDC_PROVIDER_UNREACHABLE");
    }
  }

  private IdentityProperties.OidcProvider provider(String id) {
    return properties.oidc().stream()
        .filter(p -> p.id().equals(id))
        .findFirst()
        .orElseThrow(() -> new NotFoundException("No such sign-in provider"));
  }

  private static String emailOf(JWTClaimsSet c) {
    Object e = c.getClaim("email");
    if (!(e instanceof String) || ((String) e).isBlank()) {
      e = c.getClaim("preferred_username");
    }
    if (!(e instanceof String s)) {
      return null;
    }
    try {
      return AccountService.normalise(s);
    } catch (ValidationException ex) {
      return null;
    }
  }

  private static String nameOf(JWTClaimsSet c, String email) {
    Object n = c.getClaim("name");
    if (n instanceof String s && !s.isBlank()) {
      return s.length() > 200 ? s.substring(0, 200) : s;
    }
    return email == null ? "Member" : email.substring(0, email.indexOf('@'));
  }

  private static Boolean claimBool(JWTClaimsSet c, String name) {
    Object v = c.getClaim(name);
    if (v instanceof Boolean b) {
      return b;
    }
    return v instanceof String s ? Boolean.parseBoolean(s) : null;
  }

  private static boolean amrIncludesMfa(JWTClaimsSet c) {
    Object amr = c.getClaim("amr");
    if (amr instanceof List<?> l) {
      return l.stream()
          .map(String::valueOf)
          .map(x -> x.toLowerCase(Locale.ROOT))
          .anyMatch(x -> x.equals("mfa") || x.equals("otp") || x.equals("hwk"));
    }
    return false;
  }

  private static String challenge(String verifier) {
    try {
      byte[] h =
          MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
      return Base64.getUrlEncoder().withoutPadding().encodeToString(h);
    } catch (java.security.NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String enc(String s) {
    return URLEncoder.encode(s, StandardCharsets.UTF_8);
  }
}
