package com.continuum.assurance.domain;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The immutable inputs and outputs of an assurance run. Pure data: no framework, no persistence.
 */
public final class AssuranceModel {

  private AssuranceModel() {}

  public static final String SCHEMA_VERSION = "1";

  public enum TestOutcome {
    PASS,
    FAIL,
    INCONCLUSIVE
  }

  public enum ClaimOutcome {
    SUPPORTED,
    CONTRADICTED,
    INDETERMINATE,
    NOT_TESTABLE
  }

  /** Machine-generated, deterministic. Never a human disposition (ACCEPT, REJECT, QUALIFY). */
  public enum Verdict {
    SUPPORTED,
    QUALIFIED,
    UNSUPPORTED,
    INCONCLUSIVE
  }

  public enum Classification {
    CONFIRMED_DISCREPANCY,
    EVIDENCE_LIMITATION,
    DATA_QUALITY,
    UNRESOLVED_RELATIONSHIP,
    CONTROL_FAILURE,
    /** A process rule was not followed but no fact is contradicted (for example a late review). */
    PROCESS_DEVIATION
  }

  public enum Severity {
    LOW,
    MEDIUM,
    HIGH,
    CRITICAL
  }

  public static final List<String> CLAIM_TYPES =
      List.of(
          "POPULATION_COUNT",
          "POPULATION_COMPLETE",
          "ALL_ACCOUNTS_REVIEWED",
          "NO_TERMINATED_HOLDERS",
          "ALL_ACCOUNTS_MATCHED_TO_EMPLOYEES",
          "EVIDENCE_IS_CURRENT",
          "OTHER");

  /** A statement made by the submitted assessment. Its basis is always ASSERTED. */
  public record Claim(String key, String type, String statement, Long value) {}

  public record AssessedAccount(String provider, String accountId, String reviewOutcome) {
    public String key() {
      return provider + "|" + accountId;
    }
  }

  public record AssessmentData(
      UUID versionId,
      String contentHash,
      Instant asOf,
      String conclusion,
      int declaredCount,
      List<Claim> claims,
      List<AssessedAccount> accounts,
      List<String> evidenceRefs,
      Map<String, Object> campaign) {
    /** An assessment of a family with no campaign section (privileged access review). */
    public AssessmentData(
        UUID versionId,
        String contentHash,
        Instant asOf,
        String conclusion,
        int declaredCount,
        List<Claim> claims,
        List<AssessedAccount> accounts,
        List<String> evidenceRefs) {
      this(
          versionId,
          contentHash,
          asOf,
          conclusion,
          declaredCount,
          claims,
          accounts,
          evidenceRefs,
          Map.of());
    }
  }

  public record HrRecord(
      int row,
      String employeeId,
      String status,
      LocalDate startDate,
      LocalDate endDate,
      String sourceRecordId) {}

  public record IdentityRecord(
      int row,
      String provider,
      String accountId,
      String employeeRef,
      boolean enabled,
      boolean privileged,
      String role,
      String sourceRecordId) {
    public String key() {
      return provider + "|" + accountId;
    }
  }

  /** One reviewer decision of an access recertification campaign. */
  public record DecisionRecord(
      int row,
      String campaignRef,
      String provider,
      String accountId,
      String reviewerRef,
      String decision,
      Instant decidedAt,
      String sourceRecordId) {
    public String key() {
      return provider + "|" + accountId;
    }
  }

  /** A row or file problem found while ingesting a snapshot. Blocking issues may hide records. */
  public record Issue(Integer row, String code, String detail, boolean blocking) {}

  public record Snapshot<T>(
      UUID snapshotId, Instant asOf, String evidenceSha256, List<T> records, List<Issue> issues) {
    public boolean hasBlockingIssues() {
      return issues.stream().anyMatch(Issue::blocking);
    }
  }

  /** The integrity state of one evidence item at run time: VERIFIED or why it is not. */
  public record EvidenceCheck(
      UUID evidenceId, String logicalRef, String sha256, String purpose, String status) {}

  public record Policy(Duration hrMaxAge, Duration identityMaxAge) {}

  public record Inputs(
      AssessmentData assessment,
      List<EvidenceCheck> evidence,
      Snapshot<HrRecord> hr,
      Snapshot<IdentityRecord> identity,
      Policy policy,
      Snapshot<DecisionRecord> decisions) {
    /** Inputs of a family that consumes no reviewer decisions. */
    public Inputs(
        AssessmentData assessment,
        List<EvidenceCheck> evidence,
        Snapshot<HrRecord> hr,
        Snapshot<IdentityRecord> identity,
        Policy policy) {
      this(assessment, evidence, hr, identity, policy, null);
    }
  }

  public record Finding(
      String testId,
      int testVersion,
      String type,
      Classification classification,
      Severity severity,
      String subjectRef,
      String explanation,
      Map<String, Object> sourceRefs) {}

  public record Entry(
      String testId,
      String provider,
      String accountId,
      String employeeRef,
      String outcome,
      boolean assessed,
      Map<String, Object> detail) {}

  public record TestResult(
      String testId,
      int testVersion,
      TestOutcome outcome,
      String summary,
      Map<String, Object> stats) {}

  public record ClaimResult(String key, String type, ClaimOutcome outcome, List<String> tests) {}

  public record Outcome(
      List<TestResult> tests,
      List<ClaimResult> claims,
      List<Finding> findings,
      List<Entry> entries,
      Verdict verdict,
      List<String> verdictReasons) {}
}
