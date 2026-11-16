package com.continuum.enrichment;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.ai.provider.StubModelProvider;
import com.continuum.platform.audit.AuditRecordView;
import java.io.IOException;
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
import org.junit.jupiter.api.Test;

/**
 * P5-AC-04 (NFR-05): finding-to-enrichment p95 below 10 minutes, and finding creation never blocked
 * by a provider outage, measured as defined in PHASE5_ACCEPTANCE_MATRIX.md section 4:
 *
 * <ul>
 *   <li>Profile F1: at least 200 findings; the primary model fails 30% of calls transiently and
 *       times out on 10%; the fallback is healthy; provider latency 0.5 to 20 seconds, advanced on
 *       the test clock. Latency is the time from the finding version to its enrichment.
 *   <li>Profile F2: every provider fails for 30 minutes of test time. Findings are created exactly
 *       as with AI off, the finding transaction holds no AI work, enrichment shows retries and then
 *       FAILED, and after recovery new findings are enriched.
 * </ul>
 *
 * The measured distribution is written to target/evidence/p5-ac-04.json.
 */
class EnrichmentLatencyFaultIT extends EnrichmentScenario {

  private UUID terminate(World w, String employee) {
    w.hris().terminate(employee, clock.instant());
    connectors.pollNow(w.tenant().id(), "hris");
    drainAll();
    // findings are listed newest first
    return findings.list(w.admin(), null, "R-ACCESS-001", 1).get(0).findingId();
  }

  @Test
  void underProfileF1ThePercentile95FromFindingToEnrichmentIsBelowTenMinutes() throws IOException {
    World w = seed(consequenceOnly(policy(true, "stub-a", "stub-b")), () -> {});
    int n = 200;
    for (int i = 0; i < n; i++) {
      w.hris().hire("F" + i, "Leaver F" + i, "f" + i + "@example.test", clock.instant());
      w.idp().createAccount("acct-f" + i, "f" + i, "F" + i, true, false, clock.instant());
    }
    connectors.pollNow(w.tenant().id(), "hris");
    connectors.pollNow(w.tenant().id(), "idp");
    drainAll();
    stubA()
        .profile(
            new StubModelProvider.Profile(
                0.30, 0.10, Duration.ofMillis(500), Duration.ofSeconds(20), 41L))
        .onLatency(clock::advance);
    stubB
        .profile(
            new StubModelProvider.Profile(
                0.0, 0.0, Duration.ofMillis(500), Duration.ofSeconds(20), 43L))
        .onLatency(clock::advance);

    List<Long> lagsMs = new ArrayList<>();
    int completed = 0;
    for (int i = 0; i < n; i++) {
      clock.advance(Duration.ofMinutes(2)); // one leaver every two minutes
      Instant recorded = clock.instant();
      UUID finding = terminate(w, "F" + i);
      advanceAndDrainUntilDone(w, finding);
      var c = status(list(w.analyst(), finding), "CONSEQUENCE_ANALYSIS");
      if (c.latestEnrichment() != null) {
        completed++;
        lagsMs.add(Duration.between(recorded, c.latestEnrichment().createdAt()).toMillis());
      }
    }
    lagsMs.sort(Long::compare);
    long p50 = lagsMs.get(lagsMs.size() / 2);
    long p95 = lagsMs.get((int) Math.ceil(lagsMs.size() * 0.95) - 1);
    long max = lagsMs.get(lagsMs.size() - 1);
    Map<String, Object> evidence = new LinkedHashMap<>();
    evidence.put("criterion", "P5-AC-04 latency clause, profile F1");
    evidence.put("findings", n);
    evidence.put("enriched", completed);
    evidence.put("p50Ms", p50);
    evidence.put("p95Ms", p95);
    evidence.put("maxMs", max);
    evidence.put("primaryCalls", stubA().callCount());
    evidence.put("fallbackCalls", stubB.callCount());
    Files.createDirectories(Path.of("target", "evidence"));
    Files.writeString(
        Path.of("target", "evidence", "p5-ac-04-f1.json"),
        JSON.writerWithDefaultPrettyPrinter().writeValueAsString(evidence),
        StandardCharsets.UTF_8);
    assertThat(completed).isEqualTo(n);
    assertThat(p95).isLessThan(Duration.ofMinutes(10).toMillis());
  }

  /** Lets retries become due (at most 12 minutes of test time) until the enrichment is final. */
  private void advanceAndDrainUntilDone(World w, UUID finding) {
    for (int i = 0; i < 24; i++) {
      var r = status(list(w.analyst(), finding), "CONSEQUENCE_ANALYSIS").latestRequest();
      if (r != null && !List.of("QUEUED", "RUNNING", "RETRY_SCHEDULED").contains(r.state())) {
        return;
      }
      clock.advance(Duration.ofSeconds(30));
      drainAll();
    }
  }

  @Test
  void underProfileF2FindingsAreCreatedExactlyAsWithAiOffAndEnrichmentResumesAfterTheOutage() {
    StubModelProvider.Profile down =
        new StubModelProvider.Profile(1.0, 0.0, Duration.ZERO, Duration.ZERO, 5L);
    World off = seed(false);
    World on =
        seed(
            consequenceOnly(policy(true, "stub-a", "stub-b")),
            () -> {
              stubA().profile(down);
              stubB.profile(down);
            });
    var a = findings.get(off.admin(), off.findingId());
    var b = findings.get(on.admin(), on.findingId());
    assertThat(b.versions()).hasSameSizeAs(a.versions());
    for (int i = 0; i < a.versions().size(); i++) {
      var x = a.versions().get(i);
      var y = b.versions().get(i);
      assertThat(y.assessment()).isEqualTo(x.assessment());
      assertThat(y.severity()).isEqualTo(x.severity());
      assertThat(y.ruleVersion()).isEqualTo(x.ruleVersion());
      assertThat(y.affectedEntityIds()).hasSameSizeAs(x.affectedEntityIds());
      assertThat(y.supportingFactIds()).hasSameSizeAs(x.supportingFactIds());
    }
    // The finding was recorded by its own command; AI work came later, in separate commands.
    List<AuditRecordView> records = auditRecords(on.admin());
    AuditRecordView findingCommand =
        records.stream()
            .filter(r -> r.details() != null && r.details().contains(on.findingId().toString()))
            .filter(r -> !r.commandType().startsWith("enrichment."))
            .findFirst()
            .orElseThrow();
    assertThat(findingCommand.details()).doesNotContain("enrichment", "provider", "invocation");
    assertThat(
            records.stream()
                .filter(r -> r.commandType().startsWith("enrichment."))
                .allMatch(r -> r.sequence() > findingCommand.sequence()))
        .isTrue();

    // The outage lasts 30 minutes: the enrichment retries and fails; findings keep being created.
    assertThat(
            status(list(on.analyst(), on.findingId()), "CONSEQUENCE_ANALYSIS")
                .latestRequest()
                .state())
        .isEqualTo("RETRY_SCHEDULED");
    on.hris().hire("E5", "Leaver E5", "e5@example.test", clock.instant());
    on.idp().createAccount("acct-5", "e5", "E5", true, false, clock.instant());
    connectors.pollNow(on.tenant().id(), "hris");
    connectors.pollNow(on.tenant().id(), "idp");
    drainAll();
    advanceAndDrain(Duration.ofMinutes(15), Duration.ofMinutes(1));
    on.hris().terminate("E5", clock.instant());
    connectors.pollNow(on.tenant().id(), "hris");
    drainAll();
    assertThat(findings.list(on.admin(), null, "R-ACCESS-001", 10)).hasSize(2);
    advanceAndDrain(Duration.ofMinutes(15), Duration.ofMinutes(1));
    assertThat(
            status(list(on.analyst(), on.findingId()), "CONSEQUENCE_ANALYSIS")
                .latestRequest()
                .state())
        .isEqualTo("FAILED");

    // Recovery: providers healthy again, new findings are enriched.
    stubA().profile(StubModelProvider.Profile.HEALTHY);
    stubB.profile(StubModelProvider.Profile.HEALTHY);
    gateway.resetCircuits();
    on.hris().hire("E6", "Leaver E6", "e6@example.test", clock.instant());
    on.idp().createAccount("acct-6", "e6", "E6", true, false, clock.instant());
    connectors.pollNow(on.tenant().id(), "hris");
    connectors.pollNow(on.tenant().id(), "idp");
    drainAll();
    clock.advance(Duration.ofHours(1));
    on.hris().terminate("E6", clock.instant());
    connectors.pollNow(on.tenant().id(), "hris");
    drainAll();
    UUID newest = findings.list(on.admin(), null, "R-ACCESS-001", 10).get(0).findingId();
    assertThat(status(list(on.analyst(), newest), "CONSEQUENCE_ANALYSIS").latestRequest().state())
        .isEqualTo("COMPLETED");
  }
}
