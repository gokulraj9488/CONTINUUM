package com.continuum.console;

import com.continuum.integration.app.ConnectorService;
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
import com.continuum.memory.domain.Basis;
import com.continuum.platform.actor.ActorAdminService;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.ai.policy.AiPolicy;
import com.continuum.platform.ai.policy.AiPolicyService;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestTokens;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * Hosts the environment for the operator console. It is not a test of the product and it is not
 * part of the normal build (tag {@code console}). It starts the real application on a local port,
 * loads a synthetic tenant through the real connector contract, ingestion, outbox and rule engine,
 * creates one person for every role the lifecycle involves through the real actor administration,
 * runs two investigations through the real services so the console has something to show, and
 * writes the sign-in file the console reads. A second, empty tenant exists to show that one
 * tenant's people cannot see another's data.
 *
 * <p>The synthetic identity provider is an external system in the product. This host exposes one
 * small HTTP control for it (list accounts, disable an account) so that a person using the console
 * can play the part of "the administrator who really disabled the account"; it changes nothing in
 * CONTINUUM, which learns the new state only by reading the provider back during verification.
 *
 * <pre>
 *   mvn verify -Pconsole -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false \
 *       -Dit.test=ConsoleEnvironmentIT -Dconsole.out=console-session
 * </pre>
 *
 * Nothing here records a verification result, an approval or a finding by hand.
 */
@Tag("console")
class ConsoleEnvironmentIT extends IntegrationFlowTest {

  @Autowired RuleService rules;
  @Autowired ConnectorService connectors;
  @Autowired FindingQueryService findings;
  @Autowired InvestigationService investigations;
  @Autowired ActionService actions;
  @Autowired VerificationService verification;
  @Autowired OutcomeService outcomes;

  private record Person(String key, String name, String title, List<String> roles) {
    Person(String key, String name, String title, String role) {
      this(key, name, title, List.of(role));
    }

    String roleLabel() {
      return String.join(" + ", roles);
    }
  }

  private static final List<Person> PERSONAS =
      List.of(
          new Person("analyst", "Priya Raman", "Security analyst", "analyst"),
          new Person("iam", "Imran Qureshi", "IAM administrator", "action_owner"),
          new Person("verifier", "Mei Tanaka", "Independent verifier", "verifier"),
          new Person("approver", "Hannah Brooks", "Approver", "approver"),
          new Person("riskacceptor", "Daniel Okafor", "Risk acceptor", "risk_acceptor"),
          new Person("auditor", "Alicia Moreno", "Auditor", "auditor_readonly"),
          new Person("admin", "Tenant Administrator", "Tenant administrator", "tenant_admin"),
          // Two people who hold several roles at once, so that the separation-of-duty rules (a
          // requester cannot approve, an owner cannot accept the risk, a claimant cannot verify)
          // can be tried out: the roles allow the action, the rule still forbids it.
          new Person(
              "lead",
              "Peter Nolan",
              "Security lead (analyst, approver, risk acceptor)",
              List.of("analyst", "approver", "risk_acceptor")),
          new Person(
              "dual",
              "Olivia Grant",
              "IAM administrator and verifier",
              List.of("action_owner", "verifier")));

  @org.springframework.beans.factory.annotation.Autowired AiPolicyService aiPolicies;

  private record Seeded(
      String name, String ref, String login, String employee, boolean privileged) {}

  @Test
  void hostTheConsoleEnvironment() throws Exception {
    Path out = Path.of(System.getProperty("console.out", "console-session"));
    Files.createDirectories(out);
    Files.deleteIfExists(out.resolve("STOP"));

    // ---------------------------------------------------------------- tenant A: the working tenant
    TenantFixture a = newTenant();
    CommandContext admin = admin(a);
    // Phase 5: the tenant administrator switches AI on, routed to the deterministic stub models
    // (primary stub-a, fallback stub-b), through the real audited policy command.
    var aiPolicy = AiPolicy.defaults().toJson(JSON);
    aiPolicy.put("enabled", true);
    aiPolicy.putArray("allowedProviders").add("stub").add("stub-b");
    for (String c :
        List.of("CONSEQUENCE_ANALYSIS", "SIMILAR_CASES", "SCOPE_SUGGESTION", "DRAFT_NARRATIVE")) {
      ((tools.jackson.databind.node.ObjectNode) aiPolicy.path("routes"))
          .putArray(c)
          .add("stub-a")
          .add("stub-b");
    }
    aiPolicies.update(admin, aiPolicies.get(admin).version(), aiPolicy);
    rules.installBuiltIns(admin);
    registerSource(a, "hris", "HRIS");
    registerSource(a, "idp", "IDP");
    SyntheticHris hris = new SyntheticHris("hris");
    SyntheticIdp idp = new SyntheticIdp("idp");
    connectors.register(a.id(), hris);
    connectors.register(a.id(), idp);

    Instant now = Instant.now();
    Instant hired = now.minus(Duration.ofDays(120));
    Instant left = now.minus(Duration.ofDays(3));
    List<Seeded> people =
        List.of(
            new Seeded("Dana Whitfield", "acct-dana", "dwhitfield", "E2001", false),
            new Seeded("Alex Rivera", "acct-alex", "arivera", "E2002", true),
            new Seeded("Jordan Lee", "acct-jordan", "jlee", "E2003", false),
            new Seeded("Kim Alvarez", "acct-kim", "kalvarez", "E2004", false),
            new Seeded("Robin Chen", "acct-robin", "rchen", "E2005", false),
            new Seeded("Morgan Ellis", "acct-morgan", "mellis", "E2006", false),
            new Seeded("Sasha Novak", "acct-sasha", "snovak", "E2007", false));
    for (Seeded p : people) {
      hris.hire(p.employee(), p.name(), p.login() + "@northwind.test", hired);
      idp.createAccount(p.ref(), p.login(), p.employee(), true, p.privileged(), hired);
    }
    // The organisation's context, recorded before anyone leaves, so that the findings are drawn
    // with it: the systems the accounts reach (reported by the identity provider), and what a GRC
    // analyst recorded about them (controls, risks, policies, obligations, ownership, units).
    idp.grant("acct-alex", "asset-payroll", hired);
    idp.grant("acct-dana", "asset-claims", hired);
    idp.grant("acct-jordan", "asset-claims", hired);
    idp.grant("acct-kim", "asset-claims", hired);
    connectors.pollNow(a.id(), "hris");
    connectors.pollNow(a.id(), "idp");
    drain();
    seedOrganisationalContext(a, hired);

    // Dana, Alex, Jordan and Kim have left. Kim's account was disabled at the provider (and the
    // provider told us); Robin is still employed.
    for (Seeded p : people) {
      if (!p.name().startsWith("Robin")) {
        hris.terminate(p.employee(), left);
      }
    }
    connectors.pollNow(a.id(), "hris");
    connectors.pollNow(a.id(), "idp");
    idp.disable("acct-kim", left.plus(Duration.ofHours(2)));
    connectors.pollNow(a.id(), "idp");
    drain();

    // ---------------------------------------------------------------- the people (real actors)
    Map<String, CommandContext> ctx = new LinkedHashMap<>();
    Map<String, Map<String, Object>> sign = new LinkedHashMap<>();
    for (Person p : PERSONAS) {
      String subject = p.key() + "@northwind.test";
      CommandContext c;
      if (p.key().equals("admin")) {
        // The bootstrap administrator already exists; give them a readable name.
        c = admin;
        subject = a.adminSubject();
      } else {
        actorAdmin.create(
            admin,
            new ActorAdminService.CreateActor(
                ActorType.HUMAN, subject, p.name(), p.roles(), List.of()));
        c = contextFor(a, subject);
      }
      ctx.put(p.key(), c);
      sign.put(p.key(), persona(p, a, subject, c.actor().id(), "A"));
    }

    // ---------------------------------------------------------------- the findings (real rule
    // engine)
    Map<UUID, String> nameOfPerson = new LinkedHashMap<>();
    superuser()
        .sql(
            "select f.subject_entity_id as id, f.value #>> '{}' as name from memory.fact f"
                + " join memory.entity e on e.tenant_id = f.tenant_id and e.id = f.subject_entity_id"
                + " where f.tenant_id = :t and f.predicate = 'display_name' and e.entity_type = 'PERSON'")
        .param("t", a.id())
        .query((rs, i) -> Map.entry(rs.getObject("id", UUID.class), rs.getString("name")))
        .list()
        .forEach(e -> nameOfPerson.put(e.getKey(), e.getValue()));
    Map<String, UUID> findingOf = new LinkedHashMap<>();
    for (var f : findings.list(admin, null, "R-ACCESS-001", 50)) {
      findingOf.put(nameOfPerson.get(f.rootEntityId()), f.findingId());
    }

    CommandContext analyst = ctx.get("analyst");
    CommandContext iam = ctx.get("iam");

    // Investigation 1 (Dana): the whole lifecycle, including a failed first verification.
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
            predicate(admin, danaFinding, "acct-dana"),
            "CONNECTOR_READBACK",
            "SOURCE_NOT_CLAIMANT",
            null,
            null,
            true));
    actions.claim(
        iam,
        danaAction.actionId(),
        new ActionService.ClaimCommand("Disabled the account in the admin console", List.of()));
    drain(); // verification reads the provider back: still enabled -> FAILED, action reopens
    idp.disable("acct-dana", Instant.now()); // the administrator really does it this time
    actions.claim(
        iam,
        danaAction.actionId(),
        new ActionService.ClaimCommand("Disabled the account, second attempt", List.of()));
    drain(); // verification reads the provider back: disabled -> VERIFIED
    outcomes.close(
        analyst,
        dana.investigationId(),
        new OutcomeService.CloseCommand(
            "RESOLVED_VERIFIED", "Account disabled and independently verified.", null));

    // Investigation 2 (Alex, privileged): a critical action that waits for an approval.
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
            predicate(admin, alexFinding, "acct-alex"),
            "CONNECTOR_READBACK",
            "SOURCE_NOT_CLAIMANT",
            null,
            null,
            true));
    // Jordan's finding is deliberately left without an investigation (the queue has something to
    // do).

    // ---------------------------------------------------------------- tenant B: empty, separate
    TenantFixture b = newTenant();
    rules.installBuiltIns(admin(b));
    actorAdmin.create(
        admin(b),
        new ActorAdminService.CreateActor(
            ActorType.HUMAN,
            "analyst@contoso.test",
            "Noah Fischer",
            List.of("analyst"),
            List.of()));
    CommandContext otherAnalyst = contextFor(b, "analyst@contoso.test");
    sign.put(
        "other",
        persona(
            new Person("other", "Noah Fischer", "Analyst, another organisation", "analyst"),
            b,
            "analyst@contoso.test",
            otherAnalyst.actor().id(),
            "B"));

    worker.start();

    // ---------------------------------------------------------------- the demo control of the
    // "IdP"
    HttpServer harness = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    harness.createContext(
        "/harness/idp/accounts",
        ex -> {
          try {
            String path = ex.getRequestURI().getPath();
            String json;
            int status = 200;
            if (ex.getRequestMethod().equals("GET")) {
              List<Map<String, Object>> rows = new ArrayList<>();
              for (Seeded p : people) {
                var r = idp.readBack("ACCOUNT", p.ref());
                rows.add(
                    Map.of(
                        "accountRef",
                        p.ref(),
                        "login",
                        p.login(),
                        "person",
                        p.name(),
                        "enabled",
                        r.map(x -> x.attributes().get("enabled")).orElse(false),
                        "privileged",
                        p.privileged()));
              }
              json = JSON.writeValueAsString(rows);
            } else if (ex.getRequestMethod().equals("POST") && path.endsWith("/disable")) {
              String ref = path.substring("/harness/idp/accounts/".length(), path.length() - 8);
              idp.disable(ref, Instant.now());
              json = "{\"accountRef\":\"" + ref + "\",\"enabled\":false}";
            } else if (ex.getRequestMethod().equals("POST") && path.endsWith("/enable")) {
              // Re-enabling is reported by the provider, as its webhook would: CONTINUUM ingests
              // it, and a leaver's enabled account is a recurrence (a new finding, linked).
              String ref = path.substring("/harness/idp/accounts/".length(), path.length() - 7);
              idp.enable(ref, Instant.now());
              // Delivered in the background, as a webhook would be: the person at the provider
              // does not wait for CONTINUUM to ingest it.
              Thread.ofVirtual().start(() -> connectors.pollNow(a.id(), "idp"));
              json = "{\"accountRef\":\"" + ref + "\",\"enabled\":true}";
            } else {
              status = 405;
              json = "{\"error\":\"method not allowed\"}";
            }
            byte[] body = json.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(status, body.length);
            ex.getResponseBody().write(body);
          } finally {
            ex.close();
          }
        });
    harness.start();

    String base = "http://localhost:" + port;
    Map<String, Object> file = new LinkedHashMap<>();
    file.put("generatedAt", now.toString());
    file.put("baseUrl", base);
    file.put("harnessUrl", "http://127.0.0.1:" + harness.getAddress().getPort());
    file.put("tenants", Map.of("A", a.slug(), "B", b.slug()));
    file.put("personas", new ArrayList<>(sign.values()));
    // Names for the process actors that appear in timelines (display only).
    file.put(
        "directory",
        Map.of(
            actorDirectory.findBySubject(a.id(), "system:continuum").orElseThrow().id().toString(),
            "CONTINUUM (system process)"));
    Files.writeString(
        out.resolve("personas.json"),
        JSON.writerWithDefaultPrettyPrinter().writeValueAsString(file),
        StandardCharsets.UTF_8);
    Files.writeString(out.resolve("base-url.txt"), base + "\n");
    System.out.println("CONSOLE ENVIRONMENT READY: " + base);
    System.out.println("Sign-in file: " + out.resolve("personas.json").toAbsolutePath());

    long deadline = System.nanoTime() + Duration.ofHours(6).toNanos();
    while (!Files.exists(out.resolve("STOP")) && System.nanoTime() < deadline) {
      Thread.sleep(2_000);
    }
    harness.stop(0);
    worker.stop();
  }

  private Map<String, Object> persona(
      Person p, TenantFixture t, String subject, UUID actorId, String tenantKey) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("key", p.key());
    m.put("name", p.name());
    m.put("title", p.title());
    m.put("role", p.roleLabel());
    m.put("tenant", tenantKey);
    m.put("actorId", actorId.toString());
    m.put("token", TestTokens.longLived(t.issuer(), t.claim(), subject, Duration.ofHours(6)));
    return m;
  }

  /**
   * What a GRC analyst of Northwind Assurance recorded before anyone left (synthetic): the two
   * systems the identity provider reports access to, the controls that protect them, the risks they
   * mitigate, the policy they implement and the obligations it satisfies; and, for Alex Rivera, a
   * system Alex owns and the unit Alex belongs to (context a person may want in scope). Recorded
   * through the real fact command by a named person, so every fact is attributed and audited.
   */
  private void seedOrganisationalContext(TenantFixture a, Instant at) {
    actorAdmin.create(
        admin(a),
        new ActorAdminService.CreateActor(
            ActorType.HUMAN,
            "grc@northwind.test",
            "Grace Holloway",
            List.of("analyst"),
            List.of()));
    CommandContext grc = contextFor(a, "grc@northwind.test");
    UUID payroll = assetReachedBy(a, "arivera");
    UUID claims = assetReachedBy(a, "jlee");
    asserted(grc, payroll, "name", "Payroll and treasury system", at, null);
    asserted(grc, payroll, "criticality", "HIGH", at, null);
    asserted(grc, payroll, "data_classification", "CONFIDENTIAL", at, null);
    asserted(grc, claims, "name", "Customer claims database", at, null);
    asserted(grc, claims, "criticality", "HIGH", at, null);
    asserted(grc, claims, "data_classification", "PERSONAL_DATA", at, null);

    UUID policy = entity(grc, "POLICY");
    asserted(grc, policy, "title", "Access management policy", at, null);
    asserted(grc, policy, "version", "4.2", at, null);
    UUID sox = entity(grc, "OBLIGATION");
    asserted(grc, sox, "identifier", "SOX-ITGC-AC-04", at, null);
    asserted(grc, sox, "source_type", "REGULATION", at, null);
    UUID gdpr = entity(grc, "OBLIGATION");
    asserted(grc, gdpr, "identifier", "GDPR-ART-32", at, null);
    asserted(grc, gdpr, "source_type", "REGULATION", at, null);
    facts.record(grc, relationship(policy, "satisfies", sox, at, null, Basis.ASSERTED, null));
    facts.record(grc, relationship(policy, "satisfies", gdpr, at, null, Basis.ASSERTED, null));

    UUID leaverControl = entity(grc, "CONTROL");
    asserted(grc, leaverControl, "identifier", "AC-07 Leaver access removal", at, null);
    asserted(grc, leaverControl, "control_type", "PREVENTIVE", at, null);
    asserted(grc, leaverControl, "frequency", "EVENT_DRIVEN", at, null);
    UUID reviewControl = entity(grc, "CONTROL");
    asserted(
        grc, reviewControl, "identifier", "AC-12 Quarterly privileged access review", at, null);
    asserted(grc, reviewControl, "control_type", "DETECTIVE", at, null);
    asserted(grc, reviewControl, "frequency", "QUARTERLY", at, null);
    UUID fraud = entity(grc, "RISK");
    asserted(grc, fraud, "title", "Unauthorised payments through retained access", at, null);
    asserted(grc, fraud, "inherent_rating", "HIGH", at, null);
    UUID breach = entity(grc, "RISK");
    asserted(grc, breach, "title", "Disclosure of customer personal data", at, null);
    asserted(grc, breach, "inherent_rating", "HIGH", at, null);
    for (UUID c : List.of(leaverControl, reviewControl)) {
      facts.record(grc, relationship(c, "protects", payroll, at, null, Basis.ASSERTED, null));
      facts.record(grc, relationship(c, "implements", policy, at, null, Basis.ASSERTED, null));
      facts.record(grc, relationship(c, "mitigates", fraud, at, null, Basis.ASSERTED, null));
    }
    facts.record(
        grc, relationship(leaverControl, "protects", claims, at, null, Basis.ASSERTED, null));
    facts.record(
        grc, relationship(leaverControl, "mitigates", breach, at, null, Basis.ASSERTED, null));

    // Alex's own context, not reached through the account: what a person may add to the scope.
    UUID alex = personWithSourceRef(a, "E2002");
    UUID treasury = entity(grc, "ASSET");
    asserted(grc, treasury, "name", "Treasury reconciliation service", at, null);
    asserted(grc, treasury, "criticality", "HIGH", at, null);
    facts.record(grc, relationship(treasury, "owned_by", alex, at, null, Basis.ASSERTED, null));
    UUID finance = entity(grc, "ORGANISATIONAL_UNIT");
    asserted(grc, finance, "name", "Group Finance", at, null);
    asserted(grc, finance, "unit_type", "DEPARTMENT", at, null);
    facts.record(grc, relationship(alex, "member_of", finance, at, null, Basis.ASSERTED, null));
  }

  /** The system the identity provider reports an account (by login) can reach. */
  private UUID assetReachedBy(TenantFixture a, String login) {
    return superuser()
        .sql(
            "select g.object_entity_id from memory.fact l join memory.fact g"
                + " on g.tenant_id = l.tenant_id and g.subject_entity_id = l.subject_entity_id"
                + " and g.predicate = 'grants_access_to'"
                + " where l.tenant_id = :t and l.predicate = 'account_identifier'"
                + " and l.value #>> '{}' = :login limit 1")
        .param("t", a.id())
        .param("login", login)
        .query(UUID.class)
        .single();
  }

  private UUID personWithSourceRef(TenantFixture a, String employeeId) {
    return superuser()
        .sql(
            "select subject_entity_id from memory.fact where tenant_id = :t"
                + " and predicate = 'source_identifier' and value #>> '{}' = :ref limit 1")
        .param("t", a.id())
        .param("ref", employeeId)
        .query(UUID.class)
        .single();
  }

  /**
   * The read-back predicate of the signature case: the account must be disabled per the provider.
   */
  private JsonNode predicate(CommandContext admin, UUID findingId, String accountRef) {
    var detail = findings.get(admin, findingId);
    UUID person = detail.summary().rootEntityId();
    UUID account =
        detail.versions().get(0).affectedEntityIds().stream()
            .filter(id -> !id.equals(person))
            .findFirst()
            .orElseThrow();
    return JSON.valueToTree(
        Map.of(
            "entityId",
            account.toString(),
            "sourceKey",
            "idp",
            "sourceRef",
            accountRef,
            "attribute",
            "enabled",
            "expected",
            false,
            "maxAgeSeconds",
            3600));
  }
}
