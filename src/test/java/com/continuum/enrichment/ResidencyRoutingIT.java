package com.continuum.enrichment;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.node.ObjectNode;

/**
 * NFR-13 (the part that exists): a tenant whose AI policy pins a residency region is routed only to
 * a model hosted in that region, and when no permitted model is in that region nothing is sent to
 * any model and the request records why. Pinning the tenant's stored data to a region is a hosting
 * decision (ADR-013) and is not covered here.
 *
 * <p>In the test catalogue {@code stub-b} is hosted in {@code eu-central} and {@code stub-a} states
 * no region.
 */
class ResidencyRoutingIT extends EnrichmentScenario {

  /** A further leaver; returns the finding that was not there before. */
  private UUID newLeaver(World w, String employee, String account) {
    Set<UUID> before =
        findings.list(w.admin(), null, "R-ACCESS-001", 50).stream()
            .map(f -> f.findingId())
            .collect(Collectors.toSet());
    w.hris()
        .hire(
            employee,
            "Leaver " + employee,
            employee.toLowerCase() + "@example.test",
            clock.instant());
    w.idp().createAccount(account, account, employee, true, false, clock.instant());
    connectors.pollNow(w.tenant().id(), "hris");
    connectors.pollNow(w.tenant().id(), "idp");
    drainAll();
    clock.advance(Duration.ofHours(1));
    w.hris().terminate(employee, clock.instant());
    connectors.pollNow(w.tenant().id(), "hris");
    drainAll();
    return findings.list(w.admin(), null, "R-ACCESS-001", 50).stream()
        .map(f -> f.findingId())
        .filter(id -> !before.contains(id))
        .findFirst()
        .orElseThrow();
  }

  private ObjectNode pinned(String region) {
    ObjectNode p = policy(true, "stub-a", "stub-b");
    p.putObject("residency").put("region", region);
    return p;
  }

  @Test
  void aPinnedTenantIsRoutedOnlyToAModelInItsRegionAndOtherwiseNothingIsSent() {
    World w = seed(true, "stub-a", "stub-b");

    // Pinned to eu-central: the first route entry (no stated region) is passed over for stub-b.
    setPolicy(w.admin(), pinned("eu-central"));
    UUID inRegion = newLeaver(w, "E2", "acct-2");
    var routed = status(list(w.analyst(), inRegion), "CONSEQUENCE_ANALYSIS");
    assertThat(routed.latestEnrichment()).as("request: " + routed.latestRequest()).isNotNull();
    assertThat(routed.latestEnrichment().provenance().provider()).isEqualTo("stub-b");

    // Pinned to a region no permitted model is in: no model is called, and the reason is recorded.
    setPolicy(w.admin(), pinned("ap-south"));
    int callsA = stubA().callCount();
    int callsB = stubB.callCount();
    UUID nowhere = newLeaver(w, "E3", "acct-3");
    var refused = status(list(w.analyst(), nowhere), "CONSEQUENCE_ANALYSIS");
    assertThat(refused.latestEnrichment()).isNull();
    assertThat(refused.latestRequest().state()).isEqualTo("SKIPPED_POLICY");
    assertThat(refused.latestRequest().reason()).isEqualTo("RESIDENCY");
    assertThat(stubA().callCount()).isEqualTo(callsA);
    assertThat(stubB.callCount()).isEqualTo(callsB);
  }
}
