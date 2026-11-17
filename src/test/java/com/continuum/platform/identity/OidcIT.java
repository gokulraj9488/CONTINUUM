package com.continuum.platform.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TestApi;
import com.continuum.testsupport.TestDatabase;
import com.continuum.testsupport.TestSecretProvider;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Federated sign-in against a local OpenID Connect provider: PKCE, single-use state, nonce,
 * ID-token signature and claims, and the account-linking rules.
 */
class OidcIT extends IntegrationFlowTest {

  /** What the fake provider puts in the ID token for a code. */
  record Grant(
      String challenge,
      String nonce,
      String subject,
      String email,
      boolean verified,
      boolean forgeKey,
      String overrideNonce) {}

  static final Map<String, Grant> CODES = new ConcurrentHashMap<>();
  static final KeyPair KEYS = rsa();
  static final KeyPair OTHER = rsa();
  static final HttpServer IDP = start();
  static final String ISSUER = "http://127.0.0.1:" + IDP.getAddress().getPort();

  @DynamicPropertySource
  static void identity(DynamicPropertyRegistry r) {
    r.add("continuum.identity.enabled", () -> "true");
    r.add("continuum.identity.database.url", TestDatabase::jdbcUrl);
    r.add("continuum.identity.database.username", () -> "continuum_identity");
    r.add("continuum.identity.database.password", () -> TestDatabase.IDENTITY_PASSWORD);
    r.add("continuum.identity.provisioner.url", TestDatabase::jdbcUrl);
    r.add("continuum.identity.provisioner.username", () -> "continuum_provisioner");
    r.add("continuum.identity.provisioner.password", () -> TestDatabase.PROVISIONER_PASSWORD);
    r.add("continuum.identity.public-base-url", () -> "https://console.test");
    r.add("continuum.identity.bootstrap.email", () -> "oidc.admin@continuum.test");
    r.add("continuum.identity.bootstrap.password-ref", () -> "bootstrapadmin");
    r.add("continuum.identity.oidc[0].id", () -> "testidp");
    r.add("continuum.identity.oidc[0].kind", () -> "generic");
    r.add("continuum.identity.oidc[0].display-name", () -> "Test IdP");
    r.add("continuum.identity.oidc[0].issuer", () -> ISSUER);
    r.add("continuum.identity.oidc[0].client-id", () -> "continuum-test");
    r.add("continuum.identity.oidc[0].client-secret-ref", () -> "oidcclient");
  }

  @org.springframework.beans.factory.annotation.Autowired AccountService accounts;

  @org.springframework.beans.factory.annotation.Autowired
  com.continuum.platform.identity.internal.IdentityRepository identities;

  @BeforeEach
  void clientSecret() {
    // Integration tests share one database: the bootstrap runs only when it is empty.
    if (identities.userByEmail("oidc.admin@continuum.test").isEmpty()) {
      accounts.createVerifiedAccount("oidc.admin@continuum.test", null, "OIDC Admin", true);
    }
    secrets.put("oidcclient", 1, "client-secret-value".getBytes(StandardCharsets.UTF_8));
    clock.useSystemTime();
  }

  private TestApi.Response id(String path, Object body, String session) {
    return session == null
        ? api()
            .postWithHeaders(
                null,
                "/api/v1/identity" + path,
                body,
                "X-Continuum-Console-Key",
                TestSecretProvider.CONSOLE_KEY)
        : api()
            .postWithHeaders(
                null,
                "/api/v1/identity" + path,
                body,
                "X-Continuum-Console-Key",
                TestSecretProvider.CONSOLE_KEY,
                "X-Continuum-Session",
                session);
  }

  /** Starts sign-in, plays the provider's authorization step, and returns [code, state]. */
  private String[] authorise(
      String subject, String email, boolean verified, boolean forgeKey, String overrideNonce) {
    var start =
        id(
            "/oidc/testidp/start",
            Map.of("redirectUri", "https://console.test/auth/callback/testidp"),
            null);
    assertThat(start.status()).as(start.body()).isEqualTo(200);
    String url = (String) start.map().get("authorizationUrl");
    Map<String, String> q = query(url);
    assertThat(q.get("code_challenge_method")).isEqualTo("S256");
    assertThat(q.get("client_id")).isEqualTo("continuum-test");
    String code = "code-" + java.util.UUID.randomUUID();
    CODES.put(
        code,
        new Grant(
            q.get("code_challenge"),
            q.get("nonce"),
            subject,
            email,
            verified,
            forgeKey,
            overrideNonce));
    return new String[] {code, q.get("state")};
  }

  @Test
  void anInvitedOrExistingVerifiedAddressSignsInAndLinks() {
    String[] a = authorise("sub-admin", "oidc.admin@continuum.test", true, false, null);
    var r = id("/oidc/testidp/callback", Map.of("code", a[0], "state", a[1]), null);
    assertThat(r.status()).as(r.body()).isEqualTo(200);
    String session = (String) r.map().get("sessionToken");
    var me =
        api()
            .getWithHeaders(
                null,
                "/api/v1/identity/session",
                "X-Continuum-Console-Key",
                TestSecretProvider.CONSOLE_KEY,
                "X-Continuum-Session",
                session);
    assertThat(me.map().get("email")).isEqualTo("oidc.admin@continuum.test");
    // The same provider subject signs in again to the linked account, even with another e-mail
    // claim.
    String[] again = authorise("sub-admin", "renamed@elsewhere.test", false, false, null);
    var r2 = id("/oidc/testidp/callback", Map.of("code", again[0], "state", again[1]), null);
    assertThat(r2.status()).as(r2.body()).isEqualTo(200);
  }

  @Test
  void aStateIsSingleUseAndMustBeOurs() {
    String[] a = authorise("sub-x", "oidc.admin@continuum.test", true, false, null);
    assertThat(
            id(
                    "/oidc/testidp/callback",
                    Map.of("code", a[0], "state", "forged-state-value-0000000000000000000"),
                    null)
                .status())
        .isEqualTo(401);
    assertThat(id("/oidc/testidp/callback", Map.of("code", a[0], "state", a[1]), null).status())
        .isEqualTo(200);
    assertThat(
            id("/oidc/testidp/callback", Map.of("code", a[0], "state", a[1]), null)
                .map()
                .get("code"))
        .isEqualTo("OIDC_STATE_INVALID");
  }

  @Test
  void forgedTokensWrongNoncesAndUnverifiedOrUnknownAddressesAreRefused() {
    String[] forged = authorise("sub-f", "oidc.admin@continuum.test", true, true, null);
    assertThat(
            id("/oidc/testidp/callback", Map.of("code", forged[0], "state", forged[1]), null)
                .map()
                .get("code"))
        .isEqualTo("OIDC_TOKEN_INVALID");
    String[] nonce = authorise("sub-n", "oidc.admin@continuum.test", true, false, "another-nonce");
    assertThat(
            id("/oidc/testidp/callback", Map.of("code", nonce[0], "state", nonce[1]), null)
                .map()
                .get("code"))
        .isEqualTo("OIDC_TOKEN_INVALID");
    String[] unverified = authorise("sub-u", "unverified@continuum.test", false, false, null);
    assertThat(
            id(
                    "/oidc/testidp/callback",
                    Map.of("code", unverified[0], "state", unverified[1]),
                    null)
                .map()
                .get("code"))
        .isEqualTo("OIDC_EMAIL_UNVERIFIED");
    String[] unknown = authorise("sub-k", "stranger@continuum.test", true, false, null);
    assertThat(
            id("/oidc/testidp/callback", Map.of("code", unknown[0], "state", unknown[1]), null)
                .map()
                .get("code"))
        .isEqualTo("OIDC_NO_ACCOUNT");
    // The redirect must be the registered console address.
    assertThat(
            id(
                    "/oidc/testidp/start",
                    Map.of("redirectUri", "https://evil.test/auth/callback/testidp"),
                    null)
                .status())
        .isEqualTo(400);
    var providers =
        api()
            .getWithHeaders(
                null,
                "/api/v1/identity/oidc/providers",
                "X-Continuum-Console-Key",
                TestSecretProvider.CONSOLE_KEY);
    assertThat(providers.list()).extracting(p -> p.get("id")).containsExactly("testidp");
  }

  // ------------------------------------------------------------------- the fake provider

  private static KeyPair rsa() {
    try {
      KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
      g.initialize(2048);
      return g.generateKeyPair();
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static HttpServer start() {
    try {
      HttpServer s =
          HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
      String issuer = "http://127.0.0.1:" + s.getAddress().getPort();
      s.createContext(
          "/.well-known/openid-configuration",
          ex ->
              respond(
                  ex,
                  200,
                  "{\"issuer\":\""
                      + issuer
                      + "\",\"authorization_endpoint\":\""
                      + issuer
                      + "/authorize\",\"token_endpoint\":\""
                      + issuer
                      + "/token\",\"jwks_uri\":\""
                      + issuer
                      + "/jwks\"}"));
      s.createContext(
          "/jwks",
          ex ->
              respond(
                  ex,
                  200,
                  new JWKSet(
                          new RSAKey.Builder((RSAPublicKey) KEYS.getPublic()).keyID("k1").build())
                      .toString()));
      s.createContext(
          "/token",
          ex -> {
            Map<String, String> form =
                parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            Grant g = CODES.remove(form.get("code"));
            if (g == null
                || !"client-secret-value".equals(form.get("client_secret"))
                || !"continuum-test".equals(form.get("client_id"))
                || !s256(form.get("code_verifier")).equals(g.challenge())) {
              respond(ex, 400, "{\"error\":\"invalid_grant\"}");
              return;
            }
            try {
              JWTClaimsSet.Builder c =
                  new JWTClaimsSet.Builder()
                      .issuer(issuer)
                      .subject(g.subject())
                      .audience("continuum-test")
                      .issueTime(new Date())
                      .expirationTime(new Date(System.currentTimeMillis() + 300_000))
                      .claim("nonce", g.overrideNonce() == null ? g.nonce() : g.overrideNonce())
                      .claim("email", g.email())
                      .claim("email_verified", g.verified())
                      .claim("name", "Federated Person");
              SignedJWT jwt =
                  new SignedJWT(
                      new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("k1").build(), c.build());
              jwt.sign(
                  new RSASSASigner((RSAPrivateKey) (g.forgeKey() ? OTHER : KEYS).getPrivate()));
              respond(
                  ex,
                  200,
                  "{\"id_token\":\""
                      + jwt.serialize()
                      + "\",\"access_token\":\"a\",\"token_type\":\"Bearer\"}");
            } catch (Exception e) {
              respond(ex, 500, "{}");
            }
          });
      s.start();
      return s;
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private static void respond(com.sun.net.httpserver.HttpExchange ex, int status, String body)
      throws java.io.IOException {
    byte[] b = body.getBytes(StandardCharsets.UTF_8);
    ex.getResponseHeaders().add("Content-Type", "application/json");
    ex.sendResponseHeaders(status, b.length);
    ex.getResponseBody().write(b);
    ex.close();
  }

  private static String s256(String verifier) {
    try {
      return Base64.getUrlEncoder()
          .withoutPadding()
          .encodeToString(
              MessageDigest.getInstance("SHA-256")
                  .digest(verifier.getBytes(StandardCharsets.US_ASCII)));
    } catch (Exception e) {
      return "";
    }
  }

  private static Map<String, String> parse(String form) {
    Map<String, String> m = new HashMap<>();
    for (String p : form.split("&")) {
      int i = p.indexOf('=');
      if (i > 0) {
        m.put(
            URLDecoder.decode(p.substring(0, i), StandardCharsets.UTF_8),
            URLDecoder.decode(p.substring(i + 1), StandardCharsets.UTF_8));
      }
    }
    return m;
  }

  private static Map<String, String> query(String url) {
    return parse(URI.create(url).getRawQuery());
  }

  static List<String> unused() {
    return List.of();
  }
}
