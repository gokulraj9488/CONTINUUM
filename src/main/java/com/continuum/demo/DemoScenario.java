package com.continuum.demo;

import com.continuum.integration.app.ConnectorService;
import com.continuum.integration.app.SourceSystemService;
import com.continuum.integration.connector.synthetic.SyntheticHris;
import com.continuum.integration.connector.synthetic.SyntheticIdp;
import com.continuum.intelligence.app.FindingQueryService;
import com.continuum.intelligence.app.RuleService;
import com.continuum.investigation.app.ActionService;
import com.continuum.investigation.app.InvestigationService;
import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.app.InvestigationViews.InvestigationView;
import com.continuum.investigation.app.OutcomeService;
import com.continuum.investigation.app.VerificationService;
import com.continuum.memory.app.EntityService;
import com.continuum.memory.app.FactCommandService;
import com.continuum.memory.app.FactCommandService.RecordFactCommand;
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
import com.continuum.platform.outbox.OutboxWorker;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The signature scenario of a demonstration sandbox (docs/DEMO_GUIDE.md), built through the real
 * services exactly as the console environment of the tests builds it: the synthetic HRIS and
 * identity provider speak connector contract v1, events go through ingestion, the outbox and the
 * rule engine, people are created through the actor administration, and every step is an audited
 * command of a named person or system process. Nothing is written to a table directly.
 *
 * <p>The fictional organisation Northwind Assurance: seven employees; six have left. Dana
 * Whitfield's investigation is complete (with a failed first verification); Alex Rivera's
 * privileged account waits for an approval and is the guided path; Jordan Lee, Morgan Ellis and
 * Sasha Novak have findings without an investigation; Kim Alvarez's account was disabled in time;
 * Robin Chen is still employed.
 */
@Component
public class DemoScenario {

  /** A fictional person of the demonstration and the roles they hold. */
  public record Persona(String key, String name, String title, List<String> roles) {}

  /** A synthetic account of the demonstration identity provider. */
  public record Account(
      String ref, String login, String person, String employeeId, boolean privileged) {}

  /** What a seeded sandbox needs at run time. */
  public record Seeded(
      List<Persona> personas,
      Map<String, String> subjects,
      Map<String, UUID> actorIds,
      Map<UUID, String> directory,
      SyntheticIdp idp,
      List<Account> accounts) {}

  public static final List<Persona> PERSONAS =
      List.of(
          new Persona("analyst", "Priya Raman", "Security analyst", List.of("analyst")),
          new Persona("iam", "Imran Qureshi", "IAM administrator", List.of("action_owner")),
          new Persona("verifier", "Mei Tanaka", "Independent verifier", List.of("verifier")),
          new Persona("approver", "Hannah Brooks", "Approver", List.of("approver")),
          new Persona("riskacceptor", "Daniel Okafor", "Risk acceptor", List.of("risk_acceptor")),
          new Persona("auditor", "Alicia Moreno", "Auditor", List.of("auditor_readonly")),
          new Persona(
              "admin", "Tenant Administrator", "Tenant administrator", List.of("tenant_admin")),
          new Persona(
              "lead",
              "Peter Nolan",
              "Security lead (analyst, approver, risk acceptor)",
              List.of("analyst", "approver", "risk_acceptor")),
          new Persona(
              "dual",
              "Olivia Grant",
              "IAM administrator and verifier",
              List.of("action_owner", "verifier")));

  static final List<Account> ACCOUNTS =
      List.of(
          new Account("acct-dana", "dwhitfield", "Dana Whitfield", "E2001", false),
          new Account("acct-alex", "arivera", "Alex Rivera", "E2002", true),
          new Account("acct-jordan", "jlee", "Jordan Lee", "E2003", false),
          new Account("acct-kim", "kalvarez", "Kim Alvarez", "E2004", false),
          new Account("acct-robin", "rchen", "Robin Chen", "E2005", false),
          new Account("acct-morgan", "mellis", "Morgan Ellis", "E2006", false),
          new Account("acct-sasha", "snovak", "Sasha Novak", "E2007", false));

  private static final String DOMAIN = "@northwind.demo";
  private static final Duration SETTLE_TIMEOUT = Duration.ofSeconds(90);

  private final AiPolicyService aiPolicies;
  private final com.continuum.platform.ai.policy.ModelCatalogue catalogue;
  private final RuleService rules;
  private final SourceSystemService sources;
  private final ConnectorService connectors;
  private final ActorAdminService actorAdmin;
  private final ActorDirectory actorDirectory;
  private final EntityService entities;
  private final FactCommandService facts;
  private final FindingQueryService findings;
  private final InvestigationService investigations;
  private final ActionService actions;
  private final VerificationService verification;
  private final OutcomeService outcomes;
  private final OutboxWorker worker;
  private final TenantTransactions transactions;
  private final JdbcClient jdbc;
  private final JsonMapper json;
  private final Clock clock;
  private final DemoAssurance assurance;

  public DemoScenario(
      AiPolicyService aiPolicies,
      com.continuum.platform.ai.policy.ModelCatalogue catalogue,
      RuleService rules,
      SourceSystemService sources,
      ConnectorService connectors,
      ActorAdminService actorAdmin,
      ActorDirectory actorDirectory,
      EntityService entities,
      FactCommandService facts,
      FindingQueryService findings,
      InvestigationService investigations,
      ActionService actions,
      VerificationService verification,
      OutcomeService outcomes,
      OutboxWorker worker,
      TenantTransactions transactions,
      JdbcClient jdbc,
      JsonMapper json,
      Clock clock,
      DemoAssurance assurance) {
    this.assurance = assurance;
    this.aiPolicies = aiPolicies;
    this.catalogue = catalogue;
    this.rules = rules;
    this.sources = sources;
    this.connectors = connectors;
    this.actorAdmin = actorAdmin;
    this.actorDirectory = actorDirectory;
    this.entities = entities;
    this.facts = facts;
    this.findings = findings;
    this.investigations = investigations;
    this.actions = actions;
    this.verification = verification;
    this.outcomes = outcomes;
    this.worker = worker;
    this.transactions = transactions;
    this.jdbc = jdbc;
    this.json = json;
    this.clock = clock;
  }

  /** The subject of a persona's account in a sandbox. */
  public static String subjectOf(String personaKey) {
    return personaKey + DOMAIN;
  }

  /** Builds the whole scenario in a freshly provisioned tenant. */
  public Seeded seed(UUID tenantId, String adminSubject) {
    CommandContext admin = context(tenantId, adminSubject);

    // AI: on, routed to the deterministic in-process stub (no provider, no key, no cost).
    ObjectNode policy = AiPolicy.defaults().toJson(json);
    policy.put("enabled", true);
    // A second stub (fallback) is routed to where the deployment's catalogue has one.
    boolean second = catalogue.find("stub-b").isPresent();
    var allowed = policy.putArray("allowedProviders").add("stub");
    if (second) {
      allowed.add("stub-b");
    }
    ObjectNode routes = (ObjectNode) policy.path("routes");
    for (String c :
        List.of(
            "CONSEQUENCE_ANALYSIS",
            "SIMILAR_CASES",
            "SCOPE_SUGGESTION",
            "DRAFT_NARRATIVE",
            "DRAFT_ACTIONS",
            "ASSURANCE_EXPLANATION")) {
      var r = routes.putArray(c).add("stub-a");
      if (second) {
        r.add("stub-b");
      }
    }
    aiPolicies.update(admin, aiPolicies.get(admin).version(), policy);
    rules.installBuiltIns(admin);

    registerSource(admin, tenantId, "hris", "HRIS");
    registerSource(admin, tenantId, "idp", "IDP");
    SyntheticHris hris = new SyntheticHris("hris");
    SyntheticIdp idp = new SyntheticIdp("idp");
    hris.useClock(clock);
    idp.useClock(clock);
    connectors.register(tenantId, hris);
    connectors.register(tenantId, idp);

    Instant now = TimeSupport.now(clock);
    Instant hired = now.minus(Duration.ofDays(120));
    Instant left = now.minus(Duration.ofDays(3));
    for (Account a : ACCOUNTS) {
      hris.hire(a.employeeId(), a.person(), a.login() + DOMAIN, hired);
      idp.createAccount(a.ref(), a.login(), a.employeeId(), true, a.privileged(), hired);
    }
    idp.grant("acct-alex", "asset-payroll", hired);
    idp.grant("acct-dana", "asset-claims", hired);
    idp.grant("acct-jordan", "asset-claims", hired);
    idp.grant("acct-kim", "asset-claims", hired);
    connectors.pollNow(tenantId, "hris");
    connectors.pollNow(tenantId, "idp");
    settle(tenantId);
    organisationalContext(admin, tenantId, hired);

    // Everyone except Robin Chen has left; Kim's account was disabled in time.
    for (Account a : ACCOUNTS) {
      if (!a.person().startsWith("Robin")) {
        hris.terminate(a.employeeId(), left);
      }
    }
    connectors.pollNow(tenantId, "hris");
    connectors.pollNow(tenantId, "idp");
    idp.disable("acct-kim", left.plus(Duration.ofHours(2)));
    connectors.pollNow(tenantId, "idp");
    settle(tenantId);

    // The people, through the real actor administration.
    Map<String, String> subjects = new LinkedHashMap<>();
    Map<String, UUID> actorIds = new LinkedHashMap<>();
    Map<String, CommandContext> ctx = new LinkedHashMap<>();
    for (Persona p : PERSONAS) {
      String subject = p.key().equals("admin") ? adminSubject : subjectOf(p.key());
      if (!p.key().equals("admin")) {
        actorAdmin.create(
            admin,
            new ActorAdminService.CreateActor(
                ActorType.HUMAN, subject, p.name(), p.roles(), List.of()));
      }
      CommandContext c = context(tenantId, subject);
      subjects.put(p.key(), subject);
      actorIds.put(p.key(), c.actor().id());
      ctx.put(p.key(), c);
    }

    Map<String, UUID> findingOf = findingsByPerson(admin, tenantId);
    CommandContext analyst = ctx.get("analyst");
    CommandContext iam = ctx.get("iam");

    // Dana Whitfield: the complete lifecycle, including a failed first verification.
    UUID danaFinding = findingOf.get("Dana Whitfield");
    InvestigationView dana =
        investigations.create(
            analyst,
            new InvestigationService.CreateCommand(
                danaFinding,
                "Leaver Dana Whitfield still has an enabled account",
                analyst.actor().id(),
                null,
                "The HR termination reached the identity provider team late.",
                null));
    investigations.start(analyst, dana.investigationId());
    ActionView danaAction =
        actions.request(
            analyst,
            dana.investigationId(),
            new ActionService.RequestActionCommand(
                "Disable the identity-provider account of Dana Whitfield",
                iam.actor().id(),
                "The identity provider reports the account as disabled",
                null,
                "MEDIUM"));
    verification.define(
        analyst,
        dana.investigationId(),
        new VerificationService.DefineCommand(
            danaAction.actionId(),
            readback(admin, danaFinding, "acct-dana"),
            "CONNECTOR_READBACK",
            "SOURCE_NOT_CLAIMANT",
            null,
            null,
            true));
    actions.claim(
        iam,
        danaAction.actionId(),
        new ActionService.ClaimCommand("Disabled the account in the admin console", List.of()));
    settle(tenantId); // read-back: still enabled, so FAILED and the action reopens
    idp.disable("acct-dana", TimeSupport.now(clock));
    actions.claim(
        iam,
        danaAction.actionId(),
        new ActionService.ClaimCommand("Disabled the account, second attempt", List.of()));
    settle(tenantId); // read-back: disabled, so VERIFIED
    outcomes.close(
        analyst,
        dana.investigationId(),
        new OutcomeService.CloseCommand(
            "RESOLVED_VERIFIED", "Account disabled and independently verified.", null));

    // Alex Rivera: privileged account, a critical action that waits for an approval. This is the
    // guided path a visitor follows.
    UUID alexFinding = findingOf.get("Alex Rivera");
    InvestigationView alex =
        investigations.create(
            analyst,
            new InvestigationService.CreateCommand(
                alexFinding,
                "Leaver Alex Rivera still has an enabled privileged account",
                analyst.actor().id(),
                null,
                "Privileged account missed by the leaver checklist.",
                null));
    investigations.start(analyst, alex.investigationId());
    ActionView alexAction =
        actions.request(
            analyst,
            alex.investigationId(),
            new ActionService.RequestActionCommand(
                "Disable the privileged account of Alex Rivera and rotate shared secrets",
                iam.actor().id(),
                "The identity provider reports the account as disabled",
                null,
                "CRITICAL"));
    verification.define(
        analyst,
        alex.investigationId(),
        new VerificationService.DefineCommand(
            alexAction.actionId(),
            readback(admin, alexFinding, "acct-alex"),
            "CONNECTOR_READBACK",
            "SOURCE_NOT_CLAIMANT",
            null,
            null,
            true));
    settle(tenantId);

    // AP-2: an AI-generated privileged access review claims PASSED; CONTINUUM tests it against
    // the same fictional HR and identity data and finds Alex Rivera's enabled privileged account.
    // Dana's and Kim's accounts are disabled by now; the others are enabled, as the IdP reports.
    assurance.seed(
        analyst, ACCOUNTS, List.of("acct-dana", "acct-kim"), hired, left, TimeSupport.now(clock));

    Map<UUID, String> directory = new LinkedHashMap<>();
    actorDirectory
        .findBySubject(tenantId, "system:continuum")
        .ifPresent(a -> directory.put(a.id(), "CONTINUUM (system process)"));
    actorDirectory
        .findBySubject(tenantId, "system:continuum-ai")
        .ifPresent(a -> directory.put(a.id(), "CONTINUUM AI (advisory)"));
    for (Persona p : PERSONAS) {
      directory.put(actorIds.get(p.key()), p.name());
    }
    actorDirectory
        .findBySubject(tenantId, "grc" + DOMAIN)
        .ifPresent(a -> directory.put(a.id(), "Grace Holloway"));
    return new Seeded(PERSONAS, subjects, actorIds, directory, idp, ACCOUNTS);
  }

  /**
   * Runs the outbox until this tenant has nothing due, so that asynchronous stages (normalisation,
   * rules, read-back, AI) have finished. Safe while the background worker also runs.
   */
  public void settle(UUID tenantId) {
    long deadline = System.nanoTime() + SETTLE_TIMEOUT.toNanos();
    int quiet = 0;
    while (System.nanoTime() < deadline) {
      worker.pollOnce();
      if (dueEvents(tenantId) == 0) {
        if (++quiet >= 2) {
          return;
        }
      } else {
        quiet = 0;
      }
      try {
        Thread.sleep(100);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        return;
      }
    }
    throw new IllegalStateException("the demonstration scenario did not settle in time");
  }

  private long dueEvents(UUID tenantId) {
    Instant now = TimeSupport.now(clock);
    return transactions.executeReadOnly(
        tenantId,
        () ->
            jdbc.sql(
                    """
                    SELECT count(*) FROM platform.outbox
                     WHERE tenant_id = :t
                       AND (status = 'PROCESSING'
                            OR (status = 'PENDING' AND available_at <= :now))
                    """)
                .param("t", tenantId)
                .param("now", TimeSupport.toDb(now))
                .query(Long.class)
                .single());
  }

  private CommandContext context(UUID tenantId, String subject) {
    Actor actor =
        actorDirectory
            .findBySubject(tenantId, subject)
            .orElseThrow(() -> new IllegalStateException("no actor " + subject));
    return new CommandContext(tenantId, actor, "demo-" + UUID.randomUUID());
  }

  private void registerSource(CommandContext admin, UUID tenantId, String key, String kind) {
    String subject = "svc-" + key + DOMAIN;
    actorAdmin.create(
        admin,
        new ActorAdminService.CreateActor(
            ActorType.SYSTEM, subject, "Synthetic " + key, List.of("source_system"), List.of(key)));
    UUID actorId = context(tenantId, subject).actor().id();
    sources.register(
        admin,
        new SourceSystemService.RegisterSource(
            key, "Synthetic " + key.toUpperCase(java.util.Locale.ROOT), kind, actorId, "1.0.0"));
  }

  private Map<String, UUID> findingsByPerson(CommandContext admin, UUID tenantId) {
    Map<UUID, String> nameOfPerson = new LinkedHashMap<>();
    transactions
        .executeReadOnly(
            tenantId,
            () ->
                jdbc.sql(
                        """
                        SELECT f.subject_entity_id AS id, f.value #>> '{}' AS name
                          FROM memory.fact f
                         WHERE f.tenant_id = :t AND f.predicate = 'display_name'
                           AND f.subject_type = 'PERSON'
                        """)
                    .param("t", tenantId)
                    .query(
                        (rs, i) -> Map.entry(rs.getObject("id", UUID.class), rs.getString("name")))
                    .list())
        .forEach(e -> nameOfPerson.put(e.getKey(), e.getValue()));
    Map<String, UUID> out = new LinkedHashMap<>();
    for (var f : findings.list(admin, null, "R-ACCESS-001", 50)) {
      out.put(nameOfPerson.get(f.rootEntityId()), f.findingId());
    }
    return out;
  }

  private JsonNode readback(CommandContext admin, UUID findingId, String accountRef) {
    var detail = findings.get(admin, findingId);
    UUID person = detail.summary().rootEntityId();
    UUID account =
        detail.versions().get(0).affectedEntityIds().stream()
            .filter(id -> !id.equals(person))
            .findFirst()
            .orElseThrow();
    Map<String, Object> p = new LinkedHashMap<>();
    p.put("entityId", account.toString());
    p.put("sourceKey", "idp");
    p.put("sourceRef", accountRef);
    p.put("attribute", "enabled");
    p.put("expected", false);
    p.put("maxAgeSeconds", 3600);
    return json.valueToTree(p);
  }

  /**
   * What a GRC analyst of the fictional organisation recorded before anyone left: the systems the
   * accounts reach, their controls, risks, policy and obligations, and Alex's own context.
   */
  private void organisationalContext(CommandContext admin, UUID tenantId, Instant at) {
    actorAdmin.create(
        admin,
        new ActorAdminService.CreateActor(
            ActorType.HUMAN, "grc" + DOMAIN, "Grace Holloway", List.of("analyst"), List.of()));
    CommandContext grc = context(tenantId, "grc" + DOMAIN);
    UUID payroll = assetReachedBy(tenantId, "arivera");
    UUID claims = assetReachedBy(tenantId, "jlee");
    asserted(grc, payroll, "name", "Payroll and treasury system", at);
    asserted(grc, payroll, "criticality", "HIGH", at);
    asserted(grc, payroll, "data_classification", "CONFIDENTIAL", at);
    asserted(grc, claims, "name", "Customer claims database", at);
    asserted(grc, claims, "criticality", "HIGH", at);
    asserted(grc, claims, "data_classification", "PERSONAL_DATA", at);

    UUID policy = entity(grc, "POLICY");
    asserted(grc, policy, "title", "Access management policy", at);
    asserted(grc, policy, "version", "4.2", at);
    UUID sox = entity(grc, "OBLIGATION");
    asserted(grc, sox, "identifier", "SOX-ITGC-AC-04", at);
    asserted(grc, sox, "source_type", "REGULATION", at);
    UUID gdpr = entity(grc, "OBLIGATION");
    asserted(grc, gdpr, "identifier", "GDPR-ART-32", at);
    asserted(grc, gdpr, "source_type", "REGULATION", at);
    related(grc, policy, "satisfies", sox, at);
    related(grc, policy, "satisfies", gdpr, at);

    UUID leaverControl = entity(grc, "CONTROL");
    asserted(grc, leaverControl, "identifier", "AC-07 Leaver access removal", at);
    asserted(grc, leaverControl, "control_type", "PREVENTIVE", at);
    asserted(grc, leaverControl, "frequency", "EVENT_DRIVEN", at);
    UUID reviewControl = entity(grc, "CONTROL");
    asserted(grc, reviewControl, "identifier", "AC-12 Quarterly privileged access review", at);
    asserted(grc, reviewControl, "control_type", "DETECTIVE", at);
    asserted(grc, reviewControl, "frequency", "QUARTERLY", at);
    UUID fraud = entity(grc, "RISK");
    asserted(grc, fraud, "title", "Unauthorised payments through retained access", at);
    asserted(grc, fraud, "inherent_rating", "HIGH", at);
    UUID breach = entity(grc, "RISK");
    asserted(grc, breach, "title", "Disclosure of customer personal data", at);
    asserted(grc, breach, "inherent_rating", "HIGH", at);
    for (UUID c : List.of(leaverControl, reviewControl)) {
      related(grc, c, "protects", payroll, at);
      related(grc, c, "implements", policy, at);
      related(grc, c, "mitigates", fraud, at);
    }
    related(grc, leaverControl, "protects", claims, at);
    related(grc, leaverControl, "mitigates", breach, at);

    UUID alex = personWithSourceRef(tenantId, "E2002");
    UUID treasury = entity(grc, "ASSET");
    asserted(grc, treasury, "name", "Treasury reconciliation service", at);
    asserted(grc, treasury, "criticality", "HIGH", at);
    related(grc, treasury, "owned_by", alex, at);
    UUID finance = entity(grc, "ORGANISATIONAL_UNIT");
    asserted(grc, finance, "name", "Group Finance", at);
    asserted(grc, finance, "unit_type", "DEPARTMENT", at);
    related(grc, alex, "member_of", finance, at);
  }

  private UUID entity(CommandContext ctx, String type) {
    return entities.create(ctx, type, null).id();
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

  private UUID assetReachedBy(UUID tenantId, String login) {
    return transactions.executeReadOnly(
        tenantId,
        () ->
            jdbc.sql(
                    """
                    SELECT g.object_entity_id FROM memory.fact l JOIN memory.fact g
                        ON g.tenant_id = l.tenant_id AND g.subject_entity_id = l.subject_entity_id
                       AND g.predicate = 'grants_access_to'
                     WHERE l.tenant_id = :t AND l.predicate = 'account_identifier'
                       AND l.value #>> '{}' = :login
                     LIMIT 1
                    """)
                .param("t", tenantId)
                .param("login", login)
                .query(UUID.class)
                .single());
  }

  private UUID personWithSourceRef(UUID tenantId, String employeeId) {
    return transactions.executeReadOnly(
        tenantId,
        () ->
            jdbc.sql(
                    """
                    SELECT subject_entity_id FROM memory.fact
                     WHERE tenant_id = :t AND predicate = 'source_identifier'
                       AND value #>> '{}' = :ref
                     LIMIT 1
                    """)
                .param("t", tenantId)
                .param("ref", employeeId)
                .query(UUID.class)
                .single());
  }

  /** Lets CONTINUUM ingest what the synthetic identity provider now reports. */
  public void pollIdp(UUID tenantId) {
    connectors.pollNow(tenantId, "idp");
  }

  /**
   * The demonstration's controlled organisational change: HR republishes its export reporting one
   * more leaver. Imported by the caller through the real import service.
   */
  public Map<String, Object> publishOrgChange(Seeded s, CommandContext caller) {
    UUID snapshot =
        assurance.publishOrgChange(caller, s.accounts(), TimeSupport.now(clock), clock.millis());
    return Map.of(
        "snapshotId",
        snapshot,
        "change",
        "HR now reports Robin Chen (E2005) as having left; every earlier assurance run is now"
            + " stale because newer HR data exists.");
  }

  /**
   * The administrator has disabled the leaver's privileged account and the identity export is
   * republished. Imported by the caller through the real import service as a new version of the
   * identity evidence; nothing recorded so far changes.
   */
  public Map<String, Object> publishIdentityChange(Seeded s, CommandContext caller) {
    UUID snapshot = assurance.publishIdentityChange(caller, s.accounts(), TimeSupport.now(clock));
    return Map.of(
        "snapshotId",
        snapshot,
        "change",
        "The identity export now reports Alex Rivera's privileged account (arivera) as disabled."
            + " It is a new version of the identity evidence; earlier runs are stale until a person"
            + " reassesses them.");
  }

  /** Accounts as the synthetic provider reports them now. */
  public List<Map<String, Object>> accounts(Seeded s) {
    List<Map<String, Object>> rows = new ArrayList<>();
    for (Account a : s.accounts()) {
      var r = s.idp().readBack("ACCOUNT", a.ref());
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("accountRef", a.ref());
      m.put("login", a.login());
      m.put("person", a.person());
      m.put("enabled", r.map(x -> x.attributes().get("enabled")).orElse(false));
      m.put("privileged", a.privileged());
      rows.add(m);
    }
    return rows;
  }
}
