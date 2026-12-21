package com.continuum.scenario;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.authz.AuthzContext;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.TooManyRequestsException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import com.continuum.scenario.ScenarioEvaluator.Verdict;
import com.continuum.scenario.ScenarioRepository.ReplayRow;
import com.continuum.scenario.ScenarioRepository.RunRow;
import com.continuum.scenario.ScenarioRepository.StageRow;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Scenario runs: list, inspect, start, replay, compare and report. Reading needs {@code
 * scenario.read}. Starting or replaying needs {@code scenario.run} and, in addition, a tenant the
 * operator designated as a synthetic showcase ({@link ScenarioProperties}). Preparing the showcase
 * the first time also needs an organisation administrator, because it creates the synthetic people.
 */
@Service
public class ScenarioService {

  public record ScenarioStageView(
      int stageNo,
      String key,
      String title,
      String status,
      String summary,
      JsonNode detail,
      Instant recordedAt) {}

  public record ScenarioRunSummary(
      UUID runId,
      int runNo,
      String kind,
      String label,
      Instant requestedAt,
      String datasetHash,
      String status,
      String summary,
      long stagesComplete,
      int stagesTotal) {}

  public record ScenarioReplayView(
      UUID replayId, Instant requestedAt, JsonNode result, String resultHash) {}

  public record ScenarioRunDetail(
      ScenarioRunSummary run,
      JsonNode dataset,
      List<ScenarioStageView> stages,
      List<ScenarioStageView> history,
      List<ScenarioReplayView> replays,
      JsonNode subject) {}

  public record ScenarioOverview(
      boolean showcaseTenant,
      boolean prepared,
      boolean canStart,
      boolean running,
      UUID showcaseRunId,
      List<ScenarioRunSummary> runs) {}

  public record ScenarioStartCommand(String label) {}

  private final ScenarioRepository repository;
  private final ScenarioRunner runner;
  private final ScenarioProperties properties;
  private final AuthorisationService authorisation;
  private final CommandRunner commands;
  private final TenantTransactions transactions;
  private final JsonMapper json;
  private final Clock clock;

  public ScenarioService(
      ScenarioRepository repository,
      ScenarioRunner runner,
      ScenarioProperties properties,
      AuthorisationService authorisation,
      CommandRunner commands,
      TenantTransactions transactions,
      JsonMapper json,
      Clock clock) {
    this.repository = repository;
    this.runner = runner;
    this.properties = properties;
    this.authorisation = authorisation;
    this.commands = commands;
    this.transactions = transactions;
    this.json = json;
    this.clock = clock;
  }

  // -------------------------------------------------------------------------------- reading

  public ScenarioOverview overview(CommandContext ctx) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.SCENARIO_READ);
          boolean showcase = properties.isShowcase(repository.currentTenantSlug().orElse(null));
          boolean canRun =
              authorisation.decide(ctx, Action.SCENARIO_RUN, AuthzContext.NONE).allowed();
          List<ScenarioRunSummary> runs = repository.runs().stream().map(this::summary).toList();
          UUID showcaseRun = repository.showcaseRun().map(RunRow::runId).orElse(null);
          boolean prepared = showcaseRun != null;
          return new ScenarioOverview(
              showcase,
              prepared,
              showcase && canRun && !runner.busy(),
              runner.busy(),
              showcaseRun,
              runs);
        });
  }

  public ScenarioRunDetail get(CommandContext ctx, UUID runId) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.SCENARIO_READ);
          RunRow run =
              repository.run(runId).orElseThrow(() -> new NotFoundException("No such run"));
          List<StageRow> latest = repository.latestStages(runId);
          JsonNode subject =
              latest.stream()
                  .filter(r -> r.stageNo() == 0)
                  .findFirst()
                  .map(r -> json.readTree(r.detail()).path("subject"))
                  .orElse(json.createObjectNode());
          return new ScenarioRunDetail(
              summary(run),
              json.readTree(run.dataset()),
              latest.stream().filter(r -> r.stageNo() > 0).map(this::stage).toList(),
              repository.stageHistory(runId).stream().map(this::stage).toList(),
              repository.replays(runId).stream()
                  .map(
                      r ->
                          new ScenarioReplayView(
                              r.replayId(),
                              r.requestedAt(),
                              json.readTree(r.result()),
                              r.resultHash()))
                  .toList(),
              subject);
        });
  }

  // ------------------------------------------------------------------------------- starting

  /**
   * Starts a run. The first run of a showcase tenant is the SHOWCASE run and needs an organisation
   * administrator (it creates the synthetic people); later runs are FRESH and never touch it.
   */
  public ScenarioRunSummary start(CommandContext ctx, ScenarioStartCommand cmd) {
    String label = cmd == null || cmd.label() == null ? null : cmd.label().strip();
    if (label != null && (label.isEmpty() || label.length() > 200)) {
      throw new ValidationException("LABEL_INVALID", "A label is 1 to 200 characters");
    }
    boolean showcase =
        transactions.executeReadOnly(
            ctx.tenantId(),
            () -> {
              authorisation.require(ctx, Action.SCENARIO_RUN);
              requireShowcaseTenant();
              return repository.showcaseRun().isEmpty();
            });
    if (showcase) {
      boolean admin =
          transactions.executeReadOnly(
              ctx.tenantId(),
              () -> authorisation.decide(ctx, Action.ACTOR_CREATE, AuthzContext.NONE).allowed());
      if (!admin) {
        throw new AuthorisationDeniedException(
            Action.SCENARIO_RUN.code(),
            "The showcase is prepared once by an organisation administrator");
      }
      runner.ensurePersonas(ctx);
    } else if (!runner.personasReady(ctx.tenantId())) {
      throw new ConflictException(
          "SCENARIO_NOT_PREPARED", "The showcase scenario has not been prepared");
    }
    if (!runner.reserve()) {
      throw new ConflictException(
          "SCENARIO_RUN_IN_PROGRESS", "A scenario run is already executing; try again shortly");
    }
    try {
      ObjectNode requester = requester(ctx);
      RunRow run =
          commands.execute(
              ctx,
              "scenario.run.start",
              scope -> {
                authorisation.require(ctx, Action.SCENARIO_RUN);
                requireShowcaseTenant();
                Instant now = TimeSupport.now(clock);
                if (repository.runsRequestedSince(now.minus(Duration.ofDays(1)))
                    >= properties.maxRunsPerDay()) {
                  throw new TooManyRequestsException(
                      "SCENARIO_RATE_LIMITED",
                      "This organisation has run the scenario enough today");
                }
                boolean first = repository.showcaseRun().isEmpty();
                int no = repository.nextRunNo();
                Map<String, Object> dataset = ScenarioDataset.of(no);
                RunRow row =
                    new RunRow(
                        UUID.randomUUID(),
                        no,
                        first ? "SHOWCASE" : "FRESH",
                        label != null
                            ? label
                            : first
                                ? "Northwind showcase: leaver with an enabled privileged account"
                                : "Fresh run " + no,
                        ctx.actor().id(),
                        now,
                        json.writeValueAsString(dataset),
                        ScenarioDataset.hash(json, dataset));
                repository.insertRun(row);
                scope.detail("runId", row.runId());
                scope.detail("kind", row.kind());
                scope.detail("datasetHash", row.datasetHash());
                return row;
              });
      ObjectNode subject = json.createObjectNode();
      subject.set("requester", requester);
      runner.submit(
          new ScenarioRunner.Job(
              ctx.tenantId(), run.runId(), run.runNo(), ScenarioDataset.of(run.runNo()), subject));
      return transactions.executeReadOnly(ctx.tenantId(), () -> summary(run));
    } catch (RuntimeException e) {
      runner.release();
      throw e;
    }
  }

  // -------------------------------------------------------------------------------- replay

  /** Replays a finished run and stores the result as a separate, insert-only replay record. */
  public ScenarioReplayView replay(CommandContext ctx, UUID runId) {
    ObjectNode subject =
        transactions.executeReadOnly(
            ctx.tenantId(),
            () -> {
              authorisation.require(ctx, Action.SCENARIO_RUN);
              requireShowcaseTenant();
              repository.run(runId).orElseThrow(() -> new NotFoundException("No such run"));
              return repository.latestStages(runId).stream()
                  .filter(r -> r.stageNo() == 0)
                  .findFirst()
                  .map(r -> (ObjectNode) json.readTree(r.detail()).path("subject"))
                  .orElseThrow(
                      () ->
                          new ConflictException(
                              "SCENARIO_RUN_NOT_FINISHED", "The run has not finished"));
            });
    if (subject.path("findingId").asString("").isEmpty()) {
      throw new ConflictException(
          "SCENARIO_RUN_INCOMPLETE", "The run produced no finding, so there is nothing to replay");
    }
    Map<Integer, String> original =
        transactions.executeReadOnly(
            ctx.tenantId(),
            () -> {
              Map<Integer, String> m = new LinkedHashMap<>();
              repository.latestStages(runId).forEach(r -> m.put(r.stageNo(), r.status()));
              return m;
            });
    ScenarioRunner.ReplayOutcome outcome = runner.replay(ctx.tenantId(), subject);
    ObjectNode result = json.createObjectNode();
    result.put("replayOf", runId.toString());
    result.put("ruleReplayRunId", outcome.ruleReplayRunId().toString());
    ArrayNode stages = result.putArray("stages");
    boolean allSame = true;
    for (int i = 0; i < ScenarioEvaluator.STAGES.size(); i++) {
      var st = ScenarioEvaluator.STAGES.get(i);
      Verdict v = outcome.verdicts().get(i);
      String before = original.getOrDefault(st.no(), "NOT_EVALUATED");
      ObjectNode row = stages.addObject();
      row.put("stageNo", st.no());
      row.put("key", st.key());
      row.put("originalStatus", before);
      row.put("replayStatus", v.status());
      row.put("reproduced", before.equals(v.status()));
      row.put("summary", v.summary());
      allSame &= before.equals(v.status());
    }
    result.put("allStagesReproduced", allSame);
    result.set("ruleReplay", outcome.subject().path("ruleReplay"));
    result.put("liveDataChanged", false);
    String hash = sha256(json.writeValueAsString(result));
    UUID replayId = UUID.randomUUID();
    Instant now = TimeSupport.now(clock);
    commands.execute(
        ctx,
        "scenario.run.replay",
        scope -> {
          authorisation.require(ctx, Action.SCENARIO_RUN);
          repository.insertReplay(
              new ReplayRow(
                  replayId, runId, ctx.actor().id(), now, json.writeValueAsString(result), hash));
          scope.detail("runId", runId);
          scope.detail("replayId", replayId);
          scope.detail("resultHash", hash);
          return null;
        });
    return new ScenarioReplayView(replayId, now, result, hash);
  }

  // ------------------------------------------------------------------------ compare, report

  /** Stage-by-stage comparison of two runs. */
  public JsonNode compare(CommandContext ctx, UUID a, UUID b) {
    ScenarioRunDetail left = get(ctx, a);
    ScenarioRunDetail right = get(ctx, b);
    ObjectNode out = json.createObjectNode();
    out.set("a", json.valueToTree(left.run()));
    out.set("b", json.valueToTree(right.run()));
    ArrayNode rows = out.putArray("stages");
    int differences = 0;
    for (var st : ScenarioEvaluator.STAGES) {
      String sa = statusOf(left, st.no());
      String sb = statusOf(right, st.no());
      ObjectNode row = rows.addObject();
      row.put("stageNo", st.no());
      row.put("title", st.title());
      row.put("a", sa);
      row.put("b", sb);
      row.put("same", sa.equals(sb));
      if (!sa.equals(sb)) {
        differences++;
      }
    }
    out.put("stageDifferences", differences);
    out.put(
        "note",
        "Each run uses its own synthetic people and sources, so identifiers differ by design;"
            + " the comparison is of what each stage achieved.");
    return out;
  }

  /** The run's complete evidence report as one JSON document with its own SHA-256. */
  public JsonNode report(CommandContext ctx, UUID runId) {
    ScenarioRunDetail d = get(ctx, runId);
    ObjectNode r = json.createObjectNode();
    r.put("report", "CONTINUUM end-to-end security governance scenario");
    r.put(
        "syntheticNotice",
        "Every person, account, source and record in this report is synthetic and fictional.");
    r.put("generatedAt", TimeSupport.now(clock).toString());
    r.set("run", json.valueToTree(d.run()));
    r.set("dataset", d.dataset());
    r.put("datasetSha256", d.run().datasetHash());
    r.set("stages", json.valueToTree(d.stages()));
    r.set("executionHistory", json.valueToTree(d.history()));
    r.set("replays", json.valueToTree(d.replays()));
    r.set("identifiers", d.subject());
    ArrayNode limits = r.putArray("limitations");
    limits.add(
        "Synthetic sources only: the HR system and identity provider are CONTINUUM's synthetic"
            + " connectors, not real systems.");
    limits.add(
        "The synthetic identity provider keeps its state in the application's memory; after a"
            + " restart, earlier runs can be inspected and replayed but their source can no longer"
            + " be read back.");
    limits.add(
        "The AI stage depends on a provider being configured; where none is, the stage is"
            + " BLOCKED and every deterministic stage is unaffected.");
    r.put("reportSha256", sha256(json.writeValueAsString(r)));
    return r;
  }

  // -------------------------------------------------------------------------------- helpers

  private void requireShowcaseTenant() {
    if (!properties.isShowcase(repository.currentTenantSlug().orElse(null))) {
      throw new AuthorisationDeniedException(
          Action.SCENARIO_RUN.code(),
          "This organisation is not designated as a synthetic showcase organisation");
    }
  }

  private ObjectNode requester(CommandContext ctx) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          ObjectNode r = json.createObjectNode();
          r.put("actorId", ctx.actor().id().toString());
          r.put("actorType", ctx.actor().type().name());
          ObjectNode decisions = r.putObject("decisions");
          for (Action a :
              List.of(
                  Action.SCENARIO_READ,
                  Action.SCENARIO_RUN,
                  Action.INVESTIGATION_CREATE,
                  Action.APPROVAL_DECIDE,
                  Action.INVESTIGATION_EXPORT)) {
            decisions.put(a.code(), authorisation.decide(ctx, a, AuthzContext.NONE).allowed());
          }
          return r;
        });
  }

  private ScenarioRunSummary summary(RunRow run) {
    List<StageRow> latest = repository.latestStages(run.runId());
    StageRow finished = latest.stream().filter(r -> r.stageNo() == 0).findFirst().orElse(null);
    long complete =
        latest.stream()
            .filter(r -> r.stageNo() > 0 && r.status().equals(ScenarioEvaluator.COMPLETE))
            .count();
    String status;
    String summary;
    if (finished != null) {
      status = finished.status();
      summary = finished.summary();
    } else if (run.runId().equals(runner.current())) {
      status = "RUNNING";
      summary =
          "Executing: "
              + latest.size()
              + " of "
              + ScenarioEvaluator.STAGES.size()
              + " stages evaluated so far.";
    } else {
      status = "INTERRUPTED";
      summary =
          "The run stopped before it finished (for example the application restarted); "
              + latest.size()
              + " stages were evaluated.";
    }
    return new ScenarioRunSummary(
        run.runId(),
        run.runNo(),
        run.kind(),
        run.label(),
        run.requestedAt(),
        run.datasetHash(),
        status,
        summary,
        complete,
        ScenarioEvaluator.STAGES.size());
  }

  private ScenarioStageView stage(StageRow r) {
    String title = r.stageNo() == 0 ? "Run finished" : ScenarioEvaluator.stage(r.stageNo()).title();
    JsonNode detail = json.readTree(r.detail());
    if (r.stageNo() == 0) {
      // The run's identifiers are returned once, as the run's subject.
      ObjectNode copy = (ObjectNode) detail.deepCopy();
      copy.remove("subject");
      detail = copy;
    }
    return new ScenarioStageView(
        r.stageNo(), r.stageKey(), title, r.status(), r.summary(), detail, r.recordedAt());
  }

  private static String statusOf(ScenarioRunDetail d, int stageNo) {
    return d.stages().stream()
        .filter(s -> s.stageNo() == stageNo)
        .map(ScenarioStageView::status)
        .findFirst()
        .orElse("NOT_EVALUATED");
  }

  private static String sha256(String text) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is unavailable", e);
    }
  }
}
