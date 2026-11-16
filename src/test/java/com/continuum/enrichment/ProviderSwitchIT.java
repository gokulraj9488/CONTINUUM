package com.continuum.enrichment;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.audit.AuditRecordView;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * P5-AC-05 (FR-E-04, NFR-11): switching a tenant's provider needs no code change and no restart: it
 * is one call of the policy API by the tenant administrator, recorded in the audit chain with both
 * versions and the changed keys. Other tenants are unaffected, and each capability can be routed
 * separately.
 */
class ProviderSwitchIT extends EnrichmentScenario {

  /** A second leaver in an existing world; returns the new finding. */
  private UUID newLeaver(World w, String employee, String account) {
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
    return findings.list(w.admin(), null, "R-ACCESS-001", 20).stream()
        .filter(f -> !f.findingId().equals(w.findingId()))
        .findFirst()
        .orElseThrow()
        .findingId();
  }

  private String provider(World w, UUID finding, String capability) {
    var c = status(list(w.analyst(), finding), capability);
    assertThat(c.latestEnrichment()).as("request: " + c.latestRequest()).isNotNull();
    return c.latestEnrichment().provenance().provider();
  }

  @Test
  void
      switchingATenantsProviderIsOnePolicyCallAuditedWithBothVersionsAndOtherTenantsAreUnaffected() {
    World a = seed(true, "stub-a");
    World b = seed(true, "stub-a");
    assertThat(provider(a, a.findingId(), "CONSEQUENCE_ANALYSIS")).isEqualTo("stub");

    int before = aiPolicies.get(a.admin()).version();
    var response =
        api()
            .post(
                a.tenant().tokenFor(a.tenant().adminSubject()),
                "/api/v1/ai/policy",
                Map.of("expectedVersion", before, "policy", policy(true, "stub-b")));
    assertThat(response.status()).as(response.body()).isEqualTo(200);
    assertThat(((Number) response.map().get("version")).intValue()).isEqualTo(before + 1);

    UUID second = newLeaver(a, "E2", "acct-2");
    assertThat(provider(a, second, "CONSEQUENCE_ANALYSIS")).isEqualTo("stub-b");
    UUID otherTenant = newLeaver(b, "E2", "acct-2");
    assertThat(provider(b, otherTenant, "CONSEQUENCE_ANALYSIS")).isEqualTo("stub");

    AuditRecordView change =
        auditRecords(a.admin()).stream()
            .filter(r -> r.commandType().equals("ai.policy.update"))
            .reduce((x, y) -> y)
            .orElseThrow();
    assertThat(change.actorId()).isEqualTo(a.admin().actor().id());
    JsonNode d = details(change);
    assertThat(d.path("fromVersion").asInt()).isEqualTo(before);
    assertThat(d.path("toVersion").asInt()).isEqualTo(before + 1);
    assertThat(d.path("changedKeys").toString()).contains("routes.CONSEQUENCE_ANALYSIS");
    assertThat(audit.verify(a.admin()).valid()).isTrue();
  }

  @Test
  void eachCapabilityCanBeRoutedToItsOwnProvider() {
    World w = seed(true, "stub-a");
    ObjectNode p = policy(true, "stub-a");
    ObjectNode routes = (ObjectNode) p.path("routes");
    ArrayNode consequence = routes.putArray("CONSEQUENCE_ANALYSIS");
    consequence.add("stub-b");
    setPolicy(w.admin(), p);
    UUID second = newLeaver(w, "E2", "acct-2");
    assertThat(provider(w, second, "CONSEQUENCE_ANALYSIS")).isEqualTo("stub-b");
    assertThat(provider(w, second, "SIMILAR_CASES")).isEqualTo("stub");
  }

  @Test
  void aStaleExpectedVersionIsRefusedAndAPersonIsRequired() {
    World w = seed(true, "stub-a");
    int current = aiPolicies.get(w.admin()).version();
    var stale =
        api()
            .post(
                w.tenant().tokenFor(w.tenant().adminSubject()),
                "/api/v1/ai/policy",
                Map.of("expectedVersion", current - 1, "policy", policy(true, "stub-b")));
    assertThat(stale.status()).isEqualTo(409);
    var analyst =
        api()
            .post(
                w.tenant().tokenFor("analyst-1"),
                "/api/v1/ai/policy",
                Map.of("expectedVersion", current, "policy", policy(true, "stub-b")));
    assertThat(analyst.status()).isEqualTo(403);
  }
}
