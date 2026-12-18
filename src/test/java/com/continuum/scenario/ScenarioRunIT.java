package com.continuum.scenario;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.intelligence.app.FindingQueryService;
import com.continuum.investigation.app.ActionService;
import com.continuum.investigation.app.OutcomeService;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.scenario.ScenarioService.ScenarioRunDetail;
import com.continuum.scenario.ScenarioService.ScenarioStageView;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * The consolidated end-to-end acceptance test (docs/UNIFIED_DEMONSTRATION.md): the showcase run and
 * a fresh run of the scenario execute through the real services in a designated synthetic tenant,
 * and every stage must be COMPLETE by the evaluator's reading of persisted data. It also checks
 * what a read-only reviewer can and cannot do, that a fresh run and a replay never change the
 * showcase, and that a tenant that is not designated, or another tenant, gets nothing.
 */
class ScenarioRunIT extends IntegrationFlowTest {

  private static final String SHOWCASE = "showcase-" + hex();
  private static final String SECOND_SHOWCASE = "showcase2-" + hex();

  @DynamicPropertySource
  static void scenario(DynamicPropertyRegistry r) {
    r.add("continuum.scenario.enabled", () -> "true");
    r.add("continuum.scenario.showcase-tenants[0]", () -> SHOWCASE);
    r.add("continuum.scenario.showcase-tenants[1]", () -> SECOND_SHOWCASE);
  }

  @Autowired ScenarioService scenarios;
  @Autowired FindingQueryService findings;
  @Autowired ActionService actions;
  @Autowired OutcomeService outcomes;

  @Test
  void theShowcaseAndAFreshRunCompleteEveryStageAndNeverAffectEachOtherOrAnotherTenant() {
    TenantFixture t = TenantFixture.provisionExact(SHOWCASE, TenantFixture.ISSUER);
    CommandContext admin = admin(t);

    // 1. The organisation administrator prepares the showcase: the first run is the SHOWCASE.
    ScenarioService.ScenarioRunSummary started = scenarios.start(admin, null);
    assertThat(started.kind()).isEqualTo("SHOWCASE");
    ScenarioRunDetail showcase = await(admin, started.runId());
    assertEveryStageComplete(showcase);
    assertThat(showcase.run().status()).isEqualTo("COMPLETE");
    assertThat(showcase.run().datasetHash())
        .isEqualTo(ScenarioDataset.hash(JSON, ScenarioDataset.of(showcase.run().runNo())));
    assertThat(showcase.history()).hasSizeGreaterThanOrEqualTo(13);

    // The stages say what they verified, with the identifiers a reviewer can open.
    JsonNode subject = showcase.subject();
    UUID showcaseFinding = UUID.fromString(subject.path("findingId").asString());
    UUID showcaseInvestigation = UUID.fromString(subject.path("investigationId").asString());
    UUID showcasePerson = UUID.fromString(subject.path("personId").asString());
    assertThat(stage(showcase, 5).detail().path("ruleKey").asString()).isEqualTo("R-ACCESS-001");
    assertThat(stage(showcase, 9).detail().path("method").asString())
        .isEqualTo("CONNECTOR_READBACK");
    assertThat(stage(showcase, 2).detail().path("provider").asString()).isNotEmpty();

    // 2. A read-only reviewer sees the completed scenario and can change none of it.
    CommandContext reviewer =
        actor(t, "reviewer@" + SHOWCASE, ActorType.HUMAN, List.of("auditor_readonly"), List.of());
    ScenarioService.ScenarioOverview seen = scenarios.overview(reviewer);
    assertThat(seen.showcaseTenant()).isTrue();
    assertThat(seen.prepared()).isTrue();
    assertThat(seen.showcaseRunId()).isEqualTo(showcase.run().runId());
    assertThat(scenarios.get(reviewer, showcase.run().runId()).stages()).hasSize(12);
    assertThatThrownBy(
            () ->
                outcomes.close(
                    reviewer,
                    showcaseInvestigation,
                    new OutcomeService.CloseCommand("FALSE_POSITIVE", "reviewer edit", null)))
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThatThrownBy(
            () ->
                actions.claim(
                    reviewer,
                    UUID.fromString(subject.path("actionId").asString()),
                    new ActionService.ClaimCommand("reviewer claim", List.of())))
        .isInstanceOf(AuthorisationDeniedException.class);

    // 3. The reviewer runs a fresh scenario: new people, new finding, the showcase untouched.
    List<String> showcaseStagesBefore = statuses(scenarios.get(admin, showcase.run().runId()));
    ScenarioService.ScenarioRunSummary freshStarted = scenarios.start(reviewer, null);
    assertThat(freshStarted.kind()).isEqualTo("FRESH");
    ScenarioRunDetail fresh = await(reviewer, freshStarted.runId());
    assertEveryStageComplete(fresh);
    assertThat(fresh.subject().path("findingId").asString())
        .isNotEqualTo(showcaseFinding.toString());
    assertThat(fresh.subject().path("personId").asString()).isNotEqualTo(showcasePerson.toString());
    assertThat(statuses(scenarios.get(admin, showcase.run().runId())))
        .isEqualTo(showcaseStagesBefore);
    assertThat(
            findings.list(admin, showcasePerson, "R-ACCESS-001", 50).stream()
                .filter(f -> f.episode() == 1))
        .hasSize(1);

    // 4. Replaying the showcase reproduces every stage and changes no live finding.
    int findingsBefore = findings.list(admin, null, "R-ACCESS-001", 500).size();
    ScenarioService.ScenarioReplayView replay = scenarios.replay(reviewer, showcase.run().runId());
    assertThat(replay.result().path("allStagesReproduced").asBoolean())
        .as(replay.result().toString())
        .isTrue();
    assertThat(replay.resultHash()).matches("[0-9a-f]{64}");
    assertThat(findings.list(admin, null, "R-ACCESS-001", 500)).hasSize(findingsBefore);
    assertThat(scenarios.get(reviewer, showcase.run().runId()).replays()).hasSize(1);

    // 5. Comparison and the exported report.
    JsonNode comparison = scenarios.compare(reviewer, showcase.run().runId(), fresh.run().runId());
    assertThat(comparison.path("stageDifferences").asInt()).isZero();
    JsonNode report = scenarios.report(reviewer, showcase.run().runId());
    assertThat(report.path("reportSha256").asString()).matches("[0-9a-f]{64}");
    assertThat(report.path("stages")).hasSize(12);
    assertThat(report.path("datasetSha256").asString()).isEqualTo(showcase.run().datasetHash());

    // 6. Over HTTP with the reviewer's own token; another tenant sees nothing of it.
    TestApi api = new TestApi(port);
    var http = api.get(t.tokenFor("reviewer@" + SHOWCASE), "/api/v1/scenario/runs");
    assertThat(http.status()).isEqualTo(200);
    assertThat(http.body()).contains(showcase.run().runId().toString());
    TenantFixture other = newTenant();
    assertThatThrownBy(() -> scenarios.get(admin(other), showcase.run().runId()))
        .isInstanceOf(NotFoundException.class);
    assertThat(scenarios.overview(admin(other)).runs()).isEmpty();
    var otherHttp =
        api.get(
            other.tokenFor(other.adminSubject()),
            "/api/v1/scenario/runs/" + showcase.run().runId());
    assertThat(otherHttp.status()).isEqualTo(404);
  }

  @Test
  void anOrganisationThatIsNotDesignatedCannotRunTheScenario() {
    TenantFixture t = newTenant();
    assertThat(scenarios.overview(admin(t)).showcaseTenant()).isFalse();
    assertThat(scenarios.overview(admin(t)).canStart()).isFalse();
    assertThatThrownBy(() -> scenarios.start(admin(t), null))
        .isInstanceOf(AuthorisationDeniedException.class);
  }

  @Test
  void onlyAnAdministratorCanPrepareTheShowcase() {
    TenantFixture t = TenantFixture.provisionExact(SECOND_SHOWCASE, TenantFixture.ISSUER);
    CommandContext reviewer =
        actor(
            t,
            "reviewer@" + SECOND_SHOWCASE,
            ActorType.HUMAN,
            List.of("auditor_readonly"),
            List.of());
    assertThatThrownBy(() -> scenarios.start(reviewer, null))
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThat(scenarios.overview(reviewer).prepared()).isFalse();
    assertThat(scenarios.overview(reviewer).runs()).isEmpty();
  }

  // ----------------------------------------------------------------------------------- helpers

  private ScenarioRunDetail await(CommandContext ctx, UUID runId) {
    long deadline = System.nanoTime() + Duration.ofMinutes(5).toNanos();
    while (System.nanoTime() < deadline) {
      ScenarioRunDetail d = scenarios.get(ctx, runId);
      if (!d.run().status().equals("RUNNING")) {
        return d;
      }
      try {
        Thread.sleep(250);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new AssertionError("interrupted");
      }
    }
    throw new AssertionError("the scenario run did not finish in time");
  }

  private static void assertEveryStageComplete(ScenarioRunDetail d) {
    String report =
        d.stages().stream()
            .map(s -> s.stageNo() + " " + s.key() + " " + s.status() + ": " + s.summary())
            .collect(Collectors.joining("\n"));
    assertThat(d.stages()).as(report).hasSize(12);
    assertThat(d.stages()).as(report).allMatch(s -> s.status().equals("COMPLETE"));
  }

  private static ScenarioStageView stage(ScenarioRunDetail d, int no) {
    return d.stages().stream().filter(s -> s.stageNo() == no).findFirst().orElseThrow();
  }

  private static List<String> statuses(ScenarioRunDetail d) {
    return d.stages().stream().map(s -> s.stageNo() + ":" + s.status()).toList();
  }

  private static String hex() {
    byte[] b = new byte[4];
    new SecureRandom().nextBytes(b);
    return HexFormat.of().formatHex(b);
  }
}
