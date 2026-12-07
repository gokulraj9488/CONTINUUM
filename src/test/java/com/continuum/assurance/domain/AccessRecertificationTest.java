package com.continuum.assurance.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.assurance.domain.AssuranceModel.AssessmentData;
import com.continuum.assurance.domain.AssuranceModel.Claim;
import com.continuum.assurance.domain.AssuranceModel.ClaimOutcome;
import com.continuum.assurance.domain.AssuranceModel.Classification;
import com.continuum.assurance.domain.AssuranceModel.DecisionRecord;
import com.continuum.assurance.domain.AssuranceModel.EvidenceCheck;
import com.continuum.assurance.domain.AssuranceModel.Finding;
import com.continuum.assurance.domain.AssuranceModel.HrRecord;
import com.continuum.assurance.domain.AssuranceModel.IdentityRecord;
import com.continuum.assurance.domain.AssuranceModel.Inputs;
import com.continuum.assurance.domain.AssuranceModel.Issue;
import com.continuum.assurance.domain.AssuranceModel.Outcome;
import com.continuum.assurance.domain.AssuranceModel.Policy;
import com.continuum.assurance.domain.AssuranceModel.Snapshot;
import com.continuum.assurance.domain.AssuranceModel.TestOutcome;
import com.continuum.assurance.domain.AssuranceModel.Verdict;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * AR-01..AR-07 (user access recertification). Each test starts from a fully consistent campaign and
 * breaks exactly one thing; the expected finding is derived from the data built here.
 */
class AccessRecertificationTest {

  private static final Instant AS_OF = Instant.parse("2026-12-01T00:00:00Z");
  private static final Policy POLICY = new Policy(Duration.ofDays(35), Duration.ofDays(35));
  private static final ControlFamilies FAMILIES = ControlFamilies.standard();
  private static final ControlFamily FAMILY = FAMILIES.require(UserAccessRecertification.KEY);

  private static Instant at(String date) {
    return Instant.parse(date + "T10:00:00Z");
  }

  private static HrRecord hr(int row, String id, String status, String end) {
    return new HrRecord(
        row,
        id,
        status,
        LocalDate.parse("2019-01-01"),
        end == null ? null : LocalDate.parse(end),
        "H" + row);
  }

  private static IdentityRecord acct(int row, String id, String holder, boolean on) {
    return new IdentityRecord(row, "okta", id, holder, on, false, "User", "I" + row);
  }

  private static DecisionRecord dec(
      int row, String acct, String reviewer, String what, String date) {
    return new DecisionRecord(row, "Q4", "okta", acct, reviewer, what, at(date), "D" + row);
  }

  /**
   * A clean campaign: three accounts, one revoked and disabled, reviewers independent and on time.
   */
  private static final class World {
    List<HrRecord> hr =
        new ArrayList<>(
            List.of(
                hr(2, "ANN", "ACTIVE", null),
                hr(3, "BOB", "ACTIVE", null),
                hr(4, "MEL", "ACTIVE", null),
                hr(5, "BOSS", "ACTIVE", null)));
    List<IdentityRecord> ids =
        new ArrayList<>(
            List.of(
                acct(2, "ann", "ANN", true),
                acct(3, "bob", "BOB", false),
                acct(4, "mel", "MEL", true)));
    List<DecisionRecord> decisions =
        new ArrayList<>(
            List.of(
                dec(2, "ann", "MEL", "CERTIFY", "2026-11-15"),
                dec(3, "bob", "MEL", "REVOKE", "2026-11-15"),
                dec(4, "mel", "BOSS", "CERTIFY", "2026-11-15")));
    int declared = 3;
    Map<String, Object> campaign =
        Map.of("ref", "Q4", "system", "okta", "startDate", "2026-11-01", "dueDate", "2026-11-30");
    List<EvidenceCheck> evidence =
        new ArrayList<>(
            List.of(
                new EvidenceCheck(
                    UUID.randomUUID(),
                    "signoff",
                    "ab".repeat(32),
                    "ASSESSMENT_EVIDENCE",
                    "VERIFIED")));
    List<Issue> decisionIssues = new ArrayList<>();
    Instant decisionAsOf = AS_OF.minus(Duration.ofDays(2));

    Inputs build() {
      List<Claim> claims =
          List.of(
              new Claim("c1", "ALL_ACCOUNTS_REVIEWED", "all reviewed", null),
              new Claim("c2", "NO_LEAVER_CERTIFIED", "no leaver", null),
              new Claim("c3", "REVOCATIONS_EXECUTED", "revocations done", null),
              new Claim("c4", "REVIEWERS_INDEPENDENT", "independent", null),
              new Claim("c5", "COMPLETED_ON_TIME", "on time", null));
      AssessmentData a =
          new AssessmentData(
              UUID.randomUUID(),
              "00".repeat(32),
              AS_OF,
              "PASSED",
              declared,
              claims,
              List.of(),
              List.of("signoff"),
              campaign);
      Instant t = AS_OF.minus(Duration.ofDays(2));
      return new Inputs(
          a,
          evidence,
          new Snapshot<>(UUID.randomUUID(), t, "aa", hr, List.of()),
          new Snapshot<>(UUID.randomUUID(), t, "bb", ids, List.of()),
          POLICY,
          new Snapshot<>(UUID.randomUUID(), decisionAsOf, "cc", decisions, decisionIssues));
    }
  }

  private static Outcome run(Inputs in) {
    return AssuranceEngine.execute(FAMILY, FAMILIES.registry().latest(FAMILY.key()), in);
  }

  private static TestOutcome outcomeOf(Outcome o, String id) {
    return o.tests().stream()
        .filter(t -> t.testId().equals(id))
        .findFirst()
        .orElseThrow()
        .outcome();
  }

  private static List<Finding> findingsOf(Outcome o, String id) {
    return o.findings().stream().filter(f -> f.testId().equals(id)).toList();
  }

  @Test
  void aCleanCampaignIsSupportedAndEveryClaimIsSupported() {
    Outcome o = run(new World().build());
    assertThat(o.verdict()).isEqualTo(Verdict.SUPPORTED);
    assertThat(o.findings()).isEmpty();
    assertThat(o.tests())
        .hasSize(7)
        .allSatisfy(t -> assertThat(t.outcome()).isEqualTo(TestOutcome.PASS));
    assertThat(o.claims())
        .allSatisfy(c -> assertThat(c.outcome()).isEqualTo(ClaimOutcome.SUPPORTED));
  }

  @Test
  void ar01UnverifiedEvidenceIsInconclusiveNeverAPass() {
    World w = new World();
    w.evidence.set(
        0,
        new EvidenceCheck(
            UUID.randomUUID(), "signoff", "ab".repeat(32), "ASSESSMENT_EVIDENCE", "HASH_MISMATCH"));
    Outcome o = run(w.build());
    assertThat(outcomeOf(o, "AR-01")).isEqualTo(TestOutcome.INCONCLUSIVE);
    assertThat(o.verdict()).isEqualTo(Verdict.INCONCLUSIVE);
    // Later tests are not run on unproven evidence.
    assertThat(outcomeOf(o, "AR-03")).isEqualTo(TestOutcome.INCONCLUSIVE);
  }

  @Test
  void ar02StaleMissingOrMixedInputsAreInconclusive() {
    World stale = new World();
    stale.decisionAsOf = AS_OF.minus(Duration.ofDays(90));
    assertThat(findingsOf(run(stale.build()), "AR-02"))
        .extracting(Finding::type)
        .contains("SNAPSHOT_STALE");

    World mixed = new World();
    mixed.decisions.add(
        new DecisionRecord(
            5, "OTHER-CAMPAIGN", "okta", "ann", "MEL", "CERTIFY", at("2026-11-15"), "D5"));
    Outcome o = run(mixed.build());
    assertThat(findingsOf(o, "AR-02")).extracting(Finding::type).contains("DECISION_OUT_OF_SCOPE");
    assertThat(o.verdict()).isEqualTo(Verdict.INCONCLUSIVE);

    World none = new World();
    none.campaign = Map.of("ref", "Q4");
    assertThat(findingsOf(run(none.build()), "AR-02"))
        .extracting(Finding::type)
        .contains("CAMPAIGN_INVALID");

    World blocked = new World();
    blocked.decisionIssues.add(new Issue(7, "INVALID_VALUE", "bad", true));
    assertThat(findingsOf(run(blocked.build()), "AR-02"))
        .extracting(Finding::type)
        .contains("SNAPSHOT_REJECTED_ROWS");
  }

  @Test
  void ar03MissingDecisionAndScopeMismatchAreConfirmedDiscrepancies() {
    World w = new World();
    w.ids.add(acct(5, "zed", "BOB", true)); // enabled, no decision
    Outcome o = run(w.build());
    List<Finding> f = findingsOf(o, "AR-03");
    assertThat(f)
        .extracting(Finding::type)
        .containsExactlyInAnyOrder("MISSING_DECISION", "SCOPE_COUNT_MISMATCH");
    assertThat(f)
        .allSatisfy(
            x -> assertThat(x.classification()).isEqualTo(Classification.CONFIRMED_DISCREPANCY));
    assertThat(o.verdict()).isEqualTo(Verdict.UNSUPPORTED);
    assertThat(o.entries()).anySatisfy(e -> assertThat(e.outcome()).isEqualTo("MISSING_DECISION"));
  }

  @Test
  void ar03ADisabledAccountWithoutDecisionNeedsNoReviewAndUnknownAccountsAreUnresolved() {
    World w = new World();
    w.ids.add(acct(5, "gone", "BOB", false));
    assertThat(findingsOf(run(w.build()), "AR-03")).isEmpty();

    World u = new World();
    u.decisions.add(dec(5, "ghost", "MEL", "CERTIFY", "2026-11-15"));
    List<Finding> f = findingsOf(run(u.build()), "AR-03");
    assertThat(f).extracting(Finding::type).contains("DECISION_FOR_UNKNOWN_ACCOUNT");
    assertThat(f)
        .filteredOn(x -> x.type().equals("DECISION_FOR_UNKNOWN_ACCOUNT"))
        .allSatisfy(
            x -> assertThat(x.classification()).isEqualTo(Classification.UNRESOLVED_RELATIONSHIP));
  }

  @Test
  void ar04ARevokedButStillEnabledAccountIsAControlFailure() {
    World w = new World();
    w.ids.set(1, acct(3, "bob", "BOB", true));
    Outcome o = run(w.build());
    assertThat(findingsOf(o, "AR-04"))
        .singleElement()
        .satisfies(
            f -> {
              assertThat(f.type()).isEqualTo("REVOCATION_NOT_EXECUTED");
              assertThat(f.classification()).isEqualTo(Classification.CONTROL_FAILURE);
              assertThat(f.sourceRefs())
                  .containsKeys(
                      "decisionSnapshotId", "identitySnapshotId", "decisionSourceRecordId");
            });
    assertThat(o.verdict()).isEqualTo(Verdict.UNSUPPORTED);
    assertThat(
            o.claims().stream()
                .filter(c -> c.type().equals("REVOCATIONS_EXECUTED"))
                .findFirst()
                .orElseThrow()
                .outcome())
        .isEqualTo(ClaimOutcome.CONTRADICTED);
  }

  @Test
  void ar05SelfReviewAndLeaverReviewersAreControlFailuresUnknownReviewersAreUnresolved() {
    World self = new World();
    self.decisions.set(2, dec(4, "mel", "MEL", "CERTIFY", "2026-11-15"));
    assertThat(findingsOf(run(self.build()), "AR-05"))
        .extracting(Finding::type)
        .containsExactly("SELF_REVIEW");

    World left = new World();
    left.hr.set(0, hr(2, "ANN", "ACTIVE", null));
    left.hr.add(hr(6, "OLD", "TERMINATED", "2026-10-01"));
    left.decisions.set(0, dec(2, "ann", "OLD", "CERTIFY", "2026-11-15"));
    assertThat(findingsOf(run(left.build()), "AR-05"))
        .extracting(Finding::type)
        .containsExactly("REVIEWER_WAS_LEAVER");

    World unknown = new World();
    unknown.decisions.set(0, dec(2, "ann", "NOBODY", "CERTIFY", "2026-11-15"));
    List<Finding> f = findingsOf(run(unknown.build()), "AR-05");
    assertThat(f)
        .singleElement()
        .satisfies(
            x -> assertThat(x.classification()).isEqualTo(Classification.UNRESOLVED_RELATIONSHIP));
    assertThat(run(unknown.build()).verdict()).isEqualTo(Verdict.QUALIFIED);

    // A reviewer who left after the decision was still employed at the time.
    World later = new World();
    later.hr.add(hr(6, "LATE", "TERMINATED", "2026-11-20"));
    later.decisions.set(0, dec(2, "ann", "LATE", "CERTIFY", "2026-11-15"));
    assertThat(findingsOf(run(later.build()), "AR-05")).isEmpty();
  }

  @Test
  void ar06CertifyingALeaversAccountIsAConfirmedDiscrepancyButAfterTheDecisionIsNot() {
    World w = new World();
    w.hr.set(0, hr(2, "ANN", "TERMINATED", "2026-11-01"));
    Outcome o = run(w.build());
    assertThat(findingsOf(o, "AR-06"))
        .singleElement()
        .satisfies(
            f -> {
              assertThat(f.type()).isEqualTo("LEAVER_CERTIFIED");
              assertThat(f.classification()).isEqualTo(Classification.CONFIRMED_DISCREPANCY);
              assertThat(f.sourceRefs()).containsKeys("hrSnapshotId", "hrSourceRecordId");
            });
    assertThat(o.verdict()).isEqualTo(Verdict.UNSUPPORTED);

    World after = new World();
    after.hr.set(0, hr(2, "ANN", "TERMINATED", "2026-11-20"));
    assertThat(findingsOf(run(after.build()), "AR-06")).isEmpty();

    World noDate = new World();
    noDate.hr.set(0, hr(2, "ANN", "TERMINATED", null));
    assertThat(findingsOf(run(noDate.build()), "AR-06"))
        .extracting(Finding::type)
        .containsExactly("LEAVER_CERTIFIED");

    World noHolder = new World();
    noHolder.ids.set(0, acct(2, "ann", null, true));
    assertThat(findingsOf(run(noHolder.build()), "AR-06"))
        .extracting(Finding::type)
        .containsExactly("ACCOUNT_HAS_NO_HOLDER");
  }

  @Test
  void ar07LateDecisionsOnlyQualifyAndAreNotAContradiction() {
    World w = new World();
    w.decisions.set(0, dec(2, "ann", "MEL", "CERTIFY", "2026-12-03"));
    w.decisionAsOf = AS_OF; // keep it fresh
    Outcome o = run(w.build());
    assertThat(findingsOf(o, "AR-07"))
        .singleElement()
        .satisfies(
            f -> {
              assertThat(f.type()).isEqualTo("DECISION_LATE");
              assertThat(f.classification()).isEqualTo(Classification.PROCESS_DEVIATION);
            });
    assertThat(o.verdict()).isEqualTo(Verdict.QUALIFIED);

    World early = new World();
    early.decisions.set(0, dec(2, "ann", "MEL", "CERTIFY", "2026-10-15"));
    assertThat(findingsOf(run(early.build()), "AR-07"))
        .extracting(Finding::type)
        .containsExactly("DECISION_BEFORE_START");
  }

  @Test
  void theSameInputsAlwaysGiveTheSameResultHash() {
    Inputs in = new World().build();
    assertThat(AssuranceEngine.resultHash(run(in))).isEqualTo(AssuranceEngine.resultHash(run(in)));
    World w = new World();
    w.ids.set(1, acct(3, "bob", "BOB", true));
    assertThat(AssuranceEngine.resultHash(run(w.build())))
        .isNotEqualTo(AssuranceEngine.resultHash(run(in)));
  }

  @Test
  void bothFamiliesRegisterWithTheirOwnTestsAndClaims() {
    assertThat(FAMILIES.keys())
        .containsExactly("PRIVILEGED_ACCESS_REVIEW", "USER_ACCESS_RECERTIFICATION");
    assertThat(FAMILIES.registry().latest(FAMILY.key()))
        .extracting(ControlTest::id)
        .containsExactly("AR-01", "AR-02", "AR-03", "AR-04", "AR-05", "AR-06", "AR-07");
    assertThat(FAMILIES.snapshotKinds()).containsExactly("HR", "IDENTITY", "REVIEW_DECISION");
    assertThat(FAMILY.claimTypes()).doesNotContain("POPULATION_COUNT", "NO_TERMINATED_HOLDERS");
  }
}
