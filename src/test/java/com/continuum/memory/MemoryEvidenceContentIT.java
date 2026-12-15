package com.continuum.memory;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.memory.app.EvidenceService.RegisterEvidence;
import com.continuum.memory.app.EvidenceService.RetainEvidence;
import com.continuum.memory.domain.EvidenceView;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * FR-M-11 and ADR-026 for memory evidence (V038; the gap recorded in PHASE_1_REPORT.md): evidence
 * artefacts such as documents and screenshots can be attached with their bytes. CONTINUUM computes
 * the digest itself, checks the bytes against the declared media type, stores them sealed (never in
 * clear), reads them back only after re-verifying them, only to people allowed to (never the AI
 * actor, never another tenant), audits every read, refuses altered bytes, and deletes them when a
 * personal-data erasure reaches the evidence's subject. Metadata-only registration is unchanged.
 */
class MemoryEvidenceContentIT extends MemoryIntegrationTest {

  private static final byte[] PNG_HEADER = {
    (byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 13, 'I', 'H', 'D', 'R'
  };

  private static RegisterEvidence meta(String title, String declaredSha, UUID subject) {
    return new RegisterEvidence(
        "SCREENSHOT",
        title,
        null,
        "admin-console",
        "screen-1",
        declaredSha,
        null,
        "STANDARD",
        "MEDIUM",
        subject);
  }

  private static byte[] png(String marker) {
    byte[] tail = marker.getBytes(UTF_8);
    byte[] out = new byte[PNG_HEADER.length + tail.length];
    System.arraycopy(PNG_HEADER, 0, out, 0, PNG_HEADER.length);
    System.arraycopy(tail, 0, out, PNG_HEADER.length, tail.length);
    return out;
  }

  private static String sha(byte[] b) throws Exception {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
  }

  private static String marker() {
    byte[] r = new byte[6];
    new SecureRandom().nextBytes(r);
    return "zq" + HexFormat.of().formatHex(r);
  }

  @Test
  void retainedBytesAreHashedSealedAndReadBackOnlyAfterVerification() throws Exception {
    TenantFixture t = newTenant();
    CommandContext analyst = analyst(t, "analyst");
    CommandContext auditor =
        actor(t, "auditor", ActorType.HUMAN, List.of("auditor_readonly"), List.of());
    CommandContext ai = contextFor(t, "system:continuum-ai");
    String marker = marker();
    byte[] bytes = png(marker);

    EvidenceView v =
        evidence.registerWithContent(
            analyst,
            new RetainEvidence(meta("Console screenshot", null, null), "image/png", bytes));
    assertThat(v.storageStatus()).isEqualTo("RETAINED");
    assertThat(v.hashVerified()).isTrue();
    assertThat(v.declaredContentHash()).isEqualTo(sha(bytes));
    assertThat(v.contentType()).isEqualTo("image/png");
    assertThat(v.sizeBytes()).isEqualTo(bytes.length);

    // Stored sealed: the marker never appears in the table in clear.
    long clear =
        superuser()
            .sql(
                "SELECT count(*) FROM memory.evidence_content WHERE position(convert_to(:m, 'UTF8') in sealed) > 0")
            .param("m", marker)
            .query(Long.class)
            .single();
    assertThat(clear).isZero();
    assertThat(
            superuser()
                .sql("SELECT count(*) FROM memory.evidence_content WHERE evidence_id = :id")
                .param("id", v.evidenceId())
                .query(Long.class)
                .single())
        .isEqualTo(1L);

    // People allowed to read evidence content get the exact bytes back.
    assertThat(evidence.content(auditor, v.evidenceId()).bytes()).isEqualTo(bytes);
    assertThat(evidence.content(analyst, v.evidenceId()).bytes()).isEqualTo(bytes);
    // The AI actor may read metadata, never the bytes.
    assertThat(evidence.get(ai, v.evidenceId()).evidenceId()).isEqualTo(v.evidenceId());
    assertThatThrownBy(() -> evidence.content(ai, v.evidenceId()))
        .isInstanceOf(AuthorisationDeniedException.class);
    // Another tenant cannot find it.
    CommandContext other = analyst(newTenant(), "other");
    assertThatThrownBy(() -> evidence.content(other, v.evidenceId()))
        .isInstanceOf(NotFoundException.class);

    // Every read is audited, without content.
    var reads =
        auditRecords(admin(t)).stream()
            .filter(r -> r.commandType().equals("memory.evidence.content.read"))
            .toList();
    assertThat(reads).hasSizeGreaterThanOrEqualTo(3);
    assertThat(reads).noneMatch(r -> r.details() != null && r.details().contains(marker));
    assertThat(audit.verify(admin(t)).valid()).isTrue();
  }

  @Test
  void contentIsCheckedBeforeAnythingIsStored() throws Exception {
    TenantFixture t = newTenant();
    CommandContext analyst = analyst(t, "analyst");
    byte[] bytes = png(marker());
    record Case(String contentType, byte[] content, String declared, String code) {}
    List<Case> cases =
        List.of(
            new Case("image/png", bytes, "ab".repeat(32), "EVIDENCE_HASH_MISMATCH"),
            new Case(
                "image/png", "not a picture".getBytes(UTF_8), null, "EVIDENCE_FORMAT_MISMATCH"),
            new Case("application/pdf", bytes, null, "EVIDENCE_FORMAT_MISMATCH"),
            new Case("text/plain", new byte[] {'a', 0, 'b'}, null, "EVIDENCE_FORMAT_MISMATCH"),
            new Case("application/x-msdownload", bytes, null, "EVIDENCE_FORMAT_UNSUPPORTED"),
            new Case("image/png", new byte[0], null, "EVIDENCE_EMPTY"),
            new Case("text/plain", new byte[4 * 1024 * 1024 + 1], null, "EVIDENCE_TOO_LARGE"));
    for (Case c : cases) {
      assertThatThrownBy(
              () ->
                  evidence.registerWithContent(
                      analyst,
                      new RetainEvidence(
                          meta("x", c.declared(), null), c.contentType(), c.content())))
          .as(c.code())
          .isInstanceOf(ValidationException.class)
          .extracting(e -> ((ValidationException) e).code())
          .isEqualTo(c.code());
    }
    assertThat(evidence.list(analyst, 100)).isEmpty();
    // A matching declared digest is accepted.
    assertThat(
            evidence
                .registerWithContent(
                    analyst, new RetainEvidence(meta("ok", sha(bytes), null), "image/png", bytes))
                .hashVerified())
        .isTrue();
    // The AI actor cannot register evidence at all.
    CommandContext ai = contextFor(t, "system:continuum-ai");
    assertThatThrownBy(
            () ->
                evidence.registerWithContent(
                    ai, new RetainEvidence(meta("ai", null, null), "image/png", bytes)))
        .isInstanceOf(AuthorisationDeniedException.class);
  }

  @Test
  void alteredBytesAreRefusedAndAReferenceHasNoContent() {
    TenantFixture t = newTenant();
    CommandContext analyst = analyst(t, "analyst");
    EvidenceView v =
        evidence.registerWithContent(
            analyst,
            new RetainEvidence(
                meta("Log extract", null, null), "text/plain", "line 1\nline 2\n".getBytes(UTF_8)));

    // Someone with direct database access flips one byte of the sealed blob.
    superuser()
        .sql("ALTER TABLE memory.evidence_content DISABLE TRIGGER evidence_content_guard")
        .update();
    try {
      superuser()
          .sql(
              "UPDATE memory.evidence_content SET sealed = set_byte(sealed, 20, get_byte(sealed, 20) # 1) WHERE evidence_id = :id")
          .param("id", v.evidenceId())
          .update();
    } finally {
      superuser()
          .sql("ALTER TABLE memory.evidence_content ENABLE TRIGGER evidence_content_guard")
          .update();
    }
    assertThatThrownBy(() -> evidence.content(analyst, v.evidenceId()))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("EVIDENCE_TAMPERED");
    var refused =
        auditRecords(admin(t)).stream()
            .filter(r -> r.commandType().equals("memory.evidence.content.read"))
            .toList();
    assertThat(refused).isNotEmpty();
    assertThat(refused.get(refused.size() - 1).details()).contains("TAMPERED");

    // Metadata-only evidence is unchanged and has no content to read.
    EvidenceView ref = evidence.register(analyst, meta("Reference", "ab".repeat(32), null));
    assertThat(ref.storageStatus()).isEqualTo("REFERENCE_ONLY");
    assertThat(ref.hashVerified()).isFalse();
    assertThat(ref.contentType()).isNull();
    assertThatThrownBy(() -> evidence.content(analyst, ref.evidenceId()))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("EVIDENCE_NOT_RETAINED");

    // The table is append-only for the application: no update or delete outside erasure.
    assertThatThrownBy(
            () ->
                superuser()
                    .sql("DELETE FROM memory.evidence_content WHERE evidence_id = :id")
                    .param("id", v.evidenceId())
                    .update())
        .hasMessageContaining("append-only");
  }

  @Test
  void anErasureOfTheSubjectDeletesTheRetainedBytes() {
    TenantFixture t = newTenant();
    CommandContext analyst = analyst(t, "analyst");
    CommandContext hris = source(t, "svc-hris", "hris");
    CommandContext privacy = actor(t, "dpo", ActorType.HUMAN, List.of("privacy_admin"), List.of());
    UUID person = entity(hris, "PERSON");
    EvidenceView v =
        evidence.registerWithContent(
            analyst,
            new RetainEvidence(
                meta("HR letter", null, person), "text/plain", "Dear Alice".getBytes(UTF_8)));
    UUID unrelated =
        evidence
            .registerWithContent(
                analyst,
                new RetainEvidence(
                    meta("Other", null, null), "text/plain", "Unrelated".getBytes(UTF_8)))
            .evidenceId();

    var outcome = erasure.erase(privacy, person, "Data subject request", "GDPR Art. 17");
    assertThat(outcome.evidenceCleared()).isEqualTo(1);
    assertThat(
            superuser()
                .sql("SELECT count(*) FROM memory.evidence_content WHERE evidence_id = :id")
                .param("id", v.evidenceId())
                .query(Long.class)
                .single())
        .isZero();
    assertThatThrownBy(() -> evidence.content(analyst, v.evidenceId()))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("EVIDENCE_ERASED");
    assertThat(evidence.content(analyst, unrelated).bytes()).isEqualTo("Unrelated".getBytes(UTF_8));
    var record =
        auditRecords(admin(t)).stream()
            .filter(r -> r.commandType().equals("memory.erasure.execute"))
            .findFirst()
            .orElseThrow();
    assertThat(record.details()).containsPattern("\"evidenceContentCleared\"\\s*:\\s*1");
  }
}
