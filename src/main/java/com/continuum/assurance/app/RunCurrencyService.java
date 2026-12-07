package com.continuum.assurance.app;

import com.continuum.assurance.domain.AssuranceModel.HrRecord;
import com.continuum.assurance.domain.ControlTest;
import com.continuum.assurance.domain.RunCurrency;
import com.continuum.assurance.domain.RunCurrency.EvidenceStatus;
import com.continuum.assurance.domain.RunCurrency.SnapshotRef;
import com.continuum.assurance.domain.TestRegistry;
import com.continuum.assurance.persistence.AssuranceRepository;
import com.continuum.assurance.persistence.AssuranceRepository.RunRow;
import com.continuum.assurance.persistence.AssuranceRepository.SnapshotRow;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.tenancy.TenantTransactions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Computes, at read time, whether a recorded run still reflects its data (AP-3 M3). Nothing is
 * stored as "stale" and no verdict is touched: the answer is derived from the run's recorded inputs
 * and the data that exists now, so it is always current and always reproducible.
 */
@Service
public class RunCurrencyService {

  public record ReasonView(String reason, String detail, Map<String, Object> facts) {}

  public record CurrencyView(
      UUID runId,
      String verdict,
      String state,
      boolean reassessable,
      List<ReasonView> reasons,
      List<String> explanation,
      String note) {}

  static final String NOTE =
      "Staleness is computed from the run's recorded inputs and the data that exists now. It does not"
          + " change the run's verdict or any human decision; a person decides whether to reassess.";

  private final AssuranceRepository repository;
  private final AssuranceEvidenceService evidence;
  private final TestRegistry registry;
  private final RunService runs;
  private final AuthorisationService authorisation;
  private final TenantTransactions transactions;

  public RunCurrencyService(
      AssuranceRepository repository,
      AssuranceEvidenceService evidence,
      TestRegistry registry,
      RunService runs,
      AuthorisationService authorisation,
      TenantTransactions transactions) {
    this.repository = repository;
    this.evidence = evidence;
    this.registry = registry;
    this.runs = runs;
    this.authorisation = authorisation;
    this.transactions = transactions;
  }

  public CurrencyView get(CommandContext ctx, UUID runId) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ASSURANCE_RUN_READ);
          return inTransaction(ctx.tenantId(), runId);
        });
  }

  /** Inside a tenant transaction whose caller has already authorised the read. */
  CurrencyView inTransaction(UUID tenant, UUID runId) {
    RunRow run = repository.run(runId).orElseThrow(() -> new NotFoundException("Run not found"));
    RunCurrency.Result r = RunCurrency.evaluate(facts(tenant, run));
    return new CurrencyView(
        runId,
        run.verdict(),
        r.state().name(),
        r.reassessable(),
        r.reasons().stream()
            .map(f -> new ReasonView(f.reason().name(), f.detail(), f.facts()))
            .toList(),
        r.explanation(),
        NOTE);
  }

  /** The reasons only, for recording on a reassessment. */
  List<ReasonView> reasonsOf(UUID tenant, UUID runId) {
    return inTransaction(tenant, runId).reasons();
  }

  private RunCurrency.Facts facts(UUID tenant, RunRow run) {
    var version = repository.version(run.versionId()).orElseThrow();
    SnapshotRow hr = repository.snapshot(run.hrSnapshotId()).orElseThrow();
    SnapshotRow idn = repository.snapshot(run.identitySnapshotId()).orElseThrow();
    SnapshotRow dec =
        run.decisionSnapshotId() == null
            ? null
            : repository.snapshot(run.decisionSnapshotId()).orElseThrow();

    Map<String, SnapshotRef> used = new LinkedHashMap<>();
    Map<String, SnapshotRef> latest = new LinkedHashMap<>();
    Map<String, SnapshotRow> usedRows = new LinkedHashMap<>();
    usedRows.put("HR", hr);
    usedRows.put("IDENTITY", idn);
    if (dec != null) {
      usedRows.put("REVIEW_DECISION", dec);
    }
    SnapshotRow newestHr = null;
    for (var e : usedRows.entrySet()) {
      used.put(e.getKey(), ref(e.getValue()));
      repository.snapshots(e.getKey(), 1).stream()
          .findFirst()
          .ifPresent(s -> latest.put(e.getKey(), ref(s)));
      if ("HR".equals(e.getKey())) {
        newestHr = repository.snapshots("HR", 1).stream().findFirst().orElse(null);
      }
    }

    List<EvidenceStatus> evidenceStatus = new ArrayList<>();
    Map<UUID, String> atRun = repository.runEvidenceStatus(run.runId());
    for (UUID id : new LinkedHashSet<>(runs.evidenceIds(version, hr, idn, dec))) {
      String now = evidence.integrityStatus(tenant, id);
      evidenceStatus.add(
          new EvidenceStatus(
              id,
              repository.evidence(id).map(AssuranceRepository.EvidenceRow::logicalRef).orElse("?"),
              // runs from before AP-3 recorded no status; they were VERIFIED or the run would have
              // failed AR/PA-01
              atRun.getOrDefault(id, "VERIFIED"),
              now));
    }

    Map<String, Integer> testsAtRun = new LinkedHashMap<>();
    repository.testResults(run.runId()).forEach(t -> testsAtRun.put(t.testId(), t.testVersion()));
    Map<String, Integer> latestTests = new LinkedHashMap<>();
    for (ControlTest t : registry.latest(run.controlFamily())) {
      latestTests.put(t.id(), t.version());
    }

    RunCurrency.OrgChange org = null;
    if (newestHr != null
        && !newestHr.snapshotId().equals(hr.snapshotId())
        && newestHr.ingestedAt().isAfter(hr.ingestedAt())
        && newestHr.rowsAccepted() > 0) {
      org = RunCurrency.diffOrganisation(hrRecords(hr), hrRecords(newestHr));
    }
    return new RunCurrency.Facts(
        used,
        latest,
        evidenceStatus,
        testsAtRun,
        latestTests,
        org,
        repository.runAffectedByErasure(run.runId()));
  }

  private List<HrRecord> hrRecords(SnapshotRow s) {
    return repository.hrRecords(s.snapshotId()).stream()
        .map(
            r ->
                new HrRecord(
                    r.row(),
                    r.employeeId(),
                    r.status(),
                    r.startDate(),
                    r.endDate(),
                    r.sourceRecordId()))
        .toList();
  }

  private static SnapshotRef ref(SnapshotRow s) {
    return new SnapshotRef(s.snapshotId(), s.ingestedAt(), s.rowsAccepted());
  }
}
