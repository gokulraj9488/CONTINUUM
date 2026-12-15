package com.continuum.investigation.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.TimeZone;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import tools.jackson.databind.JsonNode;

/**
 * Renders the JSON evidentiary record of an investigation (FR-I-15) as a PDF for auditors. The PDF
 * is a rendering only: it shows the record's content hash, and the JSON export remains the
 * authoritative, machine-verifiable form. Nothing is added that is not in the record, and nothing
 * is fetched: the renderer sees only the export document.
 *
 * <p>The standard PDF fonts are used, so no font file is embedded or loaded. Characters those fonts
 * cannot show are replaced with "?" rather than dropped silently.
 */
final class InvestigationPdfRenderer {

  private static final float MARGIN = 50f;
  private static final float BODY = 9f;
  private static final float SMALL = 7.5f;
  private static final float LEADING = 1.35f;

  private final PDDocument doc = new PDDocument();
  private final PDType1Font regular = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
  private final PDType1Font bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
  private final PDType1Font mono = new PDType1Font(Standard14Fonts.FontName.COURIER);
  private PDPageContentStream cs;
  private float y;
  private final float width = PDRectangle.A4.getWidth() - 2 * MARGIN;

  private InvestigationPdfRenderer() {}

  /** The export document as returned by {@link InvestigationExportService#export}. */
  static byte[] render(JsonNode export) {
    InvestigationPdfRenderer r = new InvestigationPdfRenderer();
    try {
      return r.write(export);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } finally {
      try {
        r.doc.close();
      } catch (IOException ignored) {
        // nothing more can be done; the bytes were either produced or the error is propagating
      }
    }
  }

  private byte[] write(JsonNode export) throws IOException {
    JsonNode rec = export.path("record");
    JsonNode inv = rec.path("investigation");
    String contentHash = export.path("contentHash").asString();

    PDDocumentInformation info = doc.getDocumentInformation();
    info.setTitle("Investigation record: " + safe(export.path("title").asString()));
    info.setSubject("CONTINUUM investigation evidentiary record");
    info.setProducer("CONTINUUM");
    info.setKeywords("contentHash=" + contentHash);
    Instant exportedAt = parseInstant(export.path("exportedAt").asString());
    if (exportedAt != null) {
      Calendar c = new GregorianCalendar(TimeZone.getTimeZone("UTC"));
      c.setTimeInMillis(exportedAt.toEpochMilli());
      info.setCreationDate(c);
    }

    newPage();
    text("Investigation evidentiary record", bold, 15);
    gap(4);
    text(export.path("title").asString(), bold, 11);
    kv("Investigation", inv.path("investigationId").asString());
    kv("Exported at", export.path("exportedAt").asString());
    kv("Schema version", rec.path("schemaVersion").asString());
    kv("Content hash (SHA-256)", contentHash);
    gap(4);
    para(
        "This PDF renders the JSON export of the same record. The JSON export is the authoritative"
            + " form: its content hash above lets an auditor check that the record has not changed."
            + " Claims are assertions by their claimant; only verification results and attestations"
            + " establish that something was done.",
        regular,
        SMALL);

    section("Summary");
    kv("State", inv.path("state").asString());
    kv("Outcome", inv.path("outcome").isNull() ? "none" : inv.path("outcome").asString());
    kv("Priority", inv.path("priority").asString());
    kv("Owner", inv.path("ownerId").asString());
    kv("Created at", inv.path("createdAt").asString());
    kv("Hypothesis", inv.path("hypothesis").isNull() ? "none" : inv.path("hypothesis").asString());
    kv("Scope", join(inv.path("scopeEntityIds")));

    section("Findings");
    if (rec.path("findings").isEmpty()) {
      para("No finding is linked.", regular, BODY);
    }
    for (JsonNode f : rec.path("findings")) {
      text(f.path("ruleKey").asString() + "  " + f.path("findingType").asString(), bold, BODY);
      kv("Finding", f.path("findingId").asString());
      for (JsonNode v : f.path("versions")) {
        kv(
            "Version " + v.path("version").asString(),
            v.path("assessment").asString()
                + ", severity "
                + v.path("severity").asString()
                + ", recorded "
                + v.path("recordedAt").asString());
        kv("  Evidence", join(v.path("evidenceIds")));
      }
      gap(3);
    }

    section("Actions and claims");
    if (rec.path("actions").isEmpty()) {
      para("No action was requested.", regular, BODY);
    }
    for (JsonNode d : rec.path("actions")) {
      JsonNode a = d.path("action");
      text(a.path("description").asString(), bold, BODY);
      kv("Action", a.path("actionId").asString());
      kv("Impact", a.path("impactClass").asString());
      kv("Assignee", a.path("assigneeId").asString());
      kv("Done when", a.path("acceptanceCriteria").asString());
      if (!a.path("dueAt").isNull() && !a.path("dueAt").isMissingNode()) {
        kv("Due", a.path("dueAt").asString());
      }
      for (JsonNode s : d.path("states")) {
        kv(
            "  " + s.path("recordedAt").asString(),
            s.path("state").asString()
                + " by "
                + s.path("actorId").asString()
                + (s.path("reason").isNull() || s.path("reason").isMissingNode()
                    ? ""
                    : " (" + s.path("reason").asString() + ")"));
      }
      for (JsonNode c : d.path("claims")) {
        kv(
            "  Claim " + c.path("claimedAt").asString(),
            "ASSERTED by "
                + c.path("claimantId").asString()
                + ": "
                + c.path("statement").asString());
        kv("    Evidence cited", join(c.path("evidenceIds")));
      }
      gap(3);
    }

    section("Approvals");
    if (rec.path("approvals").isEmpty()) {
      para("No approval was requested.", regular, BODY);
    }
    for (JsonNode a : rec.path("approvals")) {
      kv(
          a.path("subjectKind").asString() + " " + a.path("requestedAt").asString(),
          (a.path("decision").isNull() ? "PENDING" : a.path("decision").asString())
              + (a.path("approverId").isNull() ? "" : " by " + a.path("approverId").asString())
              + (a.path("decidedAt").isNull() ? "" : " at " + a.path("decidedAt").asString()));
      kv("  Package hash", a.path("packageHash").asString());
    }

    section("Independent verification");
    if (rec.path("requirements").isEmpty()) {
      para("No verification requirement was defined.", regular, BODY);
    }
    for (JsonNode r : rec.path("requirements")) {
      text(
          r.path("method").asString()
              + " / "
              + r.path("independenceRule").asString()
              + (r.path("required").asBoolean() ? " (required for closure)" : " (optional)"),
          bold,
          BODY);
      kv("Requirement", r.path("requirementId").asString());
      kv("Must be true", compact(r.path("predicate")));
      kv("Timing", compact(r.path("timing")));
      kv(
          "Latest result",
          r.path("latestResult").isNull() ? "none" : r.path("latestResult").asString());
      for (JsonNode res : r.path("results")) {
        kv(
            "  Attempt " + res.path("attemptNo").asString(),
            res.path("result").asString()
                + " at "
                + res.path("attemptedAt").asString()
                + " from "
                + res.path("source").asString()
                + (res.path("failureReason").isNull() || res.path("failureReason").isMissingNode()
                    ? ""
                    : " (" + res.path("failureReason").asString() + ")"));
      }
      gap(3);
    }

    section("Outcomes");
    if (rec.path("outcomes").isEmpty()) {
      para("No outcome was recorded.", regular, BODY);
    }
    for (JsonNode o : rec.path("outcomes")) {
      kv(
          o.path("kind").asString() + " " + o.path("recordedAt").asString(),
          "by " + o.path("recordedBy").asString() + ": " + o.path("summary").asString());
      if (!o.path("expiryAt").isNull() && !o.path("expiryAt").isMissingNode()) {
        kv("  Expires", o.path("expiryAt").asString());
      }
    }

    section("Evidence cited");
    if (rec.path("evidence").isEmpty()) {
      para("No evidence is cited.", regular, BODY);
    }
    for (JsonNode e : rec.path("evidence")) {
      text(e.path("title").asString() + " (" + e.path("evidenceType").asString() + ")", bold, BODY);
      kv("Evidence", e.path("evidenceId").asString());
      kv("Content hash", e.path("contentHash").asString());
      kv(
          "Hash verified",
          e.path("hashVerified").asBoolean() ? "yes" : "no (declared by the source)");
      kv("Captured at", e.path("capturedAt").asString());
      gap(3);
    }

    section("Timeline");
    for (JsonNode t : rec.path("timeline")) {
      kv(
          t.path("seq").asString() + "  " + t.path("at").asString(),
          t.path("kind").asString() + " by " + t.path("actorId").asString());
    }

    cs.close();
    footers(contentHash);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    doc.save(out);
    return out.toByteArray();
  }

  // ------------------------------------------------------------------ layout

  private void newPage() throws IOException {
    if (cs != null) {
      cs.close();
    }
    PDPage page = new PDPage(PDRectangle.A4);
    doc.addPage(page);
    cs = new PDPageContentStream(doc, page);
    y = PDRectangle.A4.getHeight() - MARGIN;
  }

  private void ensure(float needed) throws IOException {
    if (y - needed < MARGIN + 20) {
      newPage();
    }
  }

  private void gap(float points) {
    y -= points;
  }

  private void section(String title) throws IOException {
    ensure(40);
    gap(8);
    text(title, bold, 12);
    cs.setLineWidth(0.5f);
    cs.moveTo(MARGIN, y + 2);
    cs.lineTo(MARGIN + width, y + 2);
    cs.stroke();
    gap(4);
  }

  private void text(String s, PDType1Font font, float size) throws IOException {
    for (String line : wrap(safe(s), font, size, width)) {
      line(line, font, size, MARGIN);
    }
  }

  private void para(String s, PDType1Font font, float size) throws IOException {
    text(s, font, size);
  }

  /** A label and a value; identifiers and hashes are set in a fixed-width font. */
  private void kv(String key, String value) throws IOException {
    float keyWidth = 130f;
    String k = safe(key);
    String v = safe(value == null || value.isEmpty() ? "-" : value);
    PDType1Font font = looksLikeIdentifier(v) ? mono : regular;
    List<String> lines = wrap(v, font, BODY, width - keyWidth);
    ensure(BODY * LEADING * Math.min(lines.size() + 1, 10));
    if (widthOf(k, regular, BODY) > keyWidth - 6) {
      // A long label (one with a timestamp) gets its own line; the value follows, indented.
      line(k, regular, BODY, MARGIN);
      for (String l : lines) {
        line(l, font, BODY, MARGIN + keyWidth);
      }
      return;
    }
    boolean first = true;
    for (String l : lines) {
      if (first) {
        float lineY = y - BODY * LEADING;
        write(k, regular, BODY, MARGIN, lineY, 0.35f);
        first = false;
      }
      line(l, font, BODY, MARGIN + keyWidth);
    }
  }

  private void line(String s, PDType1Font font, float size, float x) throws IOException {
    ensure(size * LEADING);
    y -= size * LEADING;
    write(s, font, size, x, y, 0f);
  }

  private void write(String s, PDType1Font font, float size, float x, float atY, float grey)
      throws IOException {
    cs.beginText();
    cs.setNonStrokingColor(grey, grey, grey);
    cs.setFont(font, size);
    cs.newLineAtOffset(x, atY);
    cs.showText(s);
    cs.endText();
    cs.setNonStrokingColor(0f, 0f, 0f);
  }

  private void footers(String contentHash) throws IOException {
    int total = doc.getNumberOfPages();
    int n = 0;
    for (PDPage page : doc.getPages()) {
      n++;
      try (PDPageContentStream f =
          new PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true)) {
        f.beginText();
        f.setFont(regular, SMALL);
        f.setNonStrokingColor(0.4f, 0.4f, 0.4f);
        f.newLineAtOffset(MARGIN, MARGIN - 20);
        f.showText(
            safe(
                "CONTINUUM investigation record  |  content hash "
                    + contentHash
                    + "  |  page "
                    + n
                    + " of "
                    + total));
        f.endText();
      }
    }
  }

  // ------------------------------------------------------------------ text

  private static List<String> wrap(String s, PDType1Font font, float size, float max)
      throws IOException {
    List<String> out = new ArrayList<>();
    for (String paragraph : s.split("\n", -1)) {
      StringBuilder line = new StringBuilder();
      for (String word : paragraph.split(" ")) {
        String candidate = line.isEmpty() ? word : line + " " + word;
        if (widthOf(candidate, font, size) <= max) {
          line.setLength(0);
          line.append(candidate);
          continue;
        }
        if (!line.isEmpty()) {
          out.add(line.toString());
          line.setLength(0);
        }
        // A single word wider than the line (a hash, a long identifier) is broken by characters.
        String rest = word;
        while (widthOf(rest, font, size) > max) {
          int cut = Math.max(1, rest.length() - 1);
          while (cut > 1 && widthOf(rest.substring(0, cut), font, size) > max) {
            cut--;
          }
          out.add(rest.substring(0, cut));
          rest = rest.substring(cut);
        }
        line.append(rest);
      }
      out.add(line.toString());
    }
    return out;
  }

  private static float widthOf(String s, PDType1Font font, float size) throws IOException {
    return font.getStringWidth(s) / 1000f * size;
  }

  /** Keeps what the standard fonts can show; anything else becomes "?" so it is visibly altered. */
  static String safe(String s) {
    if (s == null) {
      return "";
    }
    StringBuilder b = new StringBuilder(s.length());
    s.codePoints()
        .forEach(
            cp -> {
              switch (cp) {
                case '\n' -> b.append('\n');
                case '\r' -> {}
                case '\t' -> b.append(' ');
                case 0x2018, 0x2019 -> b.append('\'');
                case 0x201C, 0x201D -> b.append('"');
                case 0x2013, 0x2014 -> b.append('-');
                case 0x2026 -> b.append("...");
                case 0x2022 -> b.append('*');
                default -> {
                  if ((cp >= 0x20 && cp <= 0x7E) || (cp >= 0xA0 && cp <= 0xFF)) {
                    b.appendCodePoint(cp);
                  } else {
                    b.append('?');
                  }
                }
              }
            });
    return b.toString();
  }

  private static boolean looksLikeIdentifier(String v) {
    return v.matches("[0-9a-fA-F-]{32,}(, [0-9a-fA-F-]{32,})*");
  }

  private static String join(JsonNode array) {
    if (array == null || !array.isArray() || array.isEmpty()) {
      return "none";
    }
    List<String> parts = new ArrayList<>();
    array.forEach(n -> parts.add(n.asString()));
    return String.join(", ", parts);
  }

  private static String compact(JsonNode node) {
    if (node == null || node.isNull() || node.isMissingNode()) {
      return "-";
    }
    return node.toString();
  }

  private static Instant parseInstant(String s) {
    try {
      return s == null || s.isEmpty() ? null : Instant.parse(s);
    } catch (java.time.format.DateTimeParseException e) {
      return null;
    }
  }
}
