package com.continuum.assurance.domain;

import com.continuum.assurance.domain.AssuranceModel.Claim;
import com.continuum.assurance.domain.AssuranceModel.ClaimOutcome;
import com.continuum.assurance.domain.AssuranceModel.ClaimResult;
import com.continuum.assurance.domain.AssuranceModel.Inputs;
import com.continuum.assurance.domain.AssuranceModel.TestOutcome;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The privileged access review family (the AP-2 control). Its claim evaluation is the logic that
 * previously sat inside the shared engine, moved unchanged so that AP-2 results are identical.
 */
public final class PrivilegedAccessReview implements ControlFamily {

  public static final String KEY = PrivilegedAccessTests.FAMILY;

  @Override
  public String key() {
    return KEY;
  }

  @Override
  public String displayName() {
    return "Privileged access review";
  }

  @Override
  public List<String> claimTypes() {
    return List.of(
        "POPULATION_COUNT",
        "POPULATION_COMPLETE",
        "ALL_ACCOUNTS_REVIEWED",
        "NO_TERMINATED_HOLDERS",
        "ALL_ACCOUNTS_MATCHED_TO_EMPLOYEES",
        "EVIDENCE_IS_CURRENT",
        "OTHER");
  }

  @Override
  public List<String> requiredSnapshotKinds() {
    return List.of("HR", "IDENTITY");
  }

  @Override
  public List<ControlTest> tests() {
    return PrivilegedAccessTests.all();
  }

  @Override
  public List<ClaimResult> evaluateClaims(
      Inputs in, Map<String, TestOutcome> outcomes, Map<String, Map<String, Object>> stats) {
    List<ClaimResult> out = new ArrayList<>();
    for (Claim c : in.assessment().claims()) {
      List<String> via;
      ClaimOutcome o;
      switch (c.type()) {
        case "NO_TERMINATED_HOLDERS" -> {
          via = List.of("PA-03");
          o = map(outcomes.get("PA-03"));
        }
        case "ALL_ACCOUNTS_MATCHED_TO_EMPLOYEES" -> {
          via = List.of("PA-04");
          o = map(outcomes.get("PA-04"));
        }
        case "POPULATION_COMPLETE", "ALL_ACCOUNTS_REVIEWED" -> {
          via = List.of("PA-05");
          o = map(outcomes.get("PA-05"));
        }
        case "POPULATION_COUNT" -> {
          via = List.of("PA-05");
          o = map(outcomes.get("PA-05"));
          Object derived = stats.getOrDefault("PA-05", Map.of()).get("privilegedEnabledCount");
          if (outcomes.get("PA-05") != TestOutcome.INCONCLUSIVE
              && c.value() != null
              && derived instanceof Integer d) {
            o = c.value() == d.intValue() ? ClaimOutcome.SUPPORTED : ClaimOutcome.CONTRADICTED;
          }
        }
        case "EVIDENCE_IS_CURRENT" -> {
          via = List.of("PA-01", "PA-02");
          o =
              outcomes.get("PA-01") == TestOutcome.PASS && outcomes.get("PA-02") == TestOutcome.PASS
                  ? ClaimOutcome.SUPPORTED
                  : ClaimOutcome.INDETERMINATE;
        }
        default -> {
          via = List.of();
          o = ClaimOutcome.NOT_TESTABLE;
        }
      }
      out.add(new ClaimResult(c.key(), c.type(), o, via));
    }
    return out;
  }

  private static ClaimOutcome map(TestOutcome t) {
    if (t == null || t == TestOutcome.INCONCLUSIVE) {
      return ClaimOutcome.INDETERMINATE;
    }
    return t == TestOutcome.PASS ? ClaimOutcome.SUPPORTED : ClaimOutcome.CONTRADICTED;
  }
}
