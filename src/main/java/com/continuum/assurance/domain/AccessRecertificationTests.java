package com.continuum.assurance.domain;

import com.continuum.assurance.domain.AssuranceModel.Classification;
import com.continuum.assurance.domain.AssuranceModel.DecisionRecord;
import com.continuum.assurance.domain.AssuranceModel.Entry;
import com.continuum.assurance.domain.AssuranceModel.EvidenceCheck;
import com.continuum.assurance.domain.AssuranceModel.Finding;
import com.continuum.assurance.domain.AssuranceModel.HrRecord;
import com.continuum.assurance.domain.AssuranceModel.IdentityRecord;
import com.continuum.assurance.domain.AssuranceModel.Inputs;
import com.continuum.assurance.domain.AssuranceModel.Severity;
import com.continuum.assurance.domain.AssuranceModel.Snapshot;
import com.continuum.assurance.domain.AssuranceModel.TestOutcome;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Control tests AR-01..AR-07 of the user access recertification family (version 1).
 *
 * <p>Definitions and assumptions (docs/AP_3_M2_REPORT.md):
 *
 * <ul>
 *   <li><b>System</b>: the campaign's {@code system} equals the identity {@code provider} it
 *       covers.
 *   <li><b>In scope</b>: an account of that provider that is ENABLED in the identity snapshot, or
 *       that has a decision. A disabled account with no decision needs no review.
 *   <li><b>Leaver at decision time</b>: HR status TERMINATED with an end date before the day of the
 *       decision; a TERMINATED record with no end date counts as a leaver (the date is unknown, and
 *       assuming "not yet" would hide a possible failure).
 *   <li><b>Due</b>: a decision is on time if it is made no later than the campaign's due date (UTC
 *       day).
 * </ul>
 */
public final class AccessRecertificationTests {

  public static final String FAMILY = "USER_ACCESS_RECERTIFICATION";

  private AccessRecertificationTests() {}

  public static List<ControlTest> all() {
    return List.of(
        new EvidenceIntegrity(),
        new InputsValidity(),
        new Completeness(),
        new RevocationExecuted(),
        new ReviewerIndependence(),
        new LeaverCertified(),
        new Timeliness());
  }

  // ----------------------------------------------------------------------------------- helpers

  private static Map<String, Object> stats(Object... kv) {
    Map<String, Object> m = new LinkedHashMap<>();
    for (int i = 0; i < kv.length; i += 2) {
      m.put((String) kv[i], kv[i + 1]);
    }
    return m;
  }

  private static LocalDate day(Instant i) {
    return i.atZone(ZoneOffset.UTC).toLocalDate();
  }

  private static String campaignText(Inputs in, String key) {
    Object v = in.assessment().campaign() == null ? null : in.assessment().campaign().get(key);
    return v == null ? null : v.toString();
  }

  private static LocalDate campaignDate(Inputs in, String key) {
    String t = campaignText(in, key);
    if (t == null) {
      return null;
    }
    try {
      return LocalDate.parse(t);
    } catch (DateTimeParseException e) {
      return null;
    }
  }

  private static List<DecisionRecord> decisions(Inputs in) {
    return in.decisions() == null ? List.of() : in.decisions().records();
  }

  private static Map<String, IdentityRecord> identityByKey(Inputs in) {
    Map<String, IdentityRecord> m = new HashMap<>();
    in.identity().records().forEach(r -> m.put(r.key(), r));
    return m;
  }

  private static Map<String, HrRecord> hrById(Inputs in) {
    Map<String, HrRecord> m = new HashMap<>();
    in.hr().records().forEach(r -> m.put(r.employeeId(), r));
    return m;
  }

  /** True if the person had left before the day of the given instant. */
  private static boolean leftBefore(HrRecord h, Instant at) {
    if (!"TERMINATED".equals(h.status())) {
      return false;
    }
    return h.endDate() == null || h.endDate().isBefore(day(at));
  }

  private static Map<String, Object> refs(Inputs in, DecisionRecord d, IdentityRecord id) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("decisionSnapshotId", String.valueOf(in.decisions().snapshotId()));
    m.put("decisionRow", d.row());
    m.put("decisionSourceRecordId", d.sourceRecordId());
    if (id != null) {
      m.put("identitySnapshotId", String.valueOf(in.identity().snapshotId()));
      m.put("identitySourceRecordId", id.sourceRecordId());
    }
    return m;
  }

  private static ControlTest.Result result(
      String ok, List<Finding> findings, Map<String, Object> st, List<Entry> entries) {
    if (findings.isEmpty()) {
      return new ControlTest.Result(TestOutcome.PASS, ok, st, List.of(), entries);
    }
    return new ControlTest.Result(
        TestOutcome.FAIL, findings.size() + " finding(s)", st, findings, entries);
  }

  private static ControlTest.Result inconclusive(
      String summary, Map<String, Object> st, List<Finding> f) {
    return new ControlTest.Result(TestOutcome.INCONCLUSIVE, summary, st, f, List.of());
  }

  private abstract static class Base implements ControlTest {
    @Override
    public int version() {
      return 1;
    }

    @Override
    public String family() {
      return FAMILY;
    }

    @Override
    public List<String> prerequisites() {
      return List.of("AR-01", "AR-02");
    }

    Finding finding(
        String type,
        Classification c,
        Severity s,
        String subject,
        String why,
        Map<String, Object> refs) {
      return new Finding(id(), version(), type, c, s, subject, why, refs);
    }
  }

  // AR-01 ---------------------------------------------------------------------------------------

  static final class EvidenceIntegrity extends Base {
    public String id() {
      return "AR-01";
    }

    public String name() {
      return "Evidence is present, intact and referenced";
    }

    public String description() {
      return "Every evidence item the assessment cites, and the HR, identity and decision snapshots,"
          + " must be retrievable with a SHA-256 matching the digest recorded at ingestion. At least"
          + " one item must be cited. Missing, corrupt, purged or unreadable evidence makes the"
          + " control unprovable (never a pass).";
    }

    public List<String> requiredInputs() {
      return List.of("assessment.evidenceRefs", "evidence");
    }

    @Override
    public List<String> prerequisites() {
      return List.of();
    }

    public Result run(Inputs in) {
      List<Finding> findings = new ArrayList<>();
      if (in.assessment().evidenceRefs().isEmpty()) {
        findings.add(
            finding(
                "NO_EVIDENCE_CITED",
                Classification.EVIDENCE_LIMITATION,
                Severity.HIGH,
                "assessment",
                "The assessment cites no evidence, so none of its claims can be verified.",
                Map.of()));
        return inconclusive("No evidence cited", stats("cited", 0), findings);
      }
      int bad = 0;
      for (EvidenceCheck e : in.evidence()) {
        if (!"VERIFIED".equals(e.status())) {
          bad++;
          findings.add(
              finding(
                  "EVIDENCE_" + e.status(),
                  Classification.EVIDENCE_LIMITATION,
                  Severity.HIGH,
                  e.logicalRef(),
                  "Evidence '"
                      + e.logicalRef()
                      + "' is "
                      + e.status()
                      + "; it cannot support any conclusion.",
                  Map.of("evidenceId", String.valueOf(e.evidenceId()))));
        }
      }
      int cited = in.assessment().evidenceRefs().size();
      for (String ref : in.assessment().evidenceRefs()) {
        boolean resolved =
            in.evidence().stream()
                .anyMatch(
                    e -> "ASSESSMENT_EVIDENCE".equals(e.purpose()) && ref.equals(e.logicalRef()));
        if (!resolved) {
          bad++;
          findings.add(
              finding(
                  "EVIDENCE_UNRESOLVED",
                  Classification.EVIDENCE_LIMITATION,
                  Severity.HIGH,
                  ref,
                  "Cited evidence '" + ref + "' does not resolve to stored evidence.",
                  Map.of()));
        }
      }
      if (bad > 0) {
        return inconclusive(
            bad + " evidence problem(s)", stats("cited", cited, "problems", bad), findings);
      }
      return new Result(
          TestOutcome.PASS,
          "All " + cited + " cited evidence item(s) verified",
          stats("cited", cited, "problems", 0),
          List.of(),
          List.of());
    }
  }

  // AR-02 ---------------------------------------------------------------------------------------

  static final class InputsValidity extends Base {
    public String id() {
      return "AR-02";
    }

    public String name() {
      return "Campaign, populations and decisions are present, valid and fresh";
    }

    public String description() {
      return "The campaign must be defined (reference, system, start and due dates). The HR, identity"
          + " and reviewer-decision snapshots must exist, have no blocking validation issues, contain"
          + " records and be dated within the policy window of the assessment date. Every decision"
          + " must belong to this campaign and system.";
    }

    public List<String> requiredInputs() {
      return List.of(
          "assessment.campaign", "hr_snapshot", "identity_snapshot", "decision_snapshot");
    }

    @Override
    public List<String> prerequisites() {
      return List.of("AR-01");
    }

    public Result run(Inputs in) {
      List<Finding> findings = new ArrayList<>();
      String ref = campaignText(in, "ref");
      String system = campaignText(in, "system");
      LocalDate start = campaignDate(in, "startDate");
      LocalDate due = campaignDate(in, "dueDate");
      if (ref == null || system == null || start == null || due == null || due.isBefore(start)) {
        findings.add(
            finding(
                "CAMPAIGN_INVALID",
                Classification.DATA_QUALITY,
                Severity.HIGH,
                "campaign",
                "The campaign needs a reference, a system and a start date not after its due date.",
                Map.of()));
      }
      Instant asOf = in.assessment().asOf();
      check("HR", in.hr(), asOf, in.policy().hrMaxAge(), findings);
      check("IDENTITY", in.identity(), asOf, in.policy().identityMaxAge(), findings);
      check("REVIEW_DECISION", in.decisions(), asOf, in.policy().identityMaxAge(), findings);
      if (in.decisions() != null && ref != null && system != null) {
        for (DecisionRecord d : in.decisions().records()) {
          if (!ref.equals(d.campaignRef()) || !system.equals(d.provider())) {
            findings.add(
                finding(
                    "DECISION_OUT_OF_SCOPE",
                    Classification.DATA_QUALITY,
                    Severity.HIGH,
                    d.accountId(),
                    "Decision on row "
                        + d.row()
                        + " belongs to campaign '"
                        + d.campaignRef()
                        + "' / system '"
                        + d.provider()
                        + "', not to '"
                        + ref
                        + "' / '"
                        + system
                        + "'.",
                    refs(in, d, null)));
          }
        }
      }
      if (!findings.isEmpty()) {
        return inconclusive(
            findings.size() + " input problem(s)", stats("problems", findings.size()), findings);
      }
      return new Result(
          TestOutcome.PASS,
          "Campaign, populations and decisions valid and fresh",
          stats(
              "hrRecords",
              in.hr().records().size(),
              "identityRecords",
              in.identity().records().size(),
              "decisions",
              in.decisions().records().size()),
          List.of(),
          List.of());
    }

    private void check(
        String label, Snapshot<?> s, Instant assessed, Duration max, List<Finding> out) {
      if (s == null) {
        out.add(
            finding(
                "SNAPSHOT_MISSING",
                Classification.DATA_QUALITY,
                Severity.HIGH,
                label,
                "No " + label + " snapshot was imported for this run.",
                Map.of()));
        return;
      }
      Map<String, Object> refs = Map.of("snapshotId", String.valueOf(s.snapshotId()));
      if (s.hasBlockingIssues()) {
        long n = s.issues().stream().filter(AssuranceModel.Issue::blocking).count();
        out.add(
            finding(
                "SNAPSHOT_REJECTED_ROWS",
                Classification.DATA_QUALITY,
                Severity.HIGH,
                label,
                n
                    + " blocking validation issue(s): rows were rejected or conflicting, so the"
                    + " population may be incomplete.",
                refs));
      }
      if (s.records().isEmpty()) {
        out.add(
            finding(
                "SNAPSHOT_EMPTY",
                Classification.DATA_QUALITY,
                Severity.HIGH,
                label,
                "The " + label + " snapshot contains no usable records.",
                refs));
      }
      Duration age = Duration.between(s.asOf(), assessed).abs();
      if (age.compareTo(max) > 0) {
        out.add(
            finding(
                "SNAPSHOT_STALE",
                Classification.EVIDENCE_LIMITATION,
                Severity.MEDIUM,
                label,
                "The "
                    + label
                    + " snapshot is dated "
                    + day(s.asOf())
                    + ", "
                    + age.toDays()
                    + " day(s) from the assessment date "
                    + day(assessed)
                    + "; the policy allows "
                    + max.toDays()
                    + ".",
                refs));
      }
    }
  }

  // AR-03 ---------------------------------------------------------------------------------------

  static final class Completeness extends Base {
    public String id() {
      return "AR-03";
    }

    public String name() {
      return "Every in-scope account has a reviewer decision";
    }

    public String description() {
      return "In scope are the accounts of the campaign's system that are enabled or have a decision."
          + " Each must have a decision; the number of in-scope accounts must equal the declared"
          + " count; a decision for an account unknown to the identity snapshot cannot be tied to a"
          + " real account.";
    }

    public List<String> requiredInputs() {
      return List.of("identity_snapshot", "decision_snapshot", "assessment.declaredCount");
    }

    public Result run(Inputs in) {
      String system = campaignText(in, "system");
      Map<String, DecisionRecord> decided = new HashMap<>();
      decisions(in).forEach(d -> decided.put(d.key(), d));
      Map<String, IdentityRecord> known = identityByKey(in);
      Map<String, IdentityRecord> inScope = new LinkedHashMap<>();
      for (IdentityRecord a : in.identity().records()) {
        if (system.equals(a.provider()) && (a.enabled() || decided.containsKey(a.key()))) {
          inScope.put(a.key(), a);
        }
      }
      List<Finding> findings = new ArrayList<>();
      List<Entry> entries = new ArrayList<>();
      int missing = 0;
      for (IdentityRecord a : inScope.values()) {
        DecisionRecord d = decided.get(a.key());
        entries.add(
            new Entry(
                id(),
                a.provider(),
                a.accountId(),
                a.employeeRef(),
                d == null ? "MISSING_DECISION" : d.decision(),
                d != null,
                stats("accountEnabled", a.enabled())));
        if (d == null) {
          missing++;
          findings.add(
              finding(
                  "MISSING_DECISION",
                  Classification.CONFIRMED_DISCREPANCY,
                  Severity.HIGH,
                  a.accountId(),
                  "Enabled account '"
                      + a.accountId()
                      + "' of "
                      + system
                      + " has no reviewer decision in the campaign.",
                  Map.of(
                      "identitySnapshotId",
                      String.valueOf(in.identity().snapshotId()),
                      "identitySourceRecordId",
                      a.sourceRecordId())));
        }
      }
      for (DecisionRecord d : decisions(in)) {
        if (!known.containsKey(d.key())) {
          findings.add(
              finding(
                  "DECISION_FOR_UNKNOWN_ACCOUNT",
                  Classification.UNRESOLVED_RELATIONSHIP,
                  Severity.MEDIUM,
                  d.accountId(),
                  "A decision (row "
                      + d.row()
                      + ") names account '"
                      + d.accountId()
                      + "', which is not in the identity snapshot.",
                  refs(in, d, null)));
        }
      }
      int declared = in.assessment().declaredCount();
      if (declared != inScope.size()) {
        findings.add(
            finding(
                "SCOPE_COUNT_MISMATCH",
                Classification.CONFIRMED_DISCREPANCY,
                Severity.MEDIUM,
                "campaign",
                "The assessment declares "
                    + declared
                    + " account(s) in scope; the identity data shows "
                    + inScope.size()
                    + ".",
                Map.of("identitySnapshotId", String.valueOf(in.identity().snapshotId()))));
      }
      return result(
          "All " + inScope.size() + " in-scope account(s) have a decision",
          findings,
          stats(
              "inScope",
              inScope.size(),
              "decided",
              inScope.size() - missing,
              "missing",
              missing,
              "declared",
              declared),
          entries);
    }
  }

  // AR-04 ---------------------------------------------------------------------------------------

  static final class RevocationExecuted extends Base {
    public String id() {
      return "AR-04";
    }

    public String name() {
      return "Revoked access was actually removed";
    }

    public String description() {
      return "For every REVOKE decision the account must be disabled or absent in the identity"
          + " snapshot. An account that was revoked but is still enabled is a control failure.";
    }

    public List<String> requiredInputs() {
      return List.of("identity_snapshot", "decision_snapshot");
    }

    public Result run(Inputs in) {
      Map<String, IdentityRecord> ids = identityByKey(in);
      List<Finding> findings = new ArrayList<>();
      int revokes = 0;
      for (DecisionRecord d : decisions(in)) {
        if (!"REVOKE".equals(d.decision())) {
          continue;
        }
        revokes++;
        IdentityRecord a = ids.get(d.key());
        if (a != null && a.enabled()) {
          findings.add(
              finding(
                  "REVOCATION_NOT_EXECUTED",
                  Classification.CONTROL_FAILURE,
                  Severity.HIGH,
                  d.accountId(),
                  "Access of '"
                      + d.accountId()
                      + "' was revoked by reviewer '"
                      + d.reviewerRef()
                      + "' on "
                      + day(d.decidedAt())
                      + " but the account is still enabled.",
                  refs(in, d, a)));
        }
      }
      return result(
          revokes + " revocation(s) all executed",
          findings,
          stats("revocations", revokes, "notExecuted", findings.size()),
          List.of());
    }
  }

  // AR-05 ---------------------------------------------------------------------------------------

  static final class ReviewerIndependence extends Base {
    public String id() {
      return "AR-05";
    }

    public String name() {
      return "Reviewers are independent and were employed";
    }

    public String description() {
      return "A reviewer must not review their own account and must be an HR-recorded employee who"
          + " had not left before the decision. A reviewer missing from HR cannot be verified.";
    }

    public List<String> requiredInputs() {
      return List.of("hr_snapshot", "identity_snapshot", "decision_snapshot");
    }

    public Result run(Inputs in) {
      Map<String, IdentityRecord> ids = identityByKey(in);
      Map<String, HrRecord> hr = hrById(in);
      List<Finding> findings = new ArrayList<>();
      for (DecisionRecord d : decisions(in)) {
        IdentityRecord a = ids.get(d.key());
        if (a != null && d.reviewerRef().equals(a.employeeRef())) {
          findings.add(
              finding(
                  "SELF_REVIEW",
                  Classification.CONTROL_FAILURE,
                  Severity.HIGH,
                  d.accountId(),
                  "Reviewer '"
                      + d.reviewerRef()
                      + "' reviewed their own account '"
                      + d.accountId()
                      + "'.",
                  refs(in, d, a)));
        }
        HrRecord r = hr.get(d.reviewerRef());
        if (r == null) {
          findings.add(
              finding(
                  "REVIEWER_NOT_IN_HR",
                  Classification.UNRESOLVED_RELATIONSHIP,
                  Severity.MEDIUM,
                  d.reviewerRef(),
                  "Reviewer '"
                      + d.reviewerRef()
                      + "' is not in the HR snapshot; employment cannot be verified.",
                  refs(in, d, null)));
        } else if (leftBefore(r, d.decidedAt())) {
          Map<String, Object> m = refs(in, d, null);
          m.put("hrSnapshotId", String.valueOf(in.hr().snapshotId()));
          m.put("hrSourceRecordId", r.sourceRecordId());
          findings.add(
              finding(
                  "REVIEWER_WAS_LEAVER",
                  Classification.CONTROL_FAILURE,
                  Severity.HIGH,
                  d.reviewerRef(),
                  "Reviewer '"
                      + d.reviewerRef()
                      + "' had left (HR end date "
                      + r.endDate()
                      + ") before deciding on "
                      + day(d.decidedAt())
                      + ".",
                  m));
        }
      }
      return result(
          "All " + decisions(in).size() + " decision(s) made by independent, employed reviewers",
          findings,
          stats("decisions", decisions(in).size(), "problems", findings.size()),
          List.of());
    }
  }

  // AR-06 ---------------------------------------------------------------------------------------

  static final class LeaverCertified extends Base {
    public String id() {
      return "AR-06";
    }

    public String name() {
      return "No leaver's access was certified";
    }

    public String description() {
      return "Access must not be certified (CERTIFY or MODIFY) for an account whose holder had left"
          + " according to HR before the decision. An account without a holder cannot be checked.";
    }

    public List<String> requiredInputs() {
      return List.of("hr_snapshot", "identity_snapshot", "decision_snapshot");
    }

    public Result run(Inputs in) {
      Map<String, IdentityRecord> ids = identityByKey(in);
      Map<String, HrRecord> hr = hrById(in);
      List<Finding> findings = new ArrayList<>();
      int retained = 0;
      for (DecisionRecord d : decisions(in)) {
        if ("REVOKE".equals(d.decision())) {
          continue;
        }
        retained++;
        IdentityRecord a = ids.get(d.key());
        if (a == null) {
          continue; // reported by AR-03
        }
        if (a.employeeRef() == null) {
          findings.add(
              finding(
                  "ACCOUNT_HAS_NO_HOLDER",
                  Classification.UNRESOLVED_RELATIONSHIP,
                  Severity.MEDIUM,
                  d.accountId(),
                  "Retained account '"
                      + d.accountId()
                      + "' has no holder recorded; it cannot be matched to HR.",
                  refs(in, d, a)));
          continue;
        }
        HrRecord holder = hr.get(a.employeeRef());
        if (holder == null) {
          findings.add(
              finding(
                  "HOLDER_NOT_IN_HR",
                  Classification.UNRESOLVED_RELATIONSHIP,
                  Severity.MEDIUM,
                  d.accountId(),
                  "Holder '"
                      + a.employeeRef()
                      + "' of retained account '"
                      + d.accountId()
                      + "' is not in HR.",
                  refs(in, d, a)));
        } else if (leftBefore(holder, d.decidedAt())) {
          Map<String, Object> m = refs(in, d, a);
          m.put("hrSnapshotId", String.valueOf(in.hr().snapshotId()));
          m.put("hrSourceRecordId", holder.sourceRecordId());
          findings.add(
              finding(
                  "LEAVER_CERTIFIED",
                  Classification.CONFIRMED_DISCREPANCY,
                  Severity.HIGH,
                  d.accountId(),
                  "Account '"
                      + d.accountId()
                      + "' was retained ("
                      + d.decision()
                      + ") on "
                      + day(d.decidedAt())
                      + " although its holder '"
                      + a.employeeRef()
                      + "' left on "
                      + (holder.endDate() == null
                          ? "an unrecorded date"
                          : holder.endDate().toString())
                      + ".",
                  m));
        }
      }
      return result(
          "None of " + retained + " retained account(s) belongs to a leaver",
          findings,
          stats("retained", retained, "problems", findings.size()),
          List.of());
    }
  }

  // AR-07 ---------------------------------------------------------------------------------------

  static final class Timeliness extends Base {
    public String id() {
      return "AR-07";
    }

    public String name() {
      return "Decisions were made within the campaign window";
    }

    public String description() {
      return "Each decision must be made no earlier than the campaign start and no later than its"
          + " due date (UTC day). A late decision is a process deviation that qualifies the"
          + " conclusion; it does not by itself contradict it.";
    }

    public List<String> requiredInputs() {
      return List.of("decision_snapshot", "assessment.campaign");
    }

    public Result run(Inputs in) {
      LocalDate start = campaignDate(in, "startDate");
      LocalDate due = campaignDate(in, "dueDate");
      List<Finding> findings = new ArrayList<>();
      for (DecisionRecord d : decisions(in)) {
        LocalDate when = day(d.decidedAt());
        if (when.isAfter(due)) {
          findings.add(
              finding(
                  "DECISION_LATE",
                  Classification.PROCESS_DEVIATION,
                  Severity.LOW,
                  d.accountId(),
                  "Decision on '"
                      + d.accountId()
                      + "' was made on "
                      + when
                      + ", "
                      + ChronoUnit.DAYS.between(due, when)
                      + " day(s) after the due date "
                      + due
                      + ".",
                  refs(in, d, null)));
        } else if (when.isBefore(start)) {
          findings.add(
              finding(
                  "DECISION_BEFORE_START",
                  Classification.PROCESS_DEVIATION,
                  Severity.LOW,
                  d.accountId(),
                  "Decision on '"
                      + d.accountId()
                      + "' is dated "
                      + when
                      + ", before the campaign start "
                      + start
                      + ".",
                  refs(in, d, null)));
        }
      }
      return result(
          "All " + decisions(in).size() + " decision(s) within the campaign window",
          findings,
          stats("decisions", decisions(in).size(), "outsideWindow", findings.size()),
          List.of());
    }
  }
}
