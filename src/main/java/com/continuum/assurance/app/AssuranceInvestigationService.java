package com.continuum.assurance.app;

import com.continuum.assurance.app.ReassessmentService.ReassessmentView;
import com.continuum.assurance.app.RunCurrencyService.CurrencyView;
import com.continuum.assurance.persistence.AssuranceRepository;
import com.continuum.assurance.persistence.AssuranceRepository.FindingRow;
import com.continuum.assurance.persistence.AssuranceRepository.LinkRow;
import com.continuum.investigation.app.InvestigationReadService;
import com.continuum.investigation.app.InvestigationService;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.app.InvestigationViews.OutcomeView;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.tenancy.TenantTransactions;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Persistent investigation of assurance findings (AP-3 M3, ADR-033). The case itself lives in the
 * investigation module with its existing lifecycle, ownership and history; this service only
 * records which assurance findings belong to it and explains it from recorded facts. Nothing here
 * decides a verdict, closes a case or starts a reassessment: those are human commands.
 */
@Service
public class AssuranceInvestigationService {

  public record OpenCommand(
      UUID runId, int findingNo, String title, UUID ownerId, String hypothesis, String priority) {}

  public record LinkedInvestigation(
      UUID investigationId, UUID runId, int findingNo, UUID linkId, boolean alreadyExisted) {}

  public record LinkedFinding(
      UUID linkId,
      UUID runId,
      int findingNo,
      String testId,
      String type,
      String classification,
      String severity,
      String subject,
      String explanation,
      UUID linkedBy,
      Instant linkedAt,
      String note) {}

  public record RunBlock(
      UUID runId,
      String verdict,
      String reviewState,
      CurrencyView currency,
      List<ReviewService.ReviewView> humanDecisions,
      List<ReassessmentView> reassessments,
      String latestReplay) {}

  public record Explanation(
      UUID investigationId,
      String title,
      String state,
      String outcome,
      UUID ownerId,
      List<LinkedFinding> findings,
      List<RunBlock> runs,
      boolean conclusionPossiblyStale,
      List<String> narrative,
      String note) {}

  static final String NOTE =
      "Every statement here is derived from recorded facts. Nothing here decides a verdict or closes a"
          + " case; human decisions are listed as recorded and are never changed by new data.";

  private final AssuranceRepository repository;
  private final RunService runs;
  private final RunCurrencyService currency;
  private final ReassessmentService reassessments;
  private final InvestigationService investigations;
  private final InvestigationReadService investigationReads;
  private final AuthorisationService authorisation;
  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final Clock clock;

  public AssuranceInvestigationService(
      AssuranceRepository repository,
      RunService runs,
      RunCurrencyService currency,
      ReassessmentService reassessments,
      InvestigationService investigations,
      InvestigationReadService investigationReads,
      AuthorisationService authorisation,
      CommandRunner runner,
      TenantTransactions transactions,
      Clock clock) {
    this.repository = repository;
    this.runs = runs;
    this.currency = currency;
    this.reassessments = reassessments;
    this.investigations = investigations;
    this.investigationReads = investigationReads;
    this.authorisation = authorisation;
    this.runner = runner;
    this.transactions = transactions;
    this.clock = clock;
  }

  /** Opens an investigation from a finding; asking again returns the existing one. */
  public LinkedInvestigation open(CommandContext ctx, OpenCommand cmd) {
    return runner.execute(
        ctx,
        "assurance.investigation.open",
        scope -> {
          authorisation.require(ctx, Action.ASSURANCE_INVESTIGATION_LINK);
          FindingRow finding = finding(cmd.runId(), cmd.findingNo());
          var existing = repository.linkOfFinding(cmd.runId(), cmd.findingNo());
          if (existing.isPresent()) {
            LinkRow l = existing.get();
            scope.detail("investigationId", l.investigationId().toString());
            scope.detail("alreadyExisted", true);
            return new LinkedInvestigation(
                l.investigationId(), l.runId(), l.findingNo(), l.linkId(), true);
          }
          var run = repository.run(cmd.runId()).orElseThrow();
          String title =
              cmd.title() != null && !cmd.title().isBlank()
                  ? cmd.title()
                  : "Investigation of " + finding.type() + " (" + finding.testId() + ")";
          Map<String, Object> source = new LinkedHashMap<>();
          source.put("source", "ASSURANCE_FINDING");
          source.put("runId", cmd.runId().toString());
          source.put("findingNo", cmd.findingNo());
          source.put("testId", finding.testId());
          source.put("findingType", finding.type());
          source.put("classification", finding.classification());
          source.put("runVerdict", run.verdict());
          UUID investigationId =
              investigations.openFromSourceWithinCommand(
                  ctx,
                  scope,
                  new InvestigationService.SourceCommand(
                      title,
                      cmd.ownerId(),
                      cmd.hypothesis(),
                      cmd.priority() != null ? cmd.priority() : finding.severity(),
                      source));
          UUID linkId = UUID.randomUUID();
          repository.insertLink(
              new LinkRow(
                  linkId,
                  cmd.runId(),
                  cmd.findingNo(),
                  investigationId,
                  ctx.actor().id(),
                  clock.instant(),
                  null));
          scope.detail("investigationId", investigationId.toString());
          scope.detail("runId", cmd.runId().toString());
          scope.detail("findingNo", cmd.findingNo());
          return new LinkedInvestigation(
              investigationId, cmd.runId(), cmd.findingNo(), linkId, false);
        });
  }

  /** Links another finding to an existing investigation. */
  public LinkedInvestigation link(
      CommandContext ctx, UUID investigationId, UUID runId, int findingNo, String note) {
    return runner.execute(
        ctx,
        "assurance.investigation.link",
        scope -> {
          authorisation.require(ctx, Action.ASSURANCE_INVESTIGATION_LINK);
          FindingRow finding = finding(runId, findingNo);
          var existing = repository.linkOfFinding(runId, findingNo);
          if (existing.isPresent()) {
            LinkRow l = existing.get();
            if (!l.investigationId().equals(investigationId)) {
              throw new ConflictException(
                  "FINDING_ALREADY_LINKED", "The finding already belongs to another investigation");
            }
            return new LinkedInvestigation(investigationId, runId, findingNo, l.linkId(), true);
          }
          Map<String, Object> event = new LinkedHashMap<>();
          event.put("source", "ASSURANCE_FINDING");
          event.put("runId", runId.toString());
          event.put("findingNo", findingNo);
          event.put("testId", finding.testId());
          event.put("findingType", finding.type());
          investigations.noteSourceEventWithinCommand(
              ctx, scope, investigationId, "ASSURANCE_FINDING_LINKED", event);
          UUID linkId = UUID.randomUUID();
          repository.insertLink(
              new LinkRow(
                  linkId,
                  runId,
                  findingNo,
                  investigationId,
                  ctx.actor().id(),
                  clock.instant(),
                  note));
          scope.detail("investigationId", investigationId.toString());
          scope.detail("runId", runId.toString());
          scope.detail("findingNo", findingNo);
          return new LinkedInvestigation(investigationId, runId, findingNo, linkId, false);
        });
  }

  /** The assurance side of an investigation, explained from recorded facts. */
  public Explanation explain(CommandContext ctx, UUID investigationId) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ASSURANCE_RUN_READ);
          InvestigationView inv = investigationReads.viewWithinCommand(ctx, investigationId);
          List<LinkRow> links = repository.linksOfInvestigation(investigationId);
          if (links.isEmpty()) {
            throw new NotFoundException("No assurance finding is linked to this investigation");
          }
          Map<UUID, RunService.RunDetail> details = new LinkedHashMap<>();
          List<LinkedFinding> findings = new ArrayList<>();
          for (LinkRow l : links) {
            RunService.RunDetail d = details.computeIfAbsent(l.runId(), runs::detailInTransaction);
            RunService.FindingView f =
                d.findings().stream()
                    .filter(x -> x.findingNo() == l.findingNo())
                    .findFirst()
                    .orElseThrow();
            findings.add(
                new LinkedFinding(
                    l.linkId(),
                    l.runId(),
                    l.findingNo(),
                    f.testId(),
                    f.type(),
                    f.classification(),
                    f.severity(),
                    f.subject(),
                    f.explanation(),
                    l.linkedBy(),
                    l.linkedAt(),
                    l.note()));
          }
          List<RunBlock> blocks = new ArrayList<>();
          for (var e : details.entrySet()) {
            RunService.RunDetail d = e.getValue();
            blocks.add(
                new RunBlock(
                    e.getKey(),
                    d.run().verdict(),
                    d.run().reviewState(),
                    currency.inTransaction(ctx.tenantId(), e.getKey()),
                    d.reviews(),
                    reassessments.reassessmentsInTransaction(e.getKey()),
                    d.replays().isEmpty() ? null : d.replays().get(0).outcome()));
          }
          Instant concluded =
              inv.outcomes().stream()
                  .map(OutcomeView::recordedAt)
                  .max(Comparator.naturalOrder())
                  .orElse(null);
          boolean closed = "CLOSED".equals(inv.state());
          boolean anyStale = blocks.stream().anyMatch(b -> "STALE".equals(b.currency().state()));
          boolean possiblyStale = closed && anyStale;

          List<String> narrative = new ArrayList<>();
          for (LinkedFinding f : findings) {
            narrative.add(
                "Why it was opened: finding "
                    + f.findingNo()
                    + " ("
                    + f.type()
                    + ", "
                    + f.classification()
                    + ", "
                    + f.severity()
                    + ") of run "
                    + f.runId()
                    + " by test "
                    + f.testId()
                    + ".");
          }
          for (RunBlock b : blocks) {
            narrative.add(
                "Run "
                    + b.runId()
                    + " has the recorded verdict "
                    + b.verdict()
                    + "; it is "
                    + b.currency().state()
                    + ".");
            b.currency().explanation().forEach(x -> narrative.add("  - " + x));
            for (var r : b.humanDecisions()) {
              narrative.add(
                  "Human decision: "
                      + r.disposition()
                      + " of verdict "
                      + r.verdictReviewed()
                      + " on "
                      + r.reviewedAt()
                      + (r.current() ? " (current)" : " (superseded)")
                      + ". It is signed and was not changed by later data.");
            }
            for (ReassessmentView r : b.reassessments()) {
              narrative.add(
                  "Reassessment started by a person on "
                      + r.startedAt()
                      + ": run "
                      + r.priorRunId()
                      + " compared with run "
                      + r.newRunId()
                      + "; verdict "
                      + r.differences().path("verdict").path("from").asString()
                      + " to "
                      + r.differences().path("verdict").path("to").asString()
                      + ", "
                      + r.differences().path("findings").path("added").size()
                      + " finding(s) added, "
                      + r.differences().path("findings").path("removed").size()
                      + " removed.");
            }
          }
          if (possiblyStale) {
            narrative.add(
                "The investigation was concluded"
                    + (concluded == null ? "" : " on " + concluded)
                    + " but data it relied on has since changed; its conclusion may no longer hold."
                    + " Nothing was changed automatically.");
          }
          return new Explanation(
              investigationId,
              inv.title(),
              inv.state(),
              inv.outcome(),
              inv.ownerId(),
              findings,
              blocks,
              possiblyStale,
              narrative,
              NOTE);
        });
  }

  private FindingRow finding(UUID runId, int findingNo) {
    repository.run(runId).orElseThrow(() -> new NotFoundException("Run not found"));
    return repository.findings(runId).stream()
        .filter(f -> f.findingNo() == findingNo)
        .findFirst()
        .orElseThrow(() -> new NotFoundException("Finding not found"));
  }
}
