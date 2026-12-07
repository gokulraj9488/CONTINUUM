package com.continuum.assurance;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.actor.ActorType;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi.Response;
import com.continuum.testsupport.TestDatabase;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * Independent assurance of a privileged access review, end to end through the real HTTP API, real
 * roles, the real database controls and the real signing pipeline. Synthetic data only. Expected
 * findings are derived from the seeded data in each test; nothing is hard-coded in the product.
 */
@ExtendWith(OutputCaptureExtension.class)
class AssuranceIT extends IntegrationFlowTest {

  private static final String MARKER = "CONFIDENTIAL-MARKER-7f3a9c";

  // ------------------------------------------------------------------------------- world

  record World(
      TenantFixture t,
      String analyst,
      String reviewer,
      String privacy,
      String admin,
      String auditor) {}

  private World world() {
    TenantFixture t = newTenant();
    actor(t, "ana", ActorType.HUMAN, List.of("analyst"), List.of());
    actor(t, "rev", ActorType.HUMAN, List.of("approver"), List.of());
    actor(t, "priv", ActorType.HUMAN, List.of("privacy_admin"), List.of());
    actor(t, "aud", ActorType.HUMAN, List.of("auditor_readonly"), List.of());
    return new World(
        t,
        t.tokenFor("ana"),
        t.tokenFor("rev"),
        t.tokenFor("priv"),
        t.tokenFor(t.adminSubject()),
        t.tokenFor("aud"));
  }

  private static String b64(String s) {
    return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
  }

  private static String ago(int days) {
    return LocalDate.now(ZoneOffset.UTC).minusDays(days).toString();
  }

  private static String instantAgo(int days) {
    return LocalDate.now(ZoneOffset.UTC)
        .minusDays(days)
        .atStartOfDay()
        .toInstant(ZoneOffset.UTC)
        .toString();
  }

  private static String sha256(String s) {
    try {
      return HexFormat.of()
          .formatHex(
              java.security.MessageDigest.getInstance("SHA-256")
                  .digest(s.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private void exec(String sql) {
    try (Connection c = TestDatabase.superuserConnection();
        Statement s = c.createStatement()) {
      s.execute(sql);
    } catch (Exception e) {
      throw new IllegalStateException(sql, e);
    }
  }

  private long count(String sql) {
    try (Connection c = TestDatabase.superuserConnection();
        Statement s = c.createStatement();
        ResultSet rs = s.executeQuery(sql)) {
      rs.next();
      return rs.getLong(1);
    } catch (Exception e) {
      throw new IllegalStateException(sql, e);
    }
  }

  private Response uploadEvidence(
      String token, String ref, String purpose, String content, String sens) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("logicalRef", ref);
    body.put("purpose", purpose);
    body.put("sourceSystem", "synthetic-grc");
    body.put("contentType", "text/plain");
    body.put("sensitivity", sens);
    body.put("contentBase64", b64(content));
    return api().post(token, "/api/v1/assurance/evidence", body);
  }

  private Response importCsv(String token, String kind, String ref, String asOf, String csv) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("kind", kind);
    body.put("logicalRef", ref);
    body.put("sourceSystem", kind.equals("HR") ? "synthetic-hris" : "synthetic-idp");
    body.put("asOf", asOf);
    body.put("contentBase64", b64(csv));
    return api().post(token, "/api/v1/assurance/snapshots", body);
  }

  private static final String HR_HEADER =
      "employee_id,employment_status,start_date,end_date,source_record_id\n";
  private static final String ID_HEADER =
      "provider,account_id,employee_ref,account_status,privileged,role,source_record_id\n";

  private String hrCsv() {
    return HR_HEADER
        + "E100,ACTIVE,2019-03-01,,HR-1\n"
        + "E200,ACTIVE,2021-06-15,,HR-2\n"
        + "E300,TERMINATED,2018-01-10,"
        + ago(40)
        + ",HR-3\n";
  }

  private String idCsv(boolean leaverStillEnabled) {
    return ID_HEADER
        + "aws,root-e100,E100,ENABLED,true,Administrator,ID-1\n"
        + "gcp,owner-e200,E200,ENABLED,true,Owner,ID-2\n"
        + "aws,ops-e300,E300,"
        + (leaverStillEnabled ? "ENABLED" : "DISABLED")
        + ",true,PowerUser,ID-3\n"
        + "aws,readonly-e200,E200,ENABLED,false,ReadOnly,ID-4\n";
  }

  private Map<String, Object> assessmentBody(
      String sourceRef, String evidenceRef, int declared, List<String[]> reviewed) {
    Map<String, Object> b = new LinkedHashMap<>();
    b.put("schemaVersion", "1");
    b.put("controlFamily", "PRIVILEGED_ACCESS_REVIEW");
    b.put("sourceSystem", "synthetic-grc");
    b.put("sourceRef", sourceRef);
    b.put("controlRef", "PAR-QUARTERLY");
    b.put("asOf", instantAgo(1));
    b.put("conclusion", "PASSED");
    b.put("producedBy", Map.of("kind", "HUMAN", "name", "IT Security"));
    b.put("declaredPrivilegedAccountCount", declared);
    b.put(
        "claims",
        List.of(
            Map.of(
                "key",
                "c1",
                "type",
                "NO_TERMINATED_HOLDERS",
                "statement",
                "No leaver holds privileged access"),
            Map.of(
                "key",
                "c2",
                "type",
                "POPULATION_COMPLETE",
                "statement",
                "All privileged accounts were reviewed"),
            Map.of(
                "key",
                "c3",
                "type",
                "POPULATION_COUNT",
                "statement",
                declared + " privileged accounts",
                "value",
                declared),
            Map.of(
                "key",
                "c4",
                "type",
                "ALL_ACCOUNTS_MATCHED_TO_EMPLOYEES",
                "statement",
                "Each account maps to an employee")));
    List<Map<String, Object>> accounts = new ArrayList<>();
    for (String[] a : reviewed) {
      accounts.add(Map.of("provider", a[0], "accountId", a[1], "outcome", "RETAINED"));
    }
    b.put("reviewedAccounts", accounts);
    b.put("evidenceRefs", List.of(evidenceRef));
    return b;
  }

  /** What a seeded world gives back. */
  record Seed(String evidenceId, String hrSnapshot, String idSnapshot, String versionId) {}

  private Seed seed(World w, String prefix, boolean leaverStillEnabled, int snapshotAgeDays) {
    String evidenceRef = prefix + "-review-evidence";
    Response ev =
        uploadEvidence(
            w.analyst(),
            evidenceRef,
            "ASSESSMENT_EVIDENCE",
            "Review sign-off " + prefix + " " + MARKER,
            "MEDIUM");
    assertThat(ev.status()).as(ev.body()).isEqualTo(201);
    Response hr =
        importCsv(w.analyst(), "HR", prefix + "-hr.csv", instantAgo(snapshotAgeDays), hrCsv());
    assertThat(hr.status()).as(hr.body()).isEqualTo(201);
    Response id =
        importCsv(
            w.analyst(),
            "IDENTITY",
            prefix + "-idp.csv",
            instantAgo(snapshotAgeDays),
            idCsv(leaverStillEnabled));
    assertThat(id.status()).as(id.body()).isEqualTo(201);
    List<String[]> reviewed =
        leaverStillEnabled
            ? List.of(
                new String[] {"aws", "root-e100"},
                new String[] {"gcp", "owner-e200"},
                new String[] {"aws", "ops-e300"})
            : List.of(new String[] {"aws", "root-e100"}, new String[] {"gcp", "owner-e200"});
    Response a =
        api()
            .post(
                w.analyst(),
                "/api/v1/assurance/assessments",
                assessmentBody(prefix + "-ASM", evidenceRef, reviewed.size(), reviewed));
    assertThat(a.status()).as(a.body()).isEqualTo(201);
    return new Seed(
        (String) ev.map().get("evidenceId"),
        (String) hr.map().get("snapshotId"),
        (String) id.map().get("snapshotId"),
        (String) a.map().get("versionId"));
  }

  private Response run(World w, Seed s) {
    return api()
        .post(
            w.analyst(),
            "/api/v1/assurance/runs",
            Map.of(
                "versionId",
                s.versionId(),
                "hrSnapshotId",
                s.hrSnapshot(),
                "identitySnapshotId",
                s.idSnapshot()));
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> listOf(Map<String, Object> m, String key) {
    return (List<Map<String, Object>>) m.get(key);
  }

  // ------------------------------------------------------------------------------- evidence

  @Test
  void evidenceIsSealedAndReturnsTheOriginalBytesExactly() {
    World w = world();
    // A BOM, CRLF and non-ASCII text: the original bytes must survive, not a normalised copy.
    String original = "﻿Line one\r\nLine two — ünïcode " + MARKER + "\r\n";
    Response r =
        uploadEvidence(w.analyst(), "bytes-roundtrip", "ASSESSMENT_EVIDENCE", original, "HIGH");
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    String id = (String) r.map().get("evidenceId");
    assertThat(r.map().get("sha256")).isEqualTo(sha256(original));
    assertThat(r.map().get("state")).isEqualTo("ACTIVE");
    assertThat(r.body()).doesNotContain(MARKER);

    Response c = api().get(w.analyst(), "/api/v1/assurance/evidence/" + id + "/content");
    assertThat(c.status()).as(c.body()).isEqualTo(200);
    byte[] got = Base64.getDecoder().decode((String) c.map().get("contentBase64"));
    assertThat(got).isEqualTo(original.getBytes(StandardCharsets.UTF_8));

    // At rest: sealed, and the plaintext never appears in the database.
    assertThat(
            count(
                "SELECT count(*) FROM assurance.evidence_content WHERE evidence_id = '" + id + "'"))
        .isOne();
    assertThat(
            count(
                "SELECT count(*) FROM assurance.evidence_content WHERE position(convert_to('"
                    + MARKER
                    + "','UTF8') in sealed) > 0"))
        .isZero();
    assertThat(
            count(
                "SELECT size_bytes FROM assurance.evidence_item WHERE evidence_id = '" + id + "'"))
        .isEqualTo(original.getBytes(StandardCharsets.UTF_8).length);

    // Verification re-opens and re-hashes.
    Response v = api().post(w.analyst(), "/api/v1/assurance/evidence/" + id + "/verify", Map.of());
    assertThat(v.map().get("status")).isEqualTo("VERIFIED");
  }

  @Test
  void aWrongDeclaredDigestIsRejectedAndNothingIsStored() {
    World w = world();
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("logicalRef", "declared-mismatch");
    body.put("purpose", "ASSESSMENT_EVIDENCE");
    body.put("sourceSystem", "synthetic-grc");
    body.put("contentType", "text/plain");
    body.put("sensitivity", "LOW");
    body.put("declaredSha256", sha256("something else"));
    body.put("contentBase64", b64("actual content"));
    Response r = api().post(w.analyst(), "/api/v1/assurance/evidence", body);
    assertThat(r.status()).isEqualTo(400);
    assertThat(r.map().get("code")).isEqualTo("EVIDENCE_HASH_MISMATCH");
    assertThat(api().get(w.analyst(), "/api/v1/assurance/evidence").list()).isEmpty();

    body.put("declaredSha256", sha256("actual content"));
    assertThat(api().post(w.analyst(), "/api/v1/assurance/evidence", body).status()).isEqualTo(201);
  }

  @Test
  void invalidEvidenceIsRefusedByFormatAndSize() {
    World w = world();
    String url = "/api/v1/assurance/evidence";
    Map<String, Object> ok = new LinkedHashMap<>();
    ok.put("logicalRef", "x");
    ok.put("purpose", "ASSESSMENT_EVIDENCE");
    ok.put("sourceSystem", "synthetic-grc");
    ok.put("contentType", "text/plain");
    ok.put("sensitivity", "LOW");
    ok.put("contentBase64", b64("fine"));

    Map<String, Object> m = new LinkedHashMap<>(ok);
    m.put("contentBase64", "");
    assertThat(api().post(w.analyst(), url, m).status()).isEqualTo(400); // empty
    m.put("contentBase64", "not base64 !!");
    assertThat(api().post(w.analyst(), url, m).map().get("code")).isEqualTo("CONTENT_NOT_BASE64");
    m.put("contentBase64", Base64.getEncoder().encodeToString(new byte[] {'a', 0, 'b'}));
    assertThat(api().post(w.analyst(), url, m).map().get("code")).isEqualTo("EVIDENCE_NOT_TEXT");
    m.put(
        "contentBase64", Base64.getEncoder().encodeToString(new byte[] {(byte) 0xC3, (byte) 0x28}));
    assertThat(api().post(w.analyst(), url, m).map().get("code")).isEqualTo("EVIDENCE_NOT_TEXT");
    m = new LinkedHashMap<>(ok);
    m.put("contentType", "application/x-msdownload");
    assertThat(api().post(w.analyst(), url, m).map().get("code"))
        .isEqualTo("EVIDENCE_FORMAT_UNSUPPORTED");
    m = new LinkedHashMap<>(ok);
    m.put("purpose", "SOMETHING");
    assertThat(api().post(w.analyst(), url, m).map().get("code"))
        .isEqualTo("EVIDENCE_PURPOSE_INVALID");
    m = new LinkedHashMap<>(ok);
    m.put("logicalRef", "../../etc/passwd");
    assertThat(api().post(w.analyst(), url, m).map().get("code")).isEqualTo("EVIDENCE_REF_INVALID");

    // Over the evidence limit but inside the request allowance: refused by the service.
    m = new LinkedHashMap<>(ok);
    m.put(
        "contentBase64",
        Base64.getEncoder().encodeToString(new byte[5 * 1024 * 1024 + 1]).replace('A', 'B'));
    Response big = api().post(w.analyst(), url, m);
    assertThat(big.status()).isEqualTo(400);
    assertThat(big.map().get("code")).isEqualTo("EVIDENCE_TOO_LARGE");

    // Far over the request limit: refused before the body is read.
    m = new LinkedHashMap<>(ok);
    m.put("contentBase64", "QUJD".repeat(3_000_000));
    assertThat(api().post(w.analyst(), url, m).status()).isEqualTo(413);
    assertThat(api().get(w.analyst(), url).list()).isEmpty();
  }

  @Test
  void alteredStoredEvidenceIsDetectedRecordedAndNeverReturned() {
    World w = world();
    String id =
        (String)
            uploadEvidence(
                    w.analyst(), "tamper-me", "ASSESSMENT_EVIDENCE", "original " + MARKER, "HIGH")
                .map()
                .get("evidenceId");
    exec("ALTER TABLE assurance.evidence_content DISABLE TRIGGER evidence_content_guard");
    try {
      exec(
          "UPDATE assurance.evidence_content SET sealed = set_byte(sealed, 20, get_byte(sealed, 20) # 1) WHERE evidence_id = '"
              + id
              + "'");
    } finally {
      exec("ALTER TABLE assurance.evidence_content ENABLE TRIGGER evidence_content_guard");
    }
    Response c = api().get(w.analyst(), "/api/v1/assurance/evidence/" + id + "/content");
    assertThat(c.status()).isEqualTo(409);
    assertThat(c.map().get("code")).isEqualTo("EVIDENCE_TAMPERED");
    assertThat(c.body()).doesNotContain("original");
    assertThat(
            api()
                .post(w.analyst(), "/api/v1/assurance/evidence/" + id + "/verify", Map.of())
                .map()
                .get("status"))
        .isEqualTo("TAMPERED");
    assertThat(
            count(
                "SELECT count(*) FROM assurance.evidence_integrity_event WHERE evidence_id = '"
                    + id
                    + "' AND result = 'TAMPERED'"))
        .isGreaterThanOrEqualTo(1);
    assertThat(
            api().get(w.analyst(), "/api/v1/assurance/evidence/" + id).map().get("lastIntegrity"))
        .isEqualTo("TAMPERED");
  }

  @Test
  void missingStoredBytesAreUnreadableNotSilentlyEmpty() {
    World w = world();
    String id =
        (String)
            uploadEvidence(w.analyst(), "vanish", "ASSESSMENT_EVIDENCE", "x", "LOW")
                .map()
                .get("evidenceId");
    exec("ALTER TABLE assurance.evidence_content DISABLE TRIGGER evidence_content_guard");
    try {
      exec("DELETE FROM assurance.evidence_content WHERE evidence_id = '" + id + "'");
    } finally {
      exec("ALTER TABLE assurance.evidence_content ENABLE TRIGGER evidence_content_guard");
    }
    assertThat(
            api()
                .post(w.analyst(), "/api/v1/assurance/evidence/" + id + "/verify", Map.of())
                .map()
                .get("status"))
        .isEqualTo("UNREADABLE");
  }

  @Test
  void databaseControlsRejectChangesEvenFromASuperuser() {
    World w = world();
    String id =
        (String)
            uploadEvidence(w.analyst(), "immutable", "ASSESSMENT_EVIDENCE", "keep", "LOW")
                .map()
                .get("evidenceId");
    String[] statements = {
      "UPDATE assurance.evidence_item SET size_bytes = 1 WHERE evidence_id = '" + id + "'",
      "DELETE FROM assurance.evidence_item WHERE evidence_id = '" + id + "'",
      "DELETE FROM assurance.evidence_content WHERE evidence_id = '" + id + "'",
      "UPDATE assurance.evidence_content SET key_ref = 'x' WHERE evidence_id = '" + id + "'",
      "TRUNCATE assurance.evidence_item CASCADE"
    };
    for (String s : statements) {
      org.assertj.core.api.Assertions.assertThatThrownBy(() -> exec(s))
          .as(s)
          .hasStackTraceContaining("append-only");
    }
    assertThat(
            count(
                "SELECT count(*) FROM assurance.evidence_content WHERE evidence_id = '" + id + "'"))
        .isOne();
  }

  @Test
  void retentionLegalHoldAndControlledDeletion() {
    World w = world();
    assertThat(
            api()
                .put(w.privacy(), "/api/v1/assurance/retention/RESTRICTED", Map.of("days", 30))
                .status())
        .isEqualTo(200);
    assertThat(
            api()
                .put(w.analyst(), "/api/v1/assurance/retention/RESTRICTED", Map.of("days", 1))
                .status())
        .isEqualTo(403);

    Seed s = seed(w, "ret", true, 2);
    String hrEvidence =
        (String)
            api()
                .get(w.analyst(), "/api/v1/assurance/snapshots/" + s.hrSnapshot())
                .map()
                .get("evidenceId");
    assertThat(
            count(
                "SELECT count(*) FROM assurance.hr_record WHERE snapshot_id = '"
                    + s.hrSnapshot()
                    + "'"))
        .isEqualTo(3);

    String url = "/api/v1/assurance/evidence/" + hrEvidence;
    // Not authorised: an analyst may neither hold nor purge.
    assertThat(api().post(w.analyst(), url + "/hold", Map.of("reason", "x")).status())
        .isEqualTo(403);
    assertThat(
            api().post(w.analyst(), url + "/purge", Map.of("reason", "x", "early", true)).status())
        .isEqualTo(403);
    // A reason is mandatory.
    assertThat(
            api().post(w.privacy(), url + "/purge", Map.of("reason", " ", "early", true)).status())
        .isEqualTo(400);
    // Retention has not ended: an explicit early deletion is required.
    Response notYet =
        api()
            .post(w.privacy(), url + "/purge", Map.of("reason", "Subject request", "early", false));
    assertThat(notYet.status()).isEqualTo(409);
    assertThat(notYet.map().get("code")).isEqualTo("RETENTION_NOT_ENDED");

    // A legal hold blocks deletion, early or not, until released.
    assertThat(
            api().post(w.privacy(), url + "/hold", Map.of("reason", "Litigation 2026-17")).status())
        .isEqualTo(200);
    assertThat(api().get(w.analyst(), url).map().get("legalHold")).isEqualTo(true);
    Response held =
        api().post(w.privacy(), url + "/purge", Map.of("reason", "Subject request", "early", true));
    assertThat(held.status()).isEqualTo(409);
    assertThat(held.map().get("code")).isEqualTo("LEGAL_HOLD");
    assertThat(api().post(w.privacy(), url + "/hold", Map.of("reason", "again")).status())
        .isEqualTo(409);
    assertThat(
            api()
                .post(w.privacy(), url + "/hold/release", Map.of("reason", "Matter closed"))
                .status())
        .isEqualTo(200);

    Response purged =
        api().post(w.privacy(), url + "/purge", Map.of("reason", "Subject request", "early", true));
    assertThat(purged.status()).as(purged.body()).isEqualTo(200);
    assertThat(purged.map().get("state")).isEqualTo("DELETED");

    // The payload and the personal data derived from it are gone ...
    assertThat(
            count(
                "SELECT count(*) FROM assurance.evidence_content WHERE evidence_id = '"
                    + hrEvidence
                    + "'"))
        .isZero();
    assertThat(
            count(
                "SELECT count(*) FROM assurance.hr_record WHERE snapshot_id = '"
                    + s.hrSnapshot()
                    + "'"))
        .isZero();
    // ... and only non-sensitive facts remain: that it existed, its digest, who deleted it, when,
    // why.
    Response del = api().get(w.analyst(), "/api/v1/assurance/evidence/deletions");
    assertThat(del.status()).isEqualTo(200);
    assertThat(del.body())
        .contains(hrEvidence)
        .contains("Subject request")
        .doesNotContain("E300")
        .doesNotContain("HR-3");
    assertThat(
            count(
                "SELECT count(*) FROM assurance.evidence_deletion WHERE evidence_id = '"
                    + hrEvidence
                    + "'"))
        .isOne();
    assertThat(
            count(
                "SELECT count(*) FROM assurance.evidence_item WHERE evidence_id = '"
                    + hrEvidence
                    + "'"))
        .isOne();
    Response gone = api().get(w.analyst(), url + "/content");
    assertThat(gone.status()).isEqualTo(409);
    assertThat(gone.map().get("code")).isEqualTo("EVIDENCE_PURGED");
    assertThat(
            api()
                .post(w.privacy(), url + "/purge", Map.of("reason", "again", "early", true))
                .status())
        .isEqualTo(409);
  }

  @Test
  void deletionAfterTheRetentionPeriodNeedsNoEarlyFlag() {
    World w = world();
    api().put(w.privacy(), "/api/v1/assurance/retention/LOW", Map.of("days", 1));
    String id =
        (String)
            uploadEvidence(w.analyst(), "short-lived", "ASSESSMENT_EVIDENCE", "x", "LOW")
                .map()
                .get("evidenceId");
    String url = "/api/v1/assurance/evidence/" + id + "/purge";
    assertThat(api().post(w.privacy(), url, Map.of("reason", "Expired", "early", false)).status())
        .isEqualTo(409);
    clock.advance(Duration.ofDays(2));
    Response r =
        api().post(w.privacy(), url, Map.of("reason", "Retention expired", "early", false));
    assertThat(r.status()).as(r.body()).isEqualTo(200);
  }

  // ----------------------------------------------------------------------------- assessments

  @Test
  void anAssessmentBecomesAnImmutableVersionWhoseClaimsAreOnlyAsserted() {
    World w = world();
    uploadEvidence(w.analyst(), "ev-a", "ASSESSMENT_EVIDENCE", "evidence", "LOW");
    Map<String, Object> body =
        assessmentBody(
            "ASM-1", "ev-a", 2, List.of(new String[] {"aws", "a"}, new String[] {"aws", "b"}));
    Response one = api().post(w.analyst(), "/api/v1/assurance/assessments", body);
    assertThat(one.status()).as(one.body()).isEqualTo(201);
    assertThat(one.map().get("versionNo")).isEqualTo(1);
    assertThat(one.map().get("duplicate")).isEqualTo(false);
    assertThat(one.map().get("status")).isEqualTo("ASSERTED");

    Response view =
        api().get(w.analyst(), "/api/v1/assurance/assessments/" + one.map().get("versionId"));
    assertThat(view.map().get("independentlyVerified")).isEqualTo(false);
    assertThat((String) view.map().get("assuranceStatus")).contains("not independently verified");
    assertThat(listOf(view.map(), "claims"))
        .hasSize(4)
        .allSatisfy(c -> assertThat(c.get("basis")).isEqualTo("ASSERTED"));
    assertThat(view.map().get("contentHash")).isEqualTo(one.map().get("contentHash"));
    assertThat(listOf(view.map(), "evidence")).hasSize(1);

    // Identical content is recognised; changed content is a new version; the old one is untouched.
    Response dup = api().post(w.analyst(), "/api/v1/assurance/assessments", body);
    assertThat(dup.map().get("duplicate")).isEqualTo(true);
    assertThat(dup.map().get("versionId")).isEqualTo(one.map().get("versionId"));
    body.put("conclusion", "EXCEPTIONS");
    Response two = api().post(w.analyst(), "/api/v1/assurance/assessments", body);
    assertThat(two.map().get("versionNo")).isEqualTo(2);
    assertThat(two.map().get("assessmentId")).isEqualTo(one.map().get("assessmentId"));
    assertThat(
            api()
                .get(w.analyst(), "/api/v1/assurance/assessments/" + one.map().get("versionId"))
                .map()
                .get("conclusion"))
        .isEqualTo("PASSED");
    assertThat(
            count(
                "SELECT count(*) FROM assurance.assessment_version WHERE assessment_id = '"
                    + one.map().get("assessmentId")
                    + "'"))
        .isEqualTo(2);
  }

  @Test
  void invalidAssessmentsAreRejectedWithNothingStored() {
    World w = world();
    uploadEvidence(w.analyst(), "ev-b", "ASSESSMENT_EVIDENCE", "evidence", "LOW");
    String url = "/api/v1/assurance/assessments";
    List<String[]> two = List.<String[]>of(new String[] {"aws", "a"});

    record Mutation(
        String name, java.util.function.Consumer<Map<String, Object>> change, String code) {}
    List<Mutation> cases =
        List.of(
            new Mutation(
                "missing conclusion", m -> m.remove("conclusion"), "ASSESSMENT_FIELD_MISSING"),
            new Mutation(
                "missing declared count (not read as zero)",
                m -> m.remove("declaredPrivilegedAccountCount"),
                "ASSESSMENT_FIELD_MISSING"),
            new Mutation("missing claims", m -> m.remove("claims"), "ASSESSMENT_FIELD_MISSING"),
            new Mutation(
                "unknown field", m -> m.put("approvedBy", "me"), "ASSESSMENT_UNKNOWN_FIELD"),
            new Mutation(
                "wrong schema version",
                m -> m.put("schemaVersion", "9"),
                "ASSESSMENT_SCHEMA_UNSUPPORTED"),
            new Mutation(
                "other control family",
                m -> m.put("controlFamily", "PATCHING"),
                "ASSESSMENT_CONTROL_UNSUPPORTED"),
            new Mutation(
                "bad conclusion", m -> m.put("conclusion", "GREAT"), "ASSESSMENT_FIELD_INVALID"),
            new Mutation(
                "negative count",
                m -> m.put("declaredPrivilegedAccountCount", -1),
                "ASSESSMENT_FIELD_INVALID"),
            new Mutation(
                "text count",
                m -> m.put("declaredPrivilegedAccountCount", "two"),
                "ASSESSMENT_FIELD_INVALID"),
            new Mutation("bad date", m -> m.put("asOf", "yesterday"), "ASSESSMENT_FIELD_INVALID"),
            new Mutation(
                "no claims at all", m -> m.put("claims", List.of()), "ASSESSMENT_FIELD_INVALID"),
            new Mutation(
                "unresolved evidence",
                m -> m.put("evidenceRefs", List.of("does-not-exist")),
                "EVIDENCE_REF_UNRESOLVED"),
            new Mutation(
                "duplicate claim key",
                m ->
                    m.put(
                        "claims",
                        List.of(
                            Map.of("key", "k", "type", "OTHER", "statement", "a"),
                            Map.of("key", "k", "type", "OTHER", "statement", "b"))),
                "ASSESSMENT_DUPLICATE"),
            new Mutation(
                "unknown claim type",
                m ->
                    m.put("claims", List.of(Map.of("key", "k", "type", "MAGIC", "statement", "a"))),
                "ASSESSMENT_FIELD_INVALID"));
    for (Mutation c : cases) {
      Map<String, Object> body = assessmentBody("ASM-BAD", "ev-b", 1, two);
      c.change().accept(body);
      Response r = api().post(w.analyst(), url, body);
      assertThat(r.status()).as(c.name() + ": " + r.body()).isEqualTo(400);
      assertThat(r.map().get("code")).as(c.name()).isEqualTo(c.code());
    }
    assertThat(api().post(w.analyst(), url, "{not json").map().get("code"))
        .isEqualTo("ASSESSMENT_NOT_JSON");
    assertThat(api().post(w.analyst(), url, "[]").map().get("code"))
        .isEqualTo("ASSESSMENT_NOT_OBJECT");
    assertThat(api().get(w.analyst(), url).list()).isEmpty();
  }

  // ------------------------------------------------------------------------------ populations

  @Test
  void populationImportReportsEveryRejectedRowAndKeepsItsProvenance() {
    World w = world();
    String csv =
        ID_HEADER
            + "aws,a1,E1,ENABLED,true,,I-1\n"
            + "aws,a2,E1,MAYBE,true,,I-2\n"
            + "aws,a3,E1,ENABLED,true,,I-3\n"
            + "aws,a3,E9,ENABLED,true,,I-3b\n"
            + ",a5,E1,ENABLED,true,,I-5\n";
    Response r = importCsv(w.analyst(), "IDENTITY", "idp-messy.csv", instantAgo(1), csv);
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    assertThat(r.map().get("rowsTotal")).isEqualTo(5);
    assertThat(r.map().get("rowsAccepted")).isEqualTo(1);
    assertThat(r.map().get("rowsRejected")).isEqualTo(4);
    assertThat(r.map().get("usableForAssurance")).isEqualTo(false);
    List<Map<String, Object>> issues = listOf(r.map(), "issues");
    assertThat(issues)
        .extracting(i -> i.get("code"))
        .contains("INVALID_VALUE", "CONFLICTING_RECORDS", "MISSING_REQUIRED");
    assertThat(issues)
        .anySatisfy(
            i -> {
              assertThat(i.get("code")).isEqualTo("INVALID_VALUE");
              assertThat(i.get("row")).isEqualTo(3);
            });
    // Provenance: the original file is preserved as evidence, with its digest.
    Response ev = api().get(w.analyst(), "/api/v1/assurance/evidence/" + r.map().get("evidenceId"));
    assertThat(ev.map().get("purpose")).isEqualTo("IDENTITY_SNAPSHOT");
    assertThat(ev.map().get("sha256")).isEqualTo(sha256(csv));
    assertThat(ev.map().get("sensitivity")).isEqualTo("RESTRICTED");
  }

  @Test
  void aFileThatCannotBeParsedIsRefusedAndStoresNothing() {
    World w = world();
    Response r =
        importCsv(
            w.analyst(), "HR", "bad.csv", instantAgo(1), "employee_id,start_date\nE1,2020-01-01\n");
    assertThat(r.status()).isEqualTo(400);
    assertThat(r.map().get("code")).isEqualTo("CSV_MISSING_COLUMN");
    assertThat(importCsv(w.analyst(), "HR", "bad2.csv", instantAgo(1), "\n").map().get("code"))
        .isEqualTo("CSV_EMPTY");
    assertThat(importCsv(w.analyst(), "PAYROLL", "x.csv", instantAgo(1), hrCsv()).map().get("code"))
        .isEqualTo("SNAPSHOT_KIND_INVALID");
    assertThat(
            importCsv(
                    w.analyst(),
                    "HR",
                    "future.csv",
                    LocalDate.now()
                        .plusDays(30)
                        .atStartOfDay()
                        .toInstant(ZoneOffset.UTC)
                        .toString(),
                    hrCsv())
                .map()
                .get("code"))
        .isEqualTo("SNAPSHOT_AS_OF_FUTURE");
    assertThat(api().get(w.analyst(), "/api/v1/assurance/evidence").list()).isEmpty();
    assertThat(api().get(w.analyst(), "/api/v1/assurance/snapshots").list()).isEmpty();
  }

  // ------------------------------------------------------------------------------- scenarios

  @Test
  void seededDefectIsFoundFromTheDataExplainedReviewedSignedAndReplayable(CapturedOutput log) {
    World w = world();
    Seed s = seed(w, "defect", true, 2);
    Response started = run(w, s);
    assertThat(started.status()).as(started.body()).isEqualTo(201);
    Map<String, Object> run = started.map();
    String runId = (String) ((Map<?, ?>) run.get("run")).get("runId");

    assertThat(((Map<?, ?>) run.get("run")).get("verdict")).isEqualTo("UNSUPPORTED");
    assertThat((String) run.get("verdictMeaning")).contains("not a human decision");
    List<Map<String, Object>> findings = listOf(run, "findings");
    assertThat(findings).hasSize(1);
    Map<String, Object> f = findings.get(0);
    assertThat(f.get("testId")).isEqualTo("PA-03");
    assertThat(f.get("classification")).isEqualTo("CONFIRMED_DISCREPANCY");
    assertThat(f.get("subject")).isEqualTo("aws/ops-e300");
    assertThat((String) f.get("explanation"))
        .contains("E300")
        .contains(ago(40))
        .contains("HR row 4")
        .contains("identity row 4");
    // Claims are explained: the leaver claim is contradicted by PA-03; the others are supported.
    Map<String, String> claimOutcomes = new LinkedHashMap<>();
    listOf(run, "claims")
        .forEach(c -> claimOutcomes.put((String) c.get("key"), (String) c.get("outcome")));
    assertThat(claimOutcomes)
        .containsEntry("c1", "CONTRADICTED")
        .containsEntry("c2", "SUPPORTED")
        .containsEntry("c3", "SUPPORTED")
        .containsEntry("c4", "SUPPORTED");
    assertThat(listOf(run, "claims"))
        .allSatisfy(c -> assertThat(c.get("basis")).isEqualTo("ASSERTED"));
    // Reconciliation distinguishes the leaver's account from the rest.
    assertThat(listOf(run, "reconciliation"))
        .anySatisfy(
            e -> {
              assertThat(e.get("outcome")).isEqualTo("TERMINATED_HOLDER");
              assertThat(e.get("accountId")).isEqualTo("ops-e300");
              assertThat(e.get("assessed")).isEqualTo(true);
            });
    assertThat(listOf(run, "tests"))
        .extracting(t -> t.get("testId"))
        .containsExactly("PA-01", "PA-02", "PA-03", "PA-04", "PA-05", "PA-06");

    // Human review. Only an approver; never the submitter; a reason is required to reject.
    String reviews = "/api/v1/assurance/runs/" + runId + "/reviews";
    assertThat(api().post(w.analyst(), reviews, Map.of("disposition", "ACCEPT")).status())
        .isEqualTo(403);
    assertThat(api().post(w.auditor(), reviews, Map.of("disposition", "ACCEPT")).status())
        .isEqualTo(403);
    assertThat(api().post(w.reviewer(), reviews, Map.of("disposition", "REJECT")).map().get("code"))
        .isEqualTo("REASON_REQUIRED");
    assertThat(api().post(w.reviewer(), reviews, Map.of("disposition", "MAYBE")).map().get("code"))
        .isEqualTo("DISPOSITION_INVALID");
    assertThat(
            api()
                .post(
                    w.reviewer(),
                    reviews,
                    Map.of("disposition", "REJECT", "reason", "x", "findingNos", List.of(99)))
                .map()
                .get("code"))
        .isEqualTo("FINDING_REF_INVALID");
    Response rejected =
        api()
            .post(
                w.reviewer(),
                reviews,
                Map.of(
                    "disposition",
                    "REJECT",
                    "reason",
                    "A leaver still holds privileged access",
                    "findingNos",
                    List.of(1),
                    "evidenceIds",
                    List.of(s.evidenceId())));
    assertThat(rejected.status()).as(rejected.body()).isEqualTo(201);
    assertThat(rejected.map().get("verdictReviewed")).isEqualTo("UNSUPPORTED");
    assertThat(rejected.map().get("disposition")).isEqualTo("REJECT");
    String firstReview = (String) rejected.map().get("reviewId");
    // A second review must supersede the first; nothing is rewritten.
    Response noSupersede =
        api()
            .post(
                w.reviewer(), reviews, Map.of("disposition", "QUALIFY", "reason", "Reconsidered"));
    assertThat(noSupersede.status()).isEqualTo(409);
    assertThat(noSupersede.map().get("code")).isEqualTo("REVIEW_EXISTS");
    Response qualified =
        api()
            .post(
                w.reviewer(),
                reviews,
                Map.of(
                    "disposition",
                    "QUALIFY",
                    "reason",
                    "Remediation ticket opened",
                    "supersedesReviewId",
                    firstReview));
    assertThat(qualified.status()).as(qualified.body()).isEqualTo(201);
    List<Map<String, Object>> chain = api().get(w.reviewer(), reviews).list();
    assertThat(chain).hasSize(2);
    assertThat(chain.get(0).get("current")).isEqualTo(false);
    assertThat(chain.get(1).get("current")).isEqualTo(true);
    assertThat(api().get(w.analyst(), "/api/v1/assurance/runs/" + runId).map().get("run"))
        .extracting("reviewState")
        .isEqualTo("QUALIFY");
    assertThat(
            api()
                .post(
                    w.reviewer(),
                    reviews,
                    Map.of("disposition", "ACCEPT", "supersedesReviewId", firstReview))
                .status())
        .isEqualTo(409);
    // The machine verdict itself is unchanged by review.
    assertThat(
            ((Map<?, ?>) api().get(w.analyst(), "/api/v1/assurance/runs/" + runId).map().get("run"))
                .get("verdict"))
        .isEqualTo("UNSUPPORTED");

    // Signatures: the evidence, version, run and review are signed and verify; alteration is
    // detected.
    drain();
    for (String[] rec :
        new String[][] {
          {"assurance.evidence_item", s.evidenceId()},
          {"assurance.assessment_version", s.versionId()},
          {"assurance.assurance_run", runId},
          {"assurance.review", firstReview}
        }) {
      Response v =
          api()
              .post(
                  w.admin(),
                  "/api/v1/trust/verify",
                  Map.of("recordType", rec[0], "recordId", rec[1]));
      assertThat(v.map().get("status")).as(rec[0] + ": " + v.body()).isEqualTo("VALID");
    }
    exec("ALTER TABLE assurance.review DISABLE TRIGGER review_append_only");
    try {
      exec(
          "UPDATE assurance.review SET reason = 'edited after signing' WHERE review_id = '"
              + firstReview
              + "'");
    } finally {
      exec("ALTER TABLE assurance.review ENABLE TRIGGER review_append_only");
    }
    assertThat(
            api()
                .post(
                    w.admin(),
                    "/api/v1/trust/verify",
                    Map.of("recordType", "assurance.review", "recordId", firstReview))
                .map()
                .get("status"))
        .isEqualTo("TAMPERED");

    // Replay: same pinned inputs and test versions, same result.
    Response replay =
        api().post(w.analyst(), "/api/v1/assurance/runs/" + runId + "/replay", Map.of());
    assertThat(replay.status()).as(replay.body()).isEqualTo(200);
    assertThat(replay.map().get("outcome")).isEqualTo("EQUIVALENT");
    assertThat(replay.map().get("recomputedHash")).isEqualTo(replay.map().get("originalHash"));

    // Log hygiene: no evidence content and no personal identifiers in the application log.
    assertThat(log.getAll())
        .doesNotContain(MARKER)
        .doesNotContain("ops-e300")
        .doesNotContain("E300");
  }

  @Test
  void aCleanWorldIsSupportedAndSupportedClaimsAreStillOnlyClaimsUntilReviewed() {
    World w = world();
    Seed s = seed(w, "clean", false, 2);
    Map<String, Object> run = run(w, s).map();
    assertThat(((Map<?, ?>) run.get("run")).get("verdict")).isEqualTo("SUPPORTED");
    assertThat(listOf(run, "findings")).isEmpty();
    assertThat(listOf(run, "tests"))
        .allSatisfy(t -> assertThat(t.get("outcome")).isEqualTo("PASS"));
    assertThat(listOf(run, "claims"))
        .allSatisfy(c -> assertThat(c.get("outcome")).isEqualTo("SUPPORTED"));
    assertThat(((Map<?, ?>) run.get("run")).get("reviewState")).isEqualTo("UNREVIEWED");
    // The leaver's account exists but is disabled: reconciled and not flagged.
    assertThat(listOf(run, "reconciliation"))
        .noneSatisfy(e -> assertThat(e.get("outcome")).isEqualTo("TERMINATED_HOLDER"));
  }

  @Test
  void evidenceThatCannotBeTrustedMakesTheRunInconclusiveNeverSupported() {
    World w = world();
    Seed s = seed(w, "bad-ev", false, 2);
    exec("ALTER TABLE assurance.evidence_content DISABLE TRIGGER evidence_content_guard");
    try {
      exec(
          "UPDATE assurance.evidence_content SET sealed = set_byte(sealed, 20, get_byte(sealed, 20) # 1) WHERE evidence_id = '"
              + s.evidenceId()
              + "'");
    } finally {
      exec("ALTER TABLE assurance.evidence_content ENABLE TRIGGER evidence_content_guard");
    }
    Map<String, Object> run = run(w, s).map();
    assertThat(((Map<?, ?>) run.get("run")).get("verdict")).isEqualTo("INCONCLUSIVE");
    List<Map<String, Object>> findings = listOf(run, "findings");
    assertThat(findings)
        .anySatisfy(
            f -> {
              assertThat(f.get("type")).isEqualTo("EVIDENCE_TAMPERED");
              assertThat(f.get("classification")).isEqualTo("EVIDENCE_LIMITATION");
            });
    assertThat(listOf(run, "claims"))
        .noneSatisfy(c -> assertThat(c.get("outcome")).isEqualTo("SUPPORTED"));
  }

  @Test
  void staleOrIncompletePopulationsMakeTheRunInconclusive() {
    World w = world();
    Seed stale = seed(w, "stale", false, 120);
    Map<String, Object> run = run(w, stale).map();
    assertThat(((Map<?, ?>) run.get("run")).get("verdict")).isEqualTo("INCONCLUSIVE");
    assertThat(listOf(run, "findings"))
        .anySatisfy(f -> assertThat(f.get("type")).isEqualTo("SNAPSHOT_STALE"));

    // A snapshot with rejected rows may be missing accounts, so it cannot support a conclusion.
    World w2 = world();
    uploadEvidence(w2.analyst(), "ev-c", "ASSESSMENT_EVIDENCE", "evidence", "LOW");
    String hr =
        (String)
            importCsv(w2.analyst(), "HR", "hr.csv", instantAgo(1), hrCsv()).map().get("snapshotId");
    String messy = idCsv(false) + "aws,broken,E100,MAYBE,true,,I-9\n";
    Response id = importCsv(w2.analyst(), "IDENTITY", "idp.csv", instantAgo(1), messy);
    String version =
        (String)
            api()
                .post(
                    w2.analyst(),
                    "/api/v1/assurance/assessments",
                    assessmentBody(
                        "ASM-M",
                        "ev-c",
                        2,
                        List.of(
                            new String[] {"aws", "root-e100"}, new String[] {"gcp", "owner-e200"})))
                .map()
                .get("versionId");
    Map<String, Object> r2 =
        api()
            .post(
                w2.analyst(),
                "/api/v1/assurance/runs",
                Map.of(
                    "versionId",
                    version,
                    "hrSnapshotId",
                    hr,
                    "identitySnapshotId",
                    id.map().get("snapshotId")))
            .map();
    assertThat(((Map<?, ?>) r2.get("run")).get("verdict")).isEqualTo("INCONCLUSIVE");
    assertThat(listOf(r2, "findings"))
        .anySatisfy(f -> assertThat(f.get("type")).isEqualTo("SNAPSHOT_REJECTED_ROWS"));
  }

  @Test
  void unresolvedAccountsQualifyTheConclusion() {
    World w = world();
    uploadEvidence(w.analyst(), "ev-d", "ASSESSMENT_EVIDENCE", "evidence", "LOW");
    String hr =
        (String)
            importCsv(w.analyst(), "HR", "hr.csv", instantAgo(1), hrCsv()).map().get("snapshotId");
    String csv = idCsv(false) + "aws,svc-unknown,,ENABLED,true,Admin,I-9\n";
    String id =
        (String)
            importCsv(w.analyst(), "IDENTITY", "idp.csv", instantAgo(1), csv)
                .map()
                .get("snapshotId");
    String version =
        (String)
            api()
                .post(
                    w.analyst(),
                    "/api/v1/assurance/assessments",
                    assessmentBody(
                        "ASM-U",
                        "ev-d",
                        3,
                        List.of(
                            new String[] {"aws", "root-e100"},
                            new String[] {"gcp", "owner-e200"},
                            new String[] {"aws", "svc-unknown"})))
                .map()
                .get("versionId");
    Map<String, Object> run =
        api()
            .post(
                w.analyst(),
                "/api/v1/assurance/runs",
                Map.of("versionId", version, "hrSnapshotId", hr, "identitySnapshotId", id))
            .map();
    assertThat(((Map<?, ?>) run.get("run")).get("verdict")).isEqualTo("QUALIFIED");
    assertThat(listOf(run, "findings"))
        .singleElement()
        .satisfies(
            f -> {
              assertThat(f.get("classification")).isEqualTo("UNRESOLVED_RELATIONSHIP");
              assertThat(f.get("subject")).isEqualTo("aws/svc-unknown");
            });
  }

  // ----------------------------------------------------------------------------------- replay

  @Test
  void replayDetectsLaterAlterationAndMissingHistoricalDependencies() {
    World w = world();
    Seed s = seed(w, "replay", false, 2);
    Map<String, Object> run = run(w, s).map();
    String runId = (String) ((Map<?, ?>) run.get("run")).get("runId");
    assertThat(
            api()
                .post(w.analyst(), "/api/v1/assurance/runs/" + runId + "/replay", Map.of())
                .map()
                .get("outcome"))
        .isEqualTo("EQUIVALENT");

    // Evidence altered after the run: the replay no longer reproduces the result.
    exec("ALTER TABLE assurance.evidence_content DISABLE TRIGGER evidence_content_guard");
    try {
      exec(
          "UPDATE assurance.evidence_content SET sealed = set_byte(sealed, 20, get_byte(sealed, 20) # 1) WHERE evidence_id = '"
              + s.evidenceId()
              + "'");
    } finally {
      exec("ALTER TABLE assurance.evidence_content ENABLE TRIGGER evidence_content_guard");
    }
    Response different =
        api().post(w.analyst(), "/api/v1/assurance/runs/" + runId + "/replay", Map.of());
    assertThat(different.map().get("outcome")).isEqualTo("DIFFERENT");
    assertThat(((Map<?, ?>) different.map().get("detail")).get("recomputedVerdict"))
        .isEqualTo("INCONCLUSIVE");

    // Deleted evidence: a historical dependency is missing; nothing is substituted.
    World w2 = world();
    Seed s2 = seed(w2, "replay2", false, 2);
    String runId2 = (String) ((Map<?, ?>) run(w2, s2).map().get("run")).get("runId");
    assertThat(
            api()
                .post(
                    w2.privacy(),
                    "/api/v1/assurance/evidence/" + s2.evidenceId() + "/purge",
                    Map.of("reason", "Retention policy", "early", true))
                .status())
        .isEqualTo(200);
    Response unavailable =
        api().post(w2.analyst(), "/api/v1/assurance/runs/" + runId2 + "/replay", Map.of());
    assertThat(unavailable.map().get("outcome")).isEqualTo("UNAVAILABLE");
    assertThat(unavailable.body()).contains("has been deleted");
    assertThat(unavailable.map().get("recomputedHash")).isNull();

    // A test version missing from this build is reported, never silently replaced by a newer one.
    World w3 = world();
    Seed s3 = seed(w3, "replay3", false, 2);
    String runId3 = (String) ((Map<?, ?>) run(w3, s3).map().get("run")).get("runId");
    exec("ALTER TABLE assurance.test_result DISABLE TRIGGER test_result_append_only");
    try {
      exec(
          "UPDATE assurance.test_result SET test_version = 9 WHERE run_id = '"
              + runId3
              + "' AND test_id = 'PA-03'");
    } finally {
      exec("ALTER TABLE assurance.test_result ENABLE TRIGGER test_result_append_only");
    }
    Response missing =
        api().post(w3.analyst(), "/api/v1/assurance/runs/" + runId3 + "/replay", Map.of());
    assertThat(missing.map().get("outcome")).isEqualTo("UNAVAILABLE");
    assertThat(missing.body()).contains("PA-03@9");
  }

  // ------------------------------------------------------------------------- access control

  @Test
  void roleAndObjectLevelAccessAreEnforcedAndRefusalsAreAudited() {
    World w = world();
    Seed s = seed(w, "authz", true, 2);
    String runId = (String) ((Map<?, ?>) run(w, s).map().get("run")).get("runId");

    // Unauthenticated.
    assertThat(api().get(null, "/api/v1/assurance/runs").status()).isEqualTo(401);
    assertThat(api().post(null, "/api/v1/assurance/runs", Map.of()).status()).isEqualTo(401);
    // An auditor can read everything including content, and can do nothing else.
    assertThat(api().get(w.auditor(), "/api/v1/assurance/runs/" + runId).status()).isEqualTo(200);
    assertThat(
            api()
                .get(w.auditor(), "/api/v1/assurance/evidence/" + s.evidenceId() + "/content")
                .status())
        .isEqualTo(200);
    assertThat(run(w, s).status()).isEqualTo(201);
    assertThat(
            api()
                .post(
                    w.auditor(),
                    "/api/v1/assurance/runs",
                    Map.of(
                        "versionId",
                        s.versionId(),
                        "hrSnapshotId",
                        s.hrSnapshot(),
                        "identitySnapshotId",
                        s.idSnapshot()))
                .status())
        .isEqualTo(403);
    assertThat(uploadEvidence(w.auditor(), "nope", "ASSESSMENT_EVIDENCE", "x", "LOW").status())
        .isEqualTo(403);
    assertThat(
            api()
                .post(
                    w.auditor(),
                    "/api/v1/assurance/assessments",
                    assessmentBody("A", "authz-review-evidence", 1, List.of()))
                .status())
        .isEqualTo(403);
    // The approver reads and reviews but cannot run, upload or read evidence content.
    assertThat(api().get(w.reviewer(), "/api/v1/assurance/runs/" + runId).status()).isEqualTo(200);
    assertThat(
            api()
                .get(w.reviewer(), "/api/v1/assurance/evidence/" + s.evidenceId() + "/content")
                .status())
        .isEqualTo(403);
    assertThat(
            api()
                .post(
                    w.reviewer(),
                    "/api/v1/assurance/runs",
                    Map.of(
                        "versionId",
                        s.versionId(),
                        "hrSnapshotId",
                        s.hrSnapshot(),
                        "identitySnapshotId",
                        s.idSnapshot()))
                .status())
        .isEqualTo(403);
    // Another tenant sees none of it: the same ids are simply not found.
    World other = world();
    assertThat(api().get(other.admin(), "/api/v1/assurance/runs/" + runId).status()).isEqualTo(404);
    assertThat(api().get(other.admin(), "/api/v1/assurance/evidence/" + s.evidenceId()).status())
        .isEqualTo(404);
    assertThat(
            api()
                .get(other.auditor(), "/api/v1/assurance/evidence/" + s.evidenceId() + "/content")
                .status())
        .isEqualTo(404);
    assertThat(api().get(other.admin(), "/api/v1/assurance/assessments/" + s.versionId()).status())
        .isEqualTo(404);
    assertThat(api().get(other.admin(), "/api/v1/assurance/snapshots/" + s.hrSnapshot()).status())
        .isEqualTo(404);
    assertThat(
            api()
                .post(other.analyst(), "/api/v1/assurance/runs/" + runId + "/replay", Map.of())
                .status())
        .isEqualTo(404);
    assertThat(
            api()
                .post(
                    other.privacy(),
                    "/api/v1/assurance/evidence/" + s.evidenceId() + "/purge",
                    Map.of("reason", "attack", "early", true))
                .status())
        .isEqualTo(404);
    assertThat(
            api()
                .post(
                    other.reviewer(),
                    "/api/v1/assurance/runs/" + runId + "/reviews",
                    Map.of("disposition", "ACCEPT"))
                .status())
        .isEqualTo(404);
    assertThat(
            api()
                .post(
                    other.analyst(),
                    "/api/v1/assurance/runs",
                    Map.of(
                        "versionId",
                        s.versionId(),
                        "hrSnapshotId",
                        s.hrSnapshot(),
                        "identitySnapshotId",
                        s.idSnapshot()))
                .status())
        .isEqualTo(404);
    assertThat(api().get(other.admin(), "/api/v1/assurance/evidence").list()).isEmpty();
    // The denials were audited (command type and outcome only).
    assertThat(
            count(
                "SELECT count(*) FROM platform.audit_record WHERE tenant_id = '"
                    + w.t().id()
                    + "' AND outcome = 'DENIED'"))
        .isGreaterThanOrEqualTo(4);
  }

  @Test
  void theSubmitterOfAnAssessmentCannotReviewIt() {
    World w = world();
    // A person who holds both roles: they can submit and run, but not review their own submission.
    actor(w.t(), "both", ActorType.HUMAN, List.of("analyst", "approver"), List.of());
    String both = w.t().tokenFor("both");
    uploadEvidence(both, "ev-self", "ASSESSMENT_EVIDENCE", "evidence", "LOW");
    String hr =
        (String) importCsv(both, "HR", "hr.csv", instantAgo(1), hrCsv()).map().get("snapshotId");
    String id =
        (String)
            importCsv(both, "IDENTITY", "idp.csv", instantAgo(1), idCsv(false))
                .map()
                .get("snapshotId");
    String version =
        (String)
            api()
                .post(
                    both,
                    "/api/v1/assurance/assessments",
                    assessmentBody(
                        "ASM-S",
                        "ev-self",
                        2,
                        List.of(
                            new String[] {"aws", "root-e100"}, new String[] {"gcp", "owner-e200"})))
                .map()
                .get("versionId");
    String runId =
        (String)
            ((Map<?, ?>)
                    api()
                        .post(
                            both,
                            "/api/v1/assurance/runs",
                            Map.of(
                                "versionId", version, "hrSnapshotId", hr, "identitySnapshotId", id))
                        .map()
                        .get("run"))
                .get("runId");
    Response r =
        api()
            .post(
                both,
                "/api/v1/assurance/runs/" + runId + "/reviews",
                Map.of("disposition", "ACCEPT"));
    assertThat(r.status()).isEqualTo(409);
    assertThat(r.map().get("code")).isEqualTo("SELF_REVIEW");
    // The database refuses it as well, independently of the application.
    exec("ALTER TABLE assurance.review DISABLE TRIGGER review_sign");
    try {
      org.assertj.core.api.Assertions.assertThatThrownBy(
              () ->
                  exec(
                      "INSERT INTO assurance.review (tenant_id, review_id, run_id, version_id, verdict_reviewed, disposition, reviewed_by, reviewed_at, finding_nos, evidence_ids)"
                          + " SELECT r.tenant_id, gen_random_uuid(), r.run_id, r.version_id, r.verdict, 'ACCEPT', v.submitted_by, now(), '[]', '[]'"
                          + " FROM assurance.assurance_run r JOIN assurance.assessment_version v ON v.version_id = r.version_id WHERE r.run_id = '"
                          + runId
                          + "'"))
          .hasStackTraceContaining("cannot review");
    } finally {
      exec("ALTER TABLE assurance.review ENABLE TRIGGER review_sign");
    }
  }

  @Test
  void theRegistryIsVersionedAndDescribesEveryTest() {
    World w = world();
    List<Map<String, Object>> tests = api().get(w.auditor(), "/api/v1/assurance/tests").list();
    assertThat(tests)
        .extracting(t -> t.get("id"))
        .containsExactly(
            "PA-01", "PA-02", "PA-03", "PA-04", "PA-05", "PA-06", "AR-01", "AR-02", "AR-03",
            "AR-04", "AR-05", "AR-06", "AR-07");
    assertThat(tests)
        .allSatisfy(
            t -> {
              assertThat(t.get("version")).isEqualTo(1);
              assertThat((String) t.get("description")).isNotBlank();
              assertThat(t.get("deterministic")).isEqualTo(true);
              assertThat((List<?>) t.get("requiredInputs")).isNotEmpty();
            });
  }

  @Test
  void commandsAreAuditedWithIdentifiersOnlyAndNeverContent() {
    World w = world();
    Seed s = seed(w, "audit", true, 2);
    run(w, s);
    String details = String.join("\n", jdbcAuditDetails(w.t().id()));
    assertThat(details)
        .contains("assurance.evidence.ingest")
        .contains("assurance.snapshot.import")
        .contains("assurance.run.execute");
    assertThat(details)
        .doesNotContain(MARKER)
        .doesNotContain("ops-e300")
        .doesNotContain("E300")
        .doesNotContain("Review sign-off");
  }

  private List<String> jdbcAuditDetails(UUID tenant) {
    List<String> out = new ArrayList<>();
    try (Connection c = TestDatabase.superuserConnection();
        Statement st = c.createStatement();
        ResultSet rs =
            st.executeQuery(
                "SELECT command_type || ' ' || coalesce(details::text, '') FROM platform.audit_record WHERE tenant_id = '"
                    + tenant
                    + "'")) {
      while (rs.next()) {
        out.add(rs.getString(1));
      }
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
    return out;
  }
}
