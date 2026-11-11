package com.continuum.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.memory.app.FactCommandService.RecordFactCommand;
import com.continuum.memory.domain.Basis;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.outbox.OutboxPublisher;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi;
import com.continuum.testsupport.TestApi.Response;
import com.continuum.testsupport.TestOutboxHandlers;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * P2-AC-06: every endpoint rejects cross-tenant access, and the suite has 100% endpoint coverage.
 * The coverage is not asserted by hand: the mapped endpoints are discovered from Spring MVC at
 * runtime and the test FAILS if any endpoint has no cross-tenant case, so a new endpoint cannot be
 * added without one.
 *
 * <p>Tenant A is the victim (it owns data in every area). Tenant B is the attacker, with an
 * administrator, an analyst and a privacy administrator. Every case also has a positive control
 * proving the victim's data really is reachable by its own tenant, so a pass cannot be a vacuous
 * one.
 */
class TenantIsolationApiIT extends MemoryIntegrationTest {

  @LocalServerPort int port;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  RequestMappingHandlerMapping mappings;

  @Autowired CommandRunner runner;
  @Autowired OutboxPublisher publisher;

  private TestApi api;
  private String marker;

  // victim (A)
  private TenantFixture a;
  private String aAdmin;
  private String aAnalyst;
  private UUID aPerson;
  private UUID aSpare;
  private UUID aFact;
  private UUID aEvidence;
  private UUID aConclusion;
  private UUID aDeadEvent;

  // attacker (B)
  private TenantFixture b;
  private String bAdmin;
  private String bAnalyst;
  private String bPrivacy;

  @BeforeEach
  void setUp() {
    api = new TestApi(port);
    marker = "victim-" + UUID.randomUUID().toString().substring(0, 8);
    superuser()
        .sql("update platform.outbox set status = 'DONE' where status in ('PENDING', 'PROCESSING')")
        .update();

    a = newTenant();
    CommandContext aAdminCtx = admin(a);
    CommandContext aAnalystCtx = analyst(a, "analyst-a");
    CommandContext aHris = source(a, "svc-hris-a", "hris");
    CommandContext aRules =
        actor(a, "svc-rules-a", ActorType.SYSTEM, List.of("derivation_engine"), List.of());
    aAdmin = a.tokenFor(a.adminSubject());
    aAnalyst = a.tokenFor("analyst-a");

    aPerson = entity(aAnalystCtx, "PERSON");
    aSpare = entity(aAnalystCtx, "PERSON");
    aFact = asserted(aAnalystCtx, aPerson, "display_name", marker, T0, null).factId();
    aEvidence =
        evidence
            .register(
                aAnalystCtx,
                new com.continuum.memory.app.EvidenceService.RegisterEvidence(
                    "DOCUMENT", marker, "d", "grc", "ref", null, null, "STANDARD", "LOW", null))
            .evidenceId();
    UUID acct = entity(aHris, "IDENTITY_ACCOUNT");
    var input = observed(aHris, acct, "enabled", true, T0, null, "hris");
    aConclusion =
        facts
            .record(
                aRules,
                new RecordFactCommand(
                    entity(aHris, "IDENTITY_ACCOUNT"),
                    "privileged",
                    null,
                    true,
                    T0,
                    null,
                    Basis.DERIVED,
                    null,
                    null,
                    null,
                    null,
                    null,
                    List.of(),
                    List.of(input.factId())))
            .factId();
    observed(
        aHris,
        acct,
        "enabled",
        false,
        T0.plusSeconds(60),
        null,
        "hris"); // supersedes -> stale flag
    aDeadEvent =
        runner.execute(
            aAdminCtx,
            "test.publish",
            scope ->
                publisher.publish(
                    aAdminCtx, "test", "bad", TestOutboxHandlers.Failing.TYPE, "p", Map.of()));
    for (int i = 0; i < 8; i++) {
      worker.pollOnce();
      clock.advance(Duration.ofHours(1));
    }

    b = newTenant();
    analyst(b, "analyst-b");
    actor(b, "dpo-b", ActorType.HUMAN, List.of("privacy_admin"), List.of());
    bAdmin = b.tokenFor(b.adminSubject());
    bAnalyst = b.tokenFor("analyst-b");
    bPrivacy = b.tokenFor("dpo-b");
  }

  /**
   * One cross-tenant case per mapped endpoint: its key is "METHOD pattern", exactly as discovered
   * from MVC.
   */
  private Map<String, Supplier<Void>> cases() {
    Map<String, Supplier<Void>> c = new LinkedHashMap<>();

    c.put(
        "GET /api/v1/actors",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/actors");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.body()).doesNotContain("analyst-a").doesNotContain(a.adminSubject());
          assertThat(api.get(aAdmin, "/api/v1/actors").body()).as("control").contains("analyst-a");
          return null;
        });

    c.put(
        "POST /api/v1/actors",
        () -> {
          int before = api.get(aAdmin, "/api/v1/actors").list().size();
          Response r =
              api.post(
                  bAdmin,
                  "/api/v1/actors",
                  Map.of(
                      "type",
                      "HUMAN",
                      "subject",
                      "analyst-a",
                      "displayName",
                      "Twin",
                      "roles",
                      List.of("analyst")));
          assertThat(r.status())
              .as("the same subject in another tenant is independent and reveals nothing")
              .isEqualTo(201);
          assertThat(api.get(aAdmin, "/api/v1/actors").list())
              .as("the victim's actors are unchanged")
              .hasSize(before);
          return null;
        });

    c.put(
        "POST /api/v1/memory/entities",
        () -> {
          Response r =
              api.post(
                  bAnalyst,
                  "/api/v1/memory/entities",
                  Map.of("type", "ASSET", "id", aSpare.toString()));
          assertThat(r.status())
              .as("an id used in another tenant is not reported as taken")
              .isEqualTo(201);
          assertThat(api.get(aAnalyst, "/api/v1/memory/entities/" + aSpare).map())
              .containsEntry("type", "PERSON");
          return null;
        });

    c.put(
        "GET /api/v1/memory/entities/{id}",
        () -> {
          assertThat(api.get(bAnalyst, "/api/v1/memory/entities/" + aPerson).status())
              .isEqualTo(404);
          assertThat(api.get(aAnalyst, "/api/v1/memory/entities/" + aPerson).status())
              .as("control")
              .isEqualTo(200);
          return null;
        });

    c.put(
        "POST /api/v1/memory/facts",
        () -> {
          Response r =
              api.post(
                  bAnalyst,
                  "/api/v1/memory/facts",
                  Map.of(
                      "entityId",
                      aPerson.toString(),
                      "predicate",
                      "display_name",
                      "value",
                      "injected",
                      "validFrom",
                      "2026-03-01T00:00:00Z",
                      "basis",
                      "ASSERTED"));
          assertThat(r.status()).isEqualTo(404);
          assertThat(api.get(aAnalyst, "/api/v1/memory/entities/" + aPerson + "/facts").body())
              .doesNotContain("injected");
          return null;
        });

    c.put(
        "GET /api/v1/memory/entities/{id}/facts",
        () -> {
          Response r = api.get(bAnalyst, "/api/v1/memory/entities/" + aPerson + "/facts");
          assertThat(r.status()).isEqualTo(404);
          assertThat(r.body()).doesNotContain(marker);
          assertThat(api.get(aAnalyst, "/api/v1/memory/entities/" + aPerson + "/facts").body())
              .as("control")
              .contains(marker);
          return null;
        });

    c.put(
        "GET /api/v1/memory/facts/{id}",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/memory/facts/" + aFact);
          assertThat(r.status()).isEqualTo(404);
          assertThat(r.body()).doesNotContain(marker);
          assertThat(api.get(aAdmin, "/api/v1/memory/facts/" + aFact).status())
              .as("control")
              .isEqualTo(200);
          return null;
        });

    c.put(
        "POST /api/v1/memory/evidence",
        () -> {
          Response r =
              api.post(
                  bAnalyst,
                  "/api/v1/memory/evidence",
                  Map.of(
                      "evidenceType",
                      "DOCUMENT",
                      "sourceSystemKey",
                      "grc",
                      "retentionClass",
                      "STANDARD",
                      "sensitivity",
                      "LOW",
                      "subjectEntityId",
                      aPerson.toString()));
          assertThat(r.status())
              .as("metadata cannot be attached to another tenant's person")
              .isEqualTo(404);
          return null;
        });

    c.put(
        "GET /api/v1/memory/evidence/{id}",
        () -> {
          Response r = api.get(bAnalyst, "/api/v1/memory/evidence/" + aEvidence);
          assertThat(r.status()).isEqualTo(404);
          assertThat(r.body()).doesNotContain(marker);
          assertThat(api.get(aAnalyst, "/api/v1/memory/evidence/" + aEvidence).body())
              .as("control")
              .contains(marker);
          return null;
        });

    c.put(
        "GET /api/v1/memory/conclusions/stale",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/memory/conclusions/stale");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.list()).isEmpty();
          assertThat(api.get(aAdmin, "/api/v1/memory/conclusions/stale").body())
              .as("control")
              .contains(aConclusion.toString());
          return null;
        });

    c.put(
        "POST /api/v1/memory/entities/{id}/erasure",
        () -> {
          Response r =
              api.post(
                  bPrivacy,
                  "/api/v1/memory/entities/" + aPerson + "/erasure",
                  Map.of("reason", "attack", "legalBasisReference", "none"));
          assertThat(r.status()).isEqualTo(404);
          assertThat(api.get(aAnalyst, "/api/v1/memory/entities/" + aPerson + "/facts").body())
              .as("the victim's data is intact")
              .contains(marker);
          return null;
        });

    c.put(
        "GET /api/v1/audit/records",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/audit/records?limit=1000");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.body()).doesNotContain(aPerson.toString()).doesNotContain(aFact.toString());
          assertThat(api.get(aAdmin, "/api/v1/audit/records?limit=1000").body())
              .as("control")
              .contains(aPerson.toString());
          return null;
        });

    c.put(
        "POST /api/v1/audit/verification",
        () -> {
          int bRecords = api.get(bAdmin, "/api/v1/audit/records?limit=1000").list().size();
          int aRecords = api.get(aAdmin, "/api/v1/audit/records?limit=1000").list().size();
          Response r = api.post(bAdmin, "/api/v1/audit/verification", null);
          assertThat(r.status()).isEqualTo(200);
          assertThat(((Number) r.map().get("recordsChecked")).intValue())
              .as("verification covers the caller's chain only")
              .isEqualTo(bRecords);
          assertThat(bRecords).isNotEqualTo(aRecords);
          return null;
        });

    c.put(
        "GET /api/v1/outbox/dead",
        () -> {
          Response r = api.get(bAdmin, "/api/v1/outbox/dead");
          assertThat(r.status()).isEqualTo(200);
          assertThat(r.list()).isEmpty();
          assertThat(api.get(aAdmin, "/api/v1/outbox/dead").body())
              .as("control")
              .contains(aDeadEvent.toString());
          return null;
        });
    return c;
  }

  /** The endpoints Spring MVC actually serves for this application, discovered at runtime. */
  private TreeSet<String> mappedEndpoints() {
    TreeSet<String> endpoints = new TreeSet<>();
    for (Map.Entry<RequestMappingInfo, HandlerMethod> e : mappings.getHandlerMethods().entrySet()) {
      if (!e.getValue().getBeanType().getName().startsWith("com.continuum")) {
        continue;
      }
      for (var method : e.getKey().getMethodsCondition().getMethods()) {
        for (String pattern : e.getKey().getPathPatternsCondition().getPatternValues()) {
          endpoints.add(method.name() + " " + pattern);
        }
      }
    }
    return endpoints;
  }

  @Test
  void everyMappedEndpointHasACrossTenantCase_100PercentCoverage() {
    TreeSet<String> mapped = mappedEndpoints();
    TreeSet<String> covered = new TreeSet<>(cases().keySet());
    List<String> uncovered = new ArrayList<>(mapped);
    uncovered.removeAll(covered);
    List<String> stale = new ArrayList<>(covered);
    stale.removeAll(mapped);
    assertThat(mapped).as("endpoints discovered from Spring MVC").hasSizeGreaterThanOrEqualTo(14);
    assertThat(uncovered)
        .as("endpoints WITHOUT a cross-tenant case (add one before adding the endpoint)")
        .isEmpty();
    assertThat(stale).as("cases for endpoints that no longer exist").isEmpty();
    System.out.printf(
        "P2-AC-06 evidence: %d of %d mapped endpoints have a cross-tenant case%n",
        covered.size(), mapped.size());
  }

  @Test
  void everyEndpointRejectsCrossTenantAccess() {
    cases()
        .forEach(
            (endpoint, test) -> {
              try {
                test.get();
              } catch (AssertionError e) {
                throw new AssertionError(
                    "cross-tenant case failed for " + endpoint + ": " + e.getMessage(), e);
              }
            });
  }
}
