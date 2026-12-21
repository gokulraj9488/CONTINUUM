package com.continuum.scenario;

import com.continuum.demo.DemoScenario;
import com.continuum.integration.app.ConnectorService;
import com.continuum.integration.app.EventIngestionService;
import com.continuum.integration.app.EventIngestionService.Ingress;
import com.continuum.integration.app.EventIngestionService.Receipt;
import com.continuum.integration.app.IntegrationQueryService;
import com.continuum.integration.app.SourceSystemService;
import com.continuum.integration.connector.synthetic.SyntheticHris;
import com.continuum.integration.connector.synthetic.SyntheticIdp;
import com.continuum.intelligence.app.FindingQueryService;
import com.continuum.intelligence.app.FindingQueryService.FindingSummary;
import com.continuum.intelligence.app.ReplayService;
import com.continuum.intelligence.app.RuleService;
import com.continuum.investigation.app.ActionService;
import com.continuum.investigation.app.ApprovalService;
import com.continuum.investigation.app.InvestigationService;
import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.app.InvestigationViews.ApprovalRequestView;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.app.InvestigationViews.RequirementView;
import com.continuum.investigation.app.OutcomeService;
import com.continuum.investigation.app.VerificationService;
import com.continuum.memory.app.EntityService;
import com.continuum.memory.app.FactCommandService;
import com.continuum.memory.app.FactCommandService.RecordFactCommand;
import com.continuum.memory.app.MemoryQueryService;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.Confidence;
import com.continuum.memory.domain.TimePrecision;
import com.continuum.platform.actor.Actor;
import com.continuum.platform.actor.ActorAdminService;
import com.continuum.platform.actor.ActorDirectory;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.ai.policy.AiPolicy;
import com.continuum.platform.ai.policy.AiPolicyService;
import com.continuum.platform.ai.policy.ModelCatalogue;
import com.continuum.platform.audit.AuditQueryService;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import com.continuum.scenario.ScenarioEvaluator.Verdict;
import com.continuum.scenario.ScenarioRepository.StageRow;
import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Performs the end-to-end scenario in a designated synthetic tenant through the product's own
 * services, as named synthetic people with their own roles, so separation of duties, approvals and
 * independent verification apply exactly as they do to real people. After each step it asks the
 * {@link ScenarioEvaluator} whether the stage's acceptance condition holds in the persisted data,
 * and stores that verdict. Nothing here decides a verdict.
 *
 * <p>One run executes at a time per application instance, on its own thread, because the scenario
 * waits for asynchronous processing (normalisation, rules, read-back, AI) between steps.
 */
@Component
public class ScenarioRunner {

  private static final Logger LOG = LoggerFactory.getLogger(ScenarioRunner.class);

  /** A synthetic person of the scenario. None of them can sign in: they are actors only. */
  public record Persona(String key, String name, String title, List<String> roles) {}

  public static final List<Persona> PERSONAS =
      List.of(
          new Persona(
              "operator",
              "Scenario operator",
              "Synthetic administrator that registers the run's synthetic sources",
              List.of("tenant_admin")),
          new Persona("grc", "Grace Holloway", "GRC analyst", List.of("analyst")),
          new Persona("analyst", "Priya Raman", "Security analyst", List.of("analyst")),
          new Persona(
              "lead",
              "Peter Nolan",
              "Security lead (analyst and approver)",
              List.of("analyst", "approver")),
          new Persona("approver", "Hannah Brooks", "Approver", List.of("approver")),
          new Persona("iam", "Imran Qureshi", "IAM administrator", List.of("action_owner")),
          new Persona(
              "auditor", "Alicia Moreno", "Read-only reviewer", List.of("auditor_readonly")));

  static String subjectOf(String personaKey) {
    return "scenario-" + personaKey + "@" + ScenarioDataset.DOMAIN;
  }

  /** What the service hands to the runner. */
  public record Job(
      UUID tenantId, UUID runId, int runNo, Map<String, Object> dataset, ObjectNode subject) {}

  private final DemoScenario demo;
  private final ConnectorService connectors;
  private final EventIngestionService ingestion;
  private final IntegrationQueryService integration;
  private final SourceSystemService sources;
  private final ActorAdminService actorAdmin;
  private final ActorDirectory actorDirectory;
  private final EntityService entities;
  private final FactCommandService facts;
  private final MemoryQueryService memory;
  private final RuleService rules;
  private final FindingQueryService findings;
  private final ReplayService replays;
  private final InvestigationService investigations;
  private final ActionService actions;
  private final ApprovalService approvals;
  private final VerificationService verification;
  private final OutcomeService outcomes;
  private final AiPolicyService aiPolicies;
  private final ModelCatalogue catalogue;
  private final AuditQueryService audit;
  private final ScenarioEvaluator evaluator;
  private final ScenarioRepository repository;
  private final TenantTransactions transactions;
  private final JsonMapper json;
  private final Clock clock;
  private final ExecutorService executor =
      Executors.newSingleThreadExecutor(
          r -> {
            Thread t = new Thread(r, "scenario-runner");
            t.setDaemon(true);
            return t;
          });
  private final AtomicBoolean busy = new AtomicBoolean(false);
  private volatile UUID current;

  public ScenarioRunner(
      DemoScenario demo,
      ConnectorService connectors,
      EventIngestionService ingestion,
      IntegrationQueryService integration,
      SourceSystemService sources,
      ActorAdminService actorAdmin,
      ActorDirectory actorDirectory,
      EntityService entities,
      FactCommandService facts,
      MemoryQueryService memory,
      RuleService rules,
      FindingQueryService findings,
      ReplayService replays,
      InvestigationService investigations,
      ActionService actions,
      ApprovalService approvals,
      VerificationService verification,
      OutcomeService outcomes,
      AiPolicyService aiPolicies,
      ModelCatalogue catalogue,
      AuditQueryService audit,
      ScenarioEvaluator evaluator,
      ScenarioRepository repository,
      TenantTransactions transactions,
      JsonMapper json,
      Clock clock) {
    this.demo = demo;
    this.connectors = connectors;
    this.ingestion = ingestion;
    this.integration = integration;
    this.sources = sources;
    this.actorAdmin = actorAdmin;
    this.actorDirectory = actorDirectory;
    this.entities = entities;
    this.facts = facts;
    this.memory = memory;
    this.rules = rules;
    this.findings = findings;
    this.replays = replays;
    this.investigations = investigations;
    this.actions = actions;
    this.approvals = approvals;
    this.verification = verification;
    this.outcomes = outcomes;
    this.aiPolicies = aiPolicies;
    this.catalogue = catalogue;
    this.audit = audit;
    this.evaluator = evaluator;
    this.repository = repository;
    this.transactions = transactions;
    this.json = json;
    this.clock = clock;
  }

  @PreDestroy
  void stop() {
    executor.shutdownNow();
  }

  public boolean busy() {
    return busy.get();
  }

  /** True once every persona exists in the tenant. */
  public boolean personasReady(UUID tenantId) {
    return PERSONAS.stream()
        .allMatch(p -> actorDirectory.findBySubject(tenantId, subjectOf(p.key())).isPresent());
  }

  /**
   * Creates the synthetic personas through the real actor administration. Called once, with the
   * context of the tenant administrator who prepares the showcase; it needs their permission.
   */
  public void ensurePersonas(CommandContext admin) {
    for (Persona p : PERSONAS) {
      if (actorDirectory.findBySubject(admin.tenantId(), subjectOf(p.key())).isEmpty()) {
        actorAdmin.create(
            admin,
            new ActorAdminService.CreateActor(
                ActorType.HUMAN,
                subjectOf(p.key()),
                p.name() + " (synthetic)",
                p.roles(),
                List.of()));
      }
    }
  }

  /** Reserves the runner; false if a run is already executing on this instance. */
  public boolean reserve() {
    return busy.compareAndSet(false, true);
  }

  public void release() {
    current = null;
    busy.set(false);
  }

  /** The run executing on this instance, if any. */
  public UUID current() {
    return current;
  }

  /** Executes a reserved job on the runner thread. */
  public void submit(Job job) {
    current = job.runId();
    executor.execute(
        () -> {
          try {
            execute(job);
          } catch (RuntimeException e) {
            LOG.warn("scenario run {} ended with {}", job.runId(), e.getClass().getSimpleName());
          } finally {
            release();
          }
        });
  }

  /** Runs the whole scenario synchronously (the runner thread; tests call it directly). */
  public void execute(Job job) {
    UUID t = job.tenantId();
    ObjectNode s = job.subject();
    String correlation = "scenario-" + job.runId();
    s.put("correlationId", correlation);
    Map<String, CommandContext> p = new LinkedHashMap<>();
    for (Persona persona : PERSONAS) {
      p.put(persona.key(), persona(t, persona.key(), correlation));
    }
    ObjectNode personaIds = s.putObject("personas");
    p.forEach((k, c) -> personaIds.put(k, c.actor().id().toString()));
    CommandContext reviewer = p.get("auditor");
    Long head = audit.verify(reviewer).headSequence();
    s.put("auditHeadBefore", head == null ? 0 : head);

    Steps steps = new Steps(job, p, reviewer, s);
    int failedAt = 0;
    for (int stage : new int[] {1, 3, 4, 5, 6, 2, 7, 8, 9, 10, 11, 12}) {
      if (failedAt != 0 && dependsOnEarlier(stage)) {
        record(
            job,
            reviewer,
            stage,
            new Verdict(
                ScenarioEvaluator.BLOCKED,
                "Not attempted: stage " + failedAt + " did not complete.",
                json.createObjectNode()));
        continue;
      }
      try {
        steps.perform(stage);
        Verdict v = evaluator.evaluate(stage, reviewer, s);
        record(job, reviewer, stage, v);
        if (v.status().equals(ScenarioEvaluator.FAILED) && failedAt == 0 && stage != 2) {
          failedAt = stage;
        }
      } catch (RuntimeException e) {
        ObjectNode d = json.createObjectNode();
        d.put("error", e.getClass().getSimpleName());
        if (e instanceof ValidationException ve) {
          d.put("code", ve.code());
        } else if (e instanceof ConflictException ce) {
          d.put("code", ce.code());
        } else if (e instanceof AuthorisationDeniedException ae) {
          d.put("code", ae.reason());
        }
        record(
            job,
            reviewer,
            stage,
            new Verdict(
                ScenarioEvaluator.FAILED,
                "The step could not be performed (" + e.getClass().getSimpleName() + ").",
                d));
        if (failedAt == 0 && stage != 2) {
          failedAt = stage;
        }
      }
    }
    finish(job, reviewer, s);
  }

  /** Stage 1 and the AI stage do not need the stages before them; every other stage does. */
  private static boolean dependsOnEarlier(int stage) {
    return stage != 1 && stage != 2;
  }

  /** What a replay of a finished run produced. */
  public record ReplayOutcome(List<Verdict> verdicts, ObjectNode subject, UUID ruleReplayRunId) {}

  /**
   * Replays a finished run: runs the rule replay again (it re-evaluates stored evaluations and
   * changes no live finding) and evaluates every stage again from persisted data. The run's own
   * records are never touched; the caller stores the outcome as a separate replay record.
   */
  public ReplayOutcome replay(UUID tenantId, ObjectNode original) {
    ObjectNode s = original.deepCopy();
    String correlation = "scenario-replay-" + UUID.randomUUID();
    CommandContext reviewer = persona(tenantId, "auditor", correlation);
    CommandContext lead = persona(tenantId, "lead", correlation);
    UUID person = UUID.fromString(s.path("personId").asString());
    UUID finding = UUID.fromString(s.path("findingId").asString());
    int version = findings.get(reviewer, finding).versions().get(0).ruleVersion();
    s.put("findingsBeforeReplay", findings.list(reviewer, person, "R-ACCESS-001", 50).size());
    var run = replays.replay(lead, "R-ACCESS-001", version, null);
    s.put("ruleReplayRunId", run.runId().toString());
    s.set("ruleReplay", run.report());
    s.put("findingsAfterReplay", findings.list(reviewer, person, "R-ACCESS-001", 50).size());
    return new ReplayOutcome(reevaluate(tenantId, s), s, run.runId());
  }

  /** Re-evaluates every stage of a finished run from persisted data; changes nothing. */
  public List<Verdict> reevaluate(UUID tenantId, ObjectNode subject) {
    CommandContext reviewer =
        persona(tenantId, "auditor", subject.path("correlationId").asString("scenario-replay"));
    return ScenarioEvaluator.STAGES.stream()
        .map(
            st -> {
              try {
                return evaluator.evaluate(st.no(), reviewer, subject);
              } catch (RuntimeException e) {
                ObjectNode d = json.createObjectNode();
                d.put("error", e.getClass().getSimpleName());
                return new Verdict(
                    ScenarioEvaluator.FAILED,
                    "The stage could not be re-evaluated (" + e.getClass().getSimpleName() + ").",
                    d);
              }
            })
        .toList();
  }

  public CommandContext persona(UUID tenantId, String key, String correlation) {
    Actor actor =
        actorDirectory
            .findBySubject(tenantId, subjectOf(key))
            .orElseThrow(
                () ->
                    new ValidationException(
                        "SCENARIO_NOT_PREPARED",
                        "The scenario's synthetic people do not exist in this organisation"));
    return new CommandContext(tenantId, actor, correlation);
  }

  private void record(Job job, CommandContext reviewer, int stage, Verdict v) {
    ObjectNode detail = v.detail().deepCopy();
    String summary = v.summary().length() > 2000 ? v.summary().substring(0, 2000) : v.summary();
    transactions.executeVoid(
        job.tenantId(),
        () ->
            repository.insertStage(
                new StageRow(
                    UUID.randomUUID(),
                    job.runId(),
                    stage,
                    stage == 0 ? "RUN_RESULT" : ScenarioEvaluator.stage(stage).key(),
                    v.status(),
                    summary,
                    json.writeValueAsString(detail),
                    reviewer.actor().id(),
                    TimeSupport.now(clock))));
  }

  private void finish(Job job, CommandContext reviewer, ObjectNode s) {
    List<StageRow> stages =
        transactions.executeReadOnly(job.tenantId(), () -> repository.latestStages(job.runId()));
    long complete = stages.stream().filter(r -> r.status().equals("COMPLETE")).count();
    long failed = stages.stream().filter(r -> r.status().equals("FAILED")).count();
    long blocked = stages.stream().filter(r -> r.status().equals("BLOCKED")).count();
    String status = failed > 0 ? ScenarioEvaluator.FAILED : ScenarioEvaluator.COMPLETE;
    ObjectNode d = json.createObjectNode();
    d.put("stagesComplete", complete);
    d.put("stagesFailed", failed);
    d.put("stagesBlocked", blocked);
    d.set("subject", s);
    String summary =
        complete
            + " of "
            + ScenarioEvaluator.STAGES.size()
            + " stages complete"
            + (failed > 0 ? ", " + failed + " failed" : "")
            + (blocked > 0 ? ", " + blocked + " blocked" : "")
            + ".";
    record(job, reviewer, 0, new Verdict(status, summary, d));
  }

  // ------------------------------------------------------------------------------- the steps

  /** The scenario's steps. Each records the identifiers it produced in the run's subject. */
  private final class Steps {
    private final Job job;
    private final Map<String, CommandContext> p;
    private final CommandContext reviewer;
    private final ObjectNode s;
    private final Map<String, Object> employee;
    private final Map<String, Object> manager;
    private final Map<String, Object> account;
    private final Map<String, Object> asset;
    private final String hrisKey;
    private final String idpKey;
    private SyntheticHris hris;
    private SyntheticIdp idp;
    private String terminationEnvelope;
    private Instant hired;

    Steps(Job job, Map<String, CommandContext> p, CommandContext reviewer, ObjectNode s) {
      this.job = job;
      this.p = p;
      this.reviewer = reviewer;
      this.s = s;
      this.employee = ScenarioDataset.section(job.dataset(), "employee");
      this.manager = ScenarioDataset.section(job.dataset(), "manager");
      this.account = ScenarioDataset.section(job.dataset(), "identityAccount");
      this.asset = ScenarioDataset.section(job.dataset(), "asset");
      this.hrisKey = (String) job.dataset().get("hrisSourceKey");
      this.idpKey = (String) job.dataset().get("idpSourceKey");
    }

    void perform(int stage) {
      switch (stage) {
        case 1 -> unauthorisedAttempt();
        case 2 -> settle();
        case 3 -> ingest();
        case 4 -> {}
        case 5 -> detect();
        case 6 -> {}
        case 7 -> investigate();
        case 8 -> requestApproveAndClaim();
        case 9 -> verifyAndClose();
        case 10 -> recur();
        case 11 -> replay();
        case 12 -> {}
        default -> throw new IllegalArgumentException("no stage " + stage);
      }
    }

    /** A read-only reviewer tries to open an investigation; the product must refuse it. */
    private void unauthorisedAttempt() {
      try {
        investigations.create(
            p.get("auditor"),
            new InvestigationService.CreateCommand(
                null,
                "A read-only reviewer tries to open an investigation",
                null,
                null,
                null,
                null));
        s.put("unauthorisedAttempt", "ALLOWED");
      } catch (AuthorisationDeniedException e) {
        s.put("unauthorisedAttempt", "DENIED");
      }
    }

    private void ingest() {
      CommandContext operator = p.get("operator");
      prepareAi(operator);
      rules.installBuiltIns(operator);
      registerSource(operator, hrisKey, "HRIS");
      registerSource(operator, idpKey, "IDP");
      hris = new SyntheticHris(hrisKey);
      idp = new SyntheticIdp(idpKey);
      hris.useClock(clock);
      idp.useClock(clock);
      // Only the identity provider is registered as a connector: it is the source that
      // verification reads back. Every event of both sources goes through the ingestion API.
      connectors.register(job.tenantId(), idp);

      Instant now = TimeSupport.now(clock);
      hired = now.minus(Duration.ofDays(120));
      s.put("hiredAt", hired.toString());
      ObjectNode ev = s.putObject("events");
      ev.put(
          "managerHired",
          send(
              hrisKey,
              hris.hire(
                  (String) manager.get("employeeId"),
                  (String) manager.get("displayName"),
                  (String) manager.get("email"),
                  now.minus(Duration.ofDays(900)))));
      ev.put(
          "employeeHired",
          send(
              hrisKey,
              hris.hire(
                  (String) employee.get("employeeId"),
                  (String) employee.get("displayName"),
                  (String) employee.get("email"),
                  hired)));
      String accountRef = (String) account.get("accountRef");
      ev.put(
          "accountCreated",
          send(
              idpKey,
              idp.createAccount(
                  accountRef,
                  (String) account.get("login"),
                  (String) employee.get("employeeId"),
                  true,
                  true,
                  hired)));
      ev.put(
          "accessGranted",
          send(idpKey, idp.grant(accountRef, (String) asset.get("assetRef"), hired)));
      settle();

      UUID person = subjectOfEvent(ev.path("employeeHired").asString(), 0, false);
      UUID mgr = subjectOfEvent(ev.path("managerHired").asString(), 0, false);
      UUID acct = subjectOfEvent(ev.path("accountCreated").asString(), 0, false);
      UUID assetId = subjectOfEvent(ev.path("accessGranted").asString(), -1, true);
      s.put("personId", person.toString());
      s.put("managerId", mgr.toString());
      s.put("accountId", acct.toString());
      s.put("assetId", assetId.toString());
      s.put("accountRef", accountRef);
      s.put("idpSourceKey", idpKey);
      s.put("hrisSourceKey", hrisKey);
      organisationalContext(p.get("grc"), person, mgr, assetId, hired);
      settle();

      // The change: HR records the termination; the identity account stays enabled.
      Instant terminated = TimeSupport.now(clock).minus(Duration.ofHours(2));
      s.put("terminatedAt", terminated.toString());
      terminationEnvelope = hris.terminate((String) employee.get("employeeId"), terminated);
      ev.put("termination", send(hrisKey, terminationEnvelope));
      settle();
      // The same event delivered again, as an at-least-once source would.
      Receipt again = receipt(hrisKey, terminationEnvelope);
      ObjectNode dup = s.putObject("duplicateDelivery");
      dup.put("eventId", again.eventId().toString());
      dup.put("duplicate", again.duplicate());
      settle();
    }

    private void detect() {
      UUID person = UUID.fromString(s.path("personId").asString());
      List<FindingSummary> list = findings.list(reviewer, person, "R-ACCESS-001", 10);
      list.stream()
          .filter(f -> f.episode() == 1)
          .findFirst()
          .ifPresent(f -> s.put("findingId", f.findingId().toString()));
    }

    private void investigate() {
      CommandContext analyst = p.get("analyst");
      UUID finding = UUID.fromString(s.path("findingId").asString());
      InvestigationView inv =
          investigations.create(
              analyst,
              new InvestigationService.CreateCommand(
                  finding,
                  "Leaver "
                      + employee.get("displayName")
                      + " still has an enabled privileged account",
                  analyst.actor().id(),
                  null,
                  "The HR termination did not reach the identity-provider team.",
                  null));
      investigations.start(analyst, inv.investigationId());
      s.put("investigationId", inv.investigationId().toString());
    }

    private void requestApproveAndClaim() {
      UUID inv = UUID.fromString(s.path("investigationId").asString());
      CommandContext lead = p.get("lead");
      ActionView action =
          actions.request(
              lead,
              inv,
              new ActionService.RequestActionCommand(
                  "Disable the privileged identity-provider account of "
                      + employee.get("displayName"),
                  p.get("iam").actor().id(),
                  "The identity provider reports the account as disabled",
                  null,
                  "CRITICAL"));
      s.put("actionId", action.actionId().toString());
      ApprovalRequestView request = approvals.get(lead, action.approvalRequestId());
      s.put("approvalRequestId", request.requestId().toString());
      // Separation of duties: the requester may not approve their own request.
      try {
        approvals.decide(
            lead,
            request.requestId(),
            new ApprovalService.DecisionCommand(
                "APPROVED", "Approving my own request", request.packageHash()));
        s.put("selfApproval", "ALLOWED");
      } catch (AuthorisationDeniedException e) {
        s.put("selfApproval", "DENIED");
      }
      approvals.decide(
          p.get("approver"),
          request.requestId(),
          new ApprovalService.DecisionCommand(
              "APPROVED",
              "Privileged leaver account: disabling it is proportionate",
              request.packageHash()));
      RequirementView req =
          verification.define(
              p.get("analyst"),
              inv,
              new VerificationService.DefineCommand(
                  action.actionId(),
                  readbackPredicate(),
                  "CONNECTOR_READBACK",
                  "SOURCE_NOT_CLAIMANT",
                  null,
                  null,
                  true));
      s.put("requirementId", req.requirementId().toString());
      // A claim that is not true yet: the account is still enabled at the source.
      actions.claim(
          p.get("iam"),
          action.actionId(),
          new ActionService.ClaimCommand("Disabled the account in the admin console", List.of()));
      settle();
    }

    private void verifyAndClose() {
      UUID inv = UUID.fromString(s.path("investigationId").asString());
      String accountRef = s.path("accountRef").asString();
      ((ObjectNode) s.get("events"))
          .put("accountDisabled", send(idpKey, idp.disable(accountRef, TimeSupport.now(clock))));
      settle();
      actions.claim(
          p.get("iam"),
          UUID.fromString(s.path("actionId").asString()),
          new ActionService.ClaimCommand("Disabled the account, second attempt", List.of()));
      settle();
      InvestigationView v =
          outcomes.close(
              p.get("analyst"),
              inv,
              new OutcomeService.CloseCommand(
                  "RESOLVED_VERIFIED",
                  "Account disabled and independently verified by read-back.",
                  null));
      v.outcomes().stream()
          .filter(o -> o.kind().equals("RESOLVED_VERIFIED"))
          .findFirst()
          .ifPresent(o -> s.put("outcomeId", o.outcomeId().toString()));
    }

    private void recur() {
      String accountRef = s.path("accountRef").asString();
      ((ObjectNode) s.get("events"))
          .put("accountReEnabled", send(idpKey, idp.enable(accountRef, TimeSupport.now(clock))));
      settle();
      settle();
    }

    private void replay() {
      UUID person = UUID.fromString(s.path("personId").asString());
      UUID finding = UUID.fromString(s.path("findingId").asString());
      int version = findings.get(reviewer, finding).versions().get(0).ruleVersion();
      s.put("findingsBeforeReplay", findings.list(reviewer, person, "R-ACCESS-001", 50).size());
      var run = replays.replay(p.get("lead"), "R-ACCESS-001", version, null);
      s.put("ruleReplayRunId", run.runId().toString());
      s.set("ruleReplay", run.report());
      s.put("findingsAfterReplay", findings.list(reviewer, person, "R-ACCESS-001", 50).size());
    }

    // ------------------------------------------------------------------------------- helpers

    private void settle() {
      demo.settle(job.tenantId());
    }

    private void prepareAi(CommandContext operator) {
      var current = aiPolicies.get(operator);
      if (current.policy().enabled() || catalogue.find("stub-a").isEmpty()) {
        // Either the organisation chose its own provider, or no deterministic stub is offered by
        // this deployment: the organisation's policy is left exactly as it is.
        return;
      }
      ObjectNode policy = AiPolicy.defaults().toJson(json);
      policy.put("enabled", true);
      policy.putArray("allowedProviders").add("stub");
      ObjectNode routes = (ObjectNode) policy.path("routes");
      routes.putArray("CONSEQUENCE_ANALYSIS").add("stub-a");
      aiPolicies.update(operator, current.version(), policy);
    }

    private void registerSource(CommandContext operator, String key, String kind) {
      String subject = "svc-" + key + "@" + ScenarioDataset.DOMAIN;
      actorAdmin.create(
          operator,
          new ActorAdminService.CreateActor(
              ActorType.SYSTEM,
              subject,
              "Synthetic " + kind + " (scenario run " + job.runNo() + ")",
              List.of("source_system"),
              List.of(key)));
      UUID actorId = actorDirectory.findBySubject(job.tenantId(), subject).orElseThrow().id();
      sources.register(
          operator,
          new SourceSystemService.RegisterSource(
              key,
              "Synthetic " + kind + " (scenario run " + job.runNo() + ")",
              kind,
              actorId,
              "1.0.0"));
    }

    /** Delivers an envelope through the ingestion API as the source's own system actor. */
    private String send(String sourceKey, String envelope) {
      return receipt(sourceKey, envelope).eventId().toString();
    }

    private Receipt receipt(String sourceKey, String envelope) {
      Actor source =
          actorDirectory
              .findBySubject(job.tenantId(), "svc-" + sourceKey + "@" + ScenarioDataset.DOMAIN)
              .orElseThrow();
      CommandContext ctx = new CommandContext(job.tenantId(), source, "scenario-" + job.runId());
      return ingestion.ingest(
          ctx, envelope.getBytes(StandardCharsets.UTF_8), Ingress.API, k -> k.equals(sourceKey));
    }

    /** The entity a fact of an event is about (or, for a relationship, points at). */
    private UUID subjectOfEvent(String eventId, int factIndex, boolean object) {
      List<UUID> ids = integration.status(reviewer, UUID.fromString(eventId)).factIds();
      UUID fact = ids.get(factIndex < 0 ? ids.size() - 1 : factIndex);
      var f = memory.factDetail(reviewer, fact).fact();
      return object ? f.objectEntityId() : f.subjectEntityId();
    }

    private ObjectNode readbackPredicate() {
      ObjectNode pr = json.createObjectNode();
      pr.put("entityId", s.path("accountId").asString());
      pr.put("sourceKey", idpKey);
      pr.put("sourceRef", s.path("accountRef").asString());
      pr.put("attribute", "enabled");
      pr.put("expected", false);
      pr.put("maxAgeSeconds", 3600);
      return pr;
    }

    /** What a GRC analyst of the fictional organisation recorded: assertions, not observations. */
    private void organisationalContext(
        CommandContext grc, UUID person, UUID mgr, UUID assetId, Instant at) {
      Map<String, Object> unit = ScenarioDataset.section(job.dataset(), "organisationalUnit");
      Map<String, Object> pol = ScenarioDataset.section(job.dataset(), "policy");
      Map<String, Object> obl = ScenarioDataset.section(job.dataset(), "obligation");
      Map<String, Object> ctl = ScenarioDataset.section(job.dataset(), "control");
      Map<String, Object> rsk = ScenarioDataset.section(job.dataset(), "risk");
      asserted(grc, assetId, "name", asset.get("name"), at);
      asserted(grc, assetId, "criticality", asset.get("criticality"), at);
      asserted(grc, assetId, "data_classification", asset.get("dataClassification"), at);
      UUID policy = entities.create(grc, "POLICY", null).id();
      asserted(grc, policy, "title", pol.get("title"), at);
      asserted(grc, policy, "version", pol.get("version"), at);
      UUID obligation = entities.create(grc, "OBLIGATION", null).id();
      asserted(grc, obligation, "identifier", obl.get("identifier"), at);
      asserted(grc, obligation, "source_type", obl.get("sourceType"), at);
      related(grc, policy, "satisfies", obligation, at);
      UUID control = entities.create(grc, "CONTROL", null).id();
      asserted(grc, control, "identifier", ctl.get("identifier"), at);
      asserted(grc, control, "control_type", ctl.get("controlType"), at);
      asserted(grc, control, "frequency", ctl.get("frequency"), at);
      UUID risk = entities.create(grc, "RISK", null).id();
      asserted(grc, risk, "title", rsk.get("title"), at);
      asserted(grc, risk, "inherent_rating", rsk.get("rating"), at);
      related(grc, control, "protects", assetId, at);
      related(grc, control, "implements", policy, at);
      related(grc, control, "mitigates", risk, at);
      UUID ou = entities.create(grc, "ORGANISATIONAL_UNIT", null).id();
      asserted(grc, ou, "name", unit.get("name"), at);
      asserted(grc, ou, "unit_type", unit.get("unitType"), at);
      related(grc, person, "member_of", ou, at);
      related(grc, mgr, "member_of", ou, at);
      related(grc, person, "reports_to", mgr, at);
      s.put("controlId", control.toString());
      s.put("riskId", risk.toString());
      s.put("policyId", policy.toString());
      s.put("obligationId", obligation.toString());
      s.put("organisationalUnitId", ou.toString());
    }

    private void asserted(
        CommandContext ctx, UUID entity, String predicate, Object value, Instant at) {
      facts.record(
          ctx,
          new RecordFactCommand(
              entity,
              predicate,
              null,
              value,
              at,
              null,
              Basis.ASSERTED,
              Confidence.CERTAIN,
              TimePrecision.INSTANT,
              null,
              null,
              null,
              List.of(),
              List.of()));
    }

    private void related(
        CommandContext ctx, UUID subject, String predicate, UUID object, Instant at) {
      facts.record(
          ctx,
          new RecordFactCommand(
              subject,
              predicate,
              object,
              null,
              at,
              null,
              Basis.ASSERTED,
              Confidence.CERTAIN,
              TimePrecision.INSTANT,
              null,
              null,
              null,
              List.of(),
              List.of()));
    }
  }
}
