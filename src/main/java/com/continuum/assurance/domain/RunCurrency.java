package com.continuum.assurance.domain;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Whether a recorded assurance run still reflects the data it was made from (AP-3 M3, ADR-034). It
 * is deterministic and pure: given what the run used and what exists now, it names every reason the
 * conclusion may no longer hold. It never changes a verdict and never writes anything; a person
 * decides whether to reassess.
 *
 * <p>Three different things are kept apart on purpose:
 *
 * <ul>
 *   <li><b>currency</b> (this class): CURRENT, or STALE with reasons;
 *   <li><b>verdict</b>: the run's recorded result, including INCONCLUSIVE (the tests could not
 *       decide) and UNSUPPORTED (the evidence contradicts the claims), unchanged by staleness;
 *   <li><b>reassessable</b>: false when evidence was deleted or personal data erased, so the run
 *       can be neither replayed nor repeated on its original inputs.
 * </ul>
 */
public final class RunCurrency {

  private RunCurrency() {}

  public enum Reason {
    NEWER_SNAPSHOT,
    EVIDENCE_CHANGED,
    NEWER_TEST_VERSION,
    ORG_CHANGE
  }

  public enum State {
    CURRENT,
    STALE
  }

  /** A snapshot as the currency check needs it. */
  public record SnapshotRef(UUID snapshotId, Instant ingestedAt, int rowsAccepted) {}

  /** The evidence a run used: its integrity status when used and now. */
  public record EvidenceStatus(UUID evidenceId, String logicalRef, String atRun, String now) {}

  /** Counts of what changed in the organisation between two HR snapshots. */
  public record OrgChange(int added, int removed, int statusChanged, int datesChanged) {
    public boolean any() {
      return added + removed + statusChanged + datesChanged > 0;
    }
  }

  public record Finding(Reason reason, String detail, Map<String, Object> facts) {}

  public record Result(
      State state, List<Finding> reasons, boolean reassessable, List<String> explanation) {}

  /** What the run used. {@code latest} holds the newest snapshot of each kind that exists now. */
  public record Facts(
      Map<String, SnapshotRef> usedSnapshots,
      Map<String, SnapshotRef> latestSnapshots,
      List<EvidenceStatus> evidence,
      Map<String, Integer> testVersionsAtRun,
      Map<String, Integer> latestTestVersions,
      OrgChange orgChange,
      boolean affectedByErasure) {}

  public static Result evaluate(Facts f) {
    List<Finding> reasons = new ArrayList<>();
    boolean reassessable = !f.affectedByErasure();
    for (var e :
        f.usedSnapshots().entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
      SnapshotRef used = e.getValue();
      SnapshotRef latest = f.latestSnapshots().get(e.getKey());
      if (latest != null
          && !latest.snapshotId().equals(used.snapshotId())
          && latest.rowsAccepted() > 0
          && latest.ingestedAt().isAfter(used.ingestedAt())) {
        reasons.add(
            new Finding(
                Reason.NEWER_SNAPSHOT,
                "A newer " + e.getKey() + " snapshot was imported after this run used its snapshot",
                Map.of(
                    "kind", e.getKey(),
                    "usedSnapshotId", used.snapshotId().toString(),
                    "newerSnapshotId", latest.snapshotId().toString(),
                    "importedAt", latest.ingestedAt().toString())));
      }
    }
    for (EvidenceStatus ev :
        f.evidence().stream().sorted(Comparator.comparing(EvidenceStatus::evidenceId)).toList()) {
      if (!ev.atRun().equals(ev.now())) {
        reasons.add(
            new Finding(
                Reason.EVIDENCE_CHANGED,
                "Evidence "
                    + ev.logicalRef()
                    + " was "
                    + ev.atRun()
                    + " when used and is now "
                    + ev.now(),
                Map.of(
                    "evidenceId", ev.evidenceId().toString(),
                    "statusAtRun", ev.atRun(),
                    "statusNow", ev.now())));
      }
      if ("PURGED".equals(ev.now())) {
        reassessable = false;
      }
    }
    for (var t :
        f.testVersionsAtRun().entrySet().stream().sorted(Map.Entry.comparingByKey()).toList()) {
      Integer latest = f.latestTestVersions().get(t.getKey());
      if (latest != null && latest > t.getValue()) {
        reasons.add(
            new Finding(
                Reason.NEWER_TEST_VERSION,
                "Test "
                    + t.getKey()
                    + " has a newer version ("
                    + latest
                    + ") than the one used ("
                    + t.getValue()
                    + ")",
                Map.of(
                    "testId", t.getKey(), "usedVersion", t.getValue(), "latestVersion", latest)));
      }
    }
    if (f.orgChange() != null && f.orgChange().any()) {
      OrgChange c = f.orgChange();
      reasons.add(
          new Finding(
              Reason.ORG_CHANGE,
              "The organisation changed between the HR snapshot used and the newest one: "
                  + c.added()
                  + " added, "
                  + c.removed()
                  + " removed, "
                  + c.statusChanged()
                  + " status changes, "
                  + c.datesChanged()
                  + " date changes",
              Map.of(
                  "added", c.added(),
                  "removed", c.removed(),
                  "statusChanged", c.statusChanged(),
                  "datesChanged", c.datesChanged())));
    }
    List<String> explanation = new ArrayList<>();
    if (reasons.isEmpty()) {
      explanation.add("Nothing this run depended on has changed since it was made.");
    } else {
      reasons.forEach(r -> explanation.add(r.detail()));
    }
    if (f.affectedByErasure()) {
      explanation.add(
          "Personal data used by this run was erased; it cannot be repeated on its original inputs.");
    }
    if (!reassessable && !f.affectedByErasure()) {
      explanation.add(
          "Evidence used by this run was deleted; it cannot be repeated on its original inputs.");
    }
    return new Result(
        reasons.isEmpty() ? State.CURRENT : State.STALE,
        List.copyOf(reasons),
        reassessable,
        List.copyOf(explanation));
  }

  /** Differences between two HR populations, by employee id (counts only; no identifiers leave). */
  public static OrgChange diffOrganisation(
      List<AssuranceModel.HrRecord> before, List<AssuranceModel.HrRecord> after) {
    Map<String, AssuranceModel.HrRecord> b = new java.util.HashMap<>();
    before.forEach(r -> b.put(r.employeeId(), r));
    Map<String, AssuranceModel.HrRecord> a = new java.util.HashMap<>();
    after.forEach(r -> a.put(r.employeeId(), r));
    int added = 0;
    int removed = 0;
    int status = 0;
    int dates = 0;
    for (var e : a.entrySet()) {
      AssuranceModel.HrRecord old = b.get(e.getKey());
      if (old == null) {
        added++;
        continue;
      }
      if (!old.status().equals(e.getValue().status())) {
        status++;
      } else if (!java.util.Objects.equals(old.endDate(), e.getValue().endDate())
          || !java.util.Objects.equals(old.startDate(), e.getValue().startDate())) {
        dates++;
      }
    }
    for (String id : b.keySet()) {
      if (!a.containsKey(id)) {
        removed++;
      }
    }
    return new OrgChange(added, removed, status, dates);
  }
}
