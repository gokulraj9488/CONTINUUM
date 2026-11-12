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
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.LongAdder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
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

  private static final Logger log = LoggerFactory.getLogger(ReplayService.class);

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

  /** The earliest match seen for a root; "earliest" makes the report independent of slice order. */
  private record MatchSample(Instant recordedAt, UUID factId, String severity, String resultHash) {
    MatchSample earlier(MatchSample other) {
      int c = recordedAt.compareTo(other.recordedAt);
      if (c == 0) {
        c = factId.compareTo(other.factId);
      }
      return c <= 0 ? this : other;
    }
  }

  /** Thread-safe totals of a dry-run, merged from one or more slices. */
  private static final class DryRunTotals {
    final LongAdder triggers = new LongAdder();
    final LongAdder evaluated = new LongAdder();
    final Map<String, LongAdder> outcomes = new ConcurrentHashMap<>();
    final Map<String, LongAdder> unknowns = new ConcurrentHashMap<>();
    final Map<UUID, MatchSample> wouldCreate = new ConcurrentHashMap<>();
    final Set<UUID> alreadyLive = ConcurrentHashMap.newKeySet();
    volatile boolean truncated;

    void outcome(String name) {
      outcomes.computeIfAbsent(name, k -> new LongAdder()).increment();
    }

    void unknown(String code) {
      unknowns.computeIfAbsent(code, k -> new LongAdder()).increment();
    }
  }

  private record DryRunStart(UUID runId, Rule rule, Instant now, long before) {}

  /** The bounded, single-transaction dry-run behind the API (at most MAX_LIMIT triggers). */
  public RunView dryRun(
      CommandContext ctx, String ruleKey, int version, Instant from, Instant to, Integer limit) {
    int cap = limit == null ? DEFAULT_LIMIT : Math.max(1, Math.min(limit, MAX_LIMIT));
    return runner.execute(
        ctx,
        "intelligence.run.dry_run",
        scope -> {
          long started = System.nanoTime();
          DryRunStart start = startRun(ctx, scope, ruleKey, version, from, to, cap);
          DryRunTotals totals = new DryRunTotals();
          evaluateSlice(ctx, scope, start, ruleKey, version, from, to, cap, totals);
          return finishRun(scope, start, ruleKey, version, from, to, totals, started);
        });
  }

  /**
   * The same dry-run for a window too large for one transaction: the window is cut into time slices
   * that are evaluated as separate audited commands, several at a time, and merged into one run and
   * one report. Slices only partition the facts recorded in the window, so the totals are the same
   * as for one pass; the sample of matches is the earliest match per root so the report does not
   * depend on which slice finished first.
   */
  public RunView dryRunSliced(
      CommandContext ctx,
      String ruleKey,
      int version,
      Instant from,
      Instant to,
      Duration slice,
      int parallelism) {
    if (slice == null || slice.isNegative() || slice.isZero() || parallelism < 1) {
      throw new ValidationException("SLICE_INVALID", "A positive slice and parallelism are needed");
    }
    long started = System.nanoTime();
    DryRunStart start =
        runner.execute(
            ctx,
            "intelligence.run.dry_run_start",
            scope -> startRun(ctx, scope, ruleKey, version, from, to, 0));
    DryRunTotals totals = new DryRunTotals();
    ExecutorService pool = Executors.newFixedThreadPool(parallelism);
    try {
      List<Future<?>> futures = new ArrayList<>();
      for (Instant at = from; at.isBefore(to); at = at.plus(slice)) {
        Instant sliceFrom = at;
        Instant sliceTo = at.plus(slice).isAfter(to) ? to : at.plus(slice);
        futures.add(
            pool.submit(
                () ->
                    runner.execute(
                        ctx,
                        "intelligence.run.dry_run_slice",
                        scope -> {
                          authorisation.require(ctx, Action.REPLAY_RUN);
                          evaluateSlice(
                              ctx,
                              scope,
                              start,
                              ruleKey,
                              version,
                              sliceFrom,
                              sliceTo,
                              Integer.MAX_VALUE - 1,
                              totals);
                          return null;
                        })));
      }
      int finished = 0;
      for (Future<?> f : futures) {
        try {
          f.get();
          finished++;
          if (finished % 20 == 0 || finished == futures.size()) {
            log.info(
                "dry-run progress: {}/{} slices, {} evaluations so far",
                finished,
                futures.size(),
                totals.evaluated.sum());
          }
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException("Dry-run interrupted", e);
        } catch (ExecutionException e) {
          throw new IllegalStateException(
              "A dry-run slice failed: " + e.getCause().getClass().getSimpleName(), e.getCause());
        }
      }
    } finally {
      pool.shutdownNow();
    }
    return runner.execute(
        ctx,
        "intelligence.run.dry_run_finish",
        scope -> {
          authorisation.require(ctx, Action.REPLAY_RUN);
          return finishRun(scope, start, ruleKey, version, from, to, totals, started);
        });
  }

  private DryRunStart startRun(
      CommandContext ctx,
      CommandScope scope,
      String ruleKey,
      int version,
      Instant from,
      Instant to,
      int cap) {
    authorisation.require(ctx, Action.REPLAY_RUN);
    if (from == null || to == null || !to.isAfter(from)) {
      throw new ValidationException("WINDOW_INVALID", "A window with from before to is required");
    }
    RuleVersionRow row =
        repository
            .findRuleVersion(ruleKey, version)
            .orElseThrow(() -> new NotFoundException("Rule version not found"));
    Rule rule = catalog.parse(row.documentJson());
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
    return new DryRunStart(runId, rule, now, repository.countFindingVersions());
  }

  private void evaluateSlice(
      CommandContext ctx,
      CommandScope scope,
      DryRunStart start,
      String ruleKey,
      int version,
      Instant from,
      Instant to,
      int cap,
      DryRunTotals totals) {
    Rule rule = start.rule();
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
    if (triggers.size() > cap) {
      totals.truncated = true;
      triggers = triggers.subList(0, cap);
    }
    totals.triggers.add(triggers.size());
    for (RecordedFactRef t : triggers) {
      Set<UUID> roots =
          evaluation.rootsFor(
              ctx, rule, t.predicate(), t.subjectEntityId(), t.objectEntityId(), t.recordedAt());
      for (UUID root : roots) {
        EvaluationResult r =
            evaluation.evaluateAt(ctx, rule, root, t.recordedAt(), t.recordedAt(), t.recordedAt());
        totals.evaluated.increment();
        totals.outcome(r.outcome().name());
        r.unknowns().forEach(u -> totals.unknown(u.code()));
        if (r.outcome() != Outcome.MATCH) {
          continue;
        }
        MatchSample sample =
            new MatchSample(t.recordedAt(), t.factId(), r.severity(), r.resultHash());
        MatchSample previous = totals.wouldCreate.putIfAbsent(root, sample);
        if (previous != null) {
          totals.wouldCreate.merge(root, sample, MatchSample::earlier);
          continue;
        }
        if (repository
            .latestEpisode(FindingService.keyFor(TenantContext.require(), r))
            .isPresent()) {
          totals.alreadyLive.add(root);
        }
        repository.insertEvaluation(
            new EvaluationRow(
                UUID.randomUUID(),
                start.runId(),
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
            start.now(),
            scope.commandId());
      }
    }
  }

  private RunView finishRun(
      CommandScope scope,
      DryRunStart start,
      String ruleKey,
      int version,
      Instant from,
      Instant to,
      DryRunTotals totals,
      long startedNanos) {
    long after = repository.countFindingVersions();
    if (after != start.before()) {
      throw new IllegalStateException("A dry-run changed live findings");
    }
    Map<String, Long> outcomes =
        new TreeMap<>(Map.of("MATCH", 0L, "NO_MATCH", 0L, "INDETERMINATE", 0L));
    totals.outcomes.forEach((k, v) -> outcomes.put(k, v.sum()));
    Map<String, Long> unknowns = new TreeMap<>();
    totals.unknowns.forEach((k, v) -> unknowns.put(k, v.sum()));
    List<Map<String, Object>> sample = new ArrayList<>();
    totals.wouldCreate.entrySet().stream()
        .sorted(Map.Entry.comparingByKey())
        .limit(SAMPLE)
        .forEach(
            e -> {
              Map<String, Object> s = new LinkedHashMap<>();
              s.put("rootEntityId", e.getKey().toString());
              s.put("severity", e.getValue().severity());
              s.put("resultHash", e.getValue().resultHash());
              sample.add(s);
            });
    int evaluated = Math.toIntExact(totals.evaluated.sum());
    Map<String, Object> report = new LinkedHashMap<>();
    report.put("kind", "DRY_RUN");
    report.put("ruleKey", ruleKey);
    report.put("ruleVersion", version);
    report.put("window", Map.of("from", from.toString(), "to", to.toString()));
    report.put("triggerFactsConsidered", totals.triggers.sum());
    report.put("truncated", totals.truncated);
    report.put("evaluations", evaluated);
    report.put("outcomes", outcomes);
    report.put("wouldCreateFindings", totals.wouldCreate.size());
    report.put("alreadyHaveALiveFinding", totals.alreadyLive.size());
    report.put("unknownCounts", unknowns);
    report.put("sample", sample);
    report.put("liveFindingVersionsBefore", start.before());
    report.put("liveFindingVersionsAfter", after);
    return finish(
        scope,
        start.runId(),
        ruleKey,
        version,
        "DRY_RUN",
        report,
        evaluated,
        Math.toIntExact(outcomes.get("MATCH")),
        0,
        0,
        totals.wouldCreate.size(),
        start.before(),
        after,
        start.now(),
        startedNanos);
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
