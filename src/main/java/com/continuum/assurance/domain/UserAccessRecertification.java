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
 * User access recertification (AP-3 M2, ADR-031): periodically an accountable reviewer certifies or
 * revokes each user's access to a system, and revocations must then actually happen. CONTINUUM
 * tests the review process independently of the assessment's own conclusion. It evaluates the
 * reviewer decisions, not the privileged population, and does not duplicate privileged access
 * review.
 */
public final class UserAccessRecertification implements ControlFamily {

  public static final String KEY = AccessRecertificationTests.FAMILY;

  @Override
  public String key() {
    return KEY;
  }

  @Override
  public String displayName() {
    return "User access recertification";
  }

  @Override
  public List<String> claimTypes() {
    return List.of(
        "ALL_ACCOUNTS_REVIEWED",
        "NO_LEAVER_CERTIFIED",
        "REVOCATIONS_EXECUTED",
        "REVIEWERS_INDEPENDENT",
        "COMPLETED_ON_TIME",
        "EVIDENCE_IS_CURRENT",
        "OTHER");
  }

  @Override
  public List<String> requiredSnapshotKinds() {
    return List.of("HR", "IDENTITY", "REVIEW_DECISION");
  }

  @Override
  public List<ControlTest> tests() {
    return AccessRecertificationTests.all();
  }

  @Override
  public List<ClaimResult> evaluateClaims(
      Inputs in, Map<String, TestOutcome> outcomes, Map<String, Map<String, Object>> stats) {
    List<ClaimResult> out = new ArrayList<>();
    for (Claim c : in.assessment().claims()) {
      List<String> via;
      ClaimOutcome o;
      switch (c.type()) {
        case "ALL_ACCOUNTS_REVIEWED" -> {
          via = List.of("AR-03");
          o = map(outcomes.get("AR-03"));
        }
        case "REVOCATIONS_EXECUTED" -> {
          via = List.of("AR-04");
          o = map(outcomes.get("AR-04"));
        }
        case "REVIEWERS_INDEPENDENT" -> {
          via = List.of("AR-05");
          o = map(outcomes.get("AR-05"));
        }
        case "NO_LEAVER_CERTIFIED" -> {
          via = List.of("AR-06");
          o = map(outcomes.get("AR-06"));
        }
        case "COMPLETED_ON_TIME" -> {
          via = List.of("AR-07");
          o = map(outcomes.get("AR-07"));
        }
        case "EVIDENCE_IS_CURRENT" -> {
          via = List.of("AR-01", "AR-02");
          o =
              outcomes.get("AR-01") == TestOutcome.PASS && outcomes.get("AR-02") == TestOutcome.PASS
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
