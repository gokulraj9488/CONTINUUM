package com.continuum.assurance.app;

import com.continuum.assurance.persistence.AssuranceRepository;
import com.continuum.assurance.persistence.AssuranceRepository.RunRow;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.explain.ExplanationSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * What the AI explanation may know about one finished assurance run (AP-3, ADR-033): the stored,
 * deterministic results and the references to the evidence behind them. Read-only. Subjects are the
 * opaque vault tokens, never identities; no evidence content is included; the only free text from
 * outside CONTINUUM is the assessment producer's claim statement, marked untrusted. The AI receives
 * nothing it could use to change a run, and the port has no write method.
 */
@Component
public class RunExplanationSource implements ExplanationSource {

  public static final String KIND = "ASSURANCE_RUN";

  private final AssuranceRepository repository;
  private final RunCurrencyService currency;
  private final com.continuum.platform.authz.AuthorisationService authorisation;

  public RunExplanationSource(
      AssuranceRepository repository,
      RunCurrencyService currency,
      com.continuum.platform.authz.AuthorisationService authorisation) {
    this.repository = repository;
    this.currency = currency;
    this.authorisation = authorisation;
  }

  @Override
  public String subjectKind() {
    return KIND;
  }

  @Override
  public void requireReadable(CommandContext ctx, UUID runId) {
    authorisation.require(ctx, com.continuum.platform.authz.Action.ASSURANCE_RUN_READ);
    if (repository.run(runId).isEmpty()) {
      throw new com.continuum.platform.error.NotFoundException("Run not found");
    }
  }

  @Override
  public Optional<Explained> explain(CommandContext ctx, UUID runId) {
    Optional<RunRow> found = repository.run(runId);
    if (found.isEmpty()) {
      return Optional.empty();
    }
    RunRow run = found.get();
    List<Item> items = new ArrayList<>();
    Map<String, String> verdict = new LinkedHashMap<>();
    verdict.put("controlFamily", String.valueOf(run.controlFamily()));
    verdict.put("verdict", String.valueOf(run.verdict()));
    verdict.put("status", run.status());
    verdict.put("registryVersion", run.registryVersion());
    verdict.put("startedAt", String.valueOf(run.startedAt()));
    items.add(new Item("verdict", "VERDICT", verdict, Set.of()));

    var version = repository.version(run.versionId());
    var claimsAsserted = new LinkedHashMap<String, AssuranceRepository.ClaimRow>();
    version.ifPresent(
        v -> repository.claims(v.versionId()).forEach(c -> claimsAsserted.put(c.key(), c)));
    for (var t : repository.testResults(run.runId())) {
      Map<String, String> a = new LinkedHashMap<>();
      a.put("testId", t.testId());
      a.put("testVersion", String.valueOf(t.testVersion()));
      a.put("outcome", t.outcome());
      items.add(new Item("test:" + t.testId(), "TEST", a, Set.of()));
      if ("INCONCLUSIVE".equals(t.outcome())) {
        items.add(
            new Item(
                "limit:" + t.testId(),
                "LIMITATION",
                Map.of("kind", "TEST_INCONCLUSIVE", "testId", t.testId()),
                Set.of()));
      }
    }
    for (var c : repository.claimResults(run.runId())) {
      Map<String, String> a = new LinkedHashMap<>();
      a.put("claimType", c.type());
      a.put("outcome", c.outcome());
      a.put("testedBy", String.valueOf(c.tests()));
      Set<String> untrusted = Set.of();
      var asserted = claimsAsserted.get(c.key());
      if (asserted != null && asserted.statement() != null) {
        String s = asserted.statement();
        a.put("assertedStatement", s.length() > 200 ? s.substring(0, 200) : s);
        untrusted = Set.of("assertedStatement");
      }
      items.add(new Item("claim:" + c.key(), "CLAIM", a, untrusted));
    }
    for (var f : repository.findings(run.runId())) {
      Map<String, String> a = new LinkedHashMap<>();
      a.put("findingNo", String.valueOf(f.findingNo()));
      a.put("testId", f.testId());
      a.put("findingType", f.type());
      a.put("classification", f.classification());
      a.put("severity", f.severity());
      a.put("subjectToken", String.valueOf(f.subjectRef()));
      items.add(new Item("finding:" + f.findingNo(), "FINDING", a, Set.of()));
    }
    Map<java.util.UUID, String> status = repository.runEvidenceStatus(run.runId());
    for (var e : status.entrySet()) {
      var ev = repository.evidence(e.getKey());
      Map<String, String> a = new LinkedHashMap<>();
      a.put("purpose", ev.map(x -> x.purpose()).orElse("UNKNOWN"));
      a.put("statusAtRun", e.getValue());
      a.put("sha256Prefix", ev.map(x -> x.sha256Hex().substring(0, 12)).orElse("none"));
      a.put("purged", String.valueOf(ev.map(x -> x.purged()).orElse(true)));
      items.add(new Item("evidence:" + e.getKey(), "EVIDENCE", a, Set.of()));
      if (!"VERIFIED".equals(e.getValue()) || ev.map(x -> x.purged()).orElse(true)) {
        items.add(
            new Item(
                "limit:evidence:" + e.getKey(),
                "LIMITATION",
                Map.of("kind", "EVIDENCE_NOT_VERIFIED_OR_DELETED"),
                Set.of()));
      }
    }
    populations(items, "HR", run.hrSnapshotId());
    populations(items, "IDENTITY", run.identitySnapshotId());
    populations(items, "REVIEW_DECISION", run.decisionSnapshotId());
    var reviews = repository.reviews(run.runId());
    Map<String, String> decisions = new LinkedHashMap<>();
    decisions.put("count", String.valueOf(reviews.size()));
    decisions.put(
        "latest", reviews.isEmpty() ? "NONE" : reviews.get(reviews.size() - 1).disposition());
    items.add(new Item("decisions", "DECISION", decisions, Set.of()));
    var replays = repository.replays(run.runId());
    items.add(
        new Item(
            "replay",
            "REPLAY",
            Map.of(
                "count",
                String.valueOf(replays.size()),
                "latest",
                replays.isEmpty() ? "NONE" : replays.get(replays.size() - 1).outcome()),
            Set.of()));
    var cur = currency.inTransaction(ctx.tenantId(), run.runId());
    Map<String, String> c = new LinkedHashMap<>();
    c.put("state", cur.state());
    c.put("reassessable", String.valueOf(cur.reassessable()));
    c.put("reasons", String.join(",", cur.reasons().stream().map(r -> r.reason()).toList()));
    items.add(new Item("currency", "CURRENCY", c, Set.of()));
    return Optional.of(
        new Explained(
            run.completedAt() == null ? run.startedAt() : run.completedAt(),
            "Assurance run " + run.runId(),
            List.copyOf(items)));
  }

  private void populations(List<Item> items, String kind, UUID snapshotId) {
    if (snapshotId == null) {
      return;
    }
    repository
        .snapshot(snapshotId)
        .ifPresent(
            s -> {
              Map<String, String> a = new LinkedHashMap<>();
              a.put("kind", s.kind());
              a.put("asOf", String.valueOf(s.asOf()));
              a.put("rowsAccepted", String.valueOf(s.rowsAccepted()));
              a.put("rowsRejected", String.valueOf(s.rowsRejected()));
              items.add(new Item("population:" + kind, "POPULATION", a, Set.of()));
              if (s.rowsRejected() > 0) {
                items.add(
                    new Item(
                        "limit:population:" + kind,
                        "LIMITATION",
                        Map.of("kind", "ROWS_REJECTED", "population", kind),
                        Set.of()));
              }
            });
  }
}
