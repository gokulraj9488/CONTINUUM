package com.continuum.enrichment;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.enrichment.app.EnrichmentService;
import com.continuum.platform.ai.provider.StubModelProvider;
import com.continuum.platform.ai.provider.StubModelProvider.Fault;
import com.continuum.testsupport.IndependentCitationCheck;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * Failure handling (section 19 and the design review): fallback to the next provider at once;
 * whole-route retries at 1, 3 and 6 minutes after the first attempt, then FAILED; rejected output
 * tried once on each other provider and never repaired; refusals and permanent failures; the kill
 * switch checked again before anything is persisted; and every persisted enrichment re-validated
 * against its own stored package by the independent check.
 */
class EnrichmentFailureHandlingIT extends EnrichmentScenario {

  private static final StubModelProvider.Profile ALWAYS_FAILS =
      new StubModelProvider.Profile(1.0, 0.0, Duration.ZERO, Duration.ZERO, 7L);

  private EnrichmentService.RequestSummary consequence(World w) {
    return status(list(w.analyst(), w.findingId()), "CONSEQUENCE_ANALYSIS").latestRequest();
  }

  private List<String> outcomes(EnrichmentService.RequestSummary r) {
    return r.attempts().stream().map(a -> a.provider() + ":" + a.outcome()).toList();
  }

  @Test
  void aTransientFailureFallsBackToTheNextProviderAtOnce() {
    World w =
        seed(
            consequenceOnly(policy(true, "stub-a", "stub-b")),
            () -> stubA().script(Fault.SERVER_ERROR));
    var r = consequence(w);
    assertThat(r.state()).isEqualTo("COMPLETED");
    assertThat(outcomes(r)).containsExactly("stub:FAILED_TRANSIENT", "stub-b:ACCEPTED");
    assertThat(r.attempts().get(1).startedAt()).isEqualTo(r.attempts().get(0).startedAt());
    assertThat(
            status(list(w.analyst(), w.findingId()), "CONSEQUENCE_ANALYSIS")
                .latestEnrichment()
                .provenance()
                .provider())
        .isEqualTo("stub-b");
  }

  @Test
  void rejectedOutputIsTriedOnceOnEachOtherProviderAndNeverRepaired() {
    World w =
        seed(
            consequenceOnly(policy(true, "stub-a", "stub-b")),
            () -> {
              stubA().script(Fault.SCHEMA_INVALID);
              stubB.script(Fault.ONLY_INVALID_CLAIMS);
            });
    var r = consequence(w);
    assertThat(r.state()).isEqualTo("REJECTED");
    assertThat(outcomes(r))
        .containsExactly("stub:REJECTED_SCHEMA", "stub-b:REJECTED_NO_VALID_CLAIM");
    int calls = stubA().callCount() + stubB.callCount();
    advanceAndDrain(Duration.ofMinutes(15), Duration.ofMinutes(1));
    assertThat(stubA().callCount() + stubB.callCount()).isEqualTo(calls);
    assertThat(status(list(w.analyst(), w.findingId()), "CONSEQUENCE_ANALYSIS").latestEnrichment())
        .isNull();
  }

  @Test
  void
      transientFailuresOfEveryProviderAreRetriedAtOneThreeAndSixMinutesAfterTheFirstAttemptThenFail() {
    World w =
        seed(
            consequenceOnly(policy(true, "stub-a", "stub-b")),
            () -> {
              stubA().profile(ALWAYS_FAILS);
              stubB.profile(ALWAYS_FAILS);
            });
    assertThat(consequence(w).state()).isEqualTo("RETRY_SCHEDULED");
    advanceAndDrain(Duration.ofMinutes(12), Duration.ofSeconds(30));
    var r = consequence(w);
    assertThat(r.state()).isEqualTo("FAILED");
    assertThat(r.reason()).isEqualTo("FAILED_TRANSIENT");
    assertThat(r.attempts()).hasSize(8);
    Instant first = r.attempts().get(0).startedAt();
    List<Long> roundStarts =
        r.attempts().stream()
            .filter(a -> a.provider().equals("stub"))
            .map(a -> Duration.between(first, a.startedAt()).toSeconds())
            .toList();
    assertThat(roundStarts.get(0)).isZero();
    assertThat(roundStarts.get(1)).isBetween(60L, 90L);
    assertThat(roundStarts.get(2)).isBetween(180L, 210L);
    assertThat(roundStarts.get(3)).isBetween(360L, 390L);
  }

  @Test
  void aRefusalOrAPermanentFailureFallsBackAndAPermanentFailureOpensTheCircuit() {
    World w =
        seed(
            consequenceOnly(policy(true, "stub-a", "stub-b")),
            () -> stubA().script(Fault.PERMANENT_AUTH));
    assertThat(outcomes(consequence(w)))
        .containsExactly("stub:FAILED_PERMANENT", "stub-b:ACCEPTED");
    assertThat(gateway.circuitState("stub")).isEqualTo("OPEN");
    gateway.resetCircuits();
    World v =
        seed(
            consequenceOnly(policy(true, "stub-a", "stub-b")), () -> stubA().script(Fault.REFUSAL));
    assertThat(outcomes(consequence(v))).containsExactly("stub:REFUSED", "stub-b:ACCEPTED");
  }

  @Test
  void aResponseArrivingAfterTheTenantSwitchedAiOffIsDiscardedChargedAndNeverShown() {
    AtomicBoolean flipped = new AtomicBoolean();
    World w =
        seed(
            consequenceOnly(policy(true, "stub-a")),
            () ->
                stubA()
                    .onLatency(
                        d -> {
                          // The switch is turned off while the model is answering.
                          if (flipped.compareAndSet(false, true)) {
                            var admin = contextFor(currentTenant, currentTenant.adminSubject());
                            setPolicy(admin, consequenceOnly(policy(false, "stub-a")));
                          }
                        }));
    var r = consequence(w);
    assertThat(r.state()).isEqualTo("DISCARDED_KILLED");
    assertThat(outcomes(r)).containsExactly("stub:DISCARDED_KILLED");
    assertThat(status(list(w.analyst(), w.findingId()), "CONSEQUENCE_ANALYSIS").latestEnrichment())
        .isNull();
    assertThat(budget.get(w.admin()).tokensUsed()).isPositive();
  }

  @Test
  void everyPersistedEnrichmentRevalidatesAgainstItsOwnStoredPackage() {
    World w = seed(true);
    for (Fault f :
        List.of(
            Fault.UNCITED_CLAIM,
            Fault.FOREIGN_CITATION,
            Fault.WRONG_CITATION_TYPE,
            Fault.UNDECLARED_ALIAS_IN_TEXT,
            Fault.INSTRUCTION_ECHO,
            Fault.ALL_HYPOTHESES,
            Fault.NONE)) {
      stubA().script(f);
      enrichments.request(
          w.analyst(),
          new EnrichmentService.RequestCommand("FINDING", w.findingId(), "CONSEQUENCE_ANALYSIS"));
      drainAll();
    }
    int checked = 0;
    for (var e : enrichmentsOf(w)) {
      var trace = enrichments.trace(w.auditor(), e.enrichmentId());
      Set<String> aliases = new HashSet<>();
      trace.aliasMap().propertyNames().forEach(aliases::add);
      for (JsonNode s : e.content().path("statements")) {
        assertThat(IndependentCitationCheck.compliant(e.capability(), s, aliases))
            .as(s.toString())
            .isTrue();
        checked++;
      }
    }
    assertThat(checked).isGreaterThan(10);
  }

  private List<EnrichmentService.EnrichmentView> enrichmentsOf(World w) {
    return transactions
        .executeReadOnly(
            w.tenant().id(),
            () ->
                jdbc.sql("SELECT enrichment_id FROM enrichment.enrichment")
                    .query(java.util.UUID.class)
                    .list())
        .stream()
        .map(id -> enrichments.get(w.analyst(), id))
        .toList();
  }
}
