package com.continuum.assurance.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.assurance.domain.AssuranceModel.AssessmentData;
import com.continuum.assurance.domain.AssuranceModel.Claim;
import com.continuum.assurance.domain.AssuranceModel.ClaimOutcome;
import com.continuum.assurance.domain.AssuranceModel.ClaimResult;
import com.continuum.assurance.domain.AssuranceModel.Classification;
import com.continuum.assurance.domain.AssuranceModel.Finding;
import com.continuum.assurance.domain.AssuranceModel.HrRecord;
import com.continuum.assurance.domain.AssuranceModel.Inputs;
import com.continuum.assurance.domain.AssuranceModel.Outcome;
import com.continuum.assurance.domain.AssuranceModel.Policy;
import com.continuum.assurance.domain.AssuranceModel.Severity;
import com.continuum.assurance.domain.AssuranceModel.Snapshot;
import com.continuum.assurance.domain.AssuranceModel.TestOutcome;
import com.continuum.assurance.domain.AssuranceModel.Verdict;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * M1 (ADR-031): the pipeline is family-aware. A minimal second family (a test-only fixture, not a
 * product control) proves that tests, claim evaluation and verdicts work per family through the
 * same shared engine, and that the original family is unchanged.
 */
class ControlFamiliesTest {

  /** A deliberately trivial family: the HR snapshot must hold at least one record. */
  static class FixtureFamily implements ControlFamily {
    static final String KEY = "FIXTURE_HR_NOT_EMPTY";

    @Override
    public String key() {
      return KEY;
    }

    @Override
    public String displayName() {
      return "Fixture";
    }

    @Override
    public List<String> claimTypes() {
      return List.of("HR_PRESENT");
    }

    @Override
    public List<String> requiredSnapshotKinds() {
      return List.of("HR");
    }

    @Override
    public List<ControlTest> tests() {
      return List.of(new HrPresent(1), new HrPresent(2));
    }

    @Override
    public List<ClaimResult> evaluateClaims(
        Inputs in, Map<String, TestOutcome> outcomes, Map<String, Map<String, Object>> stats) {
      return in.assessment().claims().stream()
          .map(
              c ->
                  new ClaimResult(
                      c.key(),
                      c.type(),
                      outcomes.get("FX-01") == TestOutcome.PASS
                          ? ClaimOutcome.SUPPORTED
                          : ClaimOutcome.CONTRADICTED,
                      List.of("FX-01")))
          .toList();
    }
  }

  record HrPresent(int version) implements ControlTest {
    @Override
    public String id() {
      return "FX-01";
    }

    @Override
    public String name() {
      return "HR snapshot is not empty";
    }

    @Override
    public String description() {
      return "Fixture test";
    }

    @Override
    public String family() {
      return FixtureFamily.KEY;
    }

    @Override
    public List<String> requiredInputs() {
      return List.of("HR");
    }

    @Override
    public List<String> prerequisites() {
      return List.of();
    }

    @Override
    public Result run(Inputs in) {
      if (!in.hr().records().isEmpty()) {
        return new Result(TestOutcome.PASS, "HR present", Map.of(), List.of(), List.of());
      }
      Finding f =
          new Finding(
              id(),
              version,
              "HR_EMPTY",
              Classification.CONFIRMED_DISCREPANCY,
              Severity.HIGH,
              "hr",
              "The HR snapshot is empty",
              Map.of());
      return new Result(TestOutcome.FAIL, "HR empty", Map.of(), List.of(f), List.of());
    }
  }

  private static Inputs inputs(List<HrRecord> hr, List<Claim> claims) {
    AssessmentData a =
        new AssessmentData(
            UUID.randomUUID(),
            "00".repeat(32),
            Instant.parse("2026-09-30T00:00:00Z"),
            "PASSED",
            0,
            claims,
            List.of(),
            List.of());
    Instant t = Instant.parse("2026-09-28T00:00:00Z");
    return new Inputs(
        a,
        List.of(),
        new Snapshot<>(UUID.randomUUID(), t, "aa", hr, List.of()),
        new Snapshot<>(UUID.randomUUID(), t, "bb", List.of(), List.of()),
        new Policy(Duration.ofDays(35), Duration.ofDays(35)));
  }

  private static final HrRecord PERSON =
      new HrRecord(2, "E1", "ACTIVE", LocalDate.parse("2020-01-01"), null, "H-2");

  @Test
  void aSecondFamilyRegistersBesideTheFirstAndEachOwnsItsTests() {
    ControlFamilies fam =
        new ControlFamilies(List.of(new PrivilegedAccessReview(), new FixtureFamily()));
    assertThat(fam.keys()).containsExactly(PrivilegedAccessReview.KEY, FixtureFamily.KEY);
    assertThat(fam.registry().latest(PrivilegedAccessReview.KEY))
        .extracting(ControlTest::id)
        .containsExactly("PA-01", "PA-02", "PA-03", "PA-04", "PA-05", "PA-06");
    // Only the newest version of a test runs in a new run; both stay registered for replay.
    assertThat(fam.registry().latest(FixtureFamily.KEY))
        .extracting(t -> t.id() + "@" + t.version())
        .containsExactly("FX-01@2");
    assertThat(fam.registry().find("FX-01", 1)).isPresent();
    assertThat(fam.snapshotKinds()).containsExactly("HR", "IDENTITY");
  }

  @Test
  void theSharedEngineRunsEachFamilyWithItsOwnClaimEvaluation() {
    FixtureFamily fx = new FixtureFamily();
    ControlFamilies fam = new ControlFamilies(List.of(new PrivilegedAccessReview(), fx));
    List<Claim> claims = List.of(new Claim("c1", "HR_PRESENT", "HR exists", null));

    Outcome ok =
        AssuranceEngine.execute(
            fx, fam.registry().latest(fx.key()), inputs(List.of(PERSON), claims));
    assertThat(ok.verdict()).isEqualTo(Verdict.SUPPORTED);
    assertThat(ok.claims())
        .extracting(ClaimResult::outcome)
        .containsExactly(ClaimOutcome.SUPPORTED);

    // The verdict decision table is shared: a confirmed discrepancy is UNSUPPORTED in any family.
    Outcome bad =
        AssuranceEngine.execute(fx, fam.registry().latest(fx.key()), inputs(List.of(), claims));
    assertThat(bad.verdict()).isEqualTo(Verdict.UNSUPPORTED);
    assertThat(bad.claims())
        .extracting(ClaimResult::outcome)
        .containsExactly(ClaimOutcome.CONTRADICTED);
    assertThat(AssuranceEngine.resultHash(ok)).isNotEqualTo(AssuranceEngine.resultHash(bad));
  }

  @Test
  void theOriginalFamilyIsUnchangedByTheAbstraction() {
    ControlFamilies fam = ControlFamilies.standard();
    ControlFamily pa = fam.require(PrivilegedAccessReview.KEY);
    List<Claim> claims = List.of(new Claim("c1", "NO_TERMINATED_HOLDERS", "x", null));
    Inputs in = inputs(List.of(PERSON), claims);
    Outcome viaFamily = AssuranceEngine.execute(pa, fam.registry().latest(pa.key()), in);
    Outcome viaShorthand = AssuranceEngine.execute(fam.registry().latest(pa.key()), in);
    assertThat(AssuranceEngine.resultHash(viaShorthand))
        .isEqualTo(AssuranceEngine.resultHash(viaFamily));
    assertThat(pa.claimTypes()).contains("NO_TERMINATED_HOLDERS", "POPULATION_COUNT");
    assertThat(pa.requiredSnapshotKinds()).containsExactly("HR", "IDENTITY");
  }

  @Test
  void aMiswiredFamilyDoesNotStart() {
    // A test that claims another family than the one that owns it.
    ControlFamily wrong =
        new FixtureFamily() {
          @Override
          public List<ControlTest> tests() {
            return PrivilegedAccessTests.all();
          }
        };
    assertThatThrownBy(() -> new ControlFamilies(List.of(wrong)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("belongs to");
    assertThatThrownBy(
            () ->
                new ControlFamilies(
                    List.of(new PrivilegedAccessReview(), new PrivilegedAccessReview())))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Duplicate control family");
    assertThatThrownBy(() -> ControlFamilies.standard().require("NO_SUCH_FAMILY"))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
