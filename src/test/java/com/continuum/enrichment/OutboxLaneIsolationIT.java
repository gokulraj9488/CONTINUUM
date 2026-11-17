package com.continuum.enrichment;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.enrichment.app.EnrichmentStates;
import com.continuum.platform.ai.provider.StubModelProvider;
import com.continuum.testsupport.CrashPoints;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/**
 * P5-AC-04 (ADR-023): AI provider calls run on the outbox's external lane, so finding creation does
 * not wait for them. Unlike {@link EnrichmentLatencyFaultIT}, the provider here really sleeps (wall
 * clock), the two lanes are driven by two threads exactly as the running worker drives them, and
 * the latencies are measured with {@link System#nanoTime()}.
 *
 * <p>What this proves and what it does not: it proves the isolation of deterministic processing
 * from slow model calls inside one process, against the deterministic stub with a real delay. It is
 * not a measurement of a live provider.
 */
class OutboxLaneIsolationIT extends EnrichmentScenario {

  private static final Duration PROVIDER_DELAY = Duration.ofSeconds(12);

  /** Runs the core lane only, until it is quiet. */
  private void drainCore() {
    for (int i = 0; i < 200; i++) {
      if (worker.pollCore() == 0) {
        return;
      }
    }
  }

  private static void sleep(Duration d) {
    try {
      Thread.sleep(d.toMillis());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private long completedConsequence(World w, List<UUID> findingIds) {
    return findingIds.stream()
        .filter(
            f ->
                EnrichmentStates.COMPLETED.equals(
                    stateOf(status(list(w.analyst(), f), "CONSEQUENCE_ANALYSIS").latestRequest())))
        .count();
  }

  private static String stateOf(com.continuum.enrichment.app.EnrichmentService.RequestSummary r) {
    return r == null ? null : r.state();
  }

  @Test
  void findingsAreCreatedWhileEveryExternalSlotWaitsOnASlowProvider() throws IOException {
    World w = seed(consequenceOnly(policy(true, "stub-a", "stub-b")), () -> {});
    int n = 6;
    for (int i = 0; i < n; i++) {
      w.hris().hire("S" + i, "Leaver S" + i, "s" + i + "@example.test", clock.instant());
      w.idp().createAccount("acct-s" + i, "s" + i, "S" + i, true, false, clock.instant());
    }
    connectors.pollNow(w.tenant().id(), "hris");
    connectors.pollNow(w.tenant().id(), "idp");
    drainAll();

    // From now on every model call really blocks its thread for PROVIDER_DELAY.
    stubA()
        .profile(new StubModelProvider.Profile(0, 0, PROVIDER_DELAY, PROVIDER_DELAY, 3L))
        .onLatency(OutboxLaneIsolationIT::sleep);
    int callsBefore = stubA().callCount();

    // The external lane, driven by its own thread as in the running worker.
    AtomicBoolean stop = new AtomicBoolean(false);
    AtomicReference<Throwable> laneFailure = new AtomicReference<>();
    Thread externalLane =
        new Thread(
            () -> {
              try {
                while (!stop.get()) {
                  if (worker.pollExternal() == 0) {
                    sleep(Duration.ofMillis(100));
                  }
                }
              } catch (Throwable t) {
                laneFailure.set(t);
              }
            },
            "test-external-lane");
    externalLane.setDaemon(true);

    long t0 = System.nanoTime();
    externalLane.start();
    try {
      // First leaver: its invoke event occupies the external lane while the others are processed.
      w.hris().terminate("S0", clock.instant());
      connectors.pollNow(w.tenant().id(), "hris");
      drainCore();
      long firstFindingMs = (System.nanoTime() - t0) / 1_000_000;
      // Wait until the external lane has really started the slow call.
      long waitStart = System.nanoTime();
      while (stubA().callCount() == callsBefore
          && System.nanoTime() - waitStart < Duration.ofSeconds(10).toNanos()) {
        sleep(Duration.ofMillis(50));
      }
      assertThat(stubA().callCount()).as("the slow call started").isGreaterThan(callsBefore);

      long t1 = System.nanoTime();
      for (int i = 1; i < n; i++) {
        w.hris().terminate("S" + i, clock.instant());
      }
      connectors.pollNow(w.tenant().id(), "hris");
      drainCore();
      long laterFindingsMs = (System.nanoTime() - t1) / 1_000_000;
      List<UUID> created =
          findings.list(w.admin(), null, "R-ACCESS-001", 20).stream()
              .map(f -> f.findingId())
              .filter(f -> !f.equals(w.findingId()))
              .toList();

      // Every finding exists, and none of their enrichments has completed yet: finding creation
      // did not wait for a single model call.
      assertThat(created).hasSize(n);
      long completedWhenFindingsExisted = completedConsequence(w, created);
      assertThat(laterFindingsMs).isLessThan(PROVIDER_DELAY.toMillis());
      assertThat(completedWhenFindingsExisted).isZero();

      // Then the external lane finishes every enrichment, each exactly once.
      Map<UUID, Long> enrichedAtMs = new LinkedHashMap<>();
      long deadline = System.nanoTime() + Duration.ofMinutes(4).toNanos();
      while (enrichedAtMs.size() < n && System.nanoTime() < deadline) {
        for (UUID f : created) {
          if (!enrichedAtMs.containsKey(f)
              && EnrichmentStates.COMPLETED.equals(
                  stateOf(status(list(w.analyst(), f), "CONSEQUENCE_ANALYSIS").latestRequest()))) {
            enrichedAtMs.put(f, (System.nanoTime() - t0) / 1_000_000);
          }
        }
        sleep(Duration.ofMillis(250));
      }
      assertThat(laneFailure.get()).isNull();
      assertThat(enrichedAtMs).hasSize(n);
      assertThat(stubA().callCount() - callsBefore).as("one model call per finding").isEqualTo(n);
      for (UUID f : created) {
        assertThat(enrichmentRows(w, f)).as("one enrichment per finding").isEqualTo(1);
      }

      List<Long> lags = new ArrayList<>(enrichedAtMs.values());
      lags.sort(Long::compare);
      Map<String, Object> evidence = new LinkedHashMap<>();
      evidence.put(
          "criterion",
          "P5-AC-04 isolation, wall clock: deterministic stub sleeping " + PROVIDER_DELAY);
      evidence.put("provider", "stub (not a live provider)");
      evidence.put("findings", n);
      evidence.put("firstFindingMs", firstFindingMs);
      evidence.put("laterFindingsMs", laterFindingsMs);
      evidence.put("enrichmentsCompletedWhenAllFindingsExisted", completedWhenFindingsExisted);
      evidence.put("terminationToEnrichmentMsSorted", lags);
      evidence.put("p50Ms", lags.get(lags.size() / 2));
      evidence.put("p95Ms", lags.get((int) Math.ceil(lags.size() * 0.95) - 1));
      evidence.put("maxMs", lags.get(lags.size() - 1));
      Files.createDirectories(Path.of("target", "evidence"));
      Files.writeString(
          Path.of("target", "evidence", "p5-ac-04-wallclock.json"),
          JSON.writerWithDefaultPrettyPrinter().writeValueAsString(evidence),
          StandardCharsets.UTF_8);
      assertThat(lags.get(lags.size() - 1)).isLessThan(Duration.ofMinutes(10).toMillis());
    } finally {
      stop.set(true);
      try {
        externalLane.join(Duration.ofSeconds(60).toMillis());
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      stubA().reset();
    }
  }

  @Test
  void theCoreLaneNeverClaimsAnExternalEvent() {
    World w = seed(consequenceOnly(policy(true, "stub-a", "stub-b")), () -> {});
    assertThat(worker.externalEventTypes())
        .contains(EnrichmentStates.EVENT_INVOKE, "intelligence.webhook.deliver");
    w.hris().hire("C1", "Leaver C1", "c1@example.test", clock.instant());
    w.idp().createAccount("acct-c1", "c1", "C1", true, false, clock.instant());
    connectors.pollNow(w.tenant().id(), "hris");
    connectors.pollNow(w.tenant().id(), "idp");
    drainAll();
    int calls = stubA().callCount();
    w.hris().terminate("C1", clock.instant());
    connectors.pollNow(w.tenant().id(), "hris");
    drainCore();
    List<UUID> others =
        findings.list(w.admin(), null, "R-ACCESS-001", 10).stream()
            .map(f -> f.findingId())
            .filter(f -> !f.equals(w.findingId()))
            .toList();
    // Driving only the core lane creates the finding and queues its enrichment, and calls nothing.
    assertThat(others).hasSize(1);
    UUID newest = others.get(0);
    assertThat(stubA().callCount()).isEqualTo(calls);
    assertThat(status(list(w.analyst(), newest), "CONSEQUENCE_ANALYSIS").latestRequest().state())
        .isEqualTo(EnrichmentStates.QUEUED);
    // The external lane then completes it.
    while (worker.pollExternal() > 0) {
      // drain the external lane
    }
    assertThat(status(list(w.analyst(), newest), "CONSEQUENCE_ANALYSIS").latestRequest().state())
        .isEqualTo(EnrichmentStates.COMPLETED);
  }

  /**
   * Reviewer finding D2 (reproduced): an invoke event whose every delivery fails is parked as DEAD.
   * Before the fix its request stayed RUNNING forever and its reservation stayed open; now the
   * worker lets the handler close it as FAILED with reason DELIVERY_FAILED, and the subject can be
   * enriched again on request.
   */
  @Test
  void aDeadInvokeEventClosesItsRequestAndItsReservation() {
    World w =
        seed(
            consequenceOnly(policy(true, "stub-a", "stub-b")),
            () ->
                crashes.failEveryDelivery(
                    CrashPoints.Point.AFTER_CALL_RETURNED, EnrichmentStates.EVENT_INVOKE));
    // Every delivery calls the model and then fails before completing; the worker retries with
    // backoff until the attempts are used up.
    advanceAndDrain(Duration.ofMinutes(10), Duration.ofSeconds(30));
    crashes.disarm();

    var request = status(list(w.analyst(), w.findingId()), "CONSEQUENCE_ANALYSIS").latestRequest();
    assertThat(request.state()).isEqualTo(EnrichmentStates.FAILED);
    assertThat(request.reason()).isEqualTo("DELIVERY_FAILED");
    assertThat(deadInvokeEvents(w)).isEqualTo(1);
    assertThat(budget.get(w.admin()).openReservations()).isZero();
    assertThat(
            auditRecords(w.admin()).stream()
                .anyMatch(r -> r.commandType().equals("enrichment.invoke.prepare.dead")))
        .isTrue();

    // A person can ask again, and it completes.
    enrichments.request(
        w.analyst(),
        new com.continuum.enrichment.app.EnrichmentService.RequestCommand(
            "FINDING", w.findingId(), "CONSEQUENCE_ANALYSIS"));
    drainAll();
    assertThat(
            status(list(w.analyst(), w.findingId()), "CONSEQUENCE_ANALYSIS")
                .latestRequest()
                .state())
        .isEqualTo(EnrichmentStates.COMPLETED);
  }

  private long enrichmentRows(World w, UUID findingId) {
    return transactions.executeReadOnly(
        w.tenant().id(),
        () ->
            jdbc.sql(
                    """
                    SELECT count(*) FROM enrichment.enrichment
                     WHERE tenant_id = :t AND subject_id = :s AND capability = 'CONSEQUENCE_ANALYSIS'
                    """)
                .param("t", w.tenant().id())
                .param("s", findingId)
                .query(Long.class)
                .single());
  }

  private long deadInvokeEvents(World w) {
    return transactions.executeReadOnly(
        w.tenant().id(),
        () ->
            jdbc.sql(
                    """
                    SELECT count(*) FROM platform.outbox
                     WHERE tenant_id = :t AND event_type = :type AND status = 'DEAD'
                    """)
                .param("t", w.tenant().id())
                .param("type", EnrichmentStates.EVENT_INVOKE)
                .query(Long.class)
                .single());
  }
}
