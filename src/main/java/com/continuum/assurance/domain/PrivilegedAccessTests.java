package com.continuum.assurance.domain;

import com.continuum.assurance.domain.AssuranceModel.AssessedAccount;
import com.continuum.assurance.domain.AssuranceModel.Classification;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** Control tests PA-01..PA-06 for the privileged-access-review control family (version 1). */
public final class PrivilegedAccessTests {

  public static final String FAMILY = "PRIVILEGED_ACCESS_REVIEW";

  private PrivilegedAccessTests() {}

  public static List<ControlTest> all() {
    return List.of(
        new EvidenceIntegrity(),
        new PopulationValidity(),
        new TerminatedHolders(),
        new UnresolvedAccounts(),
        new PopulationCompleteness(),
        new AssessedAccountsExist());
  }

  // ---------------------------------------------------------------------------------------------

  private static Map<String, Object> stats(Object... kv) {
    Map<String, Object> m = new LinkedHashMap<>();
    for (int i = 0; i < kv.length; i += 2) {
      m.put((String) kv[i], kv[i + 1]);
    }
    return m;
  }

  private static ControlTest.Result inconclusive(
      String summary, Map<String, Object> st, List<Finding> f) {
    return new ControlTest.Result(TestOutcome.INCONCLUSIVE, summary, st, f, List.of());
  }

  private static LocalDate day(Instant i) {
    return i.atZone(ZoneOffset.UTC).toLocalDate();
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
      return List.of("PA-01", "PA-02");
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

  // PA-01 ---------------------------------------------------------------------------------------

  static final class EvidenceIntegrity extends Base {
    public String id() {
      return "PA-01";
    }

    public String name() {
      return "Evidence is present, intact and referenced";
    }

    public String description() {
      return "Every evidence item the assessment cites must be retrievable and its SHA-256 must match"
          + " the digest recorded at ingestion. At least one item must be cited. Missing, corrupt,"
          + " purged or unreadable evidence makes the control unprovable (never a pass).";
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

  // PA-02 ---------------------------------------------------------------------------------------

  static final class PopulationValidity extends Base {
    public String id() {
      return "PA-02";
    }

    public String name() {
      return "HR and identity populations are present, valid and fresh";
    }

    public String description() {
      return "Both snapshots must exist, have no blocking validation issues (rejected rows, conflicting"
          + " duplicates), contain records, and be dated within the policy window of the assessment date.";
    }

    public List<String> requiredInputs() {
      return List.of("hr_snapshot", "identity_snapshot", "policy");
    }

    @Override
    public List<String> prerequisites() {
      return List.of("PA-01");
    }

    public Result run(Inputs in) {
      List<Finding> findings = new ArrayList<>();
      check("HR", in.hr(), in.assessment().asOf(), in.policy().hrMaxAge(), findings);
      check(
          "IDENTITY",
          in.identity(),
          in.assessment().asOf(),
          in.policy().identityMaxAge(),
          findings);
      if (!findings.isEmpty()) {
        return inconclusive(
            findings.size() + " population problem(s)",
            stats("problems", findings.size()),
            findings);
      }
      return new Result(
          TestOutcome.PASS,
          "Both populations valid and fresh",
          stats(
              "hrRecords",
              in.hr().records().size(),
              "identityRecords",
              in.identity().records().size()),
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
                    + " blocking validation issue(s): rows were rejected or conflicting, so the population may be incomplete.",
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

  // PA-03 ---------------------------------------------------------------------------------------

  static final class TerminatedHolders extends Base {
    public String id() {
      return "PA-03";
    }

    public String name() {
      return "No terminated employee holds an enabled privileged account";
    }

    public String description() {
      return "Each enabled privileged account is matched to its HR record by employee reference. A match"
          + " whose employment status is TERMINATED with an end date on or before the assessment date"
          + " is a confirmed discrepancy. One employee may hold several accounts; each is reported.";
    }

    public List<String> requiredInputs() {
      return List.of("hr_snapshot", "identity_snapshot");
    }

    public Result run(Inputs in) {
      Map<String, HrRecord> hr = hrByEmployee(in.hr());
      LocalDate asOf = day(in.assessment().asOf());
      List<Finding> findings = new ArrayList<>();
      List<Entry> entries = new ArrayList<>();
      int checked = 0;
      for (IdentityRecord a : in.identity().records()) {
        if (!a.enabled() || !a.privileged() || a.employeeRef() == null) {
          continue;
        }
        HrRecord h = hr.get(a.employeeRef());
        if (h == null) {
          continue; // PA-04 reports unresolved relationships
        }
        checked++;
        boolean terminated =
            "TERMINATED".equals(h.status()) && h.endDate() != null && !h.endDate().isAfter(asOf);
        boolean assessed = isAssessed(in, a);
        entries.add(
            new Entry(
                id(),
                a.provider(),
                a.accountId(),
                a.employeeRef(),
                terminated ? "TERMINATED_HOLDER" : "OK",
                assessed,
                Map.of("employmentStatus", h.status(), "endDate", String.valueOf(h.endDate()))));
        if (terminated) {
          findings.add(
              finding(
                  "TERMINATED_EMPLOYEE_ACTIVE_PRIVILEGED_ACCOUNT",
                  Classification.CONFIRMED_DISCREPANCY,
                  Severity.CRITICAL,
                  a.provider() + "/" + a.accountId(),
                  "Employee "
                      + a.employeeRef()
                      + " left on "
                      + h.endDate()
                      + " (HR row "
                      + h.row()
                      + ") but account "
                      + a.accountId()
                      + " on "
                      + a.provider()
                      + " is still enabled and privileged (identity row "
                      + a.row()
                      + ")."
                      + (assessed
                          ? " The submitted assessment reviewed this account and did not flag it."
                          : ""),
                  Map.of(
                      "hrRow",
                      h.row(),
                      "identityRow",
                      a.row(),
                      "hrSource",
                      h.sourceRecordId(),
                      "identitySource",
                      a.sourceRecordId())));
        }
      }
      long n = findings.size();
      return new Result(
          n > 0 ? TestOutcome.FAIL : TestOutcome.PASS,
          n > 0
              ? n + " terminated employee(s) with enabled privileged accounts"
              : "No terminated holders among " + checked + " matched privileged account(s)",
          stats("privilegedMatched", checked, "terminatedHolders", n),
          findings,
          entries);
    }
  }

  // PA-04 ---------------------------------------------------------------------------------------

  static final class UnresolvedAccounts extends Base {
    public String id() {
      return "PA-04";
    }

    public String name() {
      return "Every enabled privileged account resolves to a known employee";
    }

    public String description() {
      return "An enabled privileged account with no employee reference, or whose reference is not in the"
          + " HR snapshot, cannot be attributed to a person. It is reported as an unresolved relationship,"
          + " never assumed to be a service account or an employee.";
    }

    public List<String> requiredInputs() {
      return List.of("hr_snapshot", "identity_snapshot");
    }

    public Result run(Inputs in) {
      Map<String, HrRecord> hr = hrByEmployee(in.hr());
      List<Finding> findings = new ArrayList<>();
      List<Entry> entries = new ArrayList<>();
      int privileged = 0;
      for (IdentityRecord a : in.identity().records()) {
        if (!a.enabled() || !a.privileged()) {
          continue;
        }
        privileged++;
        String problem = null;
        if (a.employeeRef() == null) {
          problem = "has no employee reference";
        } else if (!hr.containsKey(a.employeeRef())) {
          problem = "references employee " + a.employeeRef() + ", who is not in the HR snapshot";
        }
        entries.add(
            new Entry(
                id(),
                a.provider(),
                a.accountId(),
                a.employeeRef(),
                problem == null ? "RESOLVED" : "UNRESOLVED",
                isAssessed(in, a),
                Map.of()));
        if (problem != null) {
          findings.add(
              finding(
                  "PRIVILEGED_ACCOUNT_UNRESOLVED",
                  Classification.UNRESOLVED_RELATIONSHIP,
                  Severity.MEDIUM,
                  a.provider() + "/" + a.accountId(),
                  "Enabled privileged account "
                      + a.accountId()
                      + " on "
                      + a.provider()
                      + " "
                      + problem
                      + " (identity row "
                      + a.row()
                      + ").",
                  Map.of("identityRow", a.row(), "identitySource", a.sourceRecordId())));
        }
      }
      return new Result(
          findings.isEmpty() ? TestOutcome.PASS : TestOutcome.FAIL,
          findings.isEmpty()
              ? "All " + privileged + " privileged account(s) resolve to employees"
              : findings.size() + " of " + privileged + " privileged account(s) unresolved",
          stats("privilegedEnabled", privileged, "unresolved", findings.size()),
          findings,
          entries);
    }
  }

  // PA-05 ---------------------------------------------------------------------------------------

  static final class PopulationCompleteness extends Base {
    public String id() {
      return "PA-05";
    }

    public String name() {
      return "The assessment covers the whole independently derived population";
    }

    public String description() {
      return "The set of enabled privileged accounts derived from the identity snapshot is compared with"
          + " the accounts the assessment says it reviewed and with its declared count. Accounts the"
          + " assessment did not review, or a declared count that differs, contradict a completeness claim.";
    }

    public List<String> requiredInputs() {
      return List.of("assessment.accounts", "identity_snapshot");
    }

    public Result run(Inputs in) {
      Set<String> assessed = new TreeSet<>();
      for (AssessedAccount a : in.assessment().accounts()) {
        assessed.add(a.key());
      }
      Set<String> derived = new TreeSet<>();
      List<Finding> findings = new ArrayList<>();
      List<Entry> entries = new ArrayList<>();
      for (IdentityRecord a : in.identity().records()) {
        if (!a.enabled() || !a.privileged()) {
          continue;
        }
        derived.add(a.key());
        boolean covered = assessed.contains(a.key());
        entries.add(
            new Entry(
                id(),
                a.provider(),
                a.accountId(),
                a.employeeRef(),
                covered ? "COVERED" : "NOT_REVIEWED",
                covered,
                Map.of()));
        if (!covered) {
          findings.add(
              finding(
                  "PRIVILEGED_ACCOUNT_NOT_REVIEWED",
                  Classification.CONFIRMED_DISCREPANCY,
                  Severity.HIGH,
                  a.provider() + "/" + a.accountId(),
                  "Enabled privileged account "
                      + a.accountId()
                      + " on "
                      + a.provider()
                      + " exists in the identity source (row "
                      + a.row()
                      + ") but is absent from the assessment.",
                  Map.of("identityRow", a.row())));
        }
      }
      int declared = in.assessment().declaredCount();
      if (declared != derived.size()) {
        findings.add(
            finding(
                "DECLARED_COUNT_MISMATCH",
                Classification.CONFIRMED_DISCREPANCY,
                Severity.MEDIUM,
                "assessment",
                "The assessment declares "
                    + declared
                    + " privileged account(s); the identity"
                    + " snapshot contains "
                    + derived.size()
                    + ".",
                Map.of("declared", declared, "derived", derived.size())));
      }
      return new Result(
          findings.isEmpty() ? TestOutcome.PASS : TestOutcome.FAIL,
          findings.isEmpty()
              ? "Assessment covers all " + derived.size() + " privileged account(s)"
              : findings.size() + " completeness discrepancy(ies)",
          stats(
              "privilegedEnabledCount",
              derived.size(),
              "declaredCount",
              declared,
              "reviewed",
              assessed.size()),
          findings,
          entries);
    }
  }

  // PA-06 ---------------------------------------------------------------------------------------

  static final class AssessedAccountsExist extends Base {
    public String id() {
      return "PA-06";
    }

    public String name() {
      return "Accounts the assessment reviewed exist in the identity source";
    }

    public String description() {
      return "An account named in the assessment that is absent from the identity snapshot is a data"
          + " quality issue (or an assessment error); it is reported, not ignored.";
    }

    public List<String> requiredInputs() {
      return List.of("assessment.accounts", "identity_snapshot");
    }

    public Result run(Inputs in) {
      Map<String, IdentityRecord> byKey = new HashMap<>();
      for (IdentityRecord a : in.identity().records()) {
        byKey.put(a.key(), a);
      }
      List<Finding> findings = new ArrayList<>();
      List<Entry> entries = new ArrayList<>();
      for (AssessedAccount a : in.assessment().accounts()) {
        boolean exists = byKey.containsKey(a.key());
        entries.add(
            new Entry(
                id(),
                a.provider(),
                a.accountId(),
                null,
                exists ? "PRESENT" : "ABSENT",
                true,
                Map.of()));
        if (!exists) {
          findings.add(
              finding(
                  "ASSESSED_ACCOUNT_NOT_IN_SOURCE",
                  Classification.DATA_QUALITY,
                  Severity.LOW,
                  a.provider() + "/" + a.accountId(),
                  "The assessment reviewed account "
                      + a.accountId()
                      + " on "
                      + a.provider()
                      + " but the identity snapshot has no such account.",
                  Map.of()));
        }
      }
      return new Result(
          findings.isEmpty() ? TestOutcome.PASS : TestOutcome.FAIL,
          findings.isEmpty()
              ? "All assessed accounts exist in the identity source"
              : findings.size() + " assessed account(s) not found",
          stats("assessed", in.assessment().accounts().size(), "absent", findings.size()),
          findings,
          entries);
    }
  }

  // ---------------------------------------------------------------------------------------------

  private static Map<String, HrRecord> hrByEmployee(Snapshot<HrRecord> s) {
    Map<String, HrRecord> m = new HashMap<>();
    for (HrRecord h : s.records()) {
      m.put(h.employeeId(), h);
    }
    return m;
  }

  private static boolean isAssessed(Inputs in, IdentityRecord a) {
    for (AssessedAccount x : in.assessment().accounts()) {
      if (x.key().equals(a.key())) {
        return true;
      }
    }
    return false;
  }
}
