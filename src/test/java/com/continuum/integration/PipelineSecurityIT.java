package com.continuum.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.integration.security.WebhookAuthenticator;
import com.continuum.intelligence.app.RuleService;
import com.continuum.platform.audit.AuditRecordView;
import com.continuum.platform.authz.Action;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi;
import com.continuum.testsupport.TestApi.Response;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * Cross-cutting security properties of the whole pipeline: the audit chain stays valid and holds no
 * personal content, secrets and payloads never reach the logs, and the audit log attributes every
 * stage to a named actor.
 */
@ExtendWith(OutputCaptureExtension.class)
class PipelineSecurityIT extends IntegrationFlowTest {

  private static final Instant START = Instant.parse("2026-03-01T09:00:00Z");
  private static final Instant END = Instant.parse("2026-03-10T17:00:00Z");

  @Autowired RuleService rules;

  private static final String NAME = "Zebulon Quillfeather";
  private static final String EMAIL = "zebulon.quillfeather@example.test";

  @Test
  void theAuditChainStaysValidAcrossThePipelineAndHoldsNoPersonalContent(CapturedOutput output) {
    TenantFixture t = newTenant();
    rules.installBuiltIns(admin(t));
    Src hris = registerSource(t, "hris", "HRIS");
    Src idp = registerSource(t, "idp", "IDP");
    send(
        hris,
        envelope(
            hris,
            "person.employment.started",
            "s",
            START,
            of(
                "personRef",
                "E-PII-77",
                "effectiveAt",
                START.toString(),
                "displayName",
                NAME,
                "email",
                EMAIL)));
    send(
        idp,
        envelope(
            idp,
            "identity.account.created",
            "a",
            START,
            of(
                "accountRef",
                "acct-pii",
                "accountIdentifier",
                "zq",
                "effectiveAt",
                START.toString(),
                "enabled",
                true,
                "employeeId",
                "E-PII-77")));
    send(
        hris,
        envelope(
            hris,
            "person.employment.terminated",
            "t",
            END,
            of("personRef", "E-PII-77", "effectiveAt", END.toString())));
    send(
        hris,
        "{\"specversion\":\"1.0\",\"id\":\"bad\",\"type\":\"person.employment.exploded\","
            + "\"source\":\"x\",\"time\":\"2026-03-01T09:00:00Z\",\"sourcesystem\":\"hris\",\"connectorversion\":\"1\",\"data\":{}}");
    drain();

    TestApi api = new TestApi(port);
    String token = t.tokenFor(t.adminSubject());
    Response verified = api.post(token, "/api/v1/audit/verification", null);
    assertThat(verified.status()).isEqualTo(200);
    assertThat(verified.map()).containsEntry("valid", true);
    assertThat(((Number) verified.map().get("recordsChecked")).intValue()).isGreaterThan(10);

    List<AuditRecordView> records = auditRecords(admin(t));
    List<String> types = records.stream().map(AuditRecordView::commandType).distinct().toList();
    assertThat(types)
        .contains(
            "integration.source.register",
            "integration.event.ingest",
            "integration.event.normalise",
            "intelligence.fact.recorded",
            "intelligence.rule.install_builtin");
    for (AuditRecordView r : records) {
      assertThat(r.details())
          .as(r.commandType())
          .doesNotContain(NAME)
          .doesNotContain(EMAIL)
          .doesNotContain("E-PII-77")
          .doesNotContain("zq");
      assertThat(r.actorId()).as("every record is attributed to an actor").isNotNull();
    }
    assertThat(records.stream().filter(r -> r.outcome().name().equals("REJECTED")).count())
        .as("the refused event is audited as rejected")
        .isGreaterThanOrEqualTo(1L);
    assertThat(output.getAll())
        .as("logs carry no personal content")
        .doesNotContain(NAME)
        .doesNotContain(EMAIL)
        .doesNotContain("E-PII-77");
  }

  @Test
  void keysSecretsTokensAndPayloadsNeverReachTheLogs(CapturedOutput output) {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    byte[] payloadKey = secrets.versions("payload-default").get(0).value();
    byte[] webhookSecret = secrets.randomKey();
    secrets.put("inbound-" + hris.sourceId(), 1, webhookSecret);

    String apiToken = ingestToken(hris);
    String body =
        envelope(
            hris,
            "person.employment.started",
            "log-1",
            START,
            of("personRef", "E-LOG-1", "effectiveAt", START.toString(), "displayName", NAME));
    assertThat(new TestApi(port).post(apiToken, "/api/v1/integration/events", body).status())
        .isEqualTo(202);

    long ts = Instant.now().getEpochSecond();
    String webhookBody =
        envelope(
            hris,
            "person.employment.started",
            "log-2",
            START,
            of("personRef", "E-LOG-2", "effectiveAt", START.toString(), "displayName", NAME));
    String signature =
        WebhookAuthenticator.sign(webhookSecret, ts, webhookBody.getBytes(StandardCharsets.UTF_8));
    assertThat(
            new TestApi(port)
                .postWithHeaders(
                    null,
                    "/api/v1/integration/webhooks/" + t.slug() + "/hris",
                    webhookBody,
                    WebhookAuthenticator.TIMESTAMP_HEADER,
                    Long.toString(ts),
                    WebhookAuthenticator.SIGNATURE_HEADER,
                    signature)
                .status())
        .isEqualTo(202);
    // A rejected, forged and unauthenticated call as well: failures are where leaks usually happen.
    new TestApi(port)
        .postWithHeaders(
            null,
            "/api/v1/integration/webhooks/" + t.slug() + "/hris",
            webhookBody,
            WebhookAuthenticator.TIMESTAMP_HEADER,
            "1",
            WebhookAuthenticator.SIGNATURE_HEADER,
            "v1=deadbeef");
    new TestApi(port).post("not-a-token", "/api/v1/integration/events", body);
    drain();

    String logs = output.getAll();
    assertThat(logs).doesNotContain(Base64.getEncoder().encodeToString(payloadKey));
    assertThat(logs).doesNotContain(HexFormat.of().formatHex(payloadKey));
    assertThat(logs).doesNotContain(Base64.getEncoder().encodeToString(webhookSecret));
    assertThat(logs).doesNotContain(HexFormat.of().formatHex(webhookSecret));
    assertThat(logs).doesNotContain(apiToken).doesNotContain("Bearer ").doesNotContain(signature);
    assertThat(logs).doesNotContain(NAME).doesNotContain("E-LOG-1").doesNotContain("E-LOG-2");
    assertThat(logs).doesNotContain("payload_ciphertext");
  }

  @Test
  void aRawPayloadIsNeverPresentInAnyTableOutsideTheEncryptedColumn() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    send(
        hris,
        envelope(
            hris,
            "person.employment.started",
            "col-1",
            START,
            of(
                "personRef",
                "E-COL-1",
                "effectiveAt",
                START.toString(),
                "displayName",
                NAME,
                "email",
                EMAIL)));
    drain();
    // The outbox, audit and processing log hold identifiers only. Search them as text.
    for (String table :
        List.of(
            "platform.outbox",
            "platform.audit_record",
            "integration.event_processing",
            "integration.event_rejection",
            "integration.raw_event")) {
      long hits =
          superuser()
              .sql(
                  "select count(*) from "
                      + table
                      + " t where t.tenant_id = :tenant and t::text like :pattern")
              .param("tenant", t.id())
              .param("pattern", "%" + NAME + "%")
              .query(Long.class)
              .single();
      assertThat(hits).as(table + " must not contain the person's name in clear text").isZero();
    }
    assertThat(Action.INTEGRATION_RAWEVENT_READ.code()).isEqualTo("integration.rawevent.read");
  }
}
