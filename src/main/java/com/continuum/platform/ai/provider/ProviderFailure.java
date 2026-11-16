package com.continuum.platform.ai.provider;

/**
 * A failed provider call. The message is a fixed code, never provider text (which can echo prompt
 * content). {@link Billing} records whether the provider may have charged for the call, so that the
 * budget stays conservative: a failure that may have been billed is never treated as free.
 */
public final class ProviderFailure extends Exception {

  private static final long serialVersionUID = 1L;

  public enum Kind {
    /** 429, 5xx, timeout, connection failure: retry later, fall back to another provider now. */
    TRANSIENT,
    /** A safety block or refusal by the provider: do not retry on this provider. */
    REFUSED,
    /** Authentication, unknown model, bad request: do not retry; the provider is unhealthy. */
    PERMANENT,
    /** The provider's response envelope is unreadable or oversized. */
    MALFORMED
  }

  public enum Billing {
    /** The provider certainly did not process the request (refused before processing). */
    NOT_BILLED,
    /** The provider may have processed and charged the request (timeouts, 5xx, lost responses). */
    POSSIBLY_BILLED
  }

  private final Kind kind;
  private final String code;
  private final Billing billing;
  private final ProviderResponse.Usage reportedUsage;

  public ProviderFailure(Kind kind, String code, Billing billing) {
    this(kind, code, billing, null);
  }

  public ProviderFailure(
      Kind kind, String code, Billing billing, ProviderResponse.Usage reportedUsage) {
    super(code, null, false, false);
    this.kind = kind;
    this.code = code;
    this.billing = billing;
    this.reportedUsage = reportedUsage;
  }

  public Kind kind() {
    return kind;
  }

  /** A fixed upper-case code such as {@code RATE_LIMITED}, {@code TIMEOUT}, {@code AUTH}. */
  public String code() {
    return code;
  }

  public Billing billing() {
    return billing;
  }

  /** Usage the provider reported despite the failure (a refusal usually reports input tokens). */
  public ProviderResponse.Usage reportedUsage() {
    return reportedUsage;
  }
}
