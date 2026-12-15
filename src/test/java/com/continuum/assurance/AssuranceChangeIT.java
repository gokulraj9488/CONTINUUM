package com.continuum.assurance;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.actor.ActorType;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi.Response;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * AP-3 M3 through the real HTTP API: persistent investigation of assurance findings, deterministic
 * staleness, human-started reassessment with recorded differences, and tenant isolation. Synthetic
 * data; every expectation is derived from the seeded data.
 */
class AssuranceChangeIT extends IntegrationFlowTest {

  record World(TenantFixture t, String analyst, String reviewer, String auditor, String privacy) {}

  private World world() {
    TenantFixture t = newTenant();
    actor(t, "ana", ActorType.HUMAN, List.of("analyst"), List.of());
    actor(t, "rev", ActorType.HUMAN, List.of("approver"), List.of());
    actor(t, "aud", ActorType.HUMAN, List.of("auditor_readonly"), List.of());
    actor(t, "priv", ActorType.HUMAN, List.of("privacy_admin"), List.of());
    return new World(
        t, t.tokenFor("ana"), t.tokenFor("rev"), t.tokenFor("aud"), t.tokenFor("priv"));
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
    Response r = api().post(w.analyst(), "/api/v1/assurance/snapshots", body);
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    return r;
  }

  private static final String HR =
      "employee_id,employment_status,start_date,end_date,source_record_id\n";
  private static final String ID =
      "provider,account_id,employee_ref,account_status,privileged,role,source_record_id\n";
  private static final String DEC =
      "campaign_ref,provider,account_id,reviewer_ref,decision,decided_at,source_record_id\n";

  private static String hr(boolean catTerminated) {
    return HR
        + "EMP-ANN,ACTIVE,2019-01-01,,H1\n"
        + "EMP-CAT,"
        + (catTerminated ? "TERMINATED,2018-01-01," + d(2) : "ACTIVE,2018-01-01,")
        + ",H2\n"
        + "EMP-MEL,ACTIVE,2017-01-01,,H3\n";
  }

  private static final String IDENTITY =
      ID
          + "okta,acct-ann,EMP-ANN,ENABLED,false,User,I1\n"
          + "okta,acct-cat,EMP-CAT,ENABLED,false,User,I2\n";

  private static String decisions(boolean withCat) {
    return DEC
        + "Q4,okta,acct-ann,EMP-MEL,CERTIFY,"
        + at(15)
        + ",D1\n"
        + (withCat ? "Q4,okta,acct-cat,EMP-MEL,CERTIFY," + at(15) + ",D2\n" : "");
  }

  /** The first run: the decision for acct-cat is missing, so the verdict is UNSUPPORTED. */
  private Map<String, Object> firstRun(World w, String prefix) {
    Map<String, Object> ev = new LinkedHashMap<>();
    ev.put("logicalRef", prefix + "-signoff");
    ev.put("purpose", "ASSESSMENT_EVIDENCE");
    ev.put("sourceSystem", "synthetic-grc");
    ev.put("contentType", "text/plain");
    ev.put("sensitivity", "MEDIUM");
    ev.put("contentBase64", b64("SYNTHETIC: sign-off " + prefix));
    assertThat(api().post(w.analyst(), "/api/v1/assurance/evidence", ev).status()).isEqualTo(201);
    Response h = importCsv(w, "HR", prefix + "-hr-1.csv", hr(false));
    Response i = importCsv(w, "IDENTITY", prefix + "-idp.csv", IDENTITY);
    Response dd = importCsv(w, "REVIEW_DECISION", prefix + "-dec-1.csv", decisions(false));
    Map<String, Object> b = new LinkedHashMap<>();
    b.put("schemaVersion", "1");
    b.put("controlFamily", "USER_ACCESS_RECERTIFICATION");
    b.put("sourceSystem", "synthetic-grc");
    b.put("sourceRef", prefix + "-UAR");
    b.put("controlRef", "AC-2");
    b.put("asOf", at(0));
    b.put("conclusion", "PASSED");
    b.put("producedBy", Map.of("kind", "AI", "name", "GRC Copilot (fictional AI tool)"));
    b.put("declaredAccountCount", 2);
    b.put(
        "campaign",
        Map.of(
            "ref",
            "Q4",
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
                "Every account was reviewed")));
    b.put("evidenceRefs", List.of(prefix + "-signoff"));
    Response a = api().post(w.analyst(), "/api/v1/assurance/assessments", b);
    assertThat(a.status()).as(a.body()).isEqualTo(201);
    Map<String, Object> run = new LinkedHashMap<>();
    run.put("versionId", a.map().get("versionId"));
    run.put("hrSnapshotId", h.map().get("snapshotId"));
    run.put("identitySnapshotId", i.map().get("snapshotId"));
    run.put("decisionSnapshotId", dd.map().get("snapshotId"));
    Response r = api().post(w.analyst(), "/api/v1/assurance/runs", run);
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    return r.map();
  }

  private static String runId(Map<String, Object> run) {
    return (String) ((Map<?, ?>) run.get("run")).get("runId");
  }

  private int findingNo(Map<String, Object> run, String type) {
    return ((Number)
            listOf(run, "findings").stream()
                .filter(f -> type.equals(f.get("type")))
                .findFirst()
                .orElseThrow()
                .get("findingNo"))
        .intValue();
  }

  @Test
  void aFindingOpensOneInvestigationAndMoreFindingsCanJoinIt() {
    World w = world();
    Map<String, Object> run = firstRun(w, "inv");
    String id = runId(run);
    assertThat(listOf(run, "findings")).extracting(f -> f.get("type")).contains("MISSING_DECISION");
    int no = findingNo(run, "MISSING_DECISION");

    String path = "/api/v1/assurance/runs/" + id + "/findings/" + no + "/investigation";
    Response first =
        api().post(w.analyst(), path, Map.of("hypothesis", "Synthetic: reviewer skipped it"));
    assertThat(first.status()).as(first.body()).isEqualTo(201);
    String investigation = (String) first.map().get("investigationId");
    assertThat(first.map().get("alreadyExisted")).isEqualTo(false);

    Response again = api().post(w.analyst(), path, Map.of());
    assertThat(again.map().get("investigationId")).isEqualTo(investigation);
    assertThat(again.map().get("alreadyExisted")).isEqualTo(true);

    // The case is a normal investigation of the existing module, owned by the person who opened it.
    Response inv = api().get(w.analyst(), "/api/v1/investigations/" + investigation);
    assertThat(inv.status()).as(inv.body()).isEqualTo(200);
    assertThat(inv.map().get("state")).isEqualTo("OPEN");
    assertThat(inv.map().get("ownerId")).isNotNull();

    // A second finding joins the same investigation; a finding cannot belong to two.
    List<Map<String, Object>> findings = listOf(run, "findings");
    if (findings.size() > 1) {
      int other =
          findings.stream()
              .map(f -> ((Number) f.get("findingNo")).intValue())
              .filter(n -> n != no)
              .findFirst()
              .orElseThrow();
      Response linked =
          api()
              .post(
                  w.analyst(),
                  "/api/v1/assurance/investigations/" + investigation + "/findings",
                  Map.of("runId", id, "findingNo", other, "note", "same root cause"));
      assertThat(linked.status()).as(linked.body()).isEqualTo(201);
    }
    Response conflict =
        api()
            .post(
                w.analyst(),
                "/api/v1/assurance/runs/" + id + "/findings/" + no + "/investigation",
                Map.of());
    assertThat(conflict.map().get("investigationId")).isEqualTo(investigation);

    Response explained =
        api()
            .get(w.analyst(), "/api/v1/assurance/investigations/" + investigation + "/explanation");
    assertThat(explained.status()).as(explained.body()).isEqualTo(200);
    assertThat(String.join("\n", strings(explained.map(), "narrative")))
        .contains("Why it was opened")
        .contains("MISSING_DECISION");
    assertThat(listOf(explained.map(), "runs").get(0).get("verdict")).isEqualTo("UNSUPPORTED");

    // An auditor reads but may not open an investigation; another tenant sees nothing.
    assertThat(api().post(w.auditor(), path, Map.of()).status()).isEqualTo(403);
    World other = world();
    assertThat(api().post(other.analyst(), path, Map.of()).status()).isEqualTo(404);
    assertThat(
            api()
                .get(
                    other.analyst(),
                    "/api/v1/assurance/investigations/" + investigation + "/explanation")
                .status())
        .isEqualTo(404);
  }

  @SuppressWarnings("unchecked")
  private static List<String> strings(Map<String, Object> m, String key) {
    return (List<String>) m.get(key);
  }

  @Test
  void newDataMakesARunStaleAndAPersonReassessesWithoutChangingTheOriginal() {
    World w = world();
    Map<String, Object> run = firstRun(w, "stale");
    String id = runId(run);
    String base = "/api/v1/assurance/runs/" + id;

    Response current = api().get(w.analyst(), base + "/staleness");
    assertThat(current.status()).as(current.body()).isEqualTo(200);
    assertThat(current.map().get("state")).isEqualTo("CURRENT");
    assertThat(current.map().get("verdict")).isEqualTo("UNSUPPORTED");

    // A person signs a decision on the original run.
    Response review =
        api()
            .post(
                w.reviewer(),
                base + "/reviews",
                Map.of("disposition", "REJECT", "reason", "Missing decision"));
    assertThat(review.status()).as(review.body()).isEqualTo(201);

    // A later HR snapshot (an organisational change) and corrected reviewer decisions arrive.
    Response hr2 = importCsv(w, "HR", "stale-hr-2.csv", hr(true));
    Response dec2 = importCsv(w, "REVIEW_DECISION", "stale-dec-2.csv", decisions(true));

    Response stale = api().get(w.analyst(), base + "/staleness");
    assertThat(stale.map().get("state")).isEqualTo("STALE");
    assertThat(stale.map().get("verdict")).isEqualTo("UNSUPPORTED");
    assertThat(stale.map().get("reassessable")).isEqualTo(true);
    assertThat(listOf(stale.map(), "reasons"))
        .extracting(r -> r.get("reason"))
        .contains("NEWER_SNAPSHOT", "ORG_CHANGE");

    // An auditor and the AI-free read path cannot start a reassessment.
    assertThat(api().post(w.auditor(), base + "/reassess", Map.of("reason", "no")).status())
        .isEqualTo(403);
    assertThat(api().post(w.analyst(), base + "/reassess", Map.of()).status()).isEqualTo(400);

    Response re =
        api()
            .post(
                w.analyst(),
                base + "/reassess",
                Map.of(
                    "reason",
                    "Synthetic: HR changed and corrected decisions were supplied",
                    "decisionSnapshotId",
                    dec2.map().get("snapshotId")));
    assertThat(re.status()).as(re.body()).isEqualTo(201);
    String newRunId = (String) re.map().get("newRunId");
    assertThat(newRunId).isNotEqualTo(id);
    Map<?, ?> diff = (Map<?, ?>) re.map().get("differences");
    assertThat(((Map<?, ?>) diff.get("snapshots")).get("HR")).isNotNull();
    assertThat(((Map<?, ?>) ((Map<?, ?>) diff.get("snapshots")).get("HR")).get("to"))
        .isEqualTo(hr2.map().get("snapshotId"));
    assertThat(((Map<?, ?>) diff.get("findings")).get("removed").toString())
        .contains("MISSING_DECISION");
    assertThat(((Map<?, ?>) diff.get("verdict")).get("from")).isEqualTo("UNSUPPORTED");
    // Subjects are stored as vault tokens but shown to the reader as identifiers, as runs show
    // them (a raw "~S:...~" token once reached the comparison panel).
    assertThat(re.body()).doesNotContain("~S:");
    assertThat(
            ((List<?>) ((Map<?, ?>) diff.get("findings")).get("removed"))
                .stream().map(f -> String.valueOf(((Map<?, ?>) f).get("subject"))).toList())
        .isNotEmpty()
        .allSatisfy(s -> assertThat(s).isNotBlank().doesNotContain("~S:"));
    assertThat(api().get(w.analyst(), base + "/reassessments").body()).doesNotContain("~S:");
    // ...while the stored record still holds tokens only, so an erasure keeps working.
    assertThat(
            superuser()
                .sql(
                    "SELECT differences::text FROM assurance.run_reassessment"
                        + " WHERE new_run_id = CAST(:r AS uuid)")
                .param("r", newRunId)
                .query(String.class)
                .single())
        .contains("~S:");

    // The original run, its verdict and the signed human decision are exactly as they were.
    Response original = api().get(w.analyst(), base);
    assertThat(((Map<?, ?>) original.map().get("run")).get("verdict")).isEqualTo("UNSUPPORTED");
    List<Map<String, Object>> reviews = listOf(original.map(), "reviews");
    assertThat(reviews).hasSize(1);
    assertThat(reviews.get(0).get("disposition")).isEqualTo("REJECT");
    assertThat(reviews.get(0).get("signedRecordId")).isNotNull();

    // The differences stay on record and are reachable from both runs.
    assertThat(api().get(w.analyst(), base + "/reassessments").list()).hasSize(1);
    assertThat(
            api().get(w.analyst(), "/api/v1/assurance/runs/" + newRunId + "/reassessments").list())
        .hasSize(1);
    assertThat(
            api()
                .get(w.analyst(), "/api/v1/assurance/runs/" + newRunId + "/staleness")
                .map()
                .get("state"))
        .isEqualTo("CURRENT");
  }

  @Test
  void deletedEvidenceMakesARunUnrepeatableAndARepeatInconclusiveButKeepsTheRecord() {
    World w = world();
    Map<String, Object> run = firstRun(w, "era");
    String id = runId(run);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("subjects", List.of("acct-cat", "EMP-CAT"));
    body.put("reason", "data subject request");
    body.put("purgeOriginals", true);
    assertThat(api().post(w.privacy(), "/api/v1/assurance/subjects/erase", body).status())
        .isEqualTo(200);
    Response s = api().get(w.analyst(), "/api/v1/assurance/runs/" + id + "/staleness");
    assertThat(s.map().get("reassessable")).isEqualTo(false);
    assertThat(String.join(" ", strings(s.map(), "explanation"))).contains("cannot be repeated");
    Response re =
        api()
            .post(
                w.analyst(),
                "/api/v1/assurance/runs/" + id + "/reassess",
                Map.of("reason", "try again after erasure"));
    // Deleted evidence is not "stale data": the repeat cannot decide, so it is INCONCLUSIVE, and
    // the
    // original run is untouched.
    assertThat(re.status()).as(re.body()).isEqualTo(201);
    Response repeated =
        api().get(w.analyst(), "/api/v1/assurance/runs/" + re.map().get("newRunId"));
    assertThat(((Map<?, ?>) repeated.map().get("run")).get("verdict")).isEqualTo("INCONCLUSIVE");
    assertThat(
            ((Map<?, ?>) api().get(w.analyst(), "/api/v1/assurance/runs/" + id).map().get("run"))
                .get("verdict"))
        .isEqualTo("UNSUPPORTED");
    assertThat(api().get(w.analyst(), "/api/v1/assurance/runs/" + id).status()).isEqualTo(200);
  }

  @Test
  void anotherTenantCannotSeeStalenessOrReassessAnotherTenantsRun() {
    World a = world();
    World b = world();
    String id = runId(firstRun(a, "iso"));
    assertThat(api().get(b.analyst(), "/api/v1/assurance/runs/" + id + "/staleness").status())
        .isEqualTo(404);
    assertThat(
            api()
                .post(
                    b.analyst(),
                    "/api/v1/assurance/runs/" + id + "/reassess",
                    Map.of("reason", "not mine"))
                .status())
        .isEqualTo(404);
    assertThat(api().get(b.analyst(), "/api/v1/assurance/runs/" + id + "/reassessments").status())
        .isEqualTo(404);
  }
}
