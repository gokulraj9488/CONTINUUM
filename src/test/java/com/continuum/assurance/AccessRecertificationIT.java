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
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * User access recertification (AP-3 M2) end to end through the real HTTP API on the shared
 * assurance pipeline: reviewer decisions imported as a snapshot, AR-01..07 evaluated, verdict,
 * human review, replay, erasure of the new population table, and tenant isolation. Synthetic data;
 * expected findings are derived from the seeded data.
 */
class AccessRecertificationIT extends IntegrationFlowTest {

  record World(TenantFixture t, String analyst, String reviewer, String privacy) {}

  private World world() {
    TenantFixture t = newTenant();
    actor(t, "ana", ActorType.HUMAN, List.of("analyst"), List.of());
    actor(t, "rev", ActorType.HUMAN, List.of("approver"), List.of());
    actor(t, "priv", ActorType.HUMAN, List.of("privacy_admin"), List.of());
    return new World(t, t.tokenFor("ana"), t.tokenFor("rev"), t.tokenFor("priv"));
  }

  private static String b64(String s) {
    return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
  }

  private static LocalDate d(int daysAgo) {
    return LocalDate.now(ZoneOffset.UTC).minusDays(daysAgo);
  }

  private static String at(int daysAgo) {
    return d(daysAgo).atStartOfDay().plusHours(10).toInstant(ZoneOffset.UTC).toString();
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

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> listOf(Map<String, Object> m, String key) {
    return (List<Map<String, Object>>) m.get(key);
  }

  private Response importCsv(World w, String kind, String ref, String csv) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("kind", kind);
    body.put("logicalRef", ref);
    body.put("sourceSystem", "synthetic-" + kind.toLowerCase());
    body.put("asOf", at(1));
    body.put("contentBase64", b64(csv));
    return api().post(w.analyst(), "/api/v1/assurance/snapshots", body);
  }

  private static final String HR =
      "employee_id,employment_status,start_date,end_date,source_record_id\n";
  private static final String ID =
      "provider,account_id,employee_ref,account_status,privileged,role,source_record_id\n";
  private static final String DEC =
      "campaign_ref,provider,account_id,reviewer_ref,decision,decided_at,source_record_id\n";

  /** Everything a run needs; defects selects the planted-defect world or the clean one. */
  private Response scenario(World w, String prefix, boolean defects, boolean sendDecisions) {
    String evidenceRef = prefix + "-signoff";
    Map<String, Object> ev = new LinkedHashMap<>();
    ev.put("logicalRef", evidenceRef);
    ev.put("purpose", "ASSESSMENT_EVIDENCE");
    ev.put("sourceSystem", "synthetic-grc");
    ev.put("contentType", "text/plain");
    ev.put("sensitivity", "MEDIUM");
    ev.put("contentBase64", b64("SYNTHETIC: access recertification sign-off " + prefix));
    assertThat(api().post(w.analyst(), "/api/v1/assurance/evidence", ev).status()).isEqualTo(201);

    String hr =
        HR
            + "EMP-ANN,ACTIVE,2019-01-01,,H1\n"
            + "EMP-BOB,ACTIVE,2019-01-01,,H2\n"
            + "EMP-CAT,"
            + (defects ? "TERMINATED" : "ACTIVE")
            + ",2018-01-01,"
            + (defects ? d(25).toString() : "")
            + ",H3\n"
            + "EMP-DAN,ACTIVE,2019-01-01,,H4\n"
            + "EMP-MEL,ACTIVE,2017-01-01,,H5\n"
            + "EMP-BOSS,ACTIVE,2015-01-01,,H6\n"
            + "EMP-OLD,TERMINATED,2015-01-01,"
            + d(40)
            + ",H7\n";
    String identity =
        ID
            + "okta,acct-ann,EMP-ANN,ENABLED,false,User,I1\n"
            + "okta,acct-bob,EMP-BOB,ENABLED,false,User,I2\n"
            + "okta,acct-cat,EMP-CAT,ENABLED,false,User,I3\n"
            + "okta,acct-dan,EMP-DAN,"
            + (defects ? "ENABLED" : "DISABLED")
            + ",false,User,I4\n"
            + "okta,acct-mel,EMP-MEL,ENABLED,false,User,I5\n"
            + (defects ? "okta,acct-zed,EMP-BOB,ENABLED,false,User,I6\n" : "");
    String c = "Q4-UAR";
    String decisions =
        DEC
            + c
            + ",okta,acct-ann,EMP-MEL,CERTIFY,"
            + (defects ? at(5) : at(15))
            + ",D1\n"
            + c
            + ",okta,acct-bob,"
            + (defects ? "EMP-OLD" : "EMP-MEL")
            + ",CERTIFY,"
            + at(15)
            + ",D2\n"
            + c
            + ",okta,acct-cat,EMP-MEL,CERTIFY,"
            + at(15)
            + ",D3\n"
            + c
            + ",okta,acct-dan,EMP-MEL,REVOKE,"
            + at(15)
            + ",D4\n"
            + c
            + ",okta,acct-mel,"
            + (defects ? "EMP-MEL" : "EMP-BOSS")
            + ",CERTIFY,"
            + at(15)
            + ",D5\n";
    Response h = importCsv(w, "HR", prefix + "-hr.csv", hr);
    Response i = importCsv(w, "IDENTITY", prefix + "-idp.csv", identity);
    Response dd = importCsv(w, "REVIEW_DECISION", prefix + "-decisions.csv", decisions);
    assertThat(h.status()).as(h.body()).isEqualTo(201);
    assertThat(i.status()).as(i.body()).isEqualTo(201);
    assertThat(dd.status()).as(dd.body()).isEqualTo(201);

    Map<String, Object> b = new LinkedHashMap<>();
    b.put("schemaVersion", "1");
    b.put("controlFamily", "USER_ACCESS_RECERTIFICATION");
    b.put("sourceSystem", "synthetic-grc");
    b.put("sourceRef", prefix + "-UAR");
    b.put("controlRef", "AC-2");
    b.put("asOf", at(0));
    b.put("conclusion", "PASSED");
    b.put("producedBy", Map.of("kind", "AI", "name", "GRC Copilot (fictional AI tool)"));
    b.put("declaredAccountCount", defects ? 6 : 5);
    b.put(
        "campaign",
        Map.of(
            "ref",
            c,
            "system",
            "okta",
            "startDate",
            d(30).toString(),
            "dueDate",
            d(10).toString()));
    b.put(
        "claims",
        List.of(
            Map.of(
                "key",
                "c1",
                "type",
                "ALL_ACCOUNTS_REVIEWED",
                "statement",
                "Every account was reviewed"),
            Map.of(
                "key", "c2", "type", "NO_LEAVER_CERTIFIED", "statement", "No leaver was certified"),
            Map.of(
                "key", "c3", "type", "REVOCATIONS_EXECUTED", "statement", "All revocations done"),
            Map.of(
                "key", "c4", "type", "REVIEWERS_INDEPENDENT", "statement", "Reviewers independent"),
            Map.of("key", "c5", "type", "COMPLETED_ON_TIME", "statement", "Completed on time")));
    b.put("evidenceRefs", List.of(evidenceRef));
    Response a = api().post(w.analyst(), "/api/v1/assurance/assessments", b);
    assertThat(a.status()).as(a.body()).isEqualTo(201);

    Map<String, Object> run = new LinkedHashMap<>();
    run.put("versionId", a.map().get("versionId"));
    run.put("hrSnapshotId", h.map().get("snapshotId"));
    run.put("identitySnapshotId", i.map().get("snapshotId"));
    if (sendDecisions) {
      run.put("decisionSnapshotId", dd.map().get("snapshotId"));
    }
    return api().post(w.analyst(), "/api/v1/assurance/runs", run);
  }

  @Test
  void plantedDefectsAreFoundWithEvidenceAndTheVerdictIsUnsupported() {
    World w = world();
    Response r = scenario(w, "def", true, true);
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    Map<String, Object> run = r.map();
    Map<?, ?> head = (Map<?, ?>) run.get("run");
    assertThat(head.get("verdict")).isEqualTo("UNSUPPORTED");
    assertThat(head.get("controlFamily")).isEqualTo("USER_ACCESS_RECERTIFICATION");
    assertThat(head.get("decisionSnapshotId")).isNotNull();

    List<Map<String, Object>> findings = listOf(run, "findings");
    assertThat(findings)
        .extracting(f -> f.get("type"))
        .containsExactlyInAnyOrder(
            "MISSING_DECISION",
            "LEAVER_CERTIFIED",
            "REVOCATION_NOT_EXECUTED",
            "SELF_REVIEW",
            "REVIEWER_WAS_LEAVER",
            "DECISION_LATE");
    // Each finding names its test and source rows; late decisions only qualify.
    assertThat(findings)
        .allSatisfy(
            f -> {
              assertThat(f.get("testId")).asString().startsWith("AR-");
              assertThat(String.valueOf(f.get("sourceRefs"))).isNotBlank();
            });
    assertThat(findings)
        .filteredOn(f -> "DECISION_LATE".equals(f.get("type")))
        .singleElement()
        .satisfies(f -> assertThat(f.get("classification")).isEqualTo("PROCESS_DEVIATION"));
    // Identifiers are shown readable to authorised readers but never stored in derived rows.
    assertThat(findings)
        .anySatisfy(
            f ->
                assertThat((String) f.get("explanation")).contains("acct-cat").contains("EMP-CAT"));
    assertThat(
            count(
                "SELECT count(*) FROM assurance.finding WHERE explanation LIKE '%acct-cat%' OR"
                    + " subject_ref LIKE '%acct-cat%'"))
        .isZero();
    // Claims are contradicted by the matching tests, not by the producer's say-so.
    Map<String, String> claims = new LinkedHashMap<>();
    listOf(run, "claims")
        .forEach(c -> claims.put((String) c.get("key"), (String) c.get("outcome")));
    assertThat(claims)
        .containsEntry("c1", "CONTRADICTED")
        .containsEntry("c2", "CONTRADICTED")
        .containsEntry("c3", "CONTRADICTED")
        .containsEntry("c4", "CONTRADICTED")
        .containsEntry("c5", "CONTRADICTED");
    // The first run test pins every AR test.
    assertThat(listOf(run, "tests"))
        .extracting(t -> t.get("testId"))
        .contains("AR-01", "AR-02", "AR-03", "AR-04", "AR-05", "AR-06", "AR-07");

    // The shared human review and replay apply unchanged.
    String runId = (String) head.get("runId");
    Response rev =
        api()
            .post(
                w.reviewer(),
                "/api/v1/assurance/runs/" + runId + "/reviews",
                Map.of(
                    "disposition", "REJECT", "reason", "Leaver certified and revocation missing"));
    assertThat(rev.status()).as(rev.body()).isEqualTo(201);
    Response replay =
        api().post(w.analyst(), "/api/v1/assurance/runs/" + runId + "/replay", Map.of());
    assertThat(replay.map().get("outcome")).isEqualTo("EQUIVALENT");
  }

  @Test
  void aCleanCampaignIsSupportedAndHasNoFindings() {
    World w = world();
    Response r = scenario(w, "clean", false, true);
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    Map<?, ?> head = (Map<?, ?>) r.map().get("run");
    assertThat(listOf(r.map(), "findings")).isEmpty();
    assertThat(head.get("verdict")).isEqualTo("SUPPORTED");
  }

  @Test
  void runsMustSupplyExactlyTheSnapshotsOfTheirFamily() {
    World w = world();
    Response r = scenario(w, "nodec", false, false);
    assertThat(r.status()).isEqualTo(400);
    assertThat(r.map().get("code")).isEqualTo("SNAPSHOTS_MISMATCH");
  }

  @Test
  void aMalformedDecisionFileIsRefusedOrRejectedRowByRowNeverSilentlyAccepted() {
    World w = world();
    // Wrong header: refused as a whole.
    Response bad = importCsv(w, "REVIEW_DECISION", "bad.csv", "campaign_ref,account_id\nQ4,a\n");
    assertThat(bad.status()).isEqualTo(400);
    // A bad decision value and a bad date: rows rejected with issues, none accepted.
    String csv =
        DEC
            + "Q4,okta,a1,M,MAYBE,"
            + at(3)
            + ",R1\n"
            + "Q4,okta,a2,M,CERTIFY,not-a-date,R2\n"
            + "Q4,okta,a3,M,CERTIFY,"
            + at(3)
            + ",R3\n"
            + "Q4,okta,a3,M,REVOKE,"
            + at(3)
            + ",R4\n";
    Response r = importCsv(w, "REVIEW_DECISION", "mixed.csv", csv);
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    assertThat(r.map().get("rowsTotal")).isEqualTo(4);
    assertThat(r.map().get("rowsAccepted")).isEqualTo(0);
    assertThat(r.map().get("usableForAssurance")).isEqualTo(false);
    assertThat(listOf(r.map(), "issues"))
        .extracting(i -> i.get("code"))
        .contains("INVALID_VALUE", "INVALID_DATE", "CONFLICTING_RECORDS");
  }

  @Test
  void erasingASubjectRemovesItFromDecisionRowsAndMakesAffectedRunsUnavailable() {
    World w = world();
    Response r = scenario(w, "era", true, true);
    String runId = (String) ((Map<?, ?>) r.map().get("run")).get("runId");
    assertThat(
            count(
                "SELECT count(*) FROM assurance.review_decision_record WHERE account_id = 'acct-cat'"
                    + " AND tenant_id = '"
                    + w.t().id()
                    + "'"))
        .isPositive();
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("subjects", List.of("acct-cat", "EMP-CAT"));
    body.put("reason", "data subject request");
    body.put("purgeOriginals", true);
    Response e = api().post(w.privacy(), "/api/v1/assurance/subjects/erase", body);
    assertThat(e.status()).as(e.body()).isEqualTo(200);
    assertThat(
            count(
                "SELECT count(*) FROM assurance.review_decision_record WHERE account_id = 'acct-cat'"
                    + " AND tenant_id = '"
                    + w.t().id()
                    + "'"))
        .isZero();
    assertThat(
            count(
                "SELECT count(*) FROM assurance.finding WHERE tenant_id = '"
                    + w.t().id()
                    + "' AND (explanation LIKE '%acct-cat%' OR explanation LIKE '%EMP-CAT%')"))
        .isZero();
    Response replay =
        api().post(w.analyst(), "/api/v1/assurance/runs/" + runId + "/replay", Map.of());
    assertThat(replay.map().get("outcome")).isEqualTo("UNAVAILABLE");
  }

  @Test
  void anotherTenantCannotSeeOrRunOnThisTenantsDecisionData() {
    World a = world();
    World b = world();
    Response r = scenario(a, "iso", true, true);
    Map<?, ?> head = (Map<?, ?>) r.map().get("run");
    String runId = (String) head.get("runId");
    String decisionSnapshot = (String) head.get("decisionSnapshotId");
    assertThat(api().get(b.analyst(), "/api/v1/assurance/runs/" + runId).status()).isEqualTo(404);
    assertThat(api().get(b.analyst(), "/api/v1/assurance/snapshots/" + decisionSnapshot).status())
        .isEqualTo(404);
    assertThat(api().get(b.analyst(), "/api/v1/assurance/snapshots?kind=REVIEW_DECISION").list())
        .isEmpty();
    // Another tenant cannot start a run against this tenant's snapshot ids.
    Response cross =
        api()
            .post(
                b.analyst(),
                "/api/v1/assurance/runs",
                Map.of(
                    "versionId", java.util.UUID.randomUUID().toString(),
                    "hrSnapshotId", head.get("hrSnapshotId"),
                    "identitySnapshotId", head.get("identitySnapshotId"),
                    "decisionSnapshotId", decisionSnapshot));
    assertThat(cross.status()).isEqualTo(404);
  }
}
