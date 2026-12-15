package com.continuum.investigation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.investigation.app.ActionService.ClaimCommand;
import com.continuum.investigation.app.InvestigationExportService.PdfExport;
import com.continuum.investigation.app.InvestigationViews.ActionView;
import com.continuum.investigation.app.OutcomeService.CloseCommand;
import com.continuum.memory.app.EvidenceService.RegisterEvidence;
import com.continuum.platform.error.AuthorisationDeniedException;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

/**
 * FR-I-15: the evidentiary record as a PDF for auditors. The PDF is a rendering of the JSON export:
 * it carries the same content hash, the claims marked as assertions, every cited evidence hash and
 * the verification results. It is available to exactly those who may export the JSON record.
 */
class InvestigationPdfExportIT extends InvestigationScenario {

  private static final String SHA_CLAIM = "d".repeat(64);

  @Test
  void thePdfRendersTheWholeRecordWithItsContentHashAndOnlyAnAuditorMayHaveIt() throws Exception {
    World w = seed();
    at(END.plus(Duration.ofHours(1)));
    UUID id = investigating(w).investigationId();
    ActionView action = requestAction(w, id, "MEDIUM");
    readbackRequirement(w, id, action.actionId());
    UUID evidenceId =
        evidence
            .register(
                w.iamAdmin(),
                new RegisterEvidence(
                    "DOCUMENT",
                    "Disable ticket",
                    "d",
                    "grc",
                    "ref-pdf",
                    SHA_CLAIM,
                    null,
                    "STANDARD",
                    "LOW",
                    null))
            .evidenceId();
    w.idp().disable("acct-1", clock.instant());
    // A statement with characters the standard PDF fonts cannot show.
    actions.claim(
        w.iamAdmin(),
        action.actionId(),
        new ClaimCommand("I disabled the account — done ✓", List.of(evidenceId)));
    drain();
    outcomes.close(
        w.analyst(),
        id,
        new CloseCommand("RESOLVED_VERIFIED", "Account disabled and verified", null));

    String recordHash = exports.export(w.auditor(), id).get("contentHash").asString();
    PdfExport pdf = exports.exportPdf(w.auditor(), id);

    assertThat(pdf.mediaType()).isEqualTo("application/pdf");
    assertThat(pdf.fileName()).isEqualTo("investigation-" + id + ".pdf");
    assertThat(pdf.recordContentHash()).isEqualTo(recordHash);
    byte[] bytes = Base64.getDecoder().decode(pdf.contentBase64());
    assertThat(bytes).hasSize(pdf.sizeBytes());
    assertThat(new String(bytes, 0, 5, java.nio.charset.StandardCharsets.US_ASCII))
        .isEqualTo("%PDF-");
    assertThat(pdf.sha256())
        .isEqualTo(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));

    String text;
    try (PDDocument doc = Loader.loadPDF(bytes)) {
      assertThat(doc.getNumberOfPages()).isGreaterThanOrEqualTo(1);
      assertThat(doc.getDocumentInformation().getKeywords()).contains(recordHash);
      text = new PDFTextStripper().getText(doc);
    }
    assertThat(text)
        .contains("Investigation evidentiary record")
        .contains(recordHash)
        .contains(id.toString())
        .contains("RESOLVED_VERIFIED")
        .contains("ASSERTED by " + w.iamAdmin().actor().id())
        .contains("I disabled the account - done ?")
        .contains(SHA_CLAIM)
        .contains(evidenceId.toString())
        .contains("CONNECTOR_READBACK")
        .contains("VERIFIED at")
        .contains("JSON export is the authoritative");

    // Exactly the people who may export the JSON record may have the PDF.
    assertThatThrownBy(() -> exports.exportPdf(w.analyst(), id))
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThatThrownBy(() -> exports.exportPdf(w.approver(), id))
        .isInstanceOf(AuthorisationDeniedException.class);
  }
}
