package com.continuum.platform.audit;

/** The result of a command, recorded in its single audit record. */
public enum AuditOutcome {
  /** The command succeeded and its effects were committed. */
  SUCCESS,
  /** The actor was not authorised. No effects were committed. */
  DENIED,
  /** The request was invalid or conflicted with state. No effects were committed. */
  REJECTED,
  /** A repeated source event was recognised and ignored. No new effects were committed. */
  DUPLICATE,
  /** An unexpected failure. No effects were committed. */
  FAILED
}
