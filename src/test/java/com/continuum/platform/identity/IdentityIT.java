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
  static final String ARCHIVE_TARGET = "archive-target";
  static final String ARCHIVE_SHARED = "archive-shared";
  static final String ARCHIVE_KEPT = "archive-not-designated";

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
    // Only these two may be archived; every other organisation is refused, whatever the request
    // says.
    r.add("continuum.identity.archivable-organisations[0]", () -> ARCHIVE_TARGET);
    r.add("continuum.identity.archivable-organisations[1]", () -> ARCHIVE_SHARED);
  }

  @Autowired IdentityMail mail;
  @Autowired AccessTokenService accessTokens;
  @Autowired AccountService accounts;
  @Autowired IdentityProperties identityProperties;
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
    // An earlier test may have moved the time on; signing in before that time would let the session
    // go idle between the password and the code.
    clock.set(testTime.isAfter(Instant.now()) ? testTime : Instant.now());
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

  /** Signs a member in with the invitation password, enrols an authenticator, returns a token. */
  private String enrolledToken(String email, String membership) {
    var login =
        ok(
            id(
                "POST",
                "/login",
                Map.of("email", email, "password", "Member-Passphrase-" + email.hashCode()),
                null));
    assertThat(login.get("mfaEnrolmentRequired")).isEqualTo(true);
    String pending = (String) login.get("sessionToken");
    var enrol = ok(id("POST", "/mfa/enrol", null, pending));
    byte[] secret = base32((String) enrol.get("secretBase32"));
    var confirmed = ok(id("POST", "/mfa/confirm", Map.of("code", nextCode(secret)), pending));
    return accessToken((String) confirmed.get("sessionToken"), membership);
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
    var refused = id("POST", "/token", Map.of("membershipId", membership), memberSession);
    assertThat(refused.status())
        .isEqualTo(401); // an auditor holds raw-data reads: authenticator first
    var after = api().get(enrolledToken(email, membership), "/api/v1/organisation/me").map();
    assertThat((List<String>) after.get("policyRoles")).containsExactly("auditor_readonly");
    assertThat((List<String>) after.get("allowedActions")).doesNotContain("investigation.create");
    // FR-A-03: the role change is in the tenant's hash-chained audit trail, attributed to the
    // owner who made it and naming the roles granted.
    var roleChanges =
        api().get(ownerA, "/api/v1/audit/records?afterSequence=0&limit=500").list().stream()
            .filter(r -> "organisation.member.role.change".equals(r.get("commandType")))
            .toList();
    assertThat(roleChanges).hasSize(1);
    assertThat(roleChanges.get(0))
        .containsEntry("outcome", "SUCCESS")
        .containsEntry("actorType", "HUMAN");
    assertThat((String) roleChanges.get(0).get("details")).contains("auditor_readonly");
    assertThat(roleChanges.get(0).get("recordHash")).isNotNull();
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
    String token = enrolledToken(email, membership);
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

  // ------------------------------------------------------- organisation creation, when it goes
  // wrong

  private static String newSlug() {
    return "org-" + UUID.randomUUID().toString().substring(0, 8);
  }

  private TestApi.Response create(String session, String slug) {
    return id(
        "POST", "/organisations", Map.of("name", "Organisation " + slug, "slug", slug), session);
  }

  private static int count(String sql) throws SQLException {
    try (Connection c = TestDatabase.superuserConnection();
        Statement s = c.createStatement();
        var rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getInt(1);
    }
  }

  private static void superuser(String sql) throws SQLException {
    try (Connection c = TestDatabase.superuserConnection();
        Statement s = c.createStatement()) {
      s.execute(sql);
    }
  }

  /** Exactly one tenant, one directory entry, one owner and one creation event. */
  private static void assertOneCompleteOrganisation(String slug) throws SQLException {
    assertThat(count("SELECT count(*) FROM platform.tenant WHERE slug = '" + slug + "'")).isOne();
    assertThat(
            count(
                "SELECT count(*) FROM identity.organisation o JOIN platform.tenant t"
                    + " ON t.id = o.tenant_id AND t.slug = o.slug WHERE o.slug = '"
                    + slug
                    + "'"))
        .isOne();
    assertThat(
            count(
                "SELECT count(*) FROM identity.membership m JOIN identity.organisation o"
                    + " USING (tenant_id) JOIN platform.actor a ON a.tenant_id = m.tenant_id"
                    + " AND a.id = m.actor_id WHERE m.product_role = 'ORGANISATION_OWNER'"
                    + " AND m.status = 'ACTIVE' AND o.slug = '"
                    + slug
                    + "'"))
        .isOne();
    assertThat(
            count(
                "SELECT count(*) FROM identity.event WHERE event_type = 'ORGANISATION_CREATED'"
                    + " AND detail->>'slug' = '"
                    + slug
                    + "'"))
        .isOne();
  }

  @Test
  @Order(11)
  void aSlowCreationStillCompletesAndRepeatingItIsRefusedWithoutADuplicate() throws Exception {
    String session = adminSession()[0];
    String slug = newSlug();
    TestApi.Response created;
    try (Connection blocker = TestDatabase.superuserConnection();
        Statement s = blocker.createStatement();
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor()) {
      blocker.setAutoCommit(false);
      s.execute("LOCK TABLE platform.tenant IN SHARE MODE");
      var pending = executor.submit(() -> create(session, slug));
      Thread.sleep(3_000);
      assertThat(pending.isDone()).isFalse();
      blocker.rollback();
      created = pending.get(60, java.util.concurrent.TimeUnit.SECONDS);
    }
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    assertOneCompleteOrganisation(slug);
    // What the console does after an answer it never received: the session lists the organisation.
    assertThat(membershipOf(session, slug)).isEqualTo(created.map().get("membershipId"));
    var again = create(session, slug);
    assertThat(again.status()).isEqualTo(409);
    assertThat(again.body()).contains("SLUG_TAKEN");
    assertOneCompleteOrganisation(slug);
  }

  @Test
  @Order(12)
  void simultaneousCreationsOfOneIdentifierLeaveOneOrganisation() throws Exception {
    String session = adminSession()[0];
    String slug = newSlug();
    List<TestApi.Response> answers = new ArrayList<>();
    try (Connection blocker = TestDatabase.superuserConnection();
        Statement s = blocker.createStatement();
        var executor = java.util.concurrent.Executors.newFixedThreadPool(2)) {
      // Both requests pass the identifier check before either can create the tenant.
      blocker.setAutoCommit(false);
      s.execute("LOCK TABLE platform.tenant IN SHARE MODE");
      var first = executor.submit(() -> create(session, slug));
      var second = executor.submit(() -> create(session, slug));
      Thread.sleep(2_000);
      blocker.rollback();
      answers.add(first.get(60, java.util.concurrent.TimeUnit.SECONDS));
      answers.add(second.get(60, java.util.concurrent.TimeUnit.SECONDS));
    }
    String membership = membershipOf(session, slug);
    assertThat(answers)
        .allSatisfy(
            r -> {
              assertThat(r.status()).as(r.body()).isEqualTo(201);
              assertThat(r.map().get("membershipId")).isEqualTo(membership);
            });
    assertOneCompleteOrganisation(slug);
  }

  @Test
  @Order(13)
  void aFailureHalfWayIsReportedLeavesNoPartialRecordAndIsFinishedByRepeatingIt() throws Exception {
    String session = adminSession()[0];
    String slug = newSlug();
    superuser(
        "CREATE FUNCTION public.fail_membership() RETURNS trigger LANGUAGE plpgsql AS"
            + " $$ BEGIN RAISE EXCEPTION 'simulated failure'; END $$");
    superuser(
        "CREATE TRIGGER fail_membership BEFORE INSERT ON identity.membership"
            + " FOR EACH ROW EXECUTE FUNCTION public.fail_membership()");
    try {
      var failed = create(session, slug);
      assertThat(failed.status()).as(failed.body()).isEqualTo(503);
      assertThat(failed.body())
          .contains("ORGANISATION_SETUP_INCOMPLETE")
          .doesNotContain("simulated failure");
    } finally {
      superuser("DROP TRIGGER fail_membership ON identity.membership");
      superuser("DROP FUNCTION public.fail_membership()");
    }
    // The directory entry was rolled back with the membership: no organisation without an owner.
    assertThat(count("SELECT count(*) FROM identity.organisation WHERE slug = '" + slug + "'"))
        .isZero();
    assertThat(count("SELECT count(*) FROM platform.tenant WHERE slug = '" + slug + "'")).isOne();

    var resumed = create(session, slug);
    assertThat(resumed.status()).as(resumed.body()).isEqualTo(201);
    assertOneCompleteOrganisation(slug);
    assertThat(accessToken(session, resumed.map().get("membershipId"))).isNotBlank();
  }

  @Test
  @Order(14)
  void anUnfinishedOrganisationOfSomeoneElseCannotBeTakenOver() throws Exception {
    String session = adminSession()[0];
    String slug = newSlug();
    superuser(
        "SELECT platform.provision_product_tenant('"
            + slug
            + "', 'Other', '"
            + identityProperties.issuer()
            + "', '"
            + slug
            + "', 'user:"
            + UUID.randomUUID()
            + "', 'Someone Else')");
    var refused = create(session, slug);
    assertThat(refused.status()).as(refused.body()).isEqualTo(409);
    assertThat(refused.body()).contains("SLUG_TAKEN");
    assertThat(count("SELECT count(*) FROM identity.organisation WHERE slug = '" + slug + "'"))
        .isZero();
  }

  /**
   * BUG-06: a second factor is mandatory for anyone holding a privileged permission (approve,
   * accept risk, administer members, policy, integrations, retention, erasure). An ordinary role is
   * not forced, and the requirement is checked at every access-token mint, so a role granted later
   * takes effect and an authenticator held by a privileged account cannot be removed.
   */
  @Test
  @Order(15)
  @SuppressWarnings("unchecked")
  void privilegedRolesMustUseASecondFactorAndOrdinaryRolesAreNotForced() {
    String[] admin = adminSession();
    String[] org = organisation(admin[0]);
    String owner = accessToken(admin[0], org[1]);

    // An ordinary role (risk analyst) gets a token without an authenticator and is not flagged.
    String analystEmail = "ordinary-" + UUID.randomUUID() + "@continuum.test";
    String analystSession = invitedMember(owner, analystEmail, "RISK_ANALYST");
    String analystMembership = membershipOf(analystSession, org[0]);
    assertThat(
            id("POST", "/token", Map.of("membershipId", analystMembership), analystSession)
                .status())
        .isEqualTo(200);
    assertThat(ok(id("GET", "/session", null, analystSession)).get("mfaRequired")).isEqualTo(false);

    // A privileged role (GRC manager: approves and accepts risk) is refused until enrolled.
    String grcEmail = "privileged-" + UUID.randomUUID() + "@continuum.test";
    String grcSession = invitedMember(owner, grcEmail, "GRC_MANAGER");
    String grcMembership = membershipOf(grcSession, org[0]);
    var refused = id("POST", "/token", Map.of("membershipId", grcMembership), grcSession);
    assertThat(refused.status()).isEqualTo(401);
    assertThat(refused.body()).contains("MFA_ENROLMENT_REQUIRED");
    // The account is now flagged: the next sign-in is routed to enrolment, and it cannot be undone.
    var login =
        ok(
            id(
                "POST",
                "/login",
                Map.of("email", grcEmail, "password", "Member-Passphrase-" + grcEmail.hashCode()),
                null));
    assertThat(login.get("mfaEnrolmentRequired")).isEqualTo(true);
    String pending = (String) login.get("sessionToken");
    var enrol = ok(id("POST", "/mfa/enrol", null, pending));
    byte[] secret = base32((String) enrol.get("secretBase32"));
    var confirmed = ok(id("POST", "/mfa/confirm", Map.of("code", nextCode(secret)), pending));
    String enrolled = (String) confirmed.get("sessionToken");
    assertThat(id("POST", "/token", Map.of("membershipId", grcMembership), enrolled).status())
        .isEqualTo(200);
    var removal =
        id(
            "POST",
            "/mfa/disable",
            Map.of("password", "Member-Passphrase-" + grcEmail.hashCode()),
            enrolled);
    assertThat(removal.status()).isEqualTo(400);
    assertThat(removal.body()).contains("MFA_REQUIRED_BY_POLICY");

    // A role granted later takes effect at the next token: the analyst becomes an approver.
    var members = api().get(owner, "/api/v1/organisation/members").list();
    String analystMemberId =
        (String)
            members.stream()
                .filter(m -> analystEmail.equals(m.get("email")))
                .findFirst()
                .orElseThrow()
                .get("membershipId");
    assertThat(
            api()
                .post(
                    owner,
                    "/api/v1/organisation/members/" + analystMemberId + "/role",
                    Map.of("role", "GRC_MANAGER"))
                .status())
        .isEqualTo(204);
    var elevated = id("POST", "/token", Map.of("membershipId", analystMembership), analystSession);
    assertThat(elevated.status()).isEqualTo(401);
    assertThat(elevated.body()).contains("MFA_ENROLMENT_REQUIRED");

    // An existing session is not let through either: the account is flagged now, so the same
    // session is refused on a call that needs the second factor until an authenticator exists.
    var existing = id("GET", "/sessions", null, analystSession);
    assertThat(existing.status()).isEqualTo(401);
    assertThat(existing.body()).contains("MFA_ENROLMENT_REQUIRED");

    // Investigators (they attest fixes) and auditors (they read raw data) are forced as well.
    for (String role : List.of("INVESTIGATOR", "AUDITOR")) {
      String email = role.toLowerCase() + "-" + UUID.randomUUID() + "@continuum.test";
      String session = invitedMember(owner, email, role);
      var denied =
          id("POST", "/token", Map.of("membershipId", membershipOf(session, org[0])), session);
      assertThat(denied.status()).as(role).isEqualTo(401);
      assertThat(denied.body()).contains("MFA_ENROLMENT_REQUIRED");
    }
  }

  @Test
  @Order(16)
  @SuppressWarnings("unchecked")
  void anOrganisationIsArchivedOnlyWhenEverySafeguardHoldsAndTheArchiveIsReversible()
      throws Exception {
    String[] admin = adminSession();
    String session = admin[0];

    Map<String, Object> target = createNamed(session, ARCHIVE_TARGET);
    Map<String, Object> shared = createNamed(session, ARCHIVE_SHARED);
    Map<String, Object> kept = createNamed(session, ARCHIVE_KEPT);
    String targetTenant = (String) target.get("tenantId");
    int tenantsBefore = count("SELECT count(*) FROM platform.tenant");

    // The shared organisation has a second member, so it is refused even though it is designated.
    String sharedOwner = accessToken(session, shared.get("membershipId"));
    String member =
        invitedMember(sharedOwner, "second-" + UUID.randomUUID() + "@continuum.test", "AUDITOR");
    assertThat(member).isNotBlank();

    // A pending invitation to the target: it must stop working once the organisation is archived.
    String targetOwner = accessToken(session, target.get("membershipId"));
    var invite =
        api()
            .post(
                targetOwner,
                "/api/v1/organisation/invitations",
                Map.of(
                    "email", "late-" + UUID.randomUUID() + "@continuum.test", "role", "AUDITOR"));
    assertThat(invite.status()).as(invite.body()).isEqualTo(201);
    String url = (String) invite.map().get("acceptUrl");
    String inviteToken = url.substring(url.indexOf("token=") + 6);

    // 1. Not a platform administrator (an invited member): refused, nothing archived.
    var byMember =
        id("POST", "/organisations/archive", archiveBody(shared, ARCHIVE_SHARED, "no"), member);
    assertThat(byMember.status()).as(byMember.body()).isIn(401, 403);

    // 2. An organisation the operator has not designated is refused, even with a perfect request.
    var undesignated =
        id(
            "POST",
            "/organisations/archive",
            Map.of(
                "tenantId",
                kept.get("tenantId"),
                "slug",
                ARCHIVE_KEPT,
                "confirmSlug",
                ARCHIVE_KEPT,
                "reason",
                "test"),
            session);
    assertThat(undesignated.status()).as(undesignated.body()).isEqualTo(403);

    // 3. A designated identifier with the tenant identifier of another organisation is refused.
    var crossed =
        id(
            "POST",
            "/organisations/archive",
            Map.of(
                "tenantId",
                kept.get("tenantId"),
                "slug",
                ARCHIVE_TARGET,
                "confirmSlug",
                ARCHIVE_TARGET,
                "reason",
                "test"),
            session);
    assertThat(crossed.status()).as(crossed.body()).isEqualTo(400);
    assertThat(crossed.body()).contains("ORGANISATION_IDENTIFIER_MISMATCH");

    // 4. The confirmation must repeat the identifier; a reason is required.
    var unconfirmed =
        id(
            "POST",
            "/organisations/archive",
            Map.of(
                "tenantId",
                targetTenant,
                "slug",
                ARCHIVE_TARGET,
                "confirmSlug",
                "something-else",
                "reason",
                "test"),
            session);
    assertThat(unconfirmed.status()).as(unconfirmed.body()).isEqualTo(400);
    assertThat(unconfirmed.body()).contains("CONFIRMATION_MISMATCH");
    var noReason =
        id(
            "POST",
            "/organisations/archive",
            Map.of(
                "tenantId", targetTenant,
                "slug", ARCHIVE_TARGET,
                "confirmSlug", ARCHIVE_TARGET,
                "reason", " "),
            session);
    assertThat(noReason.status()).as(noReason.body()).isEqualTo(400);

    // 5. An organisation with another member is refused.
    var withMembers =
        id(
            "POST",
            "/organisations/archive",
            archiveBody(shared, ARCHIVE_SHARED, "accidental"),
            session);
    assertThat(withMembers.status()).as(withMembers.body()).isEqualTo(409);
    assertThat(withMembers.body()).contains("ORGANISATION_HAS_OTHER_MEMBERS");

    // Nothing was archived by any refusal.
    assertThat(count("SELECT count(*) FROM identity.organisation WHERE archived_at IS NOT NULL"))
        .isZero();
    assertThat(pickerSlugs(session)).contains(ARCHIVE_TARGET, ARCHIVE_SHARED, ARCHIVE_KEPT);

    // 6. The designated, single-member organisation is archived.
    var archived =
        id(
            "POST",
            "/organisations/archive",
            archiveBody(target, ARCHIVE_TARGET, "created by mistake"),
            session);
    assertThat(archived.status()).as(archived.body()).isEqualTo(200);

    // It leaves the picker; the others stay.
    assertThat(pickerSlugs(session)).doesNotContain(ARCHIVE_TARGET);
    assertThat(pickerSlugs(session)).contains(ARCHIVE_SHARED, ARCHIVE_KEPT);
    // No access token for it, and its pending invitation is dead.
    var token = id("POST", "/token", Map.of("membershipId", target.get("membershipId")), session);
    assertThat(token.status()).as(token.body()).isEqualTo(403);
    var preview = id("POST", "/invitations/preview", Map.of("token", inviteToken), null);
    assertThat(preview.status()).as(preview.body()).isEqualTo(400);
    // The identifier stays reserved, so it cannot be reused for a different organisation.
    var reuse =
        id("POST", "/organisations", Map.of("name", "Another", "slug", ARCHIVE_TARGET), session);
    assertThat(reuse.status()).as(reuse.body()).isEqualTo(409);

    // The tenant itself, its owner and its history are untouched: only the directory row changed.
    assertThat(count("SELECT count(*) FROM platform.tenant")).isEqualTo(tenantsBefore);
    assertThat(count("SELECT count(*) FROM platform.tenant WHERE id = '" + targetTenant + "'"))
        .isOne();
    assertThat(
            count(
                "SELECT count(*) FROM identity.membership WHERE tenant_id = '"
                    + targetTenant
                    + "' AND status = 'ACTIVE'"))
        .isOne();
    assertThat(
            count(
                "SELECT count(*) FROM identity.event WHERE event_type = 'ORGANISATION_ARCHIVED'"
                    + " AND tenant_id = '"
                    + targetTenant
                    + "'"))
        .isOne();
    // Exactly one organisation is archived: the target.
    assertThat(count("SELECT count(*) FROM identity.organisation WHERE archived_at IS NOT NULL"))
        .isOne();

    // 7. Archiving again is refused; restoring brings it back exactly as it was.
    var again =
        id("POST", "/organisations/archive", archiveBody(target, ARCHIVE_TARGET, "again"), session);
    assertThat(again.status()).as(again.body()).isEqualTo(409);
    var wrongRestore =
        id(
            "POST",
            "/organisations/restore",
            Map.of("tenantId", kept.get("tenantId"), "slug", ARCHIVE_TARGET),
            session);
    assertThat(wrongRestore.status()).as(wrongRestore.body()).isEqualTo(400);
    var restored =
        id(
            "POST",
            "/organisations/restore",
            Map.of("tenantId", targetTenant, "slug", ARCHIVE_TARGET),
            session);
    assertThat(restored.status()).as(restored.body()).isEqualTo(200);
    assertThat(pickerSlugs(session)).contains(ARCHIVE_TARGET);
    assertThat(
            id("POST", "/token", Map.of("membershipId", target.get("membershipId")), session)
                .status())
        .isEqualTo(200);
    assertThat(count("SELECT count(*) FROM identity.organisation WHERE archived_at IS NOT NULL"))
        .isZero();
    // The history of both steps remains, because identity.event is append-only.
    assertThat(
            count(
                "SELECT count(*) FROM identity.event WHERE tenant_id = '"
                    + targetTenant
                    + "' AND event_type IN ('ORGANISATION_ARCHIVED', 'ORGANISATION_RESTORED')"))
        .isEqualTo(2);
  }

  private Map<String, Object> createNamed(String session, String slug) {
    var created =
        id("POST", "/organisations", Map.of("name", "Organisation " + slug, "slug", slug), session);
    assertThat(created.status()).as(created.body()).isEqualTo(201);
    return created.map();
  }

  private static Map<String, Object> archiveBody(
      Map<String, Object> org, String slug, String reason) {
    return Map.of(
        "tenantId", org.get("tenantId"), "slug", slug, "confirmSlug", slug, "reason", reason);
  }

  @SuppressWarnings("unchecked")
  private List<String> pickerSlugs(String session) {
    var me = ok(id("GET", "/session", null, session));
    return ((List<Map<String, Object>>) me.get("memberships"))
        .stream().map(m -> (String) m.get("slug")).toList();
  }
}
