package com.continuum.enrichment;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.enrichment.app.EnrichmentService;
import com.continuum.platform.ai.provider.ProviderRequest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * P5-AC-06, free text (post-audit privacy fix). The audit found that names of people who are not
 * part of a context package, written into governance titles and descriptions, reached the provider
 * and were stored with the package and the raw output. Canaries are planted where real people would
 * write them: an asset name, a short code-like asset attribute, a risk title and a control
 * description that also embeds contact details and a national identifier in ordinary sentences.
 * None may reach a provider request, a stored package, a stored raw output or an enrichment.
 *
 * <p>Scope of the guarantee: the names and identifiers the tenant's memory holds (directory pass)
 * and the contact-detail patterns. A name the tenant never recorded is not recognised; see
 * TextScrubberTest and AI_SECURITY_MODEL.md.
 */
class FreeTextPrivacyIT extends EnrichmentScenario {

  private static final String OTHER_PERSON = "Quentin Marlowe-4417";
  private static final String OTHER_ACCOUNT = "qmarlowe4417";
  private static final String PHONE = "+44 20 7946 4417";
  private static final String SSN = "321-54-4417";
  private static final String MAIL = "q.marlowe4417@corp.test";

  private UUID onlyEntity(World w, String type) {
    return transactions.executeReadOnly(
        w.tenant().id(),
        () ->
            jdbc.sql("SELECT id FROM memory.entity WHERE tenant_id = :t AND entity_type = :type")
                .param("t", w.tenant().id())
                .param("type", type)
                .query(UUID.class)
                .single());
  }

  @Test
  void namesOfPeopleOutsideThePackageAndContactDetailsInGovernanceTextNeverLeave() {
    World w = seed(true);
    // Another employee of the tenant, unrelated to the finding: in memory, not in the package.
    w.hris().hire("E44", OTHER_PERSON, "marlowe@corp.test", clock.instant());
    w.idp().createAccount("acct-44", OTHER_ACCOUNT, "E44", true, false, clock.instant());
    connectors.pollNow(w.tenant().id(), "hris");
    connectors.pollNow(w.tenant().id(), "idp");
    drainAll();
    clock.advance(Duration.ofMinutes(5));

    // People write about that employee in the governance records the finding is bound to (the
    // ones its package carries): the asset, its control and the risk that control mitigates.
    var now = clock.instant();
    asserted(
        w.analyst(),
        w.asset(),
        "data_classification",
        "Finance ERP (owner Quentin Marlowe-4417)",
        now,
        null);
    asserted(w.analyst(), w.asset(), "criticality", "Quentin", now, null);
    UUID control = onlyEntity(w, "CONTROL");
    UUID risk = onlyEntity(w, "RISK");
    asserted(
        w.analyst(),
        control,
        "description",
        "Quarterly review run by Marlowe; escalate to "
            + PHONE
            + " or "
            + MAIL
            + "; reviewer SSN "
            + SSN
            + "; account "
            + OTHER_ACCOUNT,
        now,
        null);
    asserted(w.analyst(), risk, "title", "Quentin's unreviewed ERP export", now, null);
    drainAll();

    stubA().reset();
    stubB.reset();
    enrichments.request(
        w.analyst(),
        new EnrichmentService.RequestCommand("FINDING", w.findingId(), "CONSEQUENCE_ANALYSIS"));
    drainAll();
    var done = status(list(w.analyst(), w.findingId()), "CONSEQUENCE_ANALYSIS");
    assertThat(done.latestRequest().state()).isEqualTo("COMPLETED");

    List<String> forbidden =
        List.of("Quentin", "Marlowe", "4417", OTHER_ACCOUNT, PHONE, SSN, MAIL, NAME_CANARY);

    // 1. What the provider received.
    List<ProviderRequest> sent = new ArrayList<>(stubA().received());
    sent.addAll(stubB.received());
    assertThat(sent).isNotEmpty();
    String allSent = String.join("\n", sent.stream().map(ProviderRequest::userContent).toList());
    for (String f : forbidden) {
      assertThat(allSent).as("provider request").doesNotContain(f);
    }
    // The governance text is still there, redacted, and marked untrusted.
    assertThat(allSent)
        .contains("Finance ERP (owner [REDACTED:PERSON_NAME]", "[REDACTED:PHONE]")
        .contains("[REDACTED:EMAIL]", "[REDACTED:NATIONAL_ID]", "[REDACTED:IDENTIFIER]");

    // 2. What was stored: the package (model view), every raw output, and the enrichment.
    var e = done.latestEnrichment();
    var trace = enrichments.trace(w.auditor(), e.enrichmentId());
    String view = trace.modelView().toString();
    String raw = trace.invocations().toString();
    for (String f : forbidden) {
      assertThat(view).as("stored package").doesNotContain(f);
      assertThat(raw).as("stored raw output").doesNotContain(f);
      assertThat(e.content().toString()).as("enrichment").doesNotContain(f);
    }
    assertThat(trace.redactionReport().path("scrubbedText").path("DIRECTORY_PERSON_NAME").asInt())
        .isPositive();
    assertThat(trace.redactionReport().path("scrubbedText").path("DIRECTORY_IDENTIFIER").asInt())
        .isPositive();
  }

  @org.springframework.beans.factory.annotation.Autowired
  private com.continuum.memory.app.ErasureService erasure;

  /**
   * Reviewer finding D5 (reproduced: nothing cleared it): correction text that names the data
   * subject is cleared by the person's erasure; the rating stays; nothing else can change it.
   */
  @Test
  void erasingAPersonClearsFeedbackCorrectionsThatMayNameThemAndNothingElseCanChangeFeedback() {
    World w = seed(true);
    var e = status(list(w.analyst(), w.findingId()), "CONSEQUENCE_ANALYSIS").latestEnrichment();
    enrichments.feedback(
        w.analyst(),
        e.enrichmentId(),
        new EnrichmentService.FeedbackCommand(
            null, "USEFUL_WITH_ERRORS", "Zebra Canary-7731 had already handed in the laptop"));
    assertThat(enrichments.get(w.analyst(), e.enrichmentId()).feedback().get(0).correctionText())
        .contains("Zebra");

    // The application role cannot change or delete feedback.
    for (String sql :
        List.of(
            "UPDATE enrichment.feedback SET correction_text = 'x' WHERE tenant_id = :t",
            "DELETE FROM enrichment.feedback WHERE tenant_id = :t")) {
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () ->
                  transactions.execute(
                      w.tenant().id(), () -> jdbc.sql(sql).param("t", w.tenant().id()).update()))
          .as(sql)
          .isInstanceOf(RuntimeException.class);
    }

    var privacyAdmin = humanWithRole(w.tenant(), "privacy-1", "privacy_admin");
    erasure.erase(privacyAdmin, w.person(), "Data subject request", "DSR-2026-0042");

    var after = enrichments.get(w.analyst(), e.enrichmentId()).feedback().get(0);
    assertThat(after.correctionText()).isNull();
    assertThat(after.rating()).isEqualTo("USEFUL_WITH_ERRORS");
    var record =
        auditRecords(w.admin()).stream()
            .filter(r -> r.commandType().equals("memory.erasure.execute"))
            .reduce((a, b) -> b)
            .orElseThrow();
    assertThat(details(record).path("aiFeedbackCorrectionsCleared").asInt()).isEqualTo(1);
    assertThat(record.details()).doesNotContain("Zebra");
  }
}
