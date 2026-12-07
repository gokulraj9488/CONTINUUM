package com.continuum.assurance.domain;

import com.continuum.assurance.domain.AssuranceModel.ClaimOutcome;
import com.continuum.assurance.domain.AssuranceModel.ClaimResult;
import com.continuum.assurance.domain.AssuranceModel.Classification;
import com.continuum.assurance.domain.AssuranceModel.Entry;
import com.continuum.assurance.domain.AssuranceModel.Finding;
import com.continuum.assurance.domain.AssuranceModel.Inputs;
import com.continuum.assurance.domain.AssuranceModel.Outcome;
import com.continuum.assurance.domain.AssuranceModel.TestOutcome;
import com.continuum.assurance.domain.AssuranceModel.TestResult;
import com.continuum.assurance.domain.AssuranceModel.Verdict;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Runs a fixed list of control tests over immutable inputs and aggregates a verdict. Pure: the same
 * inputs and the same test versions always produce the same {@link Outcome} and the same hash.
 * There is no scoring and no weighting; the verdict is a documented decision table over test
 * outcomes.
 */
public final class AssuranceEngine {

  private AssuranceEngine() {}

  /**
   * Shorthand for the original privileged access review family; the family is taken from the tests
   * (an empty list, or tests of a family that is not registered, use the original family's claim
   * evaluation). New code passes the family explicitly.
   */
  public static Outcome execute(List<ControlTest> tests, Inputs inputs) {
    ControlFamilies standard = ControlFamilies.standard();
    ControlFamily family =
        tests.isEmpty()
            ? standard.require(PrivilegedAccessReview.KEY)
            : standard
                .find(tests.get(0).family())
                .orElse(standard.require(PrivilegedAccessReview.KEY));
    return execute(family, tests, inputs);
  }

  /** Runs {@code tests} of {@code family} and aggregates the family-independent verdict. */
  public static Outcome execute(ControlFamily family, List<ControlTest> tests, Inputs inputs) {
    List<TestResult> results = new ArrayList<>();
    List<Finding> findings = new ArrayList<>();
    List<Entry> entries = new ArrayList<>();
    Map<String, TestOutcome> outcomes = new HashMap<>();
    Map<String, Map<String, Object>> statsById = new HashMap<>();

    for (ControlTest t : tests) {
      String blockedBy = null;
      for (String p : t.prerequisites()) {
        if (outcomes.get(p) != TestOutcome.PASS) {
          blockedBy = p;
          break;
        }
      }
      ControlTest.Result r;
      if (blockedBy != null) {
        r =
            new ControlTest.Result(
                TestOutcome.INCONCLUSIVE,
                "Not run: prerequisite " + blockedBy + " did not pass",
                Map.of("blockedBy", blockedBy),
                List.of(),
                List.of());
      } else {
        try {
          r = t.run(inputs);
        } catch (RuntimeException e) {
          // A defect in a test must never read as a pass; record the class only (no data in
          // logs/results).
          r =
              new ControlTest.Result(
                  TestOutcome.INCONCLUSIVE,
                  "Test failed to execute (" + e.getClass().getSimpleName() + ")",
                  Map.of(),
                  List.of(),
                  List.of());
        }
      }
      outcomes.put(t.id(), r.outcome());
      statsById.put(t.id(), r.stats());
      results.add(new TestResult(t.id(), t.version(), r.outcome(), r.summary(), r.stats()));
      findings.addAll(r.findings());
      entries.addAll(r.entries());
    }

    List<ClaimResult> claims = family.evaluateClaims(inputs, outcomes, statsById);
    List<String> reasons = new ArrayList<>();
    Verdict verdict = aggregate(results, findings, claims, reasons);
    return new Outcome(results, claims, findings, entries, verdict, reasons);
  }

  /** The decision table, in priority order. Documented in docs/AP_2_IMPLEMENTATION_REPORT.md. */
  static Verdict aggregate(
      List<TestResult> tests,
      List<Finding> findings,
      List<ClaimResult> claims,
      List<String> reasons) {
    long contradictions =
        findings.stream()
            .filter(
                f ->
                    f.classification() == Classification.CONFIRMED_DISCREPANCY
                        || f.classification() == Classification.CONTROL_FAILURE)
            .count();
    if (contradictions > 0) {
      reasons.add(contradictions + " confirmed discrepancy(ies) contradict the assessment");
      return Verdict.UNSUPPORTED;
    }
    List<String> inconclusive =
        tests.stream()
            .filter(t -> t.outcome() == TestOutcome.INCONCLUSIVE)
            .map(t -> t.testId())
            .toList();
    if (!inconclusive.isEmpty()) {
      reasons.add("Cannot be determined: " + String.join(", ", inconclusive) + " inconclusive");
      return Verdict.INCONCLUSIVE;
    }
    if (claims.stream().anyMatch(c -> c.outcome() == ClaimOutcome.INDETERMINATE)) {
      reasons.add("At least one claim could not be determined");
      return Verdict.INCONCLUSIVE;
    }
    if (!findings.isEmpty()) {
      reasons.add(
          findings.size() + " finding(s) qualify the conclusion (no confirmed discrepancy)");
      return Verdict.QUALIFIED;
    }
    if (tests.isEmpty() || tests.stream().anyMatch(t -> t.outcome() != TestOutcome.PASS)) {
      reasons.add("Not every test passed");
      return Verdict.INCONCLUSIVE;
    }
    reasons.add(
        "All " + tests.size() + " tests passed over verified evidence and valid populations");
    return Verdict.SUPPORTED;
  }

  // ---------------------------------------------------------------------------------------------

  /**
   * SHA-256 over a canonical rendering of everything the run concluded; equal for equal replays.
   */
  public static String resultHash(Outcome o) {
    StringBuilder sb = new StringBuilder("assurance-result-1|").append(o.verdict()).append('\n');
    for (TestResult t : o.tests()) {
      sb.append("T|")
          .append(t.testId())
          .append('@')
          .append(t.testVersion())
          .append('|')
          .append(t.outcome())
          .append('|')
          .append(canon(t.stats()))
          .append('\n');
    }
    for (ClaimResult c : o.claims()) {
      sb.append("C|").append(c.key()).append('|').append(c.outcome()).append('\n');
    }
    List<String> fs = new ArrayList<>();
    for (Finding f : o.findings()) {
      fs.add(
          "F|"
              + f.testId()
              + '@'
              + f.testVersion()
              + '|'
              + f.type()
              + '|'
              + f.classification()
              + '|'
              + f.severity()
              + '|'
              + f.subjectRef()
              + '|'
              + f.explanation()
              + '|'
              + canon(f.sourceRefs()));
    }
    fs.sort(null);
    fs.forEach(s -> sb.append(s).append('\n'));
    List<String> es = new ArrayList<>();
    for (Entry e : o.entries()) {
      es.add(
          "E|"
              + e.testId()
              + '|'
              + e.provider()
              + '|'
              + e.accountId()
              + '|'
              + e.employeeRef()
              + '|'
              + e.outcome()
              + '|'
              + e.assessed()
              + '|'
              + canon(e.detail()));
    }
    es.sort(null);
    es.forEach(s -> sb.append(s).append('\n'));
    return sha256(sb.toString());
  }

  private static String canon(Map<String, Object> m) {
    return new TreeMap<>(m).toString();
  }

  public static String sha256(String s) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
