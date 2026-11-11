package com.continuum.platform.audit;

import java.util.List;

/**
 * The outcome of recomputing a tenant's audit chain.
 *
 * <p>{@code valid = true} means every stored record is internally consistent with its predecessor
 * and has consecutive sequence numbers. It does NOT prove that no records were removed from the end
 * of the chain, nor that the whole chain was not rewritten by someone with database write access.
 * See {@link #limitations()}.
 */
public record AuditVerificationResult(
    boolean valid,
    long recordsChecked,
    Long headSequence,
    String headHash,
    Failure firstFailure,
    List<String> limitations) {

  public record Failure(long sequence, String reason) {}

  public static final List<String> LIMITATIONS =
      List.of(
          "Detects modification, deletion or reordering of records inside the chain.",
          "Does not detect truncation of records after the last stored record.",
          "Does not detect a complete rewrite of the chain by a party able to write to the database.",
          "External anchoring of the head hash, which would close these gaps, is a later milestone.");
}
