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
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Personal-data erasure (AP-2 gate 12), end to end: identifiers must be absent from every
 * protected, historical and derived record, signed records must still verify, and erasure must be
 * authorised, tenant-scoped, idempotent and blocked by a legal hold. Synthetic data; identifiers
 * are unique per test so a raw scan of the whole database proves absence.
 */
class ErasureIT extends IntegrationFlowTest {

  private static final String AS = "/api/v1/assurance";
  private static final String ERASED = "[erased subject]";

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

  /** Unique identifiers for one test. */
  record Ids(String e1, String e2, String e3, String a1, String a2, String a3) {
    static Ids fresh() {
      String x = UUID.randomUUID().toString().substring(0, 8);
      return new Ids(
          "EMP-" + x + "-1",
          "EMP-" + x + "-2",
          "EMP-" + x + "-3",
          "root-" + x + "-1",
          "owner-" + x + "-2",
          "ops-" + x + "-3");
    }

    /** A reference that is not a subject identifier. */
    String tag() {
      return "t" + Integer.toHexString(e1.hashCode() & 0xffffff);
    }

    List<String> all() {
      return List.of(e1, e2, e3, a1, a2, a3);
    }
  }

  record Seed(
      String evidenceId, String hrEvidence, String idEvidence, String versionId, String runId) {}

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

  /**
   * Rows, in any table of the application schemas, whose text form contains the identifier. The
   * population copies are included unless {@code derivedOnly}; sealed bytes hold ciphertext only.
   */
  private long occurrences(String identifier, boolean derivedOnly) {
    long total = 0;
    String like = "%" + identifier.replace("'", "''") + "%";
    try (Connection c = TestDatabase.superuserConnection();
        Statement s = c.createStatement()) {
      List<String> tables = new ArrayList<>();
      try (ResultSet rs =
          s.executeQuery(
              "SELECT table_schema || '.' || table_name FROM information_schema.tables"
                  + " WHERE table_schema IN ('assurance','trust','platform') AND table_type = 'BASE TABLE'")) {
        while (rs.next()) {
          tables.add(rs.getString(1));
        }
      }
      Set<String> population =
          Set.of("assurance.hr_record", "assurance.identity_record", "assurance.ingestion_issue");
      for (String t : tables) {
        if (derivedOnly && population.contains(t)) {
          continue;
        }
        try (ResultSet rs =
            s.executeQuery("SELECT count(*) FROM " + t + " x WHERE x::text LIKE '" + like + "'")) {
          rs.next();
          total += rs.getLong(1);
        }
      }
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
    return total;
  }

  private String hrCsv(Ids i) {
    return "employee_id,employment_status,start_date,end_date,source_record_id\n"
        + i.e1()
        + ",ACTIVE,2019-03-01,,HR-1\n"
        + i.e2()
        + ",ACTIVE,2021-06-15,,HR-2\n"
        + i.e3()
        + ",TERMINATED,2018-01-10,"
        + ago(40)
        + ",HR-3\n";
  }

  private String idCsv(Ids i) {
    return "provider,account_id,employee_ref,account_status,privileged,role,source_record_id\n"
        + "aws,"
        + i.a1()
        + ","
        + i.e1()
        + ",ENABLED,true,Administrator,ID-1\n"
        + "gcp,"
        + i.a2()
        + ","
        + i.e2()
        + ",ENABLED,true,Owner,ID-2\n"
        + "aws,"
        + i.a3()
        + ","
        + i.e3()
        + ",ENABLED,true,PowerUser,ID-3\n";
  }

  private Response post(String token, String path, Map<String, Object> body) {
    return api().post(token, path, body);
  }

  private Seed seed(World w, Ids i) {
    Map<String, Object> ev = new LinkedHashMap<>();
    ev.put("logicalRef", "rev-" + i.tag());
    ev.put("purpose", "ASSESSMENT_EVIDENCE");
    ev.put("sourceSystem", "synthetic-grc");
    ev.put("contentType", "text/plain");
    ev.put("sensitivity", "MEDIUM");
    ev.put("contentBase64", b64("Review sign-off"));
    Response e = post(w.analyst(), AS + "/evidence", ev);
    assertThat(e.status()).as(e.body()).isEqualTo(201);
    String hr = snapshot(w, "HR", "hr-" + i.tag(), hrCsv(i));
    String id = snapshot(w, "IDENTITY", "id-" + i.tag(), idCsv(i));

    Map<String, Object> a = new LinkedHashMap<>();
    a.put("schemaVersion", "1");
    a.put("controlFamily", "PRIVILEGED_ACCESS_REVIEW");
    a.put("sourceSystem", "synthetic-grc");
    a.put("sourceRef", "ASM-" + i.tag());
    a.put("controlRef", "PAR-QUARTERLY");
    a.put("asOf", instantAgo(1));
    a.put("conclusion", "PASSED");
    a.put("producedBy", Map.of("kind", "HUMAN", "name", "IT Security"));
    a.put("declaredPrivilegedAccountCount", 3);
    a.put(
        "claims",
        List.of(
            Map.of(
                "key", "c1",
                "type", "NO_TERMINATED_HOLDERS",
                "statement", "No leaver holds privileged access, checked " + i.a3()),
            Map.of(
                "key", "c2",
                "type", "POPULATION_COMPLETE",
                "statement", "All privileged accounts were reviewed")));
    a.put(
        "reviewedAccounts",
        List.of(
            Map.of("provider", "aws", "accountId", i.a1(), "outcome", "RETAINED"),
            Map.of("provider", "gcp", "accountId", i.a2(), "outcome", "RETAINED"),
            Map.of("provider", "aws", "accountId", i.a3(), "outcome", "RETAINED")));
    a.put("evidenceRefs", List.of("rev-" + i.tag()));
    Response v = post(w.analyst(), AS + "/assessments", a);
    assertThat(v.status()).as(v.body()).isEqualTo(201);
    String versionId = (String) v.map().get("versionId");

    Response run =
        post(
            w.analyst(),
            AS + "/runs",
            Map.of("versionId", versionId, "hrSnapshotId", hr, "identitySnapshotId", id));
    assertThat(run.status()).as(run.body()).isEqualTo(201);
    String runId = (String) ((Map<?, ?>) run.map().get("run")).get("runId");
    String hrEv = evidenceOf(hr);
    String idEv = evidenceOf(id);
    return new Seed((String) e.map().get("evidenceId"), hrEv, idEv, versionId, runId);
  }

  private String snapshot(World w, String kind, String ref, String csv) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("kind", kind);
    body.put("logicalRef", ref);
    body.put("sourceSystem", kind.equals("HR") ? "synthetic-hris" : "synthetic-idp");
    body.put("asOf", instantAgo(1));
    body.put("contentBase64", b64(csv));
    Response r = post(w.analyst(), AS + "/snapshots", body);
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    return (String) r.map().get("snapshotId");
  }

  private String evidenceOf(String snapshotId) {
    try (Connection c = TestDatabase.superuserConnection();
        Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery(
                "SELECT evidence_id FROM assurance.snapshot WHERE snapshot_id = '"
                    + snapshotId
                    + "'")) {
      rs.next();
      return rs.getString(1);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  private void review(World w, Seed s, Ids i) {
    Response r =
        post(
            w.reviewer(),
            AS + "/runs/" + s.runId() + "/reviews",
            Map.of(
                "disposition",
                "QUALIFY",
                "reason",
                "Follow up on " + i.a3() + " owned by " + i.e3()));
    assertThat(r.status()).as(r.body()).isEqualTo(201);
  }

  private String runBody(World w, Seed s) {
    return api().get(w.analyst(), AS + "/runs/" + s.runId()).body();
  }

  private Response erase(String token, List<String> subjects, boolean purgeOriginals) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("subjects", subjects);
    body.put("reason", "data subject request");
    body.put("purgeOriginals", purgeOriginals);
    return post(token, AS + "/subjects/erase", body);
  }

  // ----------------------------------------------------------------------------------- tests

  @Test
  void identifiersNeverReachProtectedOrDerivedRecordsAndAreReadableUntilErased() {
    World w = world();
    Ids i = Ids.fresh();
    Seed s = seed(w, i);
    review(w, s, i);
    drain();

    for (String id : i.all()) {
      assertThat(occurrences(id, true))
          .as("%s must not appear in any derived, historical, audit or signed table", id)
          .isZero();
    }
    // Sanity: the scan does find the identifier where it is deliberately retained (population
    // copy).
    assertThat(occurrences(i.a3(), false)).isPositive();

    // Authorised readers still see the real identifiers.
    assertThat(runBody(w, s)).contains(i.a3()).contains(i.e3()).doesNotContain(ERASED);
    Response version = api().get(w.analyst(), AS + "/assessments/" + s.versionId());
    assertThat(version.body()).contains(i.a1()).contains(i.a3()).doesNotContain(ERASED);
    assertThat(api().get(w.analyst(), AS + "/runs/" + s.runId() + "/reviews").body())
        .contains(i.a3());
  }

  @Test
  void erasureRemovesIdentifiersEverywhereKeepsSignaturesValidAndMakesReplayUnavailable() {
    World w = world();
    Ids i = Ids.fresh();
    Seed s = seed(w, i);
    review(w, s, i);
    drain();
    String reviewId =
        (String)
            api()
                .get(w.reviewer(), AS + "/runs/" + s.runId() + "/reviews")
                .list()
                .get(0)
                .get("reviewId");

    Response r = erase(w.privacy(), List.of(i.a3(), i.e3()), false);
    assertThat(r.status()).as(r.body()).isEqualTo(200);
    assertThat(((Number) r.map().get("subjectsErased")).intValue()).isEqualTo(2);
    assertThat(((Number) r.map().get("populationRowsRemoved")).intValue()).isPositive();
    assertThat(((Number) r.map().get("runsNoLongerReproducible")).intValue()).isPositive();
    assertThat(r.body()).doesNotContain(i.a3()).doesNotContain(i.e3());
    drain();

    // Gone from every table, including the parsed population copies.
    for (String id : List.of(i.a3(), i.e3())) {
      assertThat(occurrences(id, false)).as("%s still present", id).isZero();
    }
    // Others are untouched.
    assertThat(occurrences(i.a1(), false)).isPositive();

    // API: the erased subjects read as erased; the others are intact.
    String run = runBody(w, s);
    assertThat(run).doesNotContain(i.a3()).doesNotContain(i.e3()).contains(ERASED).contains(i.a1());
    assertThat(api().get(w.analyst(), AS + "/assessments/" + s.versionId()).body())
        .doesNotContain(i.a3())
        .contains(ERASED)
        .contains(i.a1());
    assertThat(api().get(w.analyst(), AS + "/runs/" + s.runId() + "/reviews").body())
        .doesNotContain(i.a3())
        .doesNotContain(i.e3())
        .contains(ERASED);

    // Signed records still verify: they only ever held tokens.
    for (String[] rec :
        new String[][] {
          {"assurance.assessment_version", s.versionId()},
          {"assurance.assurance_run", s.runId()},
          {"assurance.review", reviewId}
        }) {
      Response v =
          post(w.admin(), "/api/v1/trust/verify", Map.of("recordType", rec[0], "recordId", rec[1]));
      assertThat(v.map().get("status")).as(rec[0] + ": " + v.body()).isEqualTo("VALID");
    }

    // The run can no longer be reproduced; nothing is substituted.
    Response replay = post(w.analyst(), AS + "/runs/" + s.runId() + "/replay", Map.of());
    assertThat(replay.status()).as(replay.body()).isEqualTo(200);
    assertThat(replay.map().get("outcome")).isEqualTo("UNAVAILABLE");

    // Idempotent: repeating changes nothing and says so.
    Response again = erase(w.privacy(), List.of(i.a3(), i.e3()), false);
    assertThat(again.status()).as(again.body()).isEqualTo(200);
    assertThat(((Number) again.map().get("subjectsErased")).intValue()).isZero();
    assertThat(((Number) again.map().get("populationRowsRemoved")).intValue()).isZero();

    // The record of erasure holds counts and ids, not identifiers; so does the audit trail.
    Response log = api().get(w.privacy(), AS + "/erasures");
    assertThat(log.status()).isEqualTo(200);
    assertThat(log.list()).hasSize(2);
    assertThat(log.body()).doesNotContain(i.a3()).doesNotContain(i.e3());
    assertThat(occurrences(i.a3(), false)).isZero();

    // A new run over a version that names an erased subject is refused, not fabricated.
    Response rerun =
        post(
            w.analyst(),
            AS + "/runs",
            Map.of(
                "versionId", s.versionId(),
                "hrSnapshotId", snapshotOfRun(s.runId(), "hr_snapshot_id"),
                "identitySnapshotId", snapshotOfRun(s.runId(), "identity_snapshot_id")));
    assertThat(rerun.status()).as(rerun.body()).isEqualTo(409);
    assertThat(rerun.map().get("code")).isEqualTo("SUBJECT_ERASED");
  }

  private String snapshotOfRun(String runId, String column) {
    try (Connection c = TestDatabase.superuserConnection();
        Statement s = c.createStatement();
        ResultSet rs =
            s.executeQuery(
                "SELECT "
                    + column
                    + " FROM assurance.assurance_run WHERE run_id = '"
                    + runId
                    + "'")) {
      rs.next();
      return rs.getString(1);
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  @Test
  void aLegalHoldBlocksErasureCompletelyAndReleasingItAllowsIt() {
    World w = world();
    Ids i = Ids.fresh();
    Seed s = seed(w, i);

    Response hold =
        post(
            w.privacy(),
            AS + "/evidence/" + s.idEvidence() + "/hold",
            Map.of("reason", "litigation"));
    assertThat(hold.status()).as(hold.body()).isEqualTo(200);

    Response blocked = erase(w.privacy(), List.of(i.a3()), false);
    assertThat(blocked.status()).as(blocked.body()).isEqualTo(409);
    assertThat(blocked.map().get("code")).isEqualTo("LEGAL_HOLD");
    // Nothing was partly erased.
    assertThat(occurrences(i.a3(), false)).isPositive();
    assertThat(runBody(w, s)).contains(i.a3()).doesNotContain(ERASED);
    assertThat(api().get(w.privacy(), AS + "/erasures").list()).isEmpty();

    post(
        w.privacy(),
        AS + "/evidence/" + s.idEvidence() + "/hold/release",
        Map.of("reason", "settled"));
    Response ok = erase(w.privacy(), List.of(i.a3()), false);
    assertThat(ok.status()).as(ok.body()).isEqualTo(200);
    assertThat(occurrences(i.a3(), false)).isZero();
  }

  @Test
  void erasureCanAlsoDeleteTheOriginalUploadsThatHoldTheSubject() {
    World w = world();
    Ids i = Ids.fresh();
    Seed s = seed(w, i);

    Response r = erase(w.privacy(), List.of(i.a1(), i.e1()), true);
    assertThat(r.status()).as(r.body()).isEqualTo(200);
    for (String ev : List.of(s.hrEvidence(), s.idEvidence())) {
      assertThat(
              count(
                  "SELECT count(*) FROM assurance.evidence_content WHERE evidence_id = '"
                      + ev
                      + "'"))
          .as("original content of %s", ev)
          .isZero();
      assertThat(
              count(
                  "SELECT count(*) FROM assurance.evidence_deletion WHERE evidence_id = '"
                      + ev
                      + "'"))
          .isOne();
    }
    // Everything the purged evidence held is erased, including the other people in those files.
    for (String id : i.all()) {
      assertThat(occurrences(id, false)).as("%s still present", id).isZero();
    }
    assertThat(runBody(w, s)).doesNotContain(i.a2()).contains(ERASED);
  }

  @Test
  void deletingEvidenceErasesSubjectsThatNoRetainedCopyStillHolds() {
    World w = world();
    Ids i = Ids.fresh();
    Seed s = seed(w, i);

    for (String ev : List.of(s.hrEvidence(), s.idEvidence())) {
      Response p =
          post(
              w.privacy(),
              AS + "/evidence/" + ev + "/purge",
              Map.of("reason", "retention ended", "early", true));
      assertThat(p.status()).as(p.body()).isEqualTo(200);
    }
    for (String id : i.all()) {
      assertThat(occurrences(id, false)).as("%s still present", id).isZero();
    }
    String run = runBody(w, s);
    assertThat(run).doesNotContain(i.a1()).doesNotContain(i.a3()).contains(ERASED);
    assertThat(api().get(w.privacy(), AS + "/erasures").list()).isNotEmpty();
  }

  @Test
  void onlyPrivacyAdministratorsMayEraseAndRequestsAreValidated() {
    World w = world();
    Ids i = Ids.fresh();
    seed(w, i);

    for (String token : List.of(w.analyst(), w.reviewer(), w.admin(), w.auditor())) {
      assertThat(erase(token, List.of(i.a1()), false).status()).isEqualTo(403);
    }
    assertThat(occurrences(i.a1(), false)).isPositive();
    assertThat(api().get(w.analyst(), AS + "/erasures").status()).isEqualTo(403);
    assertThat(api().get(w.auditor(), AS + "/erasures").status()).isEqualTo(200);

    assertThat(erase(w.privacy(), List.of(), false).status()).isEqualTo(400);
    assertThat(erase(w.privacy(), List.of(" "), false).status()).isEqualTo(400);
    List<String> many = new ArrayList<>();
    for (int n = 0; n < 101; n++) {
      many.add("S" + n);
    }
    assertThat(erase(w.privacy(), many, false).status()).isEqualTo(400);
    Map<String, Object> noReason = new LinkedHashMap<>();
    noReason.put("subjects", List.of(i.a1()));
    noReason.put("reason", " ");
    assertThat(post(w.privacy(), AS + "/subjects/erase", noReason).status()).isEqualTo(400);
    assertThat(occurrences(i.a1(), false)).isPositive();
  }

  @Test
  void anotherTenantNamingTheSameIdentifierErasesNothingOfOurs() {
    World a = world();
    World b = world();
    Ids i = Ids.fresh();
    Seed s = seed(a, i);

    Response r = erase(b.privacy(), i.all(), true);
    assertThat(r.status()).as(r.body()).isEqualTo(200);
    assertThat(((Number) r.map().get("subjectsErased")).intValue()).isZero();
    assertThat(((Number) r.map().get("populationRowsRemoved")).intValue()).isZero();
    assertThat(runBody(a, s)).contains(i.a3()).doesNotContain(ERASED);
    assertThat(
            count(
                "SELECT count(*) FROM assurance.evidence_content WHERE evidence_id = '"
                    + s.hrEvidence()
                    + "'"))
        .isOne();
  }

  @Test
  void theVaultAndErasureRecordsCannotBeAlteredByTheApplicationRole() {
    World w = world();
    Ids i = Ids.fresh();
    seed(w, i);
    assertThat(count("SELECT count(*) FROM assurance.subject_vault")).isPositive();
    // The application role has no DELETE on the vault and cannot change an erasure record.
    assertThat(
            count(
                "SELECT count(*) FROM information_schema.role_table_grants WHERE table_schema = 'assurance'"
                    + " AND table_name = 'subject_vault' AND grantee = 'continuum_app'"
                    + " AND privilege_type IN ('DELETE','UPDATE','TRUNCATE')"))
        .isZero();
    assertThat(
            count(
                "SELECT count(*) FROM information_schema.role_table_grants WHERE table_schema = 'assurance'"
                    + " AND table_name IN ('erasure_event','erasure_affected_run') AND grantee = 'continuum_app'"
                    + " AND privilege_type IN ('DELETE','UPDATE','TRUNCATE')"))
        .isZero();
  }
}
