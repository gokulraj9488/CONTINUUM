package com.continuum.assurance.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.assurance.domain.AssuranceModel.AssessedAccount;
import com.continuum.assurance.domain.AssuranceModel.AssessmentData;
import com.continuum.assurance.domain.AssuranceModel.Claim;
import com.continuum.assurance.domain.AssuranceModel.ClaimOutcome;
import com.continuum.assurance.domain.AssuranceModel.Classification;
import com.continuum.assurance.domain.AssuranceModel.EvidenceCheck;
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
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * The pure engine: tests, verdict table and determinism. The expected findings below are asserted
 * against data constructed in each test; nothing is hard-coded into the engine.
 */
class AssuranceEngineTest {

  private static final Instant AS_OF = Instant.parse("2026-09-30T00:00:00Z");
  private static final Policy POLICY = new Policy(Duration.ofDays(35), Duration.ofDays(35));
  private static final TestRegistry REGISTRY = TestRegistry.standard();

  private static HrRecord hr(int row, String id, String status, String end) {
    return new HrRecord(
        row,
        id,
        status,
        LocalDate.parse("2020-01-01"),
        end == null ? null : LocalDate.parse(end),
        "H-" + row);
  }

  private static IdentityRecord acct(
      int row, String provider, String id, String ref, boolean on, boolean priv) {
    return new IdentityRecord(row, provider, id, ref, on, priv, "admin", "I-" + row);
  }

  private static AssessedAccount reviewed(String provider, String id) {
    return new AssessedAccount(provider, id, "RETAINED");
  }

  private static EvidenceCheck evidence(String ref, String purpose, String status) {
    return new EvidenceCheck(
        UUID.nameUUIDFromBytes(ref.getBytes()), ref, "ab".repeat(32), purpose, status);
  }

  /** A fully consistent world; each test then breaks exactly one thing. */
  private static Builder clean() {
    return new Builder();
  }

  private static final class Builder {
    List<HrRecord> hr =
        new ArrayList<>(List.of(hr(2, "E1", "ACTIVE", null), hr(3, "E2", "ACTIVE", null)));
    List<IdentityRecord> ids =
        new ArrayList<>(
            List.of(
                acct(2, "aws", "root-e1", "E1", true, true),
                acct(3, "gcp", "owner-e2", "E2", true, true),
                acct(4, "aws", "readonly", "E2", true, false)));
    List<AssessedAccount> reviewed =
        new ArrayList<>(List.of(reviewed("aws", "root-e1"), reviewed("gcp", "owner-e2")));
    int declared = 2;
    List<Claim> claims =
        new ArrayList<>(
            List.of(
                new Claim("c1", "NO_TERMINATED_HOLDERS", "No leavers hold privileged access", null),
                new Claim("c2", "POPULATION_COMPLETE", "All privileged accounts reviewed", null),
                new Claim("c3", "POPULATION_COUNT", "Two privileged accounts", 2L),
                new Claim(
                    "c4", "ALL_ACCOUNTS_MATCHED_TO_EMPLOYEES", "Each maps to an employee", null)));
    List<String> refs = new ArrayList<>(List.of("access-review.pdf.txt"));
    List<EvidenceCheck> evidence =
        new ArrayList<>(
            List.of(
                evidence("access-review.pdf.txt", "ASSESSMENT_EVIDENCE", "VERIFIED"),
                evidence("hr.csv", "HR_SNAPSHOT", "VERIFIED"),
                evidence("idp.csv", "IDENTITY_SNAPSHOT", "VERIFIED")));
    Instant hrAsOf = AS_OF.minus(Duration.ofDays(2));
    Instant idAsOf = AS_OF.minus(Duration.ofDays(2));
    List<Issue> hrIssues = new ArrayList<>();
    List<Issue> idIssues = new ArrayList<>();

    Inputs build() {
      AssessmentData a =
          new AssessmentData(
              UUID.randomUUID(),
              "00".repeat(32),
              AS_OF,
              "PASSED",
              declared,
              claims,
              reviewed,
              refs);
      return new Inputs(
          a,
          evidence,
          new Snapshot<>(UUID.randomUUID(), hrAsOf, "aa", hr, hrIssues),
          new Snapshot<>(UUID.randomUUID(), idAsOf, "bb", ids, idIssues),
          POLICY);
    }
  }

  private static Outcome run(Inputs in) {
    return AssuranceEngine.execute(REGISTRY.latest(), in);
  }

  private static TestOutcome outcomeOf(Outcome o, String id) {
    return o.tests().stream()
        .filter(t -> t.testId().equals(id))
        .findFirst()
        .orElseThrow()
        .outcome();
  }

  @Test
  void aConsistentWorldIsSupportedAndEveryClaimIsSupported() {
    Outcome o = run(clean().build());
    assertThat(o.verdict()).isEqualTo(Verdict.SUPPORTED);
    assertThat(o.findings()).isEmpty();
    assertThat(o.tests()).allMatch(t -> t.outcome() == TestOutcome.PASS);
    assertThat(o.claims()).allMatch(c -> c.outcome() == ClaimOutcome.SUPPORTED);
  }

  @Test
  void aTerminatedEmployeeWithAnEnabledPrivilegedAccountIsFoundFromTheData() {
    Builder b = clean();
    b.hr.set(1, hr(3, "E2", "TERMINATED", "2026-08-15"));
    Outcome o = run(b.build());
    assertThat(o.verdict()).isEqualTo(Verdict.UNSUPPORTED);
    var f = o.findings().stream().filter(x -> x.testId().equals("PA-03")).toList();
    assertThat(f).hasSize(1);
    assertThat(f.get(0).classification()).isEqualTo(Classification.CONFIRMED_DISCREPANCY);
    assertThat(f.get(0).subjectRef()).isEqualTo("gcp/owner-e2");
    assertThat(f.get(0).explanation()).contains("E2").contains("2026-08-15").contains("owner-e2");
    assertThat(
            o.claims().stream()
                .filter(c -> c.key().equals("c1"))
                .findFirst()
                .orElseThrow()
                .outcome())
        .isEqualTo(ClaimOutcome.CONTRADICTED);
  }

  @Test
  void oneEmployeeWithSeveralAccountsReportsEachAccount() {
    Builder b = clean();
    b.hr.set(0, hr(2, "E1", "TERMINATED", "2026-09-01"));
    b.ids.add(acct(5, "azure", "root-e1", "E1", true, true));
    b.reviewed.add(reviewed("azure", "root-e1"));
    b.declared = 3;
    Outcome o = run(b.build());
    assertThat(
            o.findings().stream().filter(x -> x.testId().equals("PA-03")).map(x -> x.subjectRef()))
        .containsExactlyInAnyOrder("aws/root-e1", "azure/root-e1");
  }

  @Test
  void aDisabledOrNonPrivilegedAccountOfALeaverIsNotAFinding() {
    Builder b = clean();
    b.hr.set(1, hr(3, "E2", "TERMINATED", "2026-08-15"));
    b.ids.set(1, acct(3, "gcp", "owner-e2", "E2", false, true)); // disabled
    b.reviewed.remove(1);
    b.declared = 1;
    b.claims.set(2, new Claim("c3", "POPULATION_COUNT", "One privileged account", 1L));
    Outcome o = run(b.build());
    assertThat(o.verdict()).isEqualTo(Verdict.SUPPORTED);
  }

  @Test
  void aFutureEndDateIsNotYetATermination() {
    Builder b = clean();
    b.hr.set(1, hr(3, "E2", "TERMINATED", "2026-12-31"));
    assertThat(run(b.build()).verdict()).isEqualTo(Verdict.SUPPORTED);
  }

  @Test
  void anUnmatchedPrivilegedAccountQualifiesAndIsNeverAssumedToBeAServiceAccount() {
    Builder b = clean();
    b.ids.add(acct(5, "aws", "mystery", null, true, true));
    b.reviewed.add(reviewed("aws", "mystery"));
    b.declared = 3;
    b.claims.set(2, new Claim("c3", "POPULATION_COUNT", "Three privileged accounts", 3L));
    Outcome o = run(b.build());
    assertThat(o.verdict()).isEqualTo(Verdict.QUALIFIED);
    var f = o.findings().get(0);
    assertThat(f.classification()).isEqualTo(Classification.UNRESOLVED_RELATIONSHIP);
    assertThat(f.explanation()).contains("no employee reference");
  }

  @Test
  void aReferenceToAnEmployeeAbsentFromHrIsUnresolved() {
    Builder b = clean();
    b.ids.set(0, acct(2, "aws", "root-e1", "E404", true, true));
    Outcome o = run(b.build());
    assertThat(o.findings())
        .singleElement()
        .satisfies(
            f -> {
              assertThat(f.classification()).isEqualTo(Classification.UNRESOLVED_RELATIONSHIP);
              assertThat(f.explanation()).contains("E404").contains("not in the HR snapshot");
            });
    assertThat(o.verdict()).isEqualTo(Verdict.QUALIFIED);
  }

  @Test
  void aPrivilegedAccountMissingFromTheAssessmentContradictsCompleteness() {
    Builder b = clean();
    b.ids.add(acct(5, "aws", "forgotten", "E1", true, true));
    Outcome o = run(b.build());
    assertThat(o.verdict()).isEqualTo(Verdict.UNSUPPORTED);
    assertThat(o.findings().stream().map(f -> f.type()))
        .contains("PRIVILEGED_ACCOUNT_NOT_REVIEWED", "DECLARED_COUNT_MISMATCH");
  }

  @Test
  void aWrongPopulationCountClaimIsContradicted() {
    Builder b = clean();
    b.claims.set(2, new Claim("c3", "POPULATION_COUNT", "Five privileged accounts", 5L));
    Outcome o = run(b.build());
    assertThat(
            o.claims().stream()
                .filter(c -> c.key().equals("c3"))
                .findFirst()
                .orElseThrow()
                .outcome())
        .isEqualTo(ClaimOutcome.CONTRADICTED);
  }

  @Test
  void anAssessedAccountThatDoesNotExistIsADataQualityFinding() {
    Builder b = clean();
    b.reviewed.add(reviewed("aws", "ghost"));
    Outcome o = run(b.build());
    assertThat(o.findings())
        .singleElement()
        .satisfies(
            f -> {
              assertThat(f.testId()).isEqualTo("PA-06");
              assertThat(f.classification()).isEqualTo(Classification.DATA_QUALITY);
            });
    assertThat(o.verdict()).isEqualTo(Verdict.QUALIFIED);
  }

  @Test
  void missingCorruptOrDeletedEvidenceIsNeverSupported() {
    for (String status : List.of("TAMPERED", "UNREADABLE", "PURGED")) {
      Builder b = clean();
      b.evidence.set(0, evidence("access-review.pdf.txt", "ASSESSMENT_EVIDENCE", status));
      Outcome o = run(b.build());
      assertThat(o.verdict()).as(status).isEqualTo(Verdict.INCONCLUSIVE);
      assertThat(o.findings().get(0).classification())
          .isEqualTo(Classification.EVIDENCE_LIMITATION);
      // Downstream tests do not pretend to have run on untrusted inputs.
      assertThat(outcomeOf(o, "PA-03")).isEqualTo(TestOutcome.INCONCLUSIVE);
    }
  }

  @Test
  void anAssessmentCitingNoEvidenceIsInconclusive() {
    Builder b = clean();
    b.refs.clear();
    b.evidence.remove(0);
    assertThat(run(b.build()).verdict()).isEqualTo(Verdict.INCONCLUSIVE);
  }

  @Test
  void aCitedReferenceWithNoStoredEvidenceIsInconclusive() {
    Builder b = clean();
    b.refs.add("never-uploaded.txt");
    Outcome o = run(b.build());
    assertThat(o.verdict()).isEqualTo(Verdict.INCONCLUSIVE);
    assertThat(o.findings()).anyMatch(f -> f.type().equals("EVIDENCE_UNRESOLVED"));
  }

  @Test
  void staleOrRejectedOrEmptyPopulationsAreInconclusive() {
    Builder stale = clean();
    stale.idAsOf = AS_OF.minus(Duration.ofDays(90));
    assertThat(run(stale.build()).verdict()).isEqualTo(Verdict.INCONCLUSIVE);
    assertThat(run(stale.build()).findings()).anyMatch(f -> f.type().equals("SNAPSHOT_STALE"));

    Builder rejected = clean();
    rejected.hrIssues.add(new Issue(7, "INVALID_DATE", "bad", true));
    Outcome o = run(rejected.build());
    assertThat(o.verdict()).isEqualTo(Verdict.INCONCLUSIVE);
    assertThat(o.findings()).anyMatch(f -> f.type().equals("SNAPSHOT_REJECTED_ROWS"));

    Builder empty = clean();
    empty.hr.clear();
    assertThat(run(empty.build()).findings()).anyMatch(f -> f.type().equals("SNAPSHOT_EMPTY"));
  }

  @Test
  void noContradictionIsAssertedWhileTheEvidenceItRestsOnIsUntrusted() {
    // The leaver is in the data, but evidence integrity (PA-01) is a prerequisite of every
    // reconciliation test. CONTINUUM does not assert a discrepancy from inputs it cannot vouch for;
    // it reports that the matter cannot be determined.
    Builder b = clean();
    b.hr.set(1, hr(3, "E2", "TERMINATED", "2026-08-15"));
    b.evidence.set(0, evidence("access-review.pdf.txt", "ASSESSMENT_EVIDENCE", "TAMPERED"));
    Outcome o = run(b.build());
    // PA-03 is blocked by the evidence prerequisite, so no contradiction is asserted from untrusted
    // data.
    assertThat(o.verdict()).isEqualTo(Verdict.INCONCLUSIVE);
  }

  @Test
  void theSameInputsGiveTheSameResultHashRegardlessOfRecordOrder() {
    Builder a = clean();
    a.hr.set(1, hr(3, "E2", "TERMINATED", "2026-08-15"));
    Builder b = clean();
    b.hr.set(1, hr(3, "E2", "TERMINATED", "2026-08-15"));
    Collections.reverse(b.ids);
    Collections.reverse(b.reviewed);
    String h1 = AssuranceEngine.resultHash(run(a.build()));
    String h2 = AssuranceEngine.resultHash(run(a.build()));
    String h3 = AssuranceEngine.resultHash(run(b.build()));
    assertThat(h1).isEqualTo(h2).hasSize(64);
    assertThat(h3).as("record order must not change the conclusion").isEqualTo(h1);
  }

  @Test
  void aDifferentInputGivesADifferentHash() {
    Builder a = clean();
    Builder b = clean();
    b.hr.set(1, hr(3, "E2", "TERMINATED", "2026-08-15"));
    assertThat(AssuranceEngine.resultHash(run(a.build())))
        .isNotEqualTo(AssuranceEngine.resultHash(run(b.build())));
  }

  @Test
  void aTestThatThrowsIsInconclusiveAndNeverAPass() {
    ControlTest broken =
        new ControlTest() {
          public String id() {
            return "PA-99";
          }

          public int version() {
            return 1;
          }

          public String name() {
            return "broken";
          }

          public String description() {
            return "always throws";
          }

          public String family() {
            return "X";
          }

          public List<String> requiredInputs() {
            return List.of();
          }

          public List<String> prerequisites() {
            return List.of();
          }

          public Result run(Inputs inputs) {
            throw new IllegalStateException("boom: secret-account-name");
          }
        };
    Outcome o = AssuranceEngine.execute(List.of(broken), clean().build());
    assertThat(o.verdict()).isEqualTo(Verdict.INCONCLUSIVE);
    assertThat(o.tests().get(0).summary())
        .contains("IllegalStateException")
        .doesNotContain("secret-account-name");
  }

  @Test
  void theRegistryKeepsOldVersionsAddressableAndRejectsDuplicates() {
    assertThat(REGISTRY.find("PA-03", 1)).isPresent();
    assertThat(REGISTRY.find("PA-03", 2)).isEmpty();
    assertThat(REGISTRY.latest())
        .extracting(ControlTest::id)
        .containsExactly("PA-01", "PA-02", "PA-03", "PA-04", "PA-05", "PA-06");
    org.assertj.core.api.Assertions.assertThatThrownBy(
            () -> new TestRegistry(List.of(REGISTRY.all().get(0), REGISTRY.all().get(0))))
        .isInstanceOf(IllegalStateException.class);
  }
}
