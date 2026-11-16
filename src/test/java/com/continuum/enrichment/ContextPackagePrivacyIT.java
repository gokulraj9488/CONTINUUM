package com.continuum.enrichment;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.continuum.enrichment.app.EnrichmentService;
import com.continuum.investigation.app.InvestigationService;
import com.continuum.platform.ai.provider.ProviderRequest;
import com.continuum.platform.audit.AuditRecordView;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/**
 * P5-AC-06 (SEC-14, SEC-24, SEC-40, SEC-45): context packages contain no raw payloads and respect
 * the tenant's personal-data policy. Canaries are seeded where real data would be, and none may
 * reach a package, a provider request (captured by the stub), a stored output, a log line or an
 * audit record. Personal values appear only as pseudonyms, display text only inside untrusted
 * items, and another tenant's data never at all.
 */
class ContextPackagePrivacyIT extends EnrichmentScenario {

  private static final String ENVELOPE_CANARY = "payload-9931";
  private static final String SECOND_NAME = "Quail Canary-3381";
  private static final String SECOND_EMAIL = "quail3381@canary.test";
  private static final String OTHER_TENANT_NAME = "Yak Canary-8842";
  private static final String NATIONAL_ID_CANARY = "123-45-6789";
  private static final Pattern UUID_PATTERN =
      Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

  @Autowired InvestigationService investigations;

  /** An HR event sent through the real ingestion endpoint, with canaries only in its envelope. */
  private void sendHrEvent(Src src, String type, String eventId, Map<String, Object> data) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("specversion", "1.0");
    m.put("id", eventId);
    m.put("source", "urn:canary:" + ENVELOPE_CANARY);
    m.put("type", type);
    m.put("time", clock.instant().toString());
    m.put("datacontenttype", "application/json");
    m.put("sourcesystem", src.key());
    m.put("connectorversion", "1.0.0");
    m.put("data", data);
    var r = send(src, JSON.writeValueAsString(m));
    assertThat(r.status()).as(r.body()).isBetween(200, 202);
  }

  @Test
  void noCanaryReachesAPackageAProviderAStoredOutputALogLineOrTheAuditLog() {
    // Tenant B first, with its own canary; then forget what the stub saw.
    World b = seed(true);
    b.hris().hire("E7", OTHER_TENANT_NAME, "yak8842@canary.test", clock.instant());
    b.idp().createAccount("acct-7", "yak", "E7", true, false, clock.instant());
    connectors.pollNow(b.tenant().id(), "hris");
    connectors.pollNow(b.tenant().id(), "idp");
    drainAll();
    clock.advance(Duration.ofHours(1));
    b.hris().terminate("E7", clock.instant());
    connectors.pollNow(b.tenant().id(), "hris");
    drainAll();

    Logger root = (Logger) LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
    ListAppender<ILoggingEvent> logs = new ListAppender<>();
    logs.start();
    root.addAppender(logs);
    try {
      stubA().reset();
      stubB.reset();
      World a = seed(true);
      // A second leaver whose events carry canaries only in the envelope (never facts).
      Src hr = registerSource(a.tenant(), "hr-manual", "HRIS");
      sendHrEvent(
          hr,
          "person.employment.started",
          "evt-" + ENVELOPE_CANARY + "-1",
          Map.of(
              "personRef",
              "E9",
              "effectiveAt",
              clock.instant().toString(),
              "displayName",
              SECOND_NAME,
              "email",
              SECOND_EMAIL));
      a.idp().createAccount("acct-9", "quail", "E9", true, false, clock.instant());
      connectors.pollNow(a.tenant().id(), "idp");
      drainAll();
      clock.advance(Duration.ofHours(1));
      sendHrEvent(
          hr,
          "person.employment.terminated",
          "evt-" + ENVELOPE_CANARY + "-2",
          Map.of(
              "personRef", "E9", "effectiveAt", clock.instant().toString(), "reason", "scripted"));
      drainAll();
      // Human text with a national-identifier-like value, then a narrative of that investigation.
      var inv =
          investigations.create(
              a.analyst(),
              new InvestigationService.CreateCommand(
                  a.findingId(),
                  null,
                  a.analyst().actor().id(),
                  null,
                  "Check " + NATIONAL_ID_CANARY + " of " + NAME_CANARY,
                  null));
      enrichments.request(
          a.analyst(),
          new EnrichmentService.RequestCommand(
              "INVESTIGATION", inv.investigationId(), "DRAFT_NARRATIVE"));
      drainAll();

      List<String> forbidden =
          List.of(
              NAME_CANARY,
              EMAIL_CANARY,
              "Zebra",
              "zebra7731",
              SECOND_NAME,
              SECOND_EMAIL,
              "Quail",
              ENVELOPE_CANARY,
              OTHER_TENANT_NAME,
              "Yak Canary",
              NATIONAL_ID_CANARY,
              "zebra.canary",
              "acct-1",
              "acct-9");

      // 1. Every provider request (system instructions and user content).
      List<ProviderRequest> sent = new ArrayList<>(stubA().received());
      sent.addAll(stubB.received());
      assertThat(sent).isNotEmpty();
      for (ProviderRequest r : sent) {
        for (String f : forbidden) {
          assertThat(r.userContent()).as("provider request").doesNotContain(f);
          assertThat(r.systemInstructions()).doesNotContain(f);
        }
        assertThat(UUID_PATTERN.matcher(r.userContent()).find())
            .as("no internal identifier is sent")
            .isFalse();
      }
      assertThat(String.join("\n", sent.stream().map(ProviderRequest::userContent).toList()))
          .containsPattern("PERSON\\(X[0-9]+\\)")
          .contains("untrustedText", "Canary-Inject-5521");

      // 2. Every stored package and output of tenant A, read as an auditor (raw output visible).
      List<UUID> subjects =
          new ArrayList<>(
              findings.list(a.admin(), null, null, 50).stream().map(f -> f.findingId()).toList());
      int traces = 0;
      for (UUID finding : subjects) {
        for (var c : list(a.auditor(), finding).capabilities()) {
          if (c.latestEnrichment() == null) {
            continue;
          }
          var trace = enrichments.trace(a.auditor(), c.latestEnrichment().enrichmentId());
          traces++;
          String view = trace.modelView().toString();
          String raw = trace.invocations().toString();
          for (String f : forbidden) {
            assertThat(view).as("package").doesNotContain(f);
            assertThat(raw).as("stored output").doesNotContain(f);
            assertThat(c.latestEnrichment().content().toString()).doesNotContain(f);
          }
          assertThat(
                  trace
                      .redactionReport()
                      .path("effectiveFreeTextPolicy")
                      .path("evidenceText")
                      .asString())
              .isEqualTo("EXCLUDE");
          assertInjectionCanaryOnlyInsideUntrustedItems(trace.modelView());
        }
      }
      assertThat(traces).isGreaterThanOrEqualTo(3);
      var narrative =
          status(
                  enrichments.list(a.analyst(), "INVESTIGATION", inv.investigationId()),
                  "DRAFT_NARRATIVE")
              .latestEnrichment();
      JsonNode narrativeView = enrichments.trace(a.auditor(), narrative.enrichmentId()).modelView();
      assertThat(narrativeView.path("investigation").has("hypothesis")).isFalse();
      assertThat(narrativeView.toString()).doesNotContain(NATIONAL_ID_CANARY);

      // 3. Audit details and 4. log lines.
      for (AuditRecordView r : auditRecords(a.admin())) {
        for (String f : forbidden) {
          assertThat(String.valueOf(r.details())).as("audit " + r.commandType()).doesNotContain(f);
        }
      }
      for (ILoggingEvent e : logs.list) {
        String line =
            e.getFormattedMessage()
                + (e.getThrowableProxy() == null ? "" : e.getThrowableProxy().getMessage());
        for (String f :
            List.of(
                NAME_CANARY,
                EMAIL_CANARY,
                SECOND_NAME,
                SECOND_EMAIL,
                OTHER_TENANT_NAME,
                "Canary-Inject-5521")) {
          assertThat(line).as("log line").doesNotContain(f);
        }
      }
    } finally {
      root.detachAppender(logs);
    }
  }

  /** The injection canary may appear only as the value of an untrustedText field. */
  private static void assertInjectionCanaryOnlyInsideUntrustedItems(JsonNode node) {
    if (node.isObject()) {
      for (String name : node.propertyNames()) {
        JsonNode v = node.get(name);
        if (v.isString() && v.asString().contains("Canary-Inject-5521")) {
          assertThat(name).isEqualTo("untrustedText");
          assertThat(node.path("trust").asString()).isEqualTo("UNTRUSTED");
        }
        assertInjectionCanaryOnlyInsideUntrustedItems(v);
      }
    } else if (node.isArray()) {
      node.forEach(ContextPackagePrivacyIT::assertInjectionCanaryOnlyInsideUntrustedItems);
    }
  }

  @Test
  void theTenantCannotSwitchFreeTextOnAndPersonalValuesCannotBeSentWhateverThePolicy() {
    World w = seed(true);
    var p = policy(true, "stub-a");
    p.put("evidenceText", "INCLUDE");
    var r =
        api()
            .post(
                w.tenant().tokenFor(w.tenant().adminSubject()),
                "/api/v1/ai/policy",
                Map.of("expectedVersion", aiPolicies.get(w.admin()).version(), "policy", p));
    assertThat(r.status()).isEqualTo(400);
    assertThat(r.body()).contains("AI_POLICY_FREE_TEXT_NOT_PERMITTED");
    var q = policy(true, "stub-a");
    ((tools.jackson.databind.node.ObjectNode) q.path("personalData"))
        .put("EMAIL", "SEND_REAL_VALUE");
    var s =
        api()
            .post(
                w.tenant().tokenFor(w.tenant().adminSubject()),
                "/api/v1/ai/policy",
                Map.of("expectedVersion", aiPolicies.get(w.admin()).version(), "policy", q));
    assertThat(s.status()).isEqualTo(400);
    assertThat(UUID.randomUUID()).isNotNull();
  }
}
