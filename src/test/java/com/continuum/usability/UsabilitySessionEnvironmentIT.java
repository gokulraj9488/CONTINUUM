package com.continuum.usability;

import com.continuum.intelligence.app.RuleService;
import com.continuum.platform.actor.CommandContext;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestTokens;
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

/**
 * Prepares and HOSTS the environment for the P3-AC-09 usability session. It is not a test of the
 * product and it is not part of the normal build (tag {@code usability}). It starts the real
 * application on a local port with a synthetic tenant, loads the scenario the participant's task is
 * about, writes the participant's API client collection and a token, and keeps the application
 * running until a file named {@code STOP} appears in the output folder or three hours pass.
 *
 * <pre>
 *   mvn verify -Pusability -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false \
 *       -Dit.test=UsabilitySessionEnvironmentIT -Dusability.out=usability-session
 * </pre>
 *
 * Nothing here simulates a participant or produces a result. The results sheet in {@code
 * docs/PHASE3_USABILITY_SESSION.md} is completed by the facilitator from what a real person did.
 */
@Tag("usability")
class UsabilitySessionEnvironmentIT extends IntegrationFlowTest {

  @Autowired RuleService rules;

  private static String iso(Instant t) {
    return t.toString();
  }

  @Test
  void hostTheSessionEnvironment() throws Exception {
    Path out = Path.of(System.getProperty("usability.out", "usability-session"));
    Files.createDirectories(out);
    Files.deleteIfExists(out.resolve("STOP"));

    TenantFixture t = newTenant();
    CommandContext admin = admin(t);
    rules.installBuiltIns(admin);
    Src hris = registerSource(t, "hris", "HRIS");
    Src idp = registerSource(t, "idp", "IDP");

    Instant now = Instant.now();
    List<String> sample = new ArrayList<>();
    // Alex: has left, still holds an ENABLED PRIVILEGED account  (the participant's finding)
    // Sam:  has left, still holds an enabled account that is not privileged
    // Robin: still employed, privileged enabled account (must not be reported)
    // Kim:  has left and the account is disabled (must not be reported)
    seedPerson(t, hris, idp, "Alex Sample", "E9001", "user-alex", true, true, now, true, sample);
    seedPerson(t, hris, idp, "Sam Sample", "E9002", "user-sam", false, true, now, true, sample);
    seedPerson(t, hris, idp, "Robin Sample", "E9003", "user-robin", true, true, now, false, sample);
    seedPerson(t, hris, idp, "Kim Sample", "E9004", "user-kim", false, false, now, true, sample);
    drain();
    worker.start();

    // The seeded people and their entity ids, so the post-session check can say whom a finding is
    // about.
    List<String> peopleLines = new ArrayList<>();
    superuser()
        .sql(
            "select f.value #>> '{}' as name, f.subject_entity_id as id from memory.fact f"
                + " join memory.entity e on e.tenant_id = f.tenant_id and e.id = f.subject_entity_id"
                + " where f.tenant_id = :t and f.predicate = 'display_name' and e.entity_type = 'PERSON'"
                + " order by 1")
        .param("t", t.id())
        .query((rs, i) -> "PERSON " + rs.getString("name") + " = " + rs.getObject("id", UUID.class))
        .list()
        .forEach(peopleLines::add);

    String token =
        TestTokens.longLived(t.issuer(), t.claim(), t.adminSubject(), Duration.ofHours(3));
    String base = "http://localhost:" + port;
    Files.writeString(out.resolve("base-url.txt"), base + "\n");
    Files.writeString(out.resolve("token.txt"), token + "\n");
    Files.writeString(
        out.resolve("facilitator-notes.txt"),
        String.join(
                "\n",
                "SESSION ENVIRONMENT (facilitator only; do not give this file to the participant)",
                "Started: " + iso(now),
                "Base URL: " + base,
                "Tenant: " + t.slug(),
                "Participant identity: "
                    + t.adminSubject()
                    + " (tenant administrator: may author and activate rules)",
                "The token in token.txt is valid for three hours.",
                "",
                "Seeded people (synthetic):",
                String.join("\n", sample),
                "",
                "Entity ids (used by ops/usability/verify-session.ps1):",
                String.join("\n", peopleLines),
                "",
                "Expected for the task in docs/PHASE3_USABILITY_SESSION.md section 4:",
                " - a rule that reports a person whose employment has ended and who holds an enabled PRIVILEGED account;",
                " - it should find Alex Sample, and neither Sam (account not privileged), Robin (still employed) nor Kim (account disabled);",
                " - the built-in rule R-ACCESS-001 already reports Alex and Sam; that is expected and is not the participant's finding.",
                "",
                "After the session, put a file named STOP in this folder to shut the environment down.",
                "")
            + "\n");
    Files.writeString(out.resolve("participant-collection.json"), collection(base, token));
    System.out.println("USABILITY SESSION ENVIRONMENT READY: " + base);
    System.out.println("Files written to " + out.toAbsolutePath());

    long deadline = System.nanoTime() + Duration.ofHours(3).toNanos();
    while (!Files.exists(out.resolve("STOP")) && System.nanoTime() < deadline) {
      Thread.sleep(5_000);
    }
    worker.stop();
  }

  /**
   * The participant's request collection: the six steps of section 6 of the guide, with no bodies.
   */
  private static String collection(String base, String token) {
    List<Map<String, Object>> items = new ArrayList<>();
    items.add(
        item(
            "1 Create a rule version (validates it)", "POST", base + "/api/v1/intelligence/rules"));
    items.add(
        item(
            "2 Dry-run a version (no effect)", "POST", base + "/api/v1/intelligence/runs/dry-run"));
    items.add(
        item(
            "3 Activate a version",
            "POST",
            base + "/api/v1/intelligence/rules/{ruleKey}/versions/{version}/activation"));
    items.add(item("4 List findings", "GET", base + "/api/v1/intelligence/findings"));
    items.add(item("5 One finding", "GET", base + "/api/v1/intelligence/findings/{findingId}"));
    items.add(
        item(
            "6 Deactivate a rule",
            "POST",
            base + "/api/v1/intelligence/rules/{ruleKey}/deactivation"));
    Map<String, Object> auth = new LinkedHashMap<>();
    auth.put("type", "bearer");
    auth.put("bearer", List.of(Map.of("key", "token", "value", token, "type", "string")));
    Map<String, Object> info = new LinkedHashMap<>();
    info.put("name", "CONTINUUM rule authoring session");
    info.put("schema", "https://schema.getpostman.com/json/collection/v2.1.0/collection.json");
    Map<String, Object> root = new LinkedHashMap<>();
    root.put("info", info);
    root.put("auth", auth);
    root.put("item", items);
    return tools.jackson.databind.json.JsonMapper.builder()
        .build()
        .writerWithDefaultPrettyPrinter()
        .writeValueAsString(root);
  }

  private static Map<String, Object> item(String name, String method, String url) {
    Map<String, Object> req = new LinkedHashMap<>();
    req.put("method", method);
    req.put("header", List.of(Map.of("key", "Content-Type", "value", "application/json")));
    req.put("url", Map.of("raw", url));
    if (method.equals("POST")) {
      req.put("body", Map.of("mode", "raw", "raw", ""));
    }
    return Map.of("name", name, "request", req);
  }

  private void seedPerson(
      TenantFixture t,
      Src hris,
      Src idp,
      String name,
      String ref,
      String accountName,
      boolean privileged,
      boolean accountEnabled,
      Instant now,
      boolean left,
      List<String> sample) {
    Instant hired = now.minus(Duration.ofDays(40));
    Instant leftAt = now.minus(Duration.ofDays(3));
    String acct = "A" + ref;
    send(
        hris,
        envelope(
            hris,
            "person.employment.started",
            "h-" + ref,
            hired,
            of(
                "personRef",
                ref,
                "effectiveAt",
                iso(hired),
                "displayName",
                name,
                "email",
                accountName + "@example.test")));
    send(
        idp,
        envelope(
            idp,
            "identity.account.created",
            "a-" + ref,
            hired,
            of(
                "accountRef",
                acct,
                "accountIdentifier",
                accountName,
                "effectiveAt",
                iso(hired),
                "enabled",
                true,
                "privileged",
                privileged,
                "employeeId",
                ref)));
    if (left) {
      send(
          hris,
          envelope(
              hris,
              "person.employment.terminated",
              "t-" + ref,
              leftAt,
              of("personRef", ref, "effectiveAt", iso(leftAt))));
    }
    if (!accountEnabled) {
      send(
          idp,
          envelope(
              idp,
              "identity.account.state_changed",
              "d-" + ref,
              leftAt.plus(Duration.ofHours(2)),
              of(
                  "accountRef",
                  acct,
                  "enabled",
                  false,
                  "effectiveAt",
                  iso(leftAt.plus(Duration.ofHours(2))))));
    }
    sample.add(
        String.format(
            " - %s (%s): %s, account %s, %s",
            name,
            ref,
            left ? "employment ended " + iso(leftAt) : "still employed",
            accountName,
            (privileged ? "privileged" : "not privileged")
                + ", "
                + (accountEnabled ? "enabled" : "disabled")));
  }
}
