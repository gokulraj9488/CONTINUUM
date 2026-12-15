package com.continuum.platform.identity;

import com.continuum.platform.authz.PrivilegedAccess;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.TooManyRequestsException;
import com.continuum.platform.error.UnauthenticatedException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.identity.internal.IdentityDatabase;
import com.continuum.platform.identity.internal.IdentityRepository;
import com.continuum.platform.identity.internal.IdentityRepository.SessionRow;
import com.continuum.platform.identity.internal.IdentityRepository.UserRow;
import com.continuum.platform.identity.internal.Passwords;
import com.continuum.platform.identity.internal.Secrets;
import com.continuum.platform.identity.internal.Totp;
import com.continuum.platform.secret.SecretBox;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Accounts, password sign-in, TOTP, sessions and the password and e-mail flows.
 *
 * <p>Sessions are server-side rows; the browser holds an opaque 256-bit token in an httpOnly cookie
 * set by the console, and only its SHA-256 is stored. A session lives 30 minutes without activity
 * and 12 hours at most; it is rotated when the second factor is presented. Failures are counted per
 * account and per address: after the limit the sign-in is refused for the window, whatever the
 * password, and unknown accounts take the same time as known ones.
 */
@Service
@ConditionalOnProperty(prefix = "continuum.identity", name = "enabled", havingValue = "true")
public final class AccountService {

  public static final String SUBJECT_PREFIX = "user:";
  private static final Pattern EMAIL =
      Pattern.compile("^[a-z0-9._%+'-]{1,64}@[a-z0-9-]+(\\.[a-z0-9-]+)+$");
  private static final Pattern RECOVERY = Pattern.compile("^[a-z0-9]{5}-[a-z0-9]{5}$");

  public record SignIn(String sessionToken, boolean mfaRequired, boolean mfaEnrolmentRequired) {}

  public record Enrolment(String secretBase32, String otpauthUri) {}

  public record Confirmed(String sessionToken, List<String> recoveryCodes) {}

  public record SessionInfo(
      UUID sessionId,
      String authMethod,
      String provider,
      Instant createdAt,
      Instant lastSeenAt,
      Instant expiresAt,
      boolean current) {}

  public record Me(
      UUID userId,
      String email,
      String displayName,
      boolean platformAdmin,
      boolean mfaEnabled,
      boolean mfaRequired,
      boolean mfaSatisfied,
      UUID sessionId,
      Instant sessionExpiresAt,
      List<IdentityRepository.MembershipChoice> memberships) {}

  /** An authenticated session, as resolved from its token. */
  public record Authenticated(SessionRow session, UserRow user) {}

  private final IdentityProperties properties;
  private final IdentityRepository repository;
  private final IdentityDatabase db;
  private final IdentityMail mail;
  private final SecretBox box;
  private final AccessTokenService tokens;
  private final JsonMapper json;
  private final Clock clock;

  private final PrivilegedAccess privileged;

  public AccountService(
      IdentityProperties properties,
      IdentityRepository repository,
      IdentityDatabase db,
      IdentityMail mail,
      SecretBox box,
      AccessTokenService tokens,
      JsonMapper json,
      Clock clock,
      PrivilegedAccess privileged) {
    this.privileged = privileged;
    this.properties = properties;
    this.repository = repository;
    this.db = db;
    this.mail = mail;
    this.box = box;
    this.tokens = tokens;
    this.json = json;
    this.clock = clock;
    if (!box.available(properties.mfaKeyRef())) {
      throw new IllegalStateException(
          "continuum.identity requires an AES-256 MFA key under the secret reference "
              + properties.mfaKeyRef());
    }
  }

  // ---------------------------------------------------------------------------------- sign-in

  public SignIn login(String rawEmail, String password, String address, String userAgent) {
    String email = normalise(rawEmail);
    byte[] emailHash = Secrets.sha256("email:" + email);
    byte[] addressHash =
        address == null || address.isBlank() ? null : Secrets.sha256("addr:" + address);
    Instant now = clock.instant();
    Instant since = now.minus(properties.lockout().window());
    if (repository.recentFailuresForEmail(emailHash, since)
            >= properties.lockout().maxFailuresPerAccount()
        || repository.recentFailuresForAddress(addressHash, since)
            >= properties.lockout().maxFailuresPerAddress()) {
      Passwords.dummyCheck(password);
      repository.recordAttempt(emailHash, addressHash, false);
      event(null, null, "LOGIN_LOCKED", Map.of());
      throw new TooManyRequestsException(
          "LOGIN_LOCKED", "Too many failed attempts. Try again later.");
    }
    Optional<UserRow> found = repository.userByEmail(email);
    Optional<String> hash = found.flatMap(u -> repository.passwordHash(u.id()));
    if (found.isEmpty() || hash.isEmpty()) {
      Passwords.dummyCheck(password);
      repository.recordAttempt(emailHash, addressHash, false);
      throw new UnauthenticatedException("INVALID_CREDENTIALS");
    }
    UserRow user = found.get();
    if (!Passwords.matches(password, hash.get())) {
      repository.recordAttempt(emailHash, addressHash, false);
      event(user.id(), null, "LOGIN_FAILED", Map.of("method", "PASSWORD"));
      throw new UnauthenticatedException("INVALID_CREDENTIALS");
    }
    // The password is right: from here the account state may be stated.
    if ("PENDING_VERIFICATION".equals(user.status())) {
      throw new UnauthenticatedException("EMAIL_NOT_VERIFIED");
    }
    if (!"ACTIVE".equals(user.status())) {
      event(user.id(), null, "LOGIN_REFUSED_DISABLED", Map.of());
      throw new UnauthenticatedException("ACCOUNT_DISABLED");
    }
    repository.recordAttempt(emailHash, addressHash, true);
    boolean hasMfa = mfaEnabled(user.id());
    boolean mandatory = mfaMandatory(user, true);
    String token = newSession(user.id(), "PASSWORD", null, !hasMfa, userAgent);
    event(user.id(), null, "LOGIN", Map.of("method", "PASSWORD", "mfaPending", hasMfa));
    return new SignIn(token, hasMfa, !hasMfa && mandatory);
  }

  /** Creates a session for a user already authenticated (password or federated sign-in). */
  String newSession(UUID userId, String method, String provider, boolean mfaSatisfied, String ua) {
    String token = Secrets.newToken();
    Instant now = clock.instant();
    repository.insertSession(
        UUID.randomUUID(),
        Secrets.sha256(token),
        userId,
        method,
        provider,
        mfaSatisfied,
        now.plus(properties.sessionIdleTimeout()),
        now.plus(properties.sessionAbsoluteTimeout()),
        ua == null ? null : ua.substring(0, Math.min(ua.length(), 300)));
    return token;
  }

  /**
   * Resolves a session token. A dead, revoked or unknown session, or an inactive account, is 401.
   * With {@code requireMfa}, a session whose second factor is still due is 401 MFA_REQUIRED.
   */
  public Authenticated authenticate(String sessionToken, boolean requireMfa) {
    if (sessionToken == null || sessionToken.length() < 40 || sessionToken.length() > 64) {
      throw new UnauthenticatedException("SESSION_INVALID");
    }
    Instant now = clock.instant();
    SessionRow s =
        repository
            .sessionByTokenHash(Secrets.sha256(sessionToken))
            .filter(r -> r.liveAt(now))
            .orElseThrow(() -> new UnauthenticatedException("SESSION_INVALID"));
    UserRow u =
        repository
            .userById(s.userId())
            .filter(x -> "ACTIVE".equals(x.status()))
            .orElseThrow(() -> new UnauthenticatedException("SESSION_INVALID"));
    if (requireMfa && !s.mfaSatisfied()) {
      throw new UnauthenticatedException("MFA_REQUIRED");
    }
    if (requireMfa && mfaMandatory(u, false) && !mfaEnabled(u.id())) {
      throw new UnauthenticatedException("MFA_ENROLMENT_REQUIRED");
    }
    repository.touchSession(s.id(), now, now.plus(properties.sessionIdleTimeout()));
    return new Authenticated(s, u);
  }

  /**
   * Whether this account must use a second factor (BUG-06): platform administrators, accounts
   * flagged by policy, and anyone who holds a privileged permission in an organisation. With {@code
   * evaluate}, the account's active memberships are checked against their organisations' policies
   * and a privileged account is flagged, so the requirement stays (an authenticator cannot be
   * removed afterwards) and is cheap to read on each request. Without it, only the stored flag and
   * the platform-administrator mark are read, which is what each request needs.
   */
  public boolean mfaMandatory(UserRow u, boolean evaluate) {
    if (u.mfaRequired() || u.platformAdmin()) {
      return true;
    }
    if (evaluate && holdsPrivilege(u.id())) {
      flagMfaRequired(u.id());
      return true;
    }
    return false;
  }

  /** Makes the second factor a standing requirement of the account (sticky). */
  public void flagMfaRequired(UUID userId) {
    repository.setMfaRequired(userId, true);
    event(userId, null, "MFA_REQUIRED_BY_PRIVILEGE", Map.of());
  }

  /** True when any active membership of the account holds a privileged permission. */
  public boolean holdsPrivilege(UUID userId) {
    for (var choice : repository.choicesFor(userId)) {
      if (!"ACTIVE".equals(choice.status())) {
        continue;
      }
      var m = repository.membership(choice.membershipId());
      if (m.isPresent() && privileged.holds(m.get().tenantId(), m.get().actorId())) {
        return true;
      }
    }
    return false;
  }

  public Me me(String sessionToken) {
    Authenticated a = authenticate(sessionToken, false);
    UserRow u = a.user();
    Instant expires =
        a.session()
                .absoluteExpiresAt()
                .isBefore(clock.instant().plus(properties.sessionIdleTimeout()))
            ? a.session().absoluteExpiresAt()
            : clock.instant().plus(properties.sessionIdleTimeout());
    return new Me(
        u.id(),
        u.email(),
        u.displayName(),
        u.platformAdmin(),
        mfaEnabled(u.id()),
        mfaMandatory(u, false),
        a.session().mfaSatisfied(),
        a.session().id(),
        expires,
        a.session().mfaSatisfied() ? repository.choicesFor(u.id()) : List.of());
  }

  public void logout(String sessionToken) {
    repository
        .sessionByTokenHash(Secrets.sha256(sessionToken == null ? "" : sessionToken))
        .ifPresent(
            s -> {
              repository.revokeSession(s.id(), "LOGOUT");
              tokens.forget(s.id());
              event(s.userId(), null, "LOGOUT", Map.of("sessionId", s.id().toString()));
            });
  }

  public List<SessionInfo> sessions(String sessionToken) {
    Authenticated a = authenticate(sessionToken, true);
    List<SessionInfo> out = new ArrayList<>();
    for (SessionRow s : repository.sessionsOf(a.user().id())) {
      out.add(
          new SessionInfo(
              s.id(),
              s.authMethod(),
              s.provider(),
              s.createdAt(),
              s.lastSeenAt(),
              s.idleExpiresAt(),
              s.id().equals(a.session().id())));
    }
    return out;
  }

  public void revokeSession(String sessionToken, UUID sessionId) {
    Authenticated a = authenticate(sessionToken, true);
    SessionRow target =
        repository
            .sessionById(sessionId)
            .filter(s -> s.userId().equals(a.user().id()))
            .orElseThrow(
                () -> new com.continuum.platform.error.NotFoundException("No such session"));
    repository.revokeSession(target.id(), "REVOKED_BY_USER");
    tokens.forget(target.id());
    event(a.user().id(), null, "SESSION_REVOKED", Map.of("sessionId", target.id().toString()));
  }

  // --------------------------------------------------------------------------------------- MFA

  public boolean mfaEnabled(UUID userId) {
    return repository.totp(userId).map(t -> t.confirmedAt() != null).orElse(false);
  }

  public Enrolment startEnrolment(String sessionToken) {
    Authenticated a = authenticate(sessionToken, false);
    UUID userId = a.user().id();
    if (mfaEnabled(userId)) {
      throw new ConflictException("MFA_ALREADY_ENABLED", "An authenticator is already enrolled");
    }
    byte[] secret = Totp.newSecret();
    byte[] sealed = box.seal(properties.mfaKeyRef(), secret, aad(userId));
    repository.putPendingTotp(userId, sealed, SecretBox.versionOf(sealed));
    return new Enrolment(
        Totp.base32(secret), Totp.otpauthUri("CONTINUUM", a.user().email(), secret));
  }

  public Confirmed confirmEnrolment(String sessionToken, String code) {
    Authenticated a = authenticate(sessionToken, false);
    UUID userId = a.user().id();
    var row =
        repository
            .totp(userId)
            .filter(t -> t.confirmedAt() == null)
            .orElseThrow(() -> new ValidationException("MFA_NOT_STARTED", "Start enrolment first"));
    byte[] secret = box.open(properties.mfaKeyRef(), row.secretCiphertext(), aad(userId));
    long step = Totp.matchingStep(secret, code, clock.instant().getEpochSecond());
    if (step < 0) {
      throw new ValidationException("MFA_CODE_INVALID", "The code is not valid");
    }
    List<String> codes = new ArrayList<>();
    List<byte[]> hashes = new ArrayList<>();
    for (int i = 0; i < 10; i++) {
      String c = recoveryCode();
      codes.add(c);
      hashes.add(Secrets.sha256("recovery:" + userId + ":" + c));
    }
    String newToken = Secrets.newToken();
    db.inTransaction(
        () -> {
          repository.confirmTotp(userId, step);
          repository.replaceRecoveryCodes(userId, hashes);
          repository.rotateSessionToken(a.session().id(), Secrets.sha256(newToken), true);
          return null;
        });
    event(userId, null, "MFA_ENROLLED", Map.of());
    return new Confirmed(newToken, codes);
  }

  /** Presents the second factor (an authenticator code or a recovery code); rotates the session. */
  public String verifyMfa(String sessionToken, String code, String address) {
    Authenticated a = authenticate(sessionToken, false);
    UUID userId = a.user().id();
    if (a.session().mfaSatisfied()) {
      return sessionToken;
    }
    byte[] emailHash = Secrets.sha256("email:" + a.user().email());
    Instant since = clock.instant().minus(properties.lockout().window());
    if (repository.recentFailuresForEmail(emailHash, since)
        >= properties.lockout().maxFailuresPerAccount()) {
      throw new TooManyRequestsException(
          "LOGIN_LOCKED", "Too many failed attempts. Try again later.");
    }
    var row =
        repository
            .totp(userId)
            .filter(t -> t.confirmedAt() != null)
            .orElseThrow(() -> new UnauthenticatedException("MFA_NOT_ENROLLED"));
    boolean ok = false;
    String used = "TOTP";
    if (code != null && RECOVERY.matcher(code.trim().toLowerCase(Locale.ROOT)).matches()) {
      ok =
          repository.useRecoveryCode(
              userId,
              Secrets.sha256("recovery:" + userId + ":" + code.trim().toLowerCase(Locale.ROOT)));
      used = "RECOVERY_CODE";
    } else {
      byte[] secret = box.open(properties.mfaKeyRef(), row.secretCiphertext(), aad(userId));
      long step = Totp.matchingStep(secret, code, clock.instant().getEpochSecond());
      ok = step >= 0 && repository.useTotpStep(userId, step);
    }
    byte[] addressHash =
        address == null || address.isBlank() ? null : Secrets.sha256("addr:" + address);
    if (!ok) {
      repository.recordAttempt(emailHash, addressHash, false);
      event(userId, null, "MFA_FAILED", Map.of());
      throw new UnauthenticatedException("MFA_CODE_INVALID");
    }
    repository.recordAttempt(emailHash, addressHash, true);
    String newToken = Secrets.newToken();
    repository.rotateSessionToken(a.session().id(), Secrets.sha256(newToken), true);
    event(userId, null, "MFA_VERIFIED", Map.of("factor", used));
    return newToken;
  }

  public void disableMfa(String sessionToken, String password) {
    Authenticated a = authenticate(sessionToken, true);
    UserRow u = a.user();
    if (mfaMandatory(u, true)) {
      throw new ValidationException(
          "MFA_REQUIRED_BY_POLICY", "Your account requires an authenticator; it cannot be removed");
    }
    String hash =
        repository
            .passwordHash(u.id())
            .orElseThrow(
                () -> new ValidationException("NO_PASSWORD", "This account has no password"));
    if (!Passwords.matches(password, hash)) {
      throw new UnauthenticatedException("INVALID_CREDENTIALS");
    }
    repository.deleteTotp(u.id());
    event(u.id(), null, "MFA_REMOVED", Map.of());
  }

  // --------------------------------------------------------------------- passwords and e-mail

  public void changePassword(String sessionToken, String current, String next) {
    Authenticated a = authenticate(sessionToken, true);
    UserRow u = a.user();
    String hash =
        repository
            .passwordHash(u.id())
            .orElseThrow(
                () -> new ValidationException("NO_PASSWORD", "This account has no password"));
    if (!Passwords.matches(current, hash)) {
      throw new UnauthenticatedException("INVALID_CREDENTIALS");
    }
    Passwords.validate(next, u.email());
    repository.setPassword(u.id(), Passwords.hash(next));
    // Every other session ends; this one continues.
    for (SessionRow s : repository.sessionsOf(u.id())) {
      if (!s.id().equals(a.session().id())) {
        repository.revokeSession(s.id(), "PASSWORD_CHANGED");
        tokens.forget(s.id());
      }
    }
    event(u.id(), null, "PASSWORD_CHANGED", Map.of());
  }

  /** Always accepted, whether or not the account exists (no enumeration). */
  public void forgotPassword(String rawEmail) {
    String email;
    try {
      email = normalise(rawEmail);
    } catch (ValidationException e) {
      return;
    }
    repository
        .userByEmail(email)
        .filter(u -> "ACTIVE".equals(u.status()))
        .filter(u -> repository.passwordHash(u.id()).isPresent())
        .ifPresent(
            u -> {
              if (!mail.delivers()) {
                event(u.id(), null, "PASSWORD_RESET_NOT_SENT", Map.of("reason", "MAIL_DISABLED"));
                return;
              }
              String token = Secrets.newToken();
              repository.insertEmailToken(
                  Secrets.sha256(token),
                  u.id(),
                  "RESET_PASSWORD",
                  clock.instant().plus(Duration.ofMinutes(30)));
              mail.send(
                  u.email(),
                  "Reset your CONTINUUM password",
                  "A password reset was requested for your account. If it was you, open this link"
                      + " within 30 minutes:\n\n"
                      + properties.publicBaseUrl()
                      + "/reset-password?token="
                      + token
                      + "\n\nIf it was not you, ignore this message; your password is unchanged.");
              event(u.id(), null, "PASSWORD_RESET_SENT", Map.of());
            });
  }

  public void resetPassword(String token, String next) {
    UUID userId =
        repository
            .consumeEmailToken(Secrets.sha256(token == null ? "" : token), "RESET_PASSWORD")
            .orElseThrow(
                () ->
                    new ValidationException("TOKEN_INVALID", "The link is invalid or has expired"));
    UserRow u = repository.userById(userId).orElseThrow();
    Passwords.validate(next, u.email());
    repository.setPassword(userId, Passwords.hash(next));
    repository.revokeSessionsOf(userId, "PASSWORD_RESET");
    event(userId, null, "PASSWORD_RESET", Map.of());
  }

  /** Self-service registration (only when enabled); the address must be verified by e-mail. */
  public void register(String rawEmail, String password, String displayName) {
    if (!properties.selfSignup()) {
      throw new ValidationException("REGISTRATION_CLOSED", "Registration is by invitation only");
    }
    if (!mail.delivers()) {
      throw new ValidationException(
          "REGISTRATION_UNAVAILABLE",
          "Registration needs e-mail verification, which is not configured");
    }
    String email = normalise(rawEmail);
    String name = displayName(displayName);
    Passwords.validate(password, email);
    if (repository.userByEmail(email).isPresent()) {
      // Same response as a new registration; the owner of the address is told instead.
      mail.send(
          email,
          "CONTINUUM registration",
          "Someone tried to register with this address, which already has an account. If it was"
              + " you, sign in or reset your password.");
      return;
    }
    UUID id = UUID.randomUUID();
    String token = Secrets.newToken();
    db.inTransaction(
        () -> {
          repository.insertUser(id, email, name, "PENDING_VERIFICATION", false, false);
          repository.setPassword(id, Passwords.hash(password));
          repository.insertEmailToken(
              Secrets.sha256(token),
              id,
              "VERIFY_EMAIL",
              clock.instant().plus(Duration.ofHours(24)));
          return null;
        });
    mail.send(
        email,
        "Confirm your CONTINUUM account",
        "Confirm your e-mail address within 24 hours:\n\n"
            + properties.publicBaseUrl()
            + "/verify-email?token="
            + token);
    event(id, null, "REGISTERED", Map.of());
  }

  public void verifyEmail(String token) {
    UUID userId =
        repository
            .consumeEmailToken(Secrets.sha256(token == null ? "" : token), "VERIFY_EMAIL")
            .orElseThrow(
                () ->
                    new ValidationException("TOKEN_INVALID", "The link is invalid or has expired"));
    repository.markEmailVerified(userId);
    event(userId, null, "EMAIL_VERIFIED", Map.of());
  }

  /** Creates an active, verified account (invitation acceptance and first administrator). */
  UUID createVerifiedAccount(String rawEmail, String password, String displayName, boolean admin) {
    String email = normalise(rawEmail);
    String name = displayName(displayName);
    if (password != null) {
      Passwords.validate(password, email);
    }
    if (repository.userByEmail(email).isPresent()) {
      throw new ConflictException("ACCOUNT_EXISTS", "An account with this address exists; sign in");
    }
    UUID id = UUID.randomUUID();
    db.inTransaction(
        () -> {
          repository.insertUser(id, email, name, "ACTIVE", true, admin);
          if (password != null) {
            repository.setPassword(id, Passwords.hash(password));
          }
          return null;
        });
    event(id, null, admin ? "PLATFORM_ADMIN_CREATED" : "ACCOUNT_CREATED", Map.of());
    return id;
  }

  /** Platform administrators disable or re-enable accounts; disabling ends every session. */
  public void setAccountEnabled(String sessionToken, UUID userId, boolean enabled) {
    Authenticated a = authenticate(sessionToken, true);
    if (!a.user().platformAdmin()) {
      throw new com.continuum.platform.error.AuthorisationDeniedException(
          "platform.account.manage", "Platform administrators only");
    }
    if (a.user().id().equals(userId)) {
      throw new ValidationException("SELF", "You cannot disable your own account");
    }
    repository
        .userById(userId)
        .orElseThrow(() -> new com.continuum.platform.error.NotFoundException("No such account"));
    repository.setUserStatus(userId, enabled ? "ACTIVE" : "DISABLED");
    if (!enabled) {
      repository.revokeSessionsOf(userId, "ACCOUNT_DISABLED");
    }
    event(
        userId,
        null,
        enabled ? "ACCOUNT_ENABLED" : "ACCOUNT_DISABLED",
        Map.of("by", a.user().id().toString()));
  }

  // ------------------------------------------------------------------------------------ helpers

  public static String normalise(String email) {
    String e = email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    if (e.length() > 320 || !EMAIL.matcher(e).matches()) {
      throw new ValidationException("EMAIL_INVALID", "Enter a valid e-mail address");
    }
    return e;
  }

  static String displayName(String name) {
    String n = name == null ? "" : name.strip();
    if (n.isEmpty() || n.length() > 200) {
      throw new ValidationException("NAME_INVALID", "Enter a name of 1 to 200 characters");
    }
    return n;
  }

  private static String aad(UUID userId) {
    return "totp|" + userId;
  }

  private static String recoveryCode() {
    String alphabet = "abcdefghjkmnpqrstuvwxyz23456789";
    byte[] r = Secrets.randomBytes(10);
    StringBuilder b = new StringBuilder();
    for (int i = 0; i < 10; i++) {
      if (i == 5) {
        b.append('-');
      }
      b.append(alphabet.charAt((r[i] & 0xff) % alphabet.length()));
    }
    return b.toString();
  }

  void event(UUID userId, UUID tenantId, String type, Map<String, Object> detail) {
    repository.event(userId, tenantId, type, json.writeValueAsString(new LinkedHashMap<>(detail)));
  }

  static byte[] utf8(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }
}
