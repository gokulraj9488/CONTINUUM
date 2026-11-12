package com.continuum.intelligence.app;

import com.continuum.intelligence.domain.EvaluationResult;
import com.continuum.intelligence.domain.EvaluationResult.Outcome;
import com.continuum.intelligence.domain.Rule;
import com.continuum.intelligence.persistence.IntelligenceRepository;
import com.continuum.intelligence.persistence.IntelligenceRepository.EvaluationRow;
import com.continuum.intelligence.persistence.IntelligenceRepository.RuleVersionRow;
import com.continuum.memory.app.MemoryQueryService;
import com.continuum.memory.app.MemoryQueryService.RecordedFactRef;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Dry-run and replay: ways to ask "what would this rule say" and "does the system still say what it
 * said", without touching anything live.
 *
 * <ul>
 *   <li><b>Dry-run</b> evaluates a rule version (active or not) against the facts recorded in a
 *       historical window, each at the moment it was recorded, and reports what it would have
 *       found. It never creates or changes a finding; the run result enforces that with a database
 *       check that the number of finding versions is unchanged.
 *   <li><b>Replay</b> re-evaluates stored live evaluations at their stored valid, known and
 *       evaluation times against the same rule version and compares result hashes. Because memory
 *       is immutable and bitemporal, an unchanged system reproduces every result exactly. The
 *       report states what differs and why when it does.
 * </ul>
 *
 * Replay re-evaluates; it never re-runs ingestion, which would write facts.
 */
@Service
public class ReplayService {

  public record RunView(
      UUID runId, String kind, String ruleKey, int ruleVersion, JsonNode report) {}

  private static final int DEFAULT_LIMIT = 5_000;
  private static final int MAX_LIMIT = 100_000;
  private static final int SAMPLE = 25;

  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final IntelligenceRepository repository;
  private final MemoryQueryService queries;
  private final EvaluationService evaluation;
  private final RuleCatalog catalog;
  private final JsonMapper json;
  private final Clock clock;

  public ReplayService(
      CommandRunner runner,
      TenantTransactions transactions,
      AuthorisationService authorisation,
      IntelligenceRepository repository,
      MemoryQueryService queries,
      EvaluationService evaluation,
      RuleCatalog catalog,
      JsonMapper json,
      Clock clock) {
    this.runner = runner;
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.repository = repository;
    this.queries = queries;
    this.evaluation = evaluation;
    this.catalog = catalog;
    this.json = json;
    this.clock = clock;
  }

  public RunView dryRun(
      CommandContext ctx, String ruleKey, int version, Instant from, Instant to, Integer limit) {
    int cap = limit == null ? DEFAULT_LIMIT : Math.max(1, Math.min(limit, MAX_LIMIT));
    return runner.execute(
        ctx,
        "intelligence.run.dry_run",
        scope -> {
          authorisation.require(ctx, Action.REPLAY_RUN);
          if (from == null || to == null || !to.isAfter(from)) {
            throw new ValidationException(
                "WINDOW_INVALID", "A window with from before to is required");
          }
          RuleVersionRow row =
              repository
                  .findRuleVersion(ruleKey, version)
                  .orElseThrow(() -> new NotFoundException("Rule version not found"));
          Rule rule = catalog.parse(row.documentJson());
          long started = System.nanoTime();
          Instant now = TimeSupport.now(clock);
          UUID runId = UUID.randomUUID();
          repository.insertRun(
              runId,
              "DRY_RUN",
              ruleKey,
              version,
              scopeJson(from, to, cap),
              ctx.actor().id(),
              now,
              scope.commandId());
          long before = repository.countFindingVersions();

          List<String> predicates =
              rule.triggers().stream()
                  .map(t -> t.predicate())
                  .filter(p -> !p.startsWith("@"))
                  .distinct()
                  .toList();
          List<RecordedFactRef> triggers =
              predicates.isEmpty()
                  ? List.of()
                  : queries.factsRecordedBetween(ctx, predicates, from, to, cap + 1);
          boolean truncated = triggers.size() > cap;
          if (truncated) {
            triggers = triggers.subList(0, cap);
          }

          int evaluated = 0;
          Map<String, Integer> outcomes =
              new TreeMap<>(Map.of("MATCH", 0, "NO_MATCH", 0, "INDETERMINATE", 0));
          Map<String, Integer> unknowns = new TreeMap<>();
          Set<UUID> wouldCreate = new LinkedHashSet<>();
          Set<UUID> alreadyLive = new LinkedHashSet<>();
          List<Map<String, Object>> sample = new ArrayList<>();
          for (RecordedFactRef t : triggers) {
            Set<UUID> roots =
                evaluation.rootsFor(
                    ctx,
                    rule,
                    t.predicate(),
                    t.subjectEntityId(),
                    t.objectEntityId(),
                    t.recordedAt());
            for (UUID root : roots) {
              EvaluationResult r =
                  evaluation.evaluateAt(
                      ctx, rule, root, t.recordedAt(), t.recordedAt(), t.recordedAt());
              evaluated++;
              outcomes.merge(r.outcome().name(), 1, Integer::sum);
              r.unknowns().forEach(u -> unknowns.merge(u.code(), 1, Integer::sum));
              if (r.outcome() == Outcome.MATCH) {
                if (wouldCreate.add(root)) {
                  if (repository
                      .latestEpisode(FindingService.keyFor(TenantContext.require(), r))
                      .isPresent()) {
                    alreadyLive.add(root);
                  }
                  if (sample.size() < SAMPLE) {
                    Map<String, Object> s = new LinkedHashMap<>();
                    s.put("rootEntityId", root.toString());
                    s.put("severity", r.severity());
                    s.put("resultHash", r.resultHash());
                    sample.add(s);
                  }
                  repository.insertEvaluation(
                      new EvaluationRow(
                          UUID.randomUUID(),
                          runId,
                          "DRY_RUN",
                          ruleKey,
                          version,
                          root,
                          "FACT",
                          t.factId().toString(),
                          t.recordedAt(),
                          t.recordedAt(),
                          t.recordedAt(),
                          r.outcome().name(),
                          r.resultHash(),
                          json.writeValueAsString(r.trace()),
                          r.citedFactIds()),
                      now,
                      scope.commandId());
                }
              }
            }
          }
          long after = repository.countFindingVersions();
          if (after != before) {
            throw new IllegalStateException("A dry-run changed live findings");
          }

          Map<String, Object> report = new LinkedHashMap<>();
          report.put("kind", "DRY_RUN");
          report.put("ruleKey", ruleKey);
          report.put("ruleVersion", version);
          report.put("window", Map.of("from", from.toString(), "to", to.toString()));
          report.put("triggerFactsConsidered", triggers.size());
          report.put("truncated", truncated);
          report.put("evaluations", evaluated);
          report.put("outcomes", outcomes);
          report.put("wouldCreateFindings", wouldCreate.size());
          report.put("alreadyHaveALiveFinding", alreadyLive.size());
          report.put("unknownCounts", unknowns);
          report.put("sample", sample);
          report.put("liveFindingVersionsBefore", before);
          report.put("liveFindingVersionsAfter", after);
          return finish(
              scope,
              runId,
              ruleKey,
              version,
              "DRY_RUN",
              report,
              evaluated,
              outcomes.get("MATCH"),
              0,
              0,
              wouldCreate.size(),
              before,
              after,
              now,
              started);
        });
  }

  public RunView replay(CommandContext ctx, String ruleKey, int version, Integer limit) {
    int cap = limit == null ? DEFAULT_LIMIT : Math.max(1, Math.min(limit, MAX_LIMIT));
    return runner.execute(
        ctx,
        "intelligence.run.replay",
        scope -> {
          authorisation.require(ctx, Action.REPLAY_RUN);
          RuleVersionRow row =
              repository
                  .findRuleVersion(ruleKey, version)
                  .orElseThrow(() -> new NotFoundException("Rule version not found"));
          Rule rule = catalog.parse(row.documentJson());
          long started = System.nanoTime();
          Instant now = TimeSupport.now(clock);
          UUID runId = UUID.randomUUID();
          repository.insertRun(
              runId,
              "REPLAY",
              ruleKey,
              version,
              "{\"limit\":" + cap + "}",
              ctx.actor().id(),
              now,
              scope.commandId());
          long before = repository.countFindingVersions();

          List<EvaluationRow> stored = repository.liveEvaluations(ruleKey, version, cap);
          int identical = 0;
          int different = 0;
          int findingChecked = 0;
          int findingIdentical = 0;
          List<Map<String, Object>> differences = new ArrayList<>();
          for (EvaluationRow e : stored) {
            EvaluationResult r =
                evaluation.evaluateAt(
                    ctx, rule, e.rootEntityId(), e.validAt(), e.knownAt(), e.evaluatedAt());
            boolean same = r.resultHash().equals(e.resultHashHex());
            if (same) {
              identical++;
            } else {
              different++;
              if (differences.size() < SAMPLE) {
                differences.add(difference(e, r));
              }
            }
            var storedContent = repository.findingContentHashOfEvaluation(e.evaluationId());
            if (storedContent.isPresent()) {
              findingChecked++;
              if (storedContent.get().equals(FindingService.contentHash(r))) {
                findingIdentical++;
              }
            }
          }
          long after = repository.countFindingVersions();
          if (after != before) {
            throw new IllegalStateException("A replay changed live findings");
          }
          Map<String, Object> report = new LinkedHashMap<>();
          report.put("kind", "REPLAY");
          report.put("ruleKey", ruleKey);
          report.put("ruleVersion", version);
          report.put("evaluations", stored.size());
          report.put("identical", identical);
          report.put("different", different);
          report.put("allIdentical", different == 0);
          report.put("findingContentChecked", findingChecked);
          report.put("findingContentIdentical", findingIdentical);
          report.put("differences", differences);
          report.put("liveFindingVersionsBefore", before);
          report.put("liveFindingVersionsAfter", after);
          return finish(
              scope,
              runId,
              ruleKey,
              version,
              "REPLAY",
              report,
              stored.size(),
              0,
              identical,
              different,
              0,
              before,
              after,
              now,
              started);
        });
  }

  public RunView get(CommandContext ctx, UUID runId) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.REPLAY_RUN);
          var run =
              repository.findRun(runId).orElseThrow(() -> new NotFoundException("Run not found"));
          String report =
              repository
                  .runReport(runId)
                  .orElseThrow(() -> new NotFoundException("Run not complete"));
          return new RunView(
              run.runId(), run.kind(), run.ruleKey(), run.ruleVersion(), json.readTree(report));
        });
  }

  // ---------------------------------------------------------------- helpers

  private RunView finish(
      com.continuum.platform.command.CommandScope scope,
      UUID runId,
      String ruleKey,
      int version,
      String kind,
      Map<String, Object> report,
      int evaluated,
      int matches,
      int identical,
      int different,
      int wouldCreate,
      long before,
      long after,
      Instant now,
      long startedNanos) {
    String deterministic = json.writeValueAsString(report);
    // Timing is useful to read but is not part of what makes a run reproducible.
    report.put("elapsedMillis", (System.nanoTime() - startedNanos) / 1_000_000);
    String full = json.writeValueAsString(report);
    repository.insertRunResult(
        runId,
        evaluated,
        matches,
        identical,
        different,
        wouldCreate,
        before,
        after,
        full,
        sha256(deterministic),
        now);
    scope.detail("runId", runId);
    scope.detail("kind", kind);
    scope.detail("evaluations", evaluated);
    return new RunView(runId, kind, ruleKey, version, json.readTree(full));
  }

  private String scopeJson(Instant from, Instant to, int limit) {
    return json.writeValueAsString(
        Map.of("from", from.toString(), "to", to.toString(), "limit", limit));
  }

  private Map<String, Object> difference(EvaluationRow stored, EvaluationResult now) {
    Map<String, Object> d = new LinkedHashMap<>();
    d.put("evaluationId", stored.evaluationId().toString());
    d.put("rootEntityId", stored.rootEntityId().toString());
    d.put("storedOutcome", stored.result());
    d.put("replayedOutcome", now.outcome().name());
    List<UUID> before = stored.inputFactIds();
    d.put(
        "inputFactsRemoved", before.stream().filter(f -> !now.citedFactIds().contains(f)).count());
    d.put("inputFactsAdded", now.citedFactIds().stream().filter(f -> !before.contains(f)).count());
    d.put(
        "reason",
        !stored.result().equals(now.outcome().name())
            ? "the outcome changed"
            : "the cited facts or their content changed");
    return d;
  }

  private static byte[] sha256(String text) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
