package com.continuum.assurance.domain;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.assurance.domain.AssuranceModel.HrRecord;
import com.continuum.assurance.domain.RunCurrency.EvidenceStatus;
import com.continuum.assurance.domain.RunCurrency.Facts;
import com.continuum.assurance.domain.RunCurrency.OrgChange;
import com.continuum.assurance.domain.RunCurrency.Reason;
import com.continuum.assurance.domain.RunCurrency.SnapshotRef;
import com.continuum.assurance.domain.RunCurrency.State;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class RunCurrencyTest {

  private static final Instant T0 = Instant.parse("2026-01-01T00:00:00Z");
  private static final UUID S1 = UUID.randomUUID();
  private static final UUID S2 = UUID.randomUUID();
  private static final UUID E1 = UUID.randomUUID();

  private static Facts facts(
      SnapshotRef latestHr, String evidenceNow, int latestTest, OrgChange org, boolean erased) {
    return new Facts(
        Map.of("HR", new SnapshotRef(S1, T0, 3)),
        Map.of("HR", latestHr),
        List.of(new EvidenceStatus(E1, "signoff", "VERIFIED", evidenceNow)),
        Map.of("PA-01", 1),
        Map.of("PA-01", latestTest),
        org,
        erased);
  }

  private static final SnapshotRef SAME = new SnapshotRef(S1, T0, 3);

  @Test
  void nothingChangedMeansCurrent() {
    var r = RunCurrency.evaluate(facts(SAME, "VERIFIED", 1, null, false));
    assertThat(r.state()).isEqualTo(State.CURRENT);
    assertThat(r.reasons()).isEmpty();
    assertThat(r.reassessable()).isTrue();
  }

  @Test
  void aNewerSnapshotWithRowsIsStaleButAnEmptyOrOlderOneIsNot() {
    var newer = new SnapshotRef(S2, T0.plusSeconds(60), 3);
    assertThat(RunCurrency.evaluate(facts(newer, "VERIFIED", 1, null, false)).reasons())
        .extracting(f -> f.reason())
        .containsExactly(Reason.NEWER_SNAPSHOT);
    assertThat(
            RunCurrency.evaluate(
                    facts(new SnapshotRef(S2, T0.plusSeconds(60), 0), "VERIFIED", 1, null, false))
                .state())
        .isEqualTo(State.CURRENT);
    assertThat(
            RunCurrency.evaluate(
                    facts(new SnapshotRef(S2, T0.minusSeconds(60), 3), "VERIFIED", 1, null, false))
                .state())
        .isEqualTo(State.CURRENT);
  }

  @Test
  void changedEvidenceNewerTestVersionAndOrgChangeEachGiveTheirOwnReason() {
    var r = RunCurrency.evaluate(facts(SAME, "TAMPERED", 2, new OrgChange(1, 0, 2, 0), false));
    assertThat(r.state()).isEqualTo(State.STALE);
    assertThat(r.reasons())
        .extracting(f -> f.reason())
        .containsExactly(Reason.EVIDENCE_CHANGED, Reason.NEWER_TEST_VERSION, Reason.ORG_CHANGE);
    assertThat(r.reassessable()).isTrue();
  }

  @Test
  void deletedEvidenceOrErasureMeansItCannotBeRepeatedOnItsOriginalInputs() {
    assertThat(RunCurrency.evaluate(facts(SAME, "PURGED", 1, null, false)).reassessable())
        .isFalse();
    var erased = RunCurrency.evaluate(facts(SAME, "VERIFIED", 1, null, true));
    assertThat(erased.reassessable()).isFalse();
    assertThat(erased.explanation()).anyMatch(s -> s.contains("erased"));
  }

  @Test
  void organisationDifferencesAreCountedByEmployee() {
    var before =
        List.of(
            new HrRecord(1, "A", "ACTIVE", LocalDate.of(2020, 1, 1), null, "r1"),
            new HrRecord(2, "B", "ACTIVE", LocalDate.of(2020, 1, 1), null, "r2"),
            new HrRecord(3, "C", "ACTIVE", LocalDate.of(2020, 1, 1), null, "r3"));
    var after =
        List.of(
            new HrRecord(
                1, "A", "TERMINATED", LocalDate.of(2020, 1, 1), LocalDate.of(2026, 1, 1), "r1"),
            new HrRecord(2, "B", "ACTIVE", LocalDate.of(2021, 1, 1), null, "r2"),
            new HrRecord(4, "D", "ACTIVE", LocalDate.of(2024, 1, 1), null, "r4"));
    assertThat(RunCurrency.diffOrganisation(before, after)).isEqualTo(new OrgChange(1, 1, 1, 1));
    assertThat(RunCurrency.diffOrganisation(before, before).any()).isFalse();
  }
}
