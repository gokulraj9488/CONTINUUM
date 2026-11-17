package com.continuum.platform.identity.internal;

import com.continuum.platform.error.ValidationException;
import java.util.Locale;
import java.util.Set;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;

/**
 * Argon2id password hashing (OWASP parameters: 19 MiB memory, 2 iterations, parallelism 1, 16-byte
 * salt, 32-byte hash) and the password policy (NIST SP 800-63B: length rather than composition
 * rules, and a list of common passwords).
 */
public final class Passwords {

  public static final int MIN_LENGTH = 12;
  public static final int MAX_LENGTH = 128;

  private static final Argon2PasswordEncoder ENCODER =
      new Argon2PasswordEncoder(16, 32, 1, 19 * 1024, 2);

  /** A hash of a random password, checked when the account does not exist (equal timing). */
  private static final String DUMMY_HASH = ENCODER.encode("dummy-" + Secrets.newToken());

  private static final Set<String> COMMON =
      Set.of(
          "password1234",
          "password12345",
          "password123456",
          "123456789012",
          "1234567890123",
          "qwertyuiop12",
          "qwerty123456",
          "letmein12345",
          "welcome12345",
          "iloveyou1234",
          "administrator",
          "changeme1234",
          "passw0rd1234",
          "continuum123",
          "continuum1234",
          "abc123456789",
          "trustno11234");

  private Passwords() {}

  public static String hash(String password) {
    return ENCODER.encode(password);
  }

  public static boolean matches(String password, String hash) {
    return password != null && hash != null && ENCODER.matches(password, hash);
  }

  /** Spends the same time as a real check, so an unknown account is not revealed by timing. */
  public static void dummyCheck(String password) {
    ENCODER.matches(password == null ? "" : password, DUMMY_HASH);
  }

  public static void validate(String password, String email) {
    if (password == null || password.length() < MIN_LENGTH) {
      throw new ValidationException(
          "PASSWORD_TOO_SHORT", "The password must have at least " + MIN_LENGTH + " characters");
    }
    if (password.length() > MAX_LENGTH) {
      throw new ValidationException(
          "PASSWORD_TOO_LONG", "The password must have at most " + MAX_LENGTH + " characters");
    }
    String lower = password.toLowerCase(Locale.ROOT);
    if (COMMON.contains(lower) || lower.chars().distinct().count() < 5) {
      throw new ValidationException("PASSWORD_TOO_COMMON", "Choose a less predictable password");
    }
    if (email != null) {
      String local = email.toLowerCase(Locale.ROOT).split("@")[0];
      if (local.length() >= 4 && lower.contains(local)) {
        throw new ValidationException(
            "PASSWORD_CONTAINS_EMAIL", "The password must not contain your e-mail name");
      }
    }
  }
}
