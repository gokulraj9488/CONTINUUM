package com.continuum.assurance.source;

/**
 * A live source of a population snapshot (AP-3 M4, ADR-032). It sits beside the frozen connector
 * contract v1 and does not change it. A source returns a <b>complete</b> population or fails: it
 * never returns a partial one, and a failure is never readable as an empty or clean population. A
 * source only reads; it has no write method.
 */
public interface SnapshotSource {

  /** A stable key, recorded as the snapshot's source system. */
  String key();

  /** The snapshot kind it delivers (for Entra ID: IDENTITY). */
  String kind();

  /** Fetches the whole population with the given credentials. Never throws for source failures. */
  FetchResult fetch(Credentials credentials);

  /** Why a fetch produced no snapshot. */
  enum FailureClass {
    AUTH_FAILED,
    CREDENTIAL_EXPIRED,
    FORBIDDEN,
    RATE_LIMITED,
    UNAVAILABLE,
    NETWORK_ERROR,
    PARTIAL,
    PAGE_LIMIT,
    INVALID_DATA,
    CONFLICTING_DATA,
    UNTRUSTED_LINK,
    UNEXPECTED_RESPONSE
  }

  /** What a fetch did; counts only, never record content. */
  record Stats(int pages, int users, int roles, int attempts, int invalid, int duplicates) {}

  /**
   * The outcome. {@code complete} is true only when every page of every list was read and every
   * record was valid; {@code content} is then the canonical CSV. Otherwise {@code failure} says why
   * and {@code message} is a fixed, secret-free sentence.
   */
  record FetchResult(
      boolean complete, byte[] content, FailureClass failure, String message, Stats stats) {
    public static FetchResult ok(byte[] content, Stats stats) {
      return new FetchResult(true, content, null, "Complete population read", stats);
    }

    public static FetchResult failed(FailureClass failure, String message, Stats stats) {
      return new FetchResult(false, null, failure, message, stats);
    }
  }

  /** The credentials for one fetch. The secret is never printed. */
  record Credentials(String directoryId, String clientId, byte[] clientSecret) {
    @Override
    public String toString() {
      return "Credentials[directoryId="
          + directoryId
          + ", clientId="
          + clientId
          + ", clientSecret=***]";
    }
  }
}
