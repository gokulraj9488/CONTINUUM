package com.continuum.assurance.app;

import com.continuum.assurance.AssuranceProperties;
import com.continuum.assurance.domain.AssuranceEngine;
import com.continuum.assurance.domain.AssuranceModel.AssessedAccount;
import com.continuum.assurance.domain.AssuranceModel.AssessmentData;
import com.continuum.assurance.domain.AssuranceModel.Claim;
import com.continuum.assurance.domain.AssuranceModel.DecisionRecord;
import com.continuum.assurance.domain.AssuranceModel.EvidenceCheck;
import com.continuum.assurance.domain.AssuranceModel.HrRecord;
import com.continuum.assurance.domain.AssuranceModel.IdentityRecord;
import com.continuum.assurance.domain.AssuranceModel.Inputs;
import com.continuum.assurance.domain.AssuranceModel.Issue;
import com.continuum.assurance.domain.AssuranceModel.Outcome;
import com.continuum.assurance.domain.AssuranceModel.Policy;
import com.continuum.assurance.domain.AssuranceModel.Snapshot;
import com.continuum.assurance.domain.ControlFamilies;
import com.continuum.assurance.domain.ControlFamily;
import com.continuum.assurance.domain.ControlTest;
import com.continuum.assurance.domain.TestRegistry;
import com.continuum.assurance.persistence.AssuranceRepository;
import com.continuum.assurance.persistence.AssuranceRepository.EvidenceRow;
import com.continuum.assurance.persistence.AssuranceRepository.RunRow;
import com.continuum.assurance.persistence.AssuranceRepository.SnapshotRow;
import com.continuum.assurance.persistence.AssuranceRepository.VersionRow;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.tenancy.TenantTransactions;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Runs the versioned control tests over pinned immutable inputs, stores the outcome, and replays a
 * past run against exactly the inputs and test versions it used.
 */
@Service
public class RunService {

  public record RunSummary(
      UUID runId,
      UUID versionId,
      UUID hrSnapshotId,
      UUID identitySnapshotId,
      String registryVersion,
      String status,
      String verdict,
      String resultHash,
      Instant startedAt,
      Instant completedAt,
      UUID startedBy,
      String reviewState,
      String controlFamily,
      UUID decisionSnapshotId) {}

  public record TestView(
      String testId,
      int testVersion,
      String name,
      String outcome,
      String summary,
      JsonNode stats) {}

  public record ClaimOutcomeView(
      String key,
      String type,
      String statement,
      String basis,
      String outcome,
      List<String> tests) {}

  public record FindingView(
      int findingNo,
      String testId,
      int testVersion,
      String type,
      String classification,
      String severity,
      String subject,
      String explanation,
      JsonNode sourceRefs) {}

  public record EntryView(
      String testId,
      String provider,
      String accountId,
      String employeeRef,
      String outcome,
      boolean assessed,
      JsonNode detail) {}

  public record ReplayView(
      UUID replayId,
      UUID runId,
      String outcome,
      String originalHash,
      String recomputedHash,
      JsonNode detail,
      Instant executedAt,
      UUID executedBy) {}

  public record RunDetail(
      RunSummary run,
      List<String> verdictReasons,
      JsonNode policy,
      String verdictMeaning,
      List<TestView> tests,
      List<ClaimOutcomeView> claims,
      List<FindingView> findings,
      List<EntryView> reconciliation,
      List<ReviewService.ReviewView> reviews,
      List<ReplayView> replays) {}

  static final String VERDICT_MEANING =
      "A verdict is CONTINUUM's deterministic result of testing the assessment's claims against"
          + " independently ingested evidence. It is not a human decision: a reviewer records ACCEPT,"
          + " REJECT or QUALIFY separately.";

  private final AssuranceRepository repository;
  private final AssuranceEvidenceService evidence;
  private final TestRegistry registry;
  private final ControlFamilies families;
  private final AssuranceProperties properties;
  private final AuthorisationService authorisation;
  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final ReviewService reviews;
  private final Clock clock;
  private final JsonMapper json;
  private final SubjectVault vault;

  public RunService(
      AssuranceRepository repository,
      AssuranceEvidenceService evidence,
      TestRegistry registry,
      ControlFamilies families,
      AssuranceProperties properties,
      AuthorisationService authorisation,
      CommandRunner runner,
      TenantTransactions transactions,
      ReviewService reviews,
      Clock clock,
      JsonMapper json,
      SubjectVault vault) {
    this.vault = vault;
    this.repository = repository;
    this.evidence = evidence;
    this.registry = registry;
    this.families = families;
    this.properties = properties;
    this.authorisation = authorisation;
    this.runner = runner;
    this.transactions = transactions;
    this.reviews = reviews;
    this.clock = clock;
    this.json = json;
  }

  // ------------------------------------------------------------------------------------ start

  public RunDetail start(
      CommandContext ctx, UUID versionId, UUID hrSnapshotId, UUID identitySnapshotId) {
    return start(ctx, versionId, Map.of("HR", hrSnapshotId, "IDENTITY", identitySnapshotId));
  }

  /**
   * Starts a run; {@code snapshotIds} must hold exactly the snapshot kinds the version's family
   * requires (for example HR and IDENTITY, plus REVIEW_DECISION for access recertification).
   */
  public RunDetail start(CommandContext ctx, UUID versionId, Map<String, UUID> snapshotIds) {
    return runner.execute(
        ctx, "assurance.run.execute", scope -> startInScope(ctx, scope, versionId, snapshotIds));
  }

  /**
   * The run itself, inside the caller's command (a reassessment records its own link atomically).
   */
  RunDetail startInScope(
      CommandContext ctx,
      com.continuum.platform.command.CommandScope scope,
      UUID versionId,
      Map<String, UUID> snapshotIds) {
    authorisation.require(ctx, Action.ASSURANCE_RUN_EXECUTE);
    VersionRow version =
        repository
            .version(versionId)
            .orElseThrow(() -> new NotFoundException("Assessment version not found"));
    ControlFamily family = families.require(version.controlFamily());
    if (!snapshotIds.keySet().equals(new java.util.HashSet<>(family.requiredSnapshotKinds()))) {
      throw new ValidationException(
          "SNAPSHOTS_MISMATCH",
          "A run of "
              + family.key()
              + " needs exactly these snapshots: "
              + String.join(", ", family.requiredSnapshotKinds()));
    }
    UUID hrSnapshotId = snapshotIds.get("HR");
    UUID identitySnapshotId = snapshotIds.get("IDENTITY");
    UUID decisionSnapshotId = snapshotIds.get("REVIEW_DECISION");
    SnapshotRow hr = snapshot(hrSnapshotId, "HR");
    SnapshotRow idn = snapshot(identitySnapshotId, "IDENTITY");
    SnapshotRow dec =
        decisionSnapshotId == null ? null : snapshot(decisionSnapshotId, "REVIEW_DECISION");
    Policy policy =
        new Policy(
            Duration.ofDays(properties.hrMaxAgeDays()),
            Duration.ofDays(properties.identityMaxAgeDays()));
    List<ControlTest> tests = registry.latest(family.key());
    Instant started = clock.instant();
    Inputs inputs;
    try {
      inputs = inputs(ctx.tenantId(), version, hr, idn, dec, policy);
    } catch (SubjectErased e) {
      throw new ConflictException(
          "SUBJECT_ERASED",
          "The assessment names a subject whose personal data was erased; it can no longer be tested");
    }

    Outcome outcome =
        protect(ctx.tenantId(), AssuranceEngine.execute(family, tests, inputs), inputs);
    String hash = AssuranceEngine.resultHash(outcome);
    UUID runId = UUID.randomUUID();
    repository.insertRun(
        new RunRow(
            runId,
            versionId,
            hrSnapshotId,
            identitySnapshotId,
            registryVersion(tests),
            write(policyJson(properties)),
            "COMPLETED",
            outcome.verdict().name(),
            write(outcome.verdictReasons()),
            HexFormat.of().parseHex(hash),
            null,
            started,
            clock.instant(),
            ctx.actor().id(),
            family.key(),
            decisionSnapshotId));
    persist(runId, outcome);
    for (UUID evidenceId : new java.util.LinkedHashSet<>(evidenceIds(version, hr, idn, dec))) {
      repository.insertRunEvidenceStatus(
          runId, evidenceId, evidence.integrityStatus(ctx.tenantId(), evidenceId));
    }
    scope
        .detail("runId", runId.toString())
        .detail("versionId", versionId.toString())
        .detail("verdict", outcome.verdict().name())
        .detail("findings", outcome.findings().size())
        .detail("resultHash", hash);
    return detailInTransaction(runId);
  }

  private void persist(UUID runId, Outcome o) {
    for (var t : o.tests()) {
      repository.insertTestResult(
          runId,
          new AssuranceRepository.TestResultRow(
              t.testId(), t.testVersion(), t.outcome().name(), t.summary(), write(t.stats())));
    }
    for (var c : o.claims()) {
      repository.insertClaimResult(
          runId,
          new AssuranceRepository.ClaimResultRow(
              c.key(), c.type(), c.outcome().name(), write(c.tests())));
    }
    int n = 0;
    for (var f : o.findings()) {
      repository.insertFinding(
          runId,
          new AssuranceRepository.FindingRow(
              ++n,
              f.testId(),
              f.testVersion(),
              f.type(),
              f.classification().name(),
              f.severity().name(),
              f.subjectRef(),
              f.explanation(),
              write(f.sourceRefs())));
    }
    int e = 0;
    for (var x : o.entries()) {
      repository.insertEntry(
          runId,
          new AssuranceRepository.EntryRow(
              ++e,
              x.testId(),
              x.provider(),
              x.accountId(),
              x.employeeRef(),
              x.outcome(),
              x.assessed(),
              write(x.detail())));
    }
  }

  // ----------------------------------------------------------------------------------- replay

  /**
   * Re-computes a completed run from its pinned inputs with the exact test versions it recorded.
   * EQUIVALENT: same result hash. DIFFERENT: the stored inputs or evidence no longer produce the
   * same result (the detail says what changed). UNAVAILABLE: a historical dependency is missing
   * (deleted evidence or a test version no longer in this build); nothing is substituted.
   */
  public ReplayView replay(CommandContext ctx, UUID runId) {
    return runner.execute(
        ctx,
        "assurance.run.replay",
        scope -> {
          authorisation.require(ctx, Action.ASSURANCE_RUN_REPLAY);
          RunRow run =
              repository.run(runId).orElseThrow(() -> new NotFoundException("Run not found"));
          if (!"COMPLETED".equals(run.status())) {
            throw new ConflictException(
                "RUN_NOT_COMPLETED", "Only a completed run can be replayed");
          }
          ObjectNode detail = json.createObjectNode();
          List<String> missing = new ArrayList<>();

          List<ControlTest> pinned = new ArrayList<>();
          for (var t : repository.testResults(runId)) {
            registry
                .find(t.testId(), t.testVersion())
                .ifPresentOrElse(
                    pinned::add, () -> missing.add("test " + t.testId() + "@" + t.testVersion()));
          }
          VersionRow version = repository.version(run.versionId()).orElseThrow();
          SnapshotRow hr = repository.snapshot(run.hrSnapshotId()).orElseThrow();
          SnapshotRow idn = repository.snapshot(run.identitySnapshotId()).orElseThrow();
          SnapshotRow dec =
              run.decisionSnapshotId() == null
                  ? null
                  : repository.snapshot(run.decisionSnapshotId()).orElseThrow();
          for (UUID evidenceId : evidenceIds(version, hr, idn, dec)) {
            if ("PURGED".equals(evidence.integrityStatus(ctx.tenantId(), evidenceId))) {
              missing.add("evidence " + evidenceId + " has been deleted");
            }
          }

          if (repository.runAffectedByErasure(runId)) {
            missing.add("personal data used by this run has been erased");
          }
          Inputs replayInputs = null;
          if (missing.isEmpty()) {
            try {
              replayInputs = inputs(ctx.tenantId(), version, hr, idn, dec, policy(run.policy()));
            } catch (SubjectErased e) {
              missing.add("personal data used by this run has been erased");
            }
          }

          String outcome;
          String recomputed = null;
          if (!missing.isEmpty()) {
            outcome = "UNAVAILABLE";
            detail.set("missingDependencies", json.valueToTree(missing));
          } else {
            Outcome o =
                protect(
                    ctx.tenantId(),
                    AssuranceEngine.execute(
                        families.require(version.controlFamily()), pinned, replayInputs),
                    replayInputs);
            recomputed = AssuranceEngine.resultHash(o);
            boolean same = recomputed.equals(run.resultHashHex());
            outcome = same ? "EQUIVALENT" : "DIFFERENT";
            detail.put("originalVerdict", run.verdict());
            detail.put("recomputedVerdict", o.verdict().name());
            if (!same) {
              detail.put(
                  "note",
                  "Stored inputs no longer yield the recorded result (for example evidence that was"
                      + " altered or can no longer be read).");
            }
          }
          detail.put("testsPinned", registryVersion(pinned));
          UUID replayId = UUID.randomUUID();
          Instant now = clock.instant();
          repository.insertReplay(
              new AssuranceRepository.ReplayRow(
                  replayId,
                  runId,
                  outcome,
                  recomputed == null ? null : HexFormat.of().parseHex(recomputed),
                  write(detail),
                  now,
                  ctx.actor().id()));
          scope
              .detail("runId", runId.toString())
              .detail("replayId", replayId.toString())
              .detail("outcome", outcome);
          return new ReplayView(
              replayId,
              runId,
              outcome,
              run.resultHashHex(),
              recomputed,
              detail,
              now,
              ctx.actor().id());
        });
  }

  // ----------------------------------------------------------------------------------- reads

  public record TestDefinition(
      String id,
      int version,
      String name,
      String description,
      String family,
      List<String> requiredInputs,
      List<String> prerequisites,
      boolean deterministic) {}

  /** Every registered test and version: what a run can apply and what a replay can pin. */
  public List<TestDefinition> catalogue(CommandContext ctx) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ASSURANCE_RUN_READ);
          return registry.all().stream()
              .map(
                  t ->
                      new TestDefinition(
                          t.id(),
                          t.version(),
                          t.name(),
                          t.description(),
                          t.family(),
                          t.requiredInputs(),
                          t.prerequisites(),
                          true))
              .toList();
        });
  }

  public List<RunSummary> list(CommandContext ctx, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ASSURANCE_RUN_READ);
          return repository.runs(Math.min(Math.max(limit, 1), 200)).stream()
              .map(this::summary)
              .toList();
        });
  }

  public RunDetail get(CommandContext ctx, UUID runId) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ASSURANCE_RUN_READ);
          return detailInTransaction(runId);
        });
  }

  RunDetail detailInTransaction(UUID runId) {
    RunRow run = repository.run(runId).orElseThrow(() -> new NotFoundException("Run not found"));
    VersionRow version = repository.version(run.versionId()).orElseThrow();
    Map<String, AssuranceRepository.ClaimRow> asserted = new LinkedHashMap<>();
    repository.claims(version.versionId()).forEach(c -> asserted.put(c.key(), c));
    var testRows = repository.testResults(runId);
    var findingRows = repository.findings(runId);
    var entryRows = repository.entries(runId).stream().limit(5000).toList();
    List<String> stored = new ArrayList<>();
    stored.add(run.verdictReasons());
    asserted.values().forEach(c -> stored.add(c.statement()));
    testRows.forEach(
        t -> {
          stored.add(t.summary());
          stored.add(t.stats());
        });
    findingRows.forEach(
        f -> {
          stored.add(f.subjectRef());
          stored.add(f.explanation());
          stored.add(f.sourceRefs());
        });
    entryRows.forEach(
        e -> {
          stored.add(e.accountId());
          stored.add(e.employeeRef());
          stored.add(e.detail());
        });
    SubjectVault.Revealer reveal = vault.revealer(TenantContext.require(), stored);
    List<TestView> tests =
        testRows.stream()
            .map(
                t ->
                    new TestView(
                        t.testId(),
                        t.testVersion(),
                        registry
                            .find(t.testId(), t.testVersion())
                            .map(ControlTest::name)
                            .orElse(null),
                        t.outcome(),
                        reveal.text(t.summary()),
                        tree(reveal.json(t.stats()))))
            .toList();
    List<ClaimOutcomeView> claims =
        repository.claimResults(runId).stream()
            .map(
                c -> {
                  var a = asserted.get(c.key());
                  return new ClaimOutcomeView(
                      c.key(),
                      c.type(),
                      a == null ? null : reveal.text(a.statement()),
                      "ASSERTED",
                      c.outcome(),
                      strings(c.tests()));
                })
            .toList();
    List<FindingView> findings =
        findingRows.stream()
            .map(
                f ->
                    new FindingView(
                        f.findingNo(),
                        f.testId(),
                        f.testVersion(),
                        f.type(),
                        f.classification(),
                        f.severity(),
                        reveal.text(f.subjectRef()),
                        reveal.text(f.explanation()),
                        tree(reveal.json(f.sourceRefs()))))
            .toList();
    List<EntryView> entries =
        entryRows.stream()
            .map(
                e ->
                    new EntryView(
                        e.testId(),
                        e.provider(),
                        reveal.text(e.accountId()),
                        reveal.text(e.employeeRef()),
                        e.outcome(),
                        e.assessed(),
                        tree(reveal.json(e.detail()))))
            .toList();
    List<ReplayView> replays =
        repository.replays(runId).stream()
            .map(
                r ->
                    new ReplayView(
                        r.replayId(),
                        r.runId(),
                        r.outcome(),
                        run.resultHashHex(),
                        r.recomputedHashHex(),
                        tree(r.detail()),
                        r.executedAt(),
                        r.executedBy()))
            .toList();
    return new RunDetail(
        summary(run),
        strings(reveal.json(run.verdictReasons())),
        tree(run.policy()),
        VERDICT_MEANING,
        tests,
        claims,
        findings,
        entries,
        reviews.forRun(runId),
        replays);
  }

  private RunSummary summary(RunRow r) {
    return new RunSummary(
        r.runId(),
        r.versionId(),
        r.hrSnapshotId(),
        r.identitySnapshotId(),
        r.registryVersion(),
        r.status(),
        r.verdict(),
        r.resultHashHex(),
        r.startedAt(),
        r.completedAt(),
        r.startedBy(),
        reviews.state(r.runId()),
        r.controlFamily(),
        r.decisionSnapshotId());
  }

  // --------------------------------------------------------------------------------- inputs

  private SnapshotRow snapshot(UUID id, String kind) {
    SnapshotRow s =
        repository.snapshot(id).orElseThrow(() -> new NotFoundException("Snapshot not found"));
    if (!kind.equals(s.kind())) {
      throw new ValidationException("SNAPSHOT_KIND_MISMATCH", "Expected a " + kind + " snapshot");
    }
    return s;
  }

  List<UUID> evidenceIds(VersionRow v, SnapshotRow hr, SnapshotRow idn, SnapshotRow dec) {
    List<UUID> ids = new ArrayList<>();
    repository.refs(v.versionId()).forEach(r -> ids.add(r.evidenceId()));
    ids.add(hr.evidenceId());
    ids.add(idn.evidenceId());
    if (dec != null) {
      ids.add(dec.evidenceId());
    }
    return ids;
  }

  private Inputs inputs(
      UUID tenant, VersionRow v, SnapshotRow hr, SnapshotRow idn, SnapshotRow dec, Policy policy) {
    List<AssuranceRepository.ClaimRow> claimRows = repository.claims(v.versionId());
    List<AssuranceRepository.AccountRow> accountRows = repository.accounts(v.versionId());
    List<String> storedIds =
        accountRows.stream().map(AssuranceRepository.AccountRow::accountId).toList();
    if (vault.hasErased(tenant, storedIds)) {
      throw new SubjectErased();
    }
    List<String> texts = new ArrayList<>(storedIds);
    claimRows.forEach(c -> texts.add(c.statement()));
    SubjectVault.Revealer reveal = vault.revealer(tenant, texts);
    List<Claim> claims =
        claimRows.stream()
            .map(c -> new Claim(c.key(), c.type(), reveal.text(c.statement()), c.value()))
            .toList();
    List<AssessedAccount> accounts =
        accountRows.stream()
            .map(
                a ->
                    new AssessedAccount(
                        a.provider(), reveal.text(a.accountId()), a.reviewOutcome()))
            .toList();
    List<AssuranceRepository.RefRow> refs = repository.refs(v.versionId());
    AssessmentData assessment =
        new AssessmentData(
            v.versionId(),
            v.contentHashHex(),
            v.asOf(),
            reveal.text(v.conclusion()),
            v.declaredCount(),
            claims,
            accounts,
            refs.stream().map(AssuranceRepository.RefRow::logicalRef).toList(),
            campaign(v));

    List<EvidenceCheck> checks = new ArrayList<>();
    for (var r : refs) {
      checks.add(check(tenant, r.evidenceId()));
    }
    checks.add(check(tenant, hr.evidenceId()));
    checks.add(check(tenant, idn.evidenceId()));
    if (dec != null) {
      checks.add(check(tenant, dec.evidenceId()));
    }
    return new Inputs(
        assessment,
        checks,
        hrSnapshot(hr),
        identitySnapshot(idn),
        policy,
        dec == null ? null : decisionSnapshot(dec));
  }

  /** The campaign section of the stored canonical content; empty for families without one. */
  private Map<String, Object> campaign(VersionRow v) {
    try {
      JsonNode c = json.readTree(v.content()).get("campaign");
      Map<String, Object> out = new java.util.LinkedHashMap<>();
      if (c != null && c.isObject()) {
        for (String k : List.of("ref", "system", "startDate", "dueDate")) {
          if (c.hasNonNull(k)) {
            out.put(k, c.get(k).asString());
          }
        }
      }
      return out;
    } catch (JacksonException e) {
      throw new IllegalStateException("Stored assessment content is unreadable", e);
    }
  }

  private Snapshot<DecisionRecord> decisionSnapshot(SnapshotRow s) {
    List<DecisionRecord> records =
        repository.decisionRecords(s.snapshotId()).stream()
            .map(
                r ->
                    new DecisionRecord(
                        r.row(),
                        r.campaignRef(),
                        r.provider(),
                        r.accountId(),
                        r.reviewerRef(),
                        r.decision(),
                        r.decidedAt(),
                        r.sourceRecordId()))
            .toList();
    return new Snapshot<>(s.snapshotId(), s.asOf(), sha(s), records, issues(s));
  }

  private EvidenceCheck check(UUID tenant, UUID evidenceId) {
    EvidenceRow row = repository.evidence(evidenceId).orElseThrow();
    return new EvidenceCheck(
        evidenceId,
        row.logicalRef(),
        row.sha256Hex(),
        row.purpose(),
        evidence.integrityStatus(tenant, evidenceId));
  }

  private Snapshot<HrRecord> hrSnapshot(SnapshotRow s) {
    List<HrRecord> records =
        repository.hrRecords(s.snapshotId()).stream()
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
    return new Snapshot<>(s.snapshotId(), s.asOf(), sha(s), records, issues(s));
  }

  private Snapshot<IdentityRecord> identitySnapshot(SnapshotRow s) {
    List<IdentityRecord> records =
        repository.identityRecords(s.snapshotId()).stream()
            .map(
                r ->
                    new IdentityRecord(
                        r.row(),
                        r.provider(),
                        r.accountId(),
                        r.employeeRef(),
                        r.enabled(),
                        r.privileged(),
                        r.role(),
                        r.sourceRecordId()))
            .toList();
    return new Snapshot<>(s.snapshotId(), s.asOf(), sha(s), records, issues(s));
  }

  private String sha(SnapshotRow s) {
    return repository.evidence(s.evidenceId()).map(EvidenceRow::sha256Hex).orElse(null);
  }

  private List<Issue> issues(SnapshotRow s) {
    return repository.issues(s.snapshotId()).stream()
        .map(i -> new Issue(i.row(), i.code(), i.detail(), i.blocking()))
        .toList();
  }

  // -------------------------------------------------------------------------------- helpers

  /** Raised when a stored assessed account refers to a subject whose data was erased. */
  private static final class SubjectErased extends RuntimeException {
    SubjectErased() {
      super("subject erased", null, false, false);
    }
  }

  /**
   * Replaces every identifier that occurs in the outcome by its vault token. The stored outcome,
   * its result hash and everything signed over it therefore hold no personal data.
   */
  private Outcome protect(UUID tenant, Outcome o, Inputs in) {
    java.util.Set<String> candidates = new java.util.TreeSet<>();
    in.assessment().accounts().forEach(a -> candidates.add(a.accountId()));
    in.hr().records().forEach(r -> candidates.add(r.employeeId()));
    if (in.decisions() != null) {
      in.decisions()
          .records()
          .forEach(
              r -> {
                candidates.add(r.accountId());
                candidates.add(r.reviewerRef());
              });
    }
    in.identity()
        .records()
        .forEach(
            r -> {
              candidates.add(r.accountId());
              if (r.employeeRef() != null) {
                candidates.add(r.employeeRef());
              }
            });
    String blob =
        write(o.tests()) + write(o.findings()) + write(o.entries()) + write(o.verdictReasons());
    List<String> present = new ArrayList<>();
    for (String id : candidates) {
      if (id != null
          && !id.isBlank()
          && (blob.contains(id) || blob.contains(SubjectVault.jsonEscape(id)))) {
        present.add(id);
      }
    }
    if (present.isEmpty()) {
      return o;
    }
    Map<String, String> tokens = vault.tokensFor(tenant, present);
    return new Outcome(
        o.tests().stream()
            .map(
                t ->
                    new com.continuum.assurance.domain.AssuranceModel.TestResult(
                        t.testId(),
                        t.testVersion(),
                        t.outcome(),
                        SubjectVault.protect(t.summary(), tokens),
                        mapValue(t.stats(), tokens)))
            .toList(),
        o.claims(),
        o.findings().stream()
            .map(
                f ->
                    new com.continuum.assurance.domain.AssuranceModel.Finding(
                        f.testId(),
                        f.testVersion(),
                        f.type(),
                        f.classification(),
                        f.severity(),
                        SubjectVault.protect(f.subjectRef(), tokens),
                        SubjectVault.protect(f.explanation(), tokens),
                        mapValue(f.sourceRefs(), tokens)))
            .toList(),
        o.entries().stream()
            .map(
                e ->
                    new com.continuum.assurance.domain.AssuranceModel.Entry(
                        e.testId(),
                        e.provider(),
                        SubjectVault.protect(e.accountId(), tokens),
                        SubjectVault.protect(e.employeeRef(), tokens),
                        e.outcome(),
                        e.assessed(),
                        mapValue(e.detail(), tokens)))
            .toList(),
        o.verdict(),
        o.verdictReasons().stream().map(r -> SubjectVault.protect(r, tokens)).toList());
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> mapValue(Map<String, Object> m, Map<String, String> tokens) {
    if (m == null) {
      return null;
    }
    return (Map<String, Object>) value(m, tokens);
  }

  private static Object value(Object v, Map<String, String> tokens) {
    if (v instanceof String s) {
      return SubjectVault.protect(s, tokens);
    }
    if (v instanceof Map<?, ?> m) {
      Map<Object, Object> out =
          m instanceof java.util.TreeMap ? new java.util.TreeMap<>() : new LinkedHashMap<>();
      m.forEach((k, x) -> out.put(k, value(x, tokens)));
      return out;
    }
    if (v instanceof List<?> l) {
      return l.stream().map(x -> value(x, tokens)).toList();
    }
    return v;
  }

  private static String registryVersion(List<ControlTest> tests) {
    return String.join(
        ",", tests.stream().map(t -> TestRegistry.key(t.id(), t.version())).toList());
  }

  private static Map<String, Object> policyJson(AssuranceProperties p) {
    Map<String, Object> m = new java.util.TreeMap<>();
    m.put("hrMaxAgeDays", p.hrMaxAgeDays());
    m.put("identityMaxAgeDays", p.identityMaxAgeDays());
    return m;
  }

  private Policy policy(String jsonText) {
    JsonNode n = tree(jsonText);
    return new Policy(
        Duration.ofDays(n.path("hrMaxAgeDays").asInt()),
        Duration.ofDays(n.path("identityMaxAgeDays").asInt()));
  }

  private List<String> strings(String text) {
    List<String> out = new java.util.ArrayList<>();
    for (JsonNode n : tree(text)) {
      out.add(n.asString());
    }
    return List.copyOf(out);
  }

  private JsonNode tree(String text) {
    try {
      return text == null ? json.nullNode() : json.readTree(text);
    } catch (JacksonException e) {
      return json.nullNode();
    }
  }

  private String write(Object o) {
    try {
      return json.writeValueAsString(o);
    } catch (JacksonException e) {
      throw new IllegalStateException(e);
    }
  }
}
