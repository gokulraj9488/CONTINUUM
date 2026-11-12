package com.continuum.intelligence;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.intelligence.app.ReplayService;
import com.continuum.intelligence.app.RuleService;
import com.continuum.platform.actor.CommandContext;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi;
import com.continuum.testsupport.TestApi.Response;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * Dry-run and replay: reproducibility, isolation from live state, and honest difference reports.
 */
class ReplayIT extends IntegrationFlowTest {

  private static final Instant START = Instant.parse("2026-03-01T09:00:00Z");
  private static final Instant END = Instant.parse("2026-03-10T17:00:00Z");

  @Autowired RuleService rules;
  @Autowired ReplayService replayService;

  private TenantFixture tenant;
  private String token;

  private void seed() {
    tenant = newTenant();
    CommandContext admin = admin(tenant);
    humanWithRole(tenant, "an-replay", "analyst");
    rules.installBuiltIns(admin);
    Src hris = registerSource(tenant, "hris", "HRIS");
    Src idp = registerSource(tenant, "idp", "IDP");
    send(
        hris,
        envelope(
            hris,
            "person.employment.started",
            "s",
            START,
            of("personRef", "E1", "effectiveAt", START.toString())));
    send(
        idp,
        envelope(
            idp,
            "identity.account.created",
            "a",
            START,
            of(
                "accountRef",
                "acct-1",
                "accountIdentifier",
                "x",
                "effectiveAt",
                START.toString(),
                "enabled",
                true,
                "employeeId",
                "E1")));
    send(
        hris,
        envelope(
            hris,
            "person.employment.terminated",
            "t",
            END,
            of("personRef", "E1", "effectiveAt", END.toString())));
    drain();
    token = tenant.tokenFor(tenant.adminSubject());
  }

  private Response post(String path, Object body) {
    return new TestApi(port).post(token, path, body);
  }

  private JsonNode json(Response r) {
    return JSON.readTree(r.body());
  }

  private long liveVersions() {
    return superuser()
        .sql("select count(*) from intelligence.finding_version where tenant_id = :t")
        .param("t", tenant.id())
        .query(Long.class)
        .single();
  }

  @Test
  void replayReproducesEveryStoredEvaluationAndEveryFindingExactly() {
    seed();
    long before = liveVersions();
    Response r =
        post("/api/v1/intelligence/runs/replay", Map.of("ruleKey", "R-ACCESS-001", "version", 1));
    assertThat(r.status()).isEqualTo(200);
    JsonNode report = json(r).get("report");
    assertThat(report.get("evaluations").asInt()).isGreaterThanOrEqualTo(2);
    assertThat(report.get("identical").asInt()).isEqualTo(report.get("evaluations").asInt());
    assertThat(report.get("different").asInt()).isZero();
    assertThat(report.get("allIdentical").asBoolean()).isTrue();
    assertThat(report.get("findingContentChecked").asInt()).isGreaterThanOrEqualTo(1);
    assertThat(report.get("findingContentIdentical").asInt())
        .isEqualTo(report.get("findingContentChecked").asInt());
    assertThat(liveVersions()).as("a replay changes nothing live").isEqualTo(before);

    // Running it again gives the same answer: the report is itself reproducible.
    JsonNode again =
        json(post(
                "/api/v1/intelligence/runs/replay",
                Map.of("ruleKey", "R-ACCESS-001", "version", 1)))
            .get("report");
    assertThat(again.get("identical").asInt()).isEqualTo(report.get("identical").asInt());
    assertThat(
            superuser()
                .sql(
                    "select count(distinct report_hash) from intelligence.run_result where tenant_id = :t")
                .param("t", tenant.id())
                .query(Long.class)
                .single())
        .as("two replays of an unchanged system have the same deterministic report hash")
        .isEqualTo(1L);
  }

  @Test
  void aReplayDetectsAChangedResultAndSaysWhatChanged() {
    seed();
    superuser()
        .sql("alter table intelligence.evaluation disable trigger evaluation_append_only")
        .update();
    try {
      superuser()
          .sql(
              "update intelligence.evaluation set result = 'NO_MATCH', result_hash = decode(repeat('ab', 32), 'hex')"
                  + " where evaluation_id = (select evaluation_id from intelligence.evaluation"
                  + " where tenant_id = :t and result = 'MATCH' limit 1)")
          .param("t", tenant.id())
          .update();
    } finally {
      superuser()
          .sql("alter table intelligence.evaluation enable trigger evaluation_append_only")
          .update();
    }
    JsonNode report =
        json(post(
                "/api/v1/intelligence/runs/replay",
                Map.of("ruleKey", "R-ACCESS-001", "version", 1)))
            .get("report");
    assertThat(report.get("different").asInt()).isEqualTo(1);
    assertThat(report.get("allIdentical").asBoolean()).isFalse();
    JsonNode d = report.get("differences").get(0);
    assertThat(d.get("storedOutcome").asString()).isEqualTo("NO_MATCH");
    assertThat(d.get("replayedOutcome").asString()).isEqualTo("MATCH");
    assertThat(d.get("reason").asString()).isEqualTo("the outcome changed");
  }

  @Test
  void aSlicedParallelDryRunGivesTheSameReportAsOnePassAndChangesNothingLive() {
    seed();
    JsonNode doc = rules.get(admin(tenant), "R-ACCESS-001", 1).document();
    rules.createVersion(
        admin(tenant),
        JSON.readTree(doc.toString().replace("\"base\":\"HIGH\"", "\"base\":\"LOW\"")));
    long before = liveVersions();
    Instant from = Instant.now().minus(Duration.ofDays(1));
    Instant to = Instant.now().plus(Duration.ofDays(1));
    var single = replayService.dryRun(admin(tenant), "R-ACCESS-001", 2, from, to, 100_000);
    var sliced =
        replayService.dryRunSliced(
            admin(tenant), "R-ACCESS-001", 2, from, to, Duration.ofHours(3), 4);
    var again =
        replayService.dryRunSliced(
            admin(tenant), "R-ACCESS-001", 2, from, to, Duration.ofHours(5), 2);
    assertThat(single.report().get("evaluations").asInt()).isGreaterThanOrEqualTo(1);
    assertThat(deterministic(sliced.report())).isEqualTo(deterministic(single.report()));
    assertThat(deterministic(again.report())).isEqualTo(deterministic(single.report()));
    assertThat(liveVersions()).as("zero live finding mutations").isEqualTo(before);
  }

  private static String deterministic(JsonNode report) {
    var copy = (tools.jackson.databind.node.ObjectNode) report.deepCopy();
    copy.remove("elapsedMillis");
    return copy.toString();
  }

  @Test
  void aDryRunOfANewRuleVersionReportsWhatItWouldFindAndTouchesNothingLive() {
    seed();
    JsonNode doc = rules.get(admin(tenant), "R-ACCESS-001", 1).document();
    var v2 =
        rules.createVersion(
            admin(tenant),
            JSON.readTree(doc.toString().replace("\"base\":\"HIGH\"", "\"base\":\"LOW\"")));
    assertThat(v2.state()).isEqualTo("INACTIVE");
    long before = liveVersions();

    Instant from = Instant.now().minus(Duration.ofDays(1));
    Instant to = Instant.now().plus(Duration.ofDays(1));
    Response r =
        post(
            "/api/v1/intelligence/runs/dry-run",
            Map.of(
                "ruleKey",
                "R-ACCESS-001",
                "version",
                2,
                "from",
                from.toString(),
                "to",
                to.toString()));
    assertThat(r.status()).isEqualTo(200);
    JsonNode report = json(r).get("report");
    assertThat(report.get("kind").asString()).isEqualTo("DRY_RUN");
    assertThat(report.get("evaluations").asInt()).isGreaterThanOrEqualTo(1);
    assertThat(report.get("outcomes").get("MATCH").asInt()).isGreaterThanOrEqualTo(1);
    assertThat(report.get("wouldCreateFindings").asInt()).isEqualTo(1);
    assertThat(report.get("alreadyHaveALiveFinding").asInt())
        .as("version 1 already produced it")
        .isEqualTo(1);
    assertThat(report.get("sample").get(0).get("severity").asString()).isEqualTo("LOW");
    assertThat(report.get("liveFindingVersionsBefore").asLong()).isEqualTo(before);
    assertThat(report.get("liveFindingVersionsAfter").asLong()).isEqualTo(before);
    assertThat(liveVersions()).as("zero live finding mutations").isEqualTo(before);

    // Sandbox evaluations are stored with a run id and are never referenced by a finding.
    assertThat(
            superuser()
                .sql(
                    "select count(*) from intelligence.evaluation where tenant_id = :t and mode = 'DRY_RUN' and run_id is not null")
                .param("t", tenant.id())
                .query(Long.class)
                .single())
        .isGreaterThanOrEqualTo(1L);
    assertThat(
            superuser()
                .sql(
                    "select count(*) from intelligence.finding_version fv join intelligence.evaluation e"
                        + " on e.tenant_id = fv.tenant_id and e.evaluation_id = fv.evaluation_id"
                        + " where fv.tenant_id = :t and e.mode <> 'LIVE'")
                .param("t", tenant.id())
                .query(Long.class)
                .single())
        .isZero();

    // The run can be read back.
    Response got =
        new TestApi(port)
            .get(token, "/api/v1/intelligence/runs/" + json(r).get("runId").asString());
    assertThat(got.status()).isEqualTo(200);
    assertThat(json(got).get("report").get("wouldCreateFindings").asInt()).isEqualTo(1);
  }

  @Test
  void aDryRunWithoutAProperWindowOrWithoutAnAuthorisedCallerIsRefused() {
    seed();
    assertThat(
            post(
                    "/api/v1/intelligence/runs/dry-run",
                    Map.of(
                        "ruleKey",
                        "R-ACCESS-001",
                        "version",
                        1,
                        "from",
                        END.toString(),
                        "to",
                        START.toString()))
                .status())
        .isEqualTo(400);
    assertThat(
            post(
                    "/api/v1/intelligence/runs/dry-run",
                    Map.of(
                        "ruleKey",
                        "R-NOPE",
                        "version",
                        1,
                        "from",
                        START.toString(),
                        "to",
                        END.toString()))
                .status())
        .isEqualTo(404);
    humanWithRole(tenant, "auditor-1", "auditor_readonly");
    assertThat(
            new TestApi(port)
                .post(
                    tenant.tokenFor("auditor-1"),
                    "/api/v1/intelligence/runs/replay",
                    Map.of("ruleKey", "R-ACCESS-001", "version", 1))
                .status())
        .as("auditors read; they do not run replays")
        .isEqualTo(403);
  }
}
