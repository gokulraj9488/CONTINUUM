package com.continuum.console;

import com.continuum.demo.DemoScenario;
import com.continuum.intelligence.app.RuleService;
import com.continuum.platform.actor.ActorAdminService;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestDatabase;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Hosts the environment for the operator console. It is not a test of the product and it is not
 * part of the normal build (tag {@code console}). It starts the real application on a local port,
 * builds the demonstration scenario in tenant A with {@link DemoScenario} (the same code a
 * self-service demonstration sandbox uses: synthetic connectors, ingestion, outbox, rule engine,
 * actor administration and investigations, all through the real services), and writes the sign-in
 * file the console reads. A second, empty tenant exists to show that one tenant's people cannot see
 * another's data.
 *
 * <p>The demonstration API is also enabled ({@code continuum.demo.enabled}), so the console's
 * self-service "Explore the demo" path can be tried and tested against this environment: each
 * visitor gets a new sandbox, separate from tenant A and from each other.
 *
 * <p>The synthetic identity provider is an external system in the product. This host exposes one
 * small HTTP control for tenant A's provider (list accounts, disable or enable an account) so that
 * a person using the console can play the part of "the administrator who really disabled the
 * account"; it changes nothing in CONTINUUM, which learns the new state only by reading the
 * provider back during verification, or from the provider's own report.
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
  @Autowired DemoScenario scenario;

  @DynamicPropertySource
  static void demo(DynamicPropertyRegistry r) {
    r.add("continuum.demo.enabled", () -> "true");
    r.add("continuum.demo.provisioner.url", TestDatabase::jdbcUrl);
    r.add("continuum.demo.provisioner.username", () -> "continuum_provisioner");
    r.add("continuum.demo.provisioner.password", () -> TestDatabase.PROVISIONER_PASSWORD);
    r.add("continuum.demo.sandbox-ttl", () -> "6h");
  }

  @Test
  void hostTheConsoleEnvironment() throws Exception {
    Path out = Path.of(System.getProperty("console.out", "console-session"));
    Files.createDirectories(out);
    Files.deleteIfExists(out.resolve("STOP"));
    // The demonstration issuer signs with the key this test API trusts.
    secrets.put("demo-signing", 1, TestTokens.privateKeyPkcs8());
    clock.useSystemTime();

    // ---------------------------------------------------------------- tenant A: the scenario
    TenantFixture a = newTenant();
    DemoScenario.Seeded seeded = scenario.seed(a.id(), a.adminSubject());
    Map<String, Map<String, Object>> sign = new LinkedHashMap<>();
    for (DemoScenario.Persona p : seeded.personas()) {
      sign.put(
          p.key(),
          persona(
              p.key(),
              p.name(),
              p.title(),
              String.join(" + ", p.roles()),
              a,
              seeded.subjects().get(p.key()),
              seeded.actorIds().get(p.key()),
              "A"));
    }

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
            "other",
            "Noah Fischer",
            "Analyst, another organisation",
            "analyst",
            b,
            "analyst@contoso.test",
            otherAnalyst.actor().id(),
            "B"));

    worker.start();

    // ---------------------------------------------------------------- the demo control of the
    // "IdP" of tenant A
    HttpServer harness = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    harness.createContext(
        "/harness/idp/accounts",
        ex -> {
          try {
            String path = ex.getRequestURI().getPath();
            String json;
            int status = 200;
            if (ex.getRequestMethod().equals("GET")) {
              json = JSON.writeValueAsString(scenario.accounts(seeded));
            } else if (ex.getRequestMethod().equals("POST") && path.endsWith("/disable")) {
              String ref = path.substring("/harness/idp/accounts/".length(), path.length() - 8);
              seeded.idp().disable(ref, Instant.now());
              json = "{\"accountRef\":\"" + ref + "\",\"enabled\":false}";
            } else if (ex.getRequestMethod().equals("POST") && path.endsWith("/enable")) {
              // Re-enabling is reported by the provider, as its webhook would: CONTINUUM ingests
              // it, and a leaver's enabled account is a recurrence (a new finding, linked).
              String ref = path.substring("/harness/idp/accounts/".length(), path.length() - 7);
              seeded.idp().enable(ref, Instant.now());
              Thread.ofVirtual().start(() -> scenario.pollIdp(a.id()));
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
    file.put("generatedAt", Instant.now().toString());
    file.put("baseUrl", base);
    file.put("harnessUrl", "http://127.0.0.1:" + harness.getAddress().getPort());
    file.put("tenants", Map.of("A", a.slug(), "B", b.slug()));
    file.put("personas", new ArrayList<>(sign.values()));
    // Names for the process actors that appear in timelines (display only).
    Map<String, String> directory = new LinkedHashMap<>();
    seeded.directory().forEach((k, v) -> directory.put(k.toString(), v));
    file.put("directory", directory);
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
      String key,
      String name,
      String title,
      String role,
      TenantFixture t,
      String subject,
      UUID actorId,
      String tenantKey) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("key", key);
    m.put("name", name);
    m.put("title", title);
    m.put("role", role);
    m.put("tenant", tenantKey);
    m.put("actorId", actorId.toString());
    m.put("token", TestTokens.longLived(t.issuer(), t.claim(), subject, Duration.ofHours(6)));
    return m;
  }
}
