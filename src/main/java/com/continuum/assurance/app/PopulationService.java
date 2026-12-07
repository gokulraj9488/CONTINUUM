package com.continuum.assurance.app;

import com.continuum.assurance.domain.AssuranceInputException;
import com.continuum.assurance.domain.AssuranceModel.Issue;
import com.continuum.assurance.domain.PopulationParser;
import com.continuum.assurance.persistence.AssuranceRepository;
import com.continuum.assurance.persistence.AssuranceRepository.SnapshotRow;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Imports HR and identity exports (the documented synthetic CSV forms) as snapshots. The original
 * file is preserved as evidence; accepted rows are stored in canonical form; every rejected or
 * conflicting row is recorded with its row number and a reason. A file with a bad header or no
 * parseable structure is refused as a whole and stores nothing.
 */
@Service
public class PopulationService {

  public record ImportCommand(
      String kind,
      String logicalRef,
      String sourceSystem,
      Instant asOf,
      String declaredSha256,
      byte[] content) {}

  public record IssueView(Integer row, String code, String detail, boolean blocking) {}

  public record SnapshotView(
      UUID snapshotId,
      String kind,
      String sourceSystem,
      Instant asOf,
      UUID evidenceId,
      String schemaVersion,
      int rowsTotal,
      int rowsAccepted,
      int rowsRejected,
      int blockingIssues,
      boolean usableForAssurance,
      Instant ingestedAt,
      List<IssueView> issues) {}

  private final AssuranceRepository repository;
  private final AssuranceEvidenceService evidence;
  private final AuthorisationService authorisation;
  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final Clock clock;

  public PopulationService(
      AssuranceRepository repository,
      AssuranceEvidenceService evidence,
      AuthorisationService authorisation,
      CommandRunner runner,
      TenantTransactions transactions,
      Clock clock) {
    this.repository = repository;
    this.evidence = evidence;
    this.authorisation = authorisation;
    this.runner = runner;
    this.transactions = transactions;
    this.clock = clock;
  }

  public SnapshotView importSnapshot(CommandContext ctx, ImportCommand cmd) {
    if (!PopulationParser.KINDS.contains(cmd.kind())) {
      throw new ValidationException(
          "SNAPSHOT_KIND_INVALID", "kind must be HR, IDENTITY or REVIEW_DECISION");
    }
    if (cmd.asOf() == null) {
      throw new ValidationException("SNAPSHOT_AS_OF_REQUIRED", "asOf is required");
    }
    if (cmd.asOf().isAfter(clock.instant().plus(Duration.ofDays(1)))) {
      throw new ValidationException("SNAPSHOT_AS_OF_FUTURE", "asOf is in the future");
    }
    return runner.execute(
        ctx,
        "assurance.snapshot.import",
        scope -> {
          authorisation.require(ctx, Action.ASSURANCE_SNAPSHOT_IMPORT);
          boolean hr = "HR".equals(cmd.kind());
          // Parse before storing anything: a refused file leaves no evidence behind.
          String text =
              new String(
                  cmd.content() == null ? new byte[0] : cmd.content(), StandardCharsets.UTF_8);
          PopulationParser.Parsed<?> parsed;
          try {
            parsed =
                switch (cmd.kind()) {
                  case "HR" -> PopulationParser.hr(text);
                  case "IDENTITY" -> PopulationParser.identity(text);
                  default -> PopulationParser.decisions(text);
                };
          } catch (AssuranceInputException e) {
            throw new ValidationException(e.code(), e.getMessage());
          }

          AssuranceEvidenceService.EvidenceView ev =
              evidence.ingestInTransaction(
                  ctx,
                  scope,
                  new AssuranceEvidenceService.IngestCommand(
                      cmd.logicalRef(),
                      switch (cmd.kind()) {
                        case "HR" -> "HR_SNAPSHOT";
                        case "IDENTITY" -> "IDENTITY_SNAPSHOT";
                        default -> "REVIEW_DECISION_SNAPSHOT";
                      },
                      cmd.sourceSystem(),
                      "text/csv",
                      "RESTRICTED",
                      cmd.declaredSha256(),
                      cmd.content()));

          UUID id = UUID.randomUUID();
          int accepted = parsed.records().size();
          repository.insertSnapshot(
              new SnapshotRow(
                  id,
                  cmd.kind(),
                  cmd.sourceSystem(),
                  cmd.asOf(),
                  ev.evidenceId(),
                  "1",
                  parsed.rowsTotal(),
                  accepted,
                  parsed.rowsTotal() - accepted,
                  clock.instant(),
                  ctx.actor().id()));
          if (hr) {
            for (Object o : parsed.records()) {
              var r = (com.continuum.assurance.domain.AssuranceModel.HrRecord) o;
              repository.insertHr(
                  id,
                  new AssuranceRepository.HrRow(
                      r.row(),
                      r.employeeId(),
                      r.status(),
                      r.startDate(),
                      r.endDate(),
                      r.sourceRecordId()));
            }
          } else if ("REVIEW_DECISION".equals(cmd.kind())) {
            for (Object o : parsed.records()) {
              var r = (com.continuum.assurance.domain.AssuranceModel.DecisionRecord) o;
              repository.insertDecision(
                  id,
                  new AssuranceRepository.DecisionRow(
                      r.row(),
                      r.campaignRef(),
                      r.provider(),
                      r.accountId(),
                      r.reviewerRef(),
                      r.decision(),
                      r.decidedAt(),
                      r.sourceRecordId()));
            }
          } else {
            for (Object o : parsed.records()) {
              var r = (com.continuum.assurance.domain.AssuranceModel.IdentityRecord) o;
              repository.insertIdentity(
                  id,
                  new AssuranceRepository.IdentityRow(
                      r.row(),
                      r.provider(),
                      r.accountId(),
                      r.employeeRef(),
                      r.enabled(),
                      r.privileged(),
                      r.role(),
                      r.sourceRecordId()));
            }
          }
          repository.insertIssues(id, parsed.issues());
          long blocking = parsed.issues().stream().filter(Issue::blocking).count();
          scope
              .detail("snapshotId", id.toString())
              .detail("kind", cmd.kind())
              .detail("rowsTotal", parsed.rowsTotal())
              .detail("rowsAccepted", accepted)
              .detail("issues", parsed.issues().size())
              .detail("blockingIssues", blocking);
          return view(repository.snapshot(id).orElseThrow(), true);
        });
  }

  public List<SnapshotView> list(CommandContext ctx, String kind, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ASSURANCE_EVIDENCE_READ);
          return repository.snapshots(kind, Math.min(Math.max(limit, 1), 200)).stream()
              .map(s -> view(s, false))
              .toList();
        });
  }

  public SnapshotView get(CommandContext ctx, UUID id) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ASSURANCE_EVIDENCE_READ);
          return view(
              repository
                  .snapshot(id)
                  .orElseThrow(() -> new NotFoundException("Snapshot not found")),
              true);
        });
  }

  private SnapshotView view(SnapshotRow s, boolean withIssues) {
    List<AssuranceRepository.IssueRow> issues = repository.issues(s.snapshotId());
    long blocking = issues.stream().filter(AssuranceRepository.IssueRow::blocking).count();
    return new SnapshotView(
        s.snapshotId(),
        s.kind(),
        s.sourceSystemKey(),
        s.asOf(),
        s.evidenceId(),
        s.schemaVersion(),
        s.rowsTotal(),
        s.rowsAccepted(),
        s.rowsRejected(),
        (int) blocking,
        blocking == 0 && s.rowsAccepted() > 0,
        s.ingestedAt(),
        withIssues
            ? issues.stream()
                .limit(1000)
                .map(i -> new IssueView(i.row(), i.code(), i.detail(), i.blocking()))
                .toList()
            : List.of());
  }
}
