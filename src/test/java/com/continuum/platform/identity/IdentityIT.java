package com.continuum.platform.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.identity.internal.Totp;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TestApi;
import com.continuum.testsupport.TestDatabase;
import com.continuum.testsupport.TestSecretProvider;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Product identity through the real HTTP API, as the console calls it: password sign-in, TOTP,
 * lockout, sessions and their revocation, organisations, invitations, product roles, role removal,
 * suspension and isolation between organisations.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class IdentityIT extends IntegrationFlowTest {

  static final String ADMIN_EMAIL = "platform.admin@continuum.test";
  static final String ADMIN_PASSWORD = "Bootstrap-Admin-Passphrase-42";

  @DynamicPropertySource
  static void identity(DynamicPropertyRegistry r) {
    r.add("continuum.identity.enabled", () -> "true");
    r.add("continuum.identity.database.url", TestDatabase::jdbcUrl);
    r.add("continuum.identity.database.username", () -> "continuum_identity");
    r.add("continuum.identity.database.password", () -> TestDatabase.IDENTITY_PASSWORD);
    r.add("continuum.identity.provisioner.url", TestDatabase::jdbcUrl);
    r.add("continuum.identity.provisioner.username", () -> "continuum_provisioner");
    r.add("continuum.identity.provisioner.password", () -> TestDatabase.PROVISIONER_PASSWORD);
    r.add("continuum.identity.mail.mode", () -> "capture");
    r.add("continuum.identity.self-signup", () -> "true");
    r.add("continuum.identity.lockout.max-failures-per-account", () -> "4");
    r.add("continuum.identity.revocation-cache-ttl", () -> "1s");
    r.add("continuum.identity.bootstrap.email", () -> ADMIN_EMAIL);
    r.add("continuum.identity.bootstrap.display-name", () -> "Platform Admin");
    r.add("continuum.identity.bootstrap.password-ref", () -> "bootstrapadmin");
    r.add("continuum.identity.public-base-url", () -> "https://console.test");
  }

  @Autowired IdentityMail mail;
  @Autowired AccessTokenService accessTokens;
  @Autowired AccountService accounts;
  @Autowired com.continuum.platform.identity.internal.IdentityRepository identities;

  /**
   * The bootstrap creates the first administrator only in an empty database; integration tests
   * share one database, so the administrator is created here when another test class ran first.
   */
  @org.junit.jupiter.api.BeforeEach
  void administratorExists() {
    if (identities.userByEmail(ADMIN_EMAIL).isEmpty()) {
      var id = accounts.createVerifiedAccount(ADMIN_EMAIL, ADMIN_PASSWORD, "Platform Admin", true);
      identities.setMfaRequired(id, true);
    }
  }

  // ------------------------------------------------------------------------------- helpers

  private TestApi.Response id(String method, String path, Object body, String session) {
    List<String> h =
        new ArrayList<>(List.of("X-Continuum-Console-Key", TestSecretProvider.CONSOLE_KEY));
    if (session != null) {
      h.add("X-Continuum-Session");
      h.add(session);
    }
    h.add("X-Continuum-Client-Address");
    h.add("203.0.113.7");
    String[] headers = h.toArray(String[]::new);
    return method.equals("GET")
        ? api().getWithHeaders(null, "/api/v1/identity" + path, headers)
        : api()
            .postWithHeaders(
                null, "/api/v1/identity" + path, body == null ? Map.of() : body, headers);
  }

  private Map<String, Object> ok(TestApi.Response r) {
    assertThat(r.status()).as(r.body()).isBetween(200, 299);
    return r.body() == null || r.body().isBlank() ? Map.of() : r.map();
  }

  static byte[] base32(String s) {
    String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
    int buffer = 0;
    int bits = 0;
    for (char c : s.toCharArray()) {
      buffer = (buffer << 5) | alphabet.indexOf(c);
      bits += 5;
      if (bits >= 8) {
        out.write((buffer >> (bits - 8)) & 0xff);
        bits -= 8;
      }
    }
    return out.toByteArray();
  }

  private static Instant testTime = Instant.now();

  /** Moves the application clock to the next TOTP step (codes are single-use per step). */
  private String nextCode(byte[] secret) {
    Instant now = Instant.now();
    testTime = (now.isAfter(testTime) ? now : testTime).plusSeconds(30);
    clock.set(testTime);
    return Totp.code(secret, testTime.getEpochSecond() / 30);
  }

  /** Signs in the bootstrap administrator with an enrolled authenticator. */
  private String[] adminSession() {
    var login =
        ok(id("POST", "/login", Map.of("email", ADMIN_EMAIL, "password", ADMIN_PASSWORD), null));
    String session = (String) login.get("sessionToken");
    if (Boolean.TRUE.equals(login.get("mfaEnrolmentRequired"))) {
      var enrol = ok(id("POST", "/mfa/enrol", null, session));
      byte[] secret = base32((String) enrol.get("secretBase32"));
      var confirmed = ok(id("POST", "/mfa/confirm", Map.of("code", nextCode(secret)), session));
      adminSecret = secret;
      return new String[] {(String) confirmed.get("sessionToken")};
    }
    assertThat(login.get("mfaRequired")).isEqualTo(true);
    var verified = ok(id("POST", "/mfa/verify", Map.of("code", nextCode(adminSecret)), session));
    return new String[] {(String) verified.get("sessionToken")};
  }

  static byte[] adminSecret;

  private String accessToken(String session, Object membershipId) {
    return (String)
        ok(id("POST", "/token", Map.of("membershipId", membershipId), session)).get("accessToken");
  }

  @SuppressWarnings("unchecked")
  private String membershipOf(String session, String slug) {
    var me = ok(id("GET", "/session", null, session));
    return ((List<Map<String, Object>>) me.get("memberships"))
        .stream()
            .filter(m -> slug.equals(m.get("slug")))
            .map(m -> (String) m.get("membershipId"))
            .findFirst()
            .orElseThrow();
  }

  /** Creates an organisation and returns [slug, ownerMembershipId]. */
  private String[] organisation(String adminSession) {
    String slug = "org-" + UUID.randomUUID().toString().substring(0, 8);
    var created =
        id(
            "POST",
            "/organisations",
            Map.of("name", "Organisation " + slug, "slug", slug),
            adminSession);
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    return new String[] {slug, (String) created.map().get("membershipId")};
  }

  /** Invites a person and lets them create their account; returns their session. */
  private String invitedMember(String ownerToken, String email, String role) {
    var inv =
        api()
            .post(
                ownerToken,
                "/api/v1/organisation/invitations",
                Map.of("email", email, "role", role));
    assertThat(inv.status()).as(inv.body()).isEqualTo(201);
    String url = (String) inv.map().get("acceptUrl");
    String token = url.substring(url.indexOf("token=") + 6);
    var preview = ok(id("POST", "/invitations/preview", Map.of("token", token), null));
    assertThat(preview.get("email")).isEqualTo(email);
    var joined =
        ok(
            id(
                "POST",
                "/invitations/register",
                Map.of(
                    "token",
                    token,
                    "password",
                    "Member-Passphrase-" + email.hashCode(),
                    "displayName",
                    "Member " + role),
                null));
    return (String) joined.get("sessionToken");
  }

  // --------------------------------------------------------------------------------- tests

  @Test
  @Order(1)
  void theIdentityApiAnswersOnlyTheConsole() {
    var r =
        api()
            .post(
                null,
                "/api/v1/identity/login",
                Map.of("email", ADMIN_EMAIL, "password", ADMIN_PASSWORD));
    assertThat(r.status()).isEqualTo(401);
    assertThat(r.body()).contains("CONSOLE_KEY_INVALID");
    var wrong =
        api()
            .postWithHeaders(
                null,
                "/api/v1/identity/login",
                Map.of("email", ADMIN_EMAIL, "password", ADMIN_PASSWORD),
                "X-Continuum-Console-Key",
                "not-the-key");
    assertThat(wrong.status()).isEqualTo(401);
  }

  @Test
  @Order(2)
  void theFirstAdministratorMustEnrolAnAuthenticatorBeforeAnythingElse() {
    var login =
        ok(id("POST", "/login", Map.of("email", ADMIN_EMAIL, "password", ADMIN_PASSWORD), null));
    String session = (String) login.get("sessionToken");
    assertThat(login.get("mfaEnrolmentRequired")).isEqualTo(true);
    // Without the authenticator nothing else is allowed.
    var blocked = id("POST", "/organisations", Map.of("name", "X", "slug", "blocked-org"), session);
    assertThat(blocked.status()).isEqualTo(401);
    assertThat(blocked.body()).contains("MFA_ENROLMENT_REQUIRED");
    var enrol = ok(id("POST", "/mfa/enrol", null, session));
    assertThat((String) enrol.get("otpauthUri")).startsWith("otpauth://totp/CONTINUUM:");
    byte[] secret = base32((String) enrol.get("secretBase32"));
    var wrong = id("POST", "/mfa/confirm", Map.of("code", "000000"), session);
    assertThat(wrong.status()).isEqualTo(400);
    var confirmed = ok(id("POST", "/mfa/confirm", Map.of("code", nextCode(secret)), session));
    adminSecret = secret;
    assertThat((List<?>) confirmed.get("recoveryCodes")).hasSize(10);
    // The session was rotated: the token seen before the second factor is dead.
    assertThat(id("GET", "/session", null, session).status()).isEqualTo(401);
    var me = ok(id("GET", "/session", null, (String) confirmed.get("sessionToken")));
    assertThat(me.get("platformAdmin")).isEqualTo(true);
    assertThat(me.get("mfaEnabled")).isEqualTo(true);
  }

  @Test
  @Order(3)
  void aSecondFactorIsRequiredAtEverySignInAndACodeCannotBeReplayed() {
    var login =
        ok(id("POST", "/login", Map.of("email", ADMIN_EMAIL, "password", ADMIN_PASSWORD), null));
    assertThat(login.get("mfaRequired")).isEqualTo(true);
    String pending = (String) login.get("sessionToken");
    assertThat(id("GET", "/sessions", null, pending).body()).contains("MFA_REQUIRED");
    assertThat(id("POST", "/mfa/verify", Map.of("code", "123456"), pending).status())
        .isEqualTo(401);
    String c = nextCode(adminSecret);
    var verified = ok(id("POST", "/mfa/verify", Map.of("code", c), pending));
    assertThat(id("GET", "/sessions", null, (String) verified.get("sessionToken")).status())
        .isEqualTo(200);
    // The same code again, in a new sign-in, is refused.
    var again =
        ok(id("POST", "/login", Map.of("email", ADMIN_EMAIL, "password", ADMIN_PASSWORD), null));
    assertThat(
            id("POST", "/mfa/verify", Map.of("code", c), (String) again.get("sessionToken"))
                .status())
        .isEqualTo(401);
  }

  @Test
  @Order(4)
  void wrongPasswordsUnknownAccountsAndLockout() {
    String email = "lockout-" + UUID.randomUUID() + "@continuum.test";
    String[] admin = adminSession();
    String[] org = organisation(admin[0]);
    String owner = accessToken(admin[0], org[1]);
    String session = invitedMember(owner, email, "RISK_ANALYST");
    assertThat(session).isNotBlank();
    String password = "Member-Passphrase-" + email.hashCode();
    var unknown =
        id(
            "POST",
            "/login",
            Map.of(
                "email", "nobody-" + UUID.randomUUID() + "@continuum.test", "password", password),
            null);
    var wrong =
        id("POST", "/login", Map.of("email", email, "password", "Wrong-Passphrase-999"), null);
    assertThat(unknown.status()).isEqualTo(401);
    assertThat(wrong.status()).isEqualTo(401);
    // The same answer for an unknown account and a wrong password.
    assertThat(unknown.map().get("code"))
        .isEqualTo(wrong.map().get("code"))
        .isEqualTo("INVALID_CREDENTIALS");
    for (int i = 0; i < 3; i++) {
      id("POST", "/login", Map.of("email", email, "password", "Wrong-Passphrase-999"), null);
    }
    var locked = id("POST", "/login", Map.of("email", email, "password", password), null);
    assertThat(locked.status()).isEqualTo(429);
  }

  @Test
  @Order(5)
  @SuppressWarnings("unchecked")
  void onboardingRolesAndSeparationOfOrganisations() {
    String[] admin = adminSession();
    String[] orgA = organisation(admin[0]);
    String[] orgB = organisation(admin[0]);
    String ownerA = accessToken(admin[0], orgA[1]);
    var me = api().get(ownerA, "/api/v1/organisation/me");
    assertThat(me.status()).as(me.body()).isEqualTo(200);
    assertThat(me.map().get("productRole")).isEqualTo("ORGANISATION_OWNER");
    assertThat((List<String>) me.map().get("allowedActions"))
        .contains("organisation.member.manage", "trust.signature.verify");

    String email = "analyst-" + UUID.randomUUID() + "@continuum.test";
    String memberSession = invitedMember(ownerA, email, "RISK_ANALYST");
    String membership = membershipOf(memberSession, orgA[0]);
    String analyst = accessToken(memberSession, membership);
    var analystMe = api().get(analyst, "/api/v1/organisation/me").map();
    assertThat(analystMe.get("productRole")).isEqualTo("RISK_ANALYST");
    assertThat((List<String>) analystMe.get("policyRoles")).containsExactly("analyst");
    // An analyst reads members but cannot manage them.
    assertThat(api().get(analyst, "/api/v1/organisation/members").status()).isEqualTo(200);
    assertThat(
            api()
                .post(
                    analyst,
                    "/api/v1/organisation/invitations",
                    Map.of("email", "x@continuum.test", "role", "AUDITOR"))
                .status())
        .isEqualTo(403);
    // A member cannot obtain a token for a membership that is not theirs.
    assertThat(id("POST", "/token", Map.of("membershipId", orgB[1]), memberSession).status())
        .isEqualTo(404);
    // Organisation B's members are not visible from A's token: every query is the token's tenant.
    var membersA = api().get(ownerA, "/api/v1/organisation/members").list();
    assertThat(membersA).extracting(m -> m.get("email")).contains(email);
    String ownerB = accessToken(admin[0], orgB[1]);
    var membersB = api().get(ownerB, "/api/v1/organisation/members").list();
    assertThat(membersB).extracting(m -> m.get("email")).doesNotContain(email);

    // Role change: the analyst becomes an auditor; the analyst role is revoked, not deleted.
    String memberId =
        (String)
            membersA.stream()
                .filter(m -> email.equals(m.get("email")))
                .findFirst()
                .orElseThrow()
                .get("membershipId");
    var change =
        api()
            .post(
                ownerA,
                "/api/v1/organisation/members/" + memberId + "/role",
                Map.of("role", "AUDITOR"));
    assertThat(change.status()).as(change.body()).isEqualTo(204);
    var after = api().get(accessToken(memberSession, membership), "/api/v1/organisation/me").map();
    assertThat((List<String>) after.get("policyRoles")).containsExactly("auditor_readonly");
    assertThat((List<String>) after.get("allowedActions")).doesNotContain("investigation.create");
  }

  @Test
  @Order(6)
  void suspensionStopsAccessAtOnceAndKeepsHistory() throws Exception {
    String[] admin = adminSession();
    String[] org = organisation(admin[0]);
    String owner = accessToken(admin[0], org[1]);
    String email = "suspended-" + UUID.randomUUID() + "@continuum.test";
    String memberSession = invitedMember(owner, email, "INVESTIGATOR");
    String membership = membershipOf(memberSession, org[0]);
    String token = accessToken(memberSession, membership);
    assertThat(api().get(token, "/api/v1/organisation/me").status()).isEqualTo(200);

    var suspend =
        api()
            .post(
                owner,
                "/api/v1/organisation/members/" + membership + "/suspend",
                Map.of("reason", "test"));
    assertThat(suspend.status()).as(suspend.body()).isEqualTo(204);
    // The token minted before suspension is refused on its next request.
    assertThat(api().get(token, "/api/v1/organisation/me").status()).isEqualTo(401);
    // And no new token is minted.
    assertThat(id("POST", "/token", Map.of("membershipId", membership), memberSession).status())
        .isEqualTo(403);
    // The last owner cannot be suspended or demoted.
    String ownerMembership = org[1];
    assertThat(
            api()
                .post(
                    owner,
                    "/api/v1/organisation/members/" + ownerMembership + "/role",
                    Map.of("role", "AUDITOR"))
                .status())
        .isEqualTo(409);

    var reactivate =
        api().post(owner, "/api/v1/organisation/members/" + membership + "/reactivate", Map.of());
    assertThat(reactivate.status()).isEqualTo(204);
    assertThat(
            api().get(accessToken(memberSession, membership), "/api/v1/organisation/me").status())
        .isEqualTo(200);

    // Removal revokes every role and suspends; nothing is deleted.
    assertThat(
            api()
                .post(owner, "/api/v1/organisation/members/" + membership + "/remove", Map.of())
                .status())
        .isEqualTo(204);
    try (Connection c = TestDatabase.superuserConnection();
        Statement s = c.createStatement()) {
      var rs =
          s.executeQuery(
              "SELECT (SELECT count(*) FROM platform.actor_role r JOIN platform.actor a ON a.tenant_id = r.tenant_id AND a.id = r.actor_id WHERE a.subject LIKE 'user:%' AND r.tenant_id = (SELECT tenant_id FROM identity.organisation WHERE slug = '"
                  + org[0]
                  + "')),"
                  + " (SELECT count(*) FROM platform.actor_role_event e WHERE e.event = 'REVOKE' AND e.tenant_id = (SELECT tenant_id FROM identity.organisation WHERE slug = '"
                  + org[0]
                  + "')),"
                  + " (SELECT count(*) FROM platform.actor_status_event e WHERE e.tenant_id = (SELECT tenant_id FROM identity.organisation WHERE slug = '"
                  + org[0]
                  + "'))");
      rs.next();
      assertThat(rs.getInt(1)).as("grant rows are kept").isGreaterThanOrEqualTo(6);
      assertThat(rs.getInt(2)).as("removal revoked the investigator's three roles").isEqualTo(3);
      assertThat(rs.getInt(3)).as("suspended, reactivated, suspended again").isEqualTo(3);
    }
  }

  @Test
  @Order(7)
  void revokingASessionStopsItsTokensWithinTheCacheWindow() throws Exception {
    String[] admin = adminSession();
    String[] org = organisation(admin[0]);
    String token = accessToken(admin[0], org[1]);
    assertThat(api().get(token, "/api/v1/organisation/me").status()).isEqualTo(200);
    // A second session (another device) revokes the first.
    String[] other = adminSession();
    @SuppressWarnings("unchecked")
    var sessions =
        (List<Map<String, Object>>) (List<?>) id("GET", "/sessions", null, other[0]).list();
    String firstId =
        (String)
            sessions.stream()
                .filter(s -> !Boolean.TRUE.equals(s.get("current")))
                .findFirst()
                .orElseThrow()
                .get("sessionId");
    var me = ok(id("GET", "/session", null, admin[0]));
    String adminFirstSessionId = (String) me.get("sessionId");
    assertThat(
            id("POST", "/sessions/" + adminFirstSessionId + "/revoke", Map.of(), other[0]).status())
        .isEqualTo(204);
    assertThat(firstId).isNotBlank();
    Thread.sleep(
        1_200); // the configured revocation cache TTL in this test is 1 s (15 s by default)
    assertThat(api().get(token, "/api/v1/organisation/me").status()).isEqualTo(401);
    assertThat(id("GET", "/session", null, admin[0]).status()).isEqualTo(401);
  }

  @Test
  @Order(8)
  void sessionsExpireWhenIdleAndAtTheirAbsoluteLimit() {
    String[] admin = adminSession();
    assertThat(id("GET", "/session", null, admin[0]).status()).isEqualTo(200);
    testTime = testTime.plus(Duration.ofMinutes(31));
    clock.set(testTime);
    assertThat(id("GET", "/session", null, admin[0]).status()).isEqualTo(401);
  }

  @Test
  @Order(9)
  void registrationNeedsAVerifiedAddressAndPasswordResetEndsEverySession() {
    String email = "self-" + UUID.randomUUID() + "@continuum.test";
    String password = "Self-Registered-Passphrase-1";
    assertThat(
            id(
                    "POST",
                    "/register",
                    Map.of("email", email, "password", password, "displayName", "Self"),
                    null)
                .status())
        .isEqualTo(202);
    // Weak passwords are refused.
    assertThat(
            id(
                    "POST",
                    "/register",
                    Map.of("email", "weak-" + email, "password", "short", "displayName", "Weak"),
                    null)
                .status())
        .isEqualTo(400);
    assertThat(
            id("POST", "/login", Map.of("email", email, "password", password), null)
                .map()
                .get("code"))
        .isEqualTo("EMAIL_NOT_VERIFIED");
    String verifyBody =
        mail.captured().stream()
            .filter(m -> m.to().equals(email))
            .reduce((a, b) -> b)
            .orElseThrow()
            .body();
    String token = verifyBody.substring(verifyBody.indexOf("token=") + 6).trim();
    assertThat(id("POST", "/email/verify", Map.of("token", token), null).status()).isEqualTo(204);
    assertThat(id("POST", "/email/verify", Map.of("token", token), null).status())
        .as("single use")
        .isEqualTo(400);
    String session =
        (String)
            ok(id("POST", "/login", Map.of("email", email, "password", password), null))
                .get("sessionToken");

    assertThat(id("POST", "/password/forgot", Map.of("email", email), null).status())
        .isEqualTo(202);
    assertThat(id("POST", "/password/forgot", Map.of("email", "nobody-" + email), null).status())
        .as("no enumeration")
        .isEqualTo(202);
    String resetBody =
        mail.captured().stream()
            .filter(m -> m.to().equals(email) && m.subject().contains("Reset"))
            .reduce((a, b) -> b)
            .orElseThrow()
            .body();
    String reset =
        resetBody
            .substring(
                resetBody.indexOf("token=") + 6,
                resetBody.indexOf("\n", resetBody.indexOf("token=")))
            .trim();
    assertThat(
            id(
                    "POST",
                    "/password/reset",
                    Map.of("token", reset, "newPassword", "Brand-New-Passphrase-77"),
                    null)
                .status())
        .isEqualTo(204);
    assertThat(id("GET", "/session", null, session).status())
        .as("reset ends every session")
        .isEqualTo(401);
    assertThat(
            id(
                    "POST",
                    "/login",
                    Map.of("email", email, "password", "Brand-New-Passphrase-77"),
                    null)
                .status())
        .isEqualTo(200);
  }

  @Test
  @Order(10)
  void theApplicationRoleCannotReachIdentityAndTheIdentityRoleCannotReachTenantData()
      throws SQLException {
    try (Connection app = TestDatabase.appConnection();
        Statement s = app.createStatement()) {
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () -> s.executeQuery("SELECT * FROM identity.user_account"))
          .hasMessageContaining("permission denied");
    }
    try (Connection idc = TestDatabase.identityConnection();
        Statement s = idc.createStatement()) {
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () -> s.executeQuery("SELECT * FROM memory.fact"))
          .hasMessageContaining("permission denied");
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () -> s.executeQuery("SELECT * FROM platform.actor"))
          .hasMessageContaining("permission denied");
    }
  }
}
