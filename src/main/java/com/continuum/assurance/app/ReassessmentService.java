package com.continuum.assurance.app;

import com.continuum.assurance.app.RunCurrencyService.ReasonView;
import com.continuum.assurance.domain.ControlFamilies;
import com.continuum.assurance.persistence.AssuranceRepository;
import com.continuum.assurance.persistence.AssuranceRepository.FindingRow;
import com.continuum.assurance.persistence.AssuranceRepository.ReassessmentRow;
import com.continuum.assurance.persistence.AssuranceRepository.RunRow;
import com.continuum.assurance.persistence.AssuranceRepository.TestResultRow;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A person starts a reassessment of a run whose inputs changed (AP-3 M3, ADR-034). A new run is
 * made with the same assessment version and the current tests; the original run, its findings, its
 * reviews and its signed decisions are never touched. What differed is recorded, using tokens only,
 * so the record holds no personal data and survives erasure of the underlying rows.
 */
@Service
public class ReassessmentService {

  public record ReassessmentView(
      UUID reassessmentId,
      UUID priorRunId,
      UUID newRunId,
      String reason,
      List<ReasonView> staleReasons,
      JsonNode differences,
      UUID startedBy,
      Instant startedAt) {}

  private final AssuranceRepository repository;
  private final RunService runs;
  private final RunCurrencyService currency;
  private final ControlFamilies families;
  private final AuthorisationService authorisation;
  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final SubjectVault vault;
  private final Clock clock;
  private final JsonMapper json;

  public ReassessmentService(
      AssuranceRepository repository,
      RunService runs,
      RunCurrencyService currency,
      ControlFamilies families,
      AuthorisationService authorisation,
      CommandRunner runner,
      TenantTransactions transactions,
      SubjectVault vault,
      Clock clock,
      JsonMapper json) {
    this.repository = repository;
    this.runs = runs;
    this.currency = currency;
    this.families = families;
    this.authorisation = authorisation;
    this.runner = runner;
    this.transactions = transactions;
    this.vault = vault;
    this.clock = clock;
    this.json = json;
  }

  /**
   * Reassesses {@code priorRunId}. {@code snapshotIds} may name the snapshots to use per kind; any
   * kind not named uses the newest snapshot of that kind.
   */
  public ReassessmentView reassess(
      CommandContext ctx, UUID priorRunId, String reason, Map<String, UUID> snapshotIds) {
    if (reason == null || reason.isBlank()) {
      throw new ValidationException("REASON_REQUIRED", "A reassessment needs a reason");
    }
    if (reason.length() > 2000) {
      throw new ValidationException("REASON_TOO_LONG", "The reason is limited to 2000 characters");
    }
    return runner.execute(
        ctx,
        "assurance.run.reassess",
        scope -> {
          authorisation.require(ctx, Action.ASSURANCE_RUN_EXECUTE);
          RunRow prior =
              repository.run(priorRunId).orElseThrow(() -> new NotFoundException("Run not found"));
          if (!"COMPLETED".equals(prior.status())) {
            throw new ConflictException(
                "RUN_NOT_COMPLETED", "Only a completed run can be reassessed");
          }
          var version = repository.version(prior.versionId()).orElseThrow();
          var family = families.require(version.controlFamily());
          List<ReasonView> staleReasons = currency.reasonsOf(ctx.tenantId(), priorRunId);

          Map<String, UUID> chosen = new LinkedHashMap<>();
          for (String kind : family.requiredSnapshotKinds()) {
            UUID id = snapshotIds == null ? null : snapshotIds.get(kind);
            if (id == null) {
              id =
                  repository.snapshots(kind, 1).stream()
                      .findFirst()
                      .map(AssuranceRepository.SnapshotRow::snapshotId)
                      .orElse(null);
            }
            if (id == null) {
              throw new ValidationException(
                  "SNAPSHOT_REQUIRED", "No " + kind + " snapshot exists to reassess with");
            }
            chosen.put(kind, id);
          }

          RunService.RunDetail created = runs.startInScope(ctx, scope, prior.versionId(), chosen);
          UUID newRunId = created.run().runId();
          RunRow next = repository.run(newRunId).orElseThrow();
          ObjectNode differences = differences(prior, next, staleReasons);
          UUID id = UUID.randomUUID();
          Instant now = clock.instant();
          repository.insertReassessment(
              new ReassessmentRow(
                  id,
                  priorRunId,
                  newRunId,
                  reason.strip(),
                  write(staleReasons),
                  write(differences),
                  ctx.actor().id(),
                  now));
          scope
              .detail("reassessmentId", id.toString())
              .detail("priorRunId", priorRunId.toString())
              .detail("newRunId", newRunId.toString())
              .detail("staleReasons", staleReasons.size());
          String stored = write(differences);
          return new ReassessmentView(
              id,
              priorRunId,
              newRunId,
              reason.strip(),
              staleReasons,
              read(vault.revealer(ctx.tenantId(), List.of(stored)).json(stored)),
              ctx.actor().id(),
              now);
        });
  }

  public List<ReassessmentView> list(CommandContext ctx, UUID runId) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ASSURANCE_RUN_READ);
          repository.run(runId).orElseThrow(() -> new NotFoundException("Run not found"));
          return repository.reassessmentsOf(runId).stream().map(this::view).toList();
        });
  }

  List<ReassessmentView> reassessmentsInTransaction(UUID runId) {
    return repository.reassessmentsOf(runId).stream().map(this::view).toList();
  }

  /**
   * The stored record keeps subject identifiers as vault tokens (so an erasure removes them); the
   * view reveals them for the reader, as runs and reviews do. An erased subject reads as erased.
   */
  ReassessmentView view(ReassessmentRow r) {
    SubjectVault.Revealer reveal =
        vault.revealer(
            com.continuum.platform.tenancy.TenantContext.require(),
            List.of(r.differences(), r.staleReasons()));
    return new ReassessmentView(
        r.reassessmentId(),
        r.priorRunId(),
        r.newRunId(),
        r.reason(),
        readReasons(reveal.json(r.staleReasons())),
        read(reveal.json(r.differences())),
        r.startedBy(),
        r.startedAt());
  }

  // ------------------------------------------------------------------------------- differences

  private ObjectNode differences(RunRow prior, RunRow next, List<ReasonView> staleReasons) {
    ObjectNode d = json.createObjectNode();
    d.set("verdict", change(prior.verdict(), next.verdict()));
    d.put(
        "resultHashChanged",
        !java.util.Objects.equals(prior.resultHashHex(), next.resultHashHex()));

    ObjectNode snaps = json.createObjectNode();
    snaps.set("HR", change(prior.hrSnapshotId(), next.hrSnapshotId()));
    snaps.set("IDENTITY", change(prior.identitySnapshotId(), next.identitySnapshotId()));
    if (prior.decisionSnapshotId() != null || next.decisionSnapshotId() != null) {
      snaps.set("REVIEW_DECISION", change(prior.decisionSnapshotId(), next.decisionSnapshotId()));
    }
    d.set("snapshots", snaps);

    // Which version of which evidence each side used (the snapshot hides this behind an id).
    ObjectNode versions = json.createObjectNode();
    versions.set("HR", evidenceChange(prior.hrSnapshotId(), next.hrSnapshotId()));
    versions.set("IDENTITY", evidenceChange(prior.identitySnapshotId(), next.identitySnapshotId()));
    if (prior.decisionSnapshotId() != null || next.decisionSnapshotId() != null) {
      versions.set(
          "REVIEW_DECISION", evidenceChange(prior.decisionSnapshotId(), next.decisionSnapshotId()));
    }
    d.set("evidenceVersions", versions);

    Map<String, TestResultRow> before = byTest(repository.testResults(prior.runId()));
    Map<String, TestResultRow> after = byTest(repository.testResults(next.runId()));
    ArrayNode tests = json.createArrayNode();
    for (String id : new LinkedHashSet<>(merge(before.keySet(), after.keySet()))) {
      TestResultRow a = before.get(id);
      TestResultRow b = after.get(id);
      Integer av = a == null ? null : a.testVersion();
      Integer bv = b == null ? null : b.testVersion();
      String ao = a == null ? null : a.outcome();
      String bo = b == null ? null : b.outcome();
      if (!java.util.Objects.equals(av, bv) || !java.util.Objects.equals(ao, bo)) {
        ObjectNode t = json.createObjectNode();
        t.put("testId", id);
        t.put("versionFrom", av);
        t.put("versionTo", bv);
        t.put("outcomeFrom", ao);
        t.put("outcomeTo", bo);
        tests.add(t);
      }
    }
    d.set("tests", tests);

    Map<String, FindingRow> fa = byKey(repository.findings(prior.runId()));
    Map<String, FindingRow> fb = byKey(repository.findings(next.runId()));
    ArrayNode added = json.createArrayNode();
    ArrayNode removed = json.createArrayNode();
    int unchanged = 0;
    for (var e : fb.entrySet()) {
      if (fa.containsKey(e.getKey())) {
        unchanged++;
      } else {
        added.add(findingNode(e.getValue()));
      }
    }
    for (var e : fa.entrySet()) {
      if (!fb.containsKey(e.getKey())) {
        removed.add(findingNode(e.getValue()));
      }
    }
    ObjectNode findings = json.createObjectNode();
    findings.set("added", added);
    findings.set("removed", removed);
    findings.put("unchanged", unchanged);
    d.set("findings", findings);

    ArrayNode inputs = json.createArrayNode();
    staleReasons.forEach(r -> inputs.add(r.reason() + ": " + r.detail()));
    d.set("inputsThatChanged", inputs);
    d.put(
        "note",
        "The original run, its findings, reviews and signed decisions are unchanged. This record"
            + " holds identifiers and tokens only.");
    return d;
  }

  private ObjectNode change(Object from, Object to) {
    ObjectNode n = json.createObjectNode();
    n.put("from", from == null ? null : from.toString());
    n.put("to", to == null ? null : to.toString());
    n.put("changed", !java.util.Objects.equals(from, to));
    return n;
  }

  private ObjectNode evidenceChange(UUID from, UUID to) {
    ObjectNode n = json.createObjectNode();
    n.set("from", evidenceOf(from));
    n.set("to", evidenceOf(to));
    n.put("changed", !java.util.Objects.equals(from, to));
    return n;
  }

  /** Reference, version and content hash of the evidence behind a snapshot (identifiers only). */
  private JsonNode evidenceOf(UUID snapshotId) {
    if (snapshotId == null) {
      return json.nullNode();
    }
    return repository
        .snapshot(snapshotId)
        .flatMap(sn -> repository.evidence(sn.evidenceId()))
        .<JsonNode>map(
            e -> {
              ObjectNode n = json.createObjectNode();
              n.put("logicalRef", e.logicalRef());
              n.put("version", e.version());
              n.put("sha256", java.util.HexFormat.of().formatHex(e.sha256()));
              return n;
            })
        .orElse(json.nullNode());
  }

  private ObjectNode findingNode(FindingRow f) {
    ObjectNode n = json.createObjectNode();
    n.put("testId", f.testId());
    n.put("type", f.type());
    n.put("classification", f.classification());
    n.put("severity", f.severity());
    n.put("subject", f.subjectRef());
    return n;
  }

  private static Map<String, TestResultRow> byTest(List<TestResultRow> rows) {
    return rows.stream()
        .collect(Collectors.toMap(TestResultRow::testId, r -> r, (x, y) -> x, LinkedHashMap::new));
  }

  private static Map<String, FindingRow> byKey(List<FindingRow> rows) {
    Map<String, FindingRow> m = new LinkedHashMap<>();
    for (FindingRow f : rows) {
      m.putIfAbsent(f.testId() + "|" + f.type() + "|" + f.subjectRef(), f);
    }
    return m;
  }

  private static Set<String> merge(Set<String> a, Set<String> b) {
    Set<String> out = new LinkedHashSet<>(a);
    out.addAll(b);
    return out;
  }

  private String write(Object o) {
    try {
      return json.writeValueAsString(o);
    } catch (JacksonException e) {
      throw new IllegalStateException(e);
    }
  }

  private JsonNode read(String text) {
    try {
      return json.readTree(text);
    } catch (JacksonException e) {
      throw new IllegalStateException(e);
    }
  }

  private List<ReasonView> readReasons(String text) {
    List<ReasonView> out = new ArrayList<>();
    for (JsonNode n : read(text)) {
      Map<String, Object> facts = new LinkedHashMap<>();
      if (n.has("facts") && n.get("facts").isObject()) {
        n.get("facts")
            .properties()
            .forEach(e -> facts.put(e.getKey(), json.convertValue(e.getValue(), Object.class)));
      }
      out.add(new ReasonView(n.get("reason").asString(), n.get("detail").asString(), facts));
    }
    return out;
  }
}
