package com.continuum.platform.ai.provider;

import java.util.function.Supplier;

/**
 * The credential for one model call, when the tenant has its own (an organisation's sealed API key,
 * decrypted only for the duration of the call on the calling thread). Absent, the provider uses the
 * platform key from the secret store. The key is never stored, logged or returned.
 */
public final class ProviderCallContext {

  private static final ThreadLocal<Credential> CURRENT = new ThreadLocal<>();

  /** A provider's key for the current call. */
  public record Credential(String providerId, String apiKey) {
    @Override
    public String toString() {
      return "Credential[providerId=" + providerId + ", apiKey=***]";
    }
  }

  private ProviderCallContext() {}

  public static <T> T with(Credential credential, Supplier<T> call) {
    if (credential == null) {
      return call.get();
    }
    Credential previous = CURRENT.get();
    CURRENT.set(credential);
    try {
      return call.get();
    } finally {
      if (previous == null) {
        CURRENT.remove();
      } else {
        CURRENT.set(previous);
      }
    }
  }

  /**
   * Holds the credential for the current thread until closed (no lambda: checked failures pass).
   */
  public static Scope open(Credential credential) {
    Credential previous = CURRENT.get();
    if (credential != null) {
      CURRENT.set(credential);
    }
    return () -> {
      if (previous == null) {
        CURRENT.remove();
      } else {
        CURRENT.set(previous);
      }
    };
  }

  /** A credential scope; closing it never throws. */
  public interface Scope extends AutoCloseable {
    @Override
    void close();
  }

  static String keyFor(String providerId) {
    Credential c = CURRENT.get();
    return c != null && c.providerId().equals(providerId) ? c.apiKey() : null;
  }
}
