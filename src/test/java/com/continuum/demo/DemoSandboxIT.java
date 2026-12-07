package com.continuum.demo;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TestDatabase;
import com.continuum.testsupport.TestTokens;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The self-service demonstration (docs/DEMO_GUIDE.md), through the real HTTP API as a visitor's
 * console uses it: a sandbox is created anonymously and seeded with the signature scenario through
 * the real services; its secret buys tokens for its predefined personas only; sandboxes are
 * isolated from each other like any tenants; roles and separation of duty apply unchanged; the
 * synthetic identity provider can be operated only by people of the sandbox it belongs to.
 */
class DemoSandboxIT extends IntegrationFlowTest {

  @DynamicPropertySource
  static void demo(DynamicPropertyRegistry r) {
    r.add("continuum.demo.enabled", () -> "true");
    r.add("continuum.demo.provisioner.url", TestDatabase::jdbcUrl);
    r.add("continuum.demo.provisioner.username", () -> "continuum_provisioner");
    r.add("continuum.demo.provisioner.password", () -> TestDatabase.PROVISIONER_PASSWORD);
  }

  @BeforeEach
  void signingKey() {
    secrets.put("demo-signing", 1, TestTokens.privateKeyPkcs8());
    clock.useSystemTime();
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> sandbox() {
    var r = api().post(null, "/api/v1/demo/sandboxes", Map.of());
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    return r.map();
  }

  private String token(Map<String, Object> sandbox, String persona) {
    var r =
        api()
            .post(
                null,
                "/api/v1/demo/sandboxes/" + sandbox.get("sandboxId") + "/token",
                Map.of("secret", sandbox.get("secret"), "persona", persona));
    assertThat(r.status()).as(r.body()).isEqualTo(200);
    return (String) r.map().get("token");
  }

  @Test
  @SuppressWarnings("unchecked")
  void aVisitorGetsASeededSandboxWithPredefinedPersonasOnly() {
    Map<String, Object> s = sandbox();
    List<Map<String, Object>> personas = (List<Map<String, Object>>) s.get("personas");
    assertThat(personas)
        .extracting(p -> p.get("key"))
        .containsExactly(
            "analyst",
            "iam",
            "verifier",
            "approver",
            "riskacceptor",
            "auditor",
            "admin",
            "lead",
            "dual");
    assertThat(personas).allSatisfy(p -> assertThat(p).doesNotContainKey("token"));
    assertThat((String) s.get("secret")).hasSizeGreaterThan(40);

    String analyst = token(s, "analyst");
    // The scenario was built by the real pipeline: findings from the rule engine, two
    // investigations (one closed after a failed and a successful verification, one waiting).
    var findings =
        api().get(analyst, "/api/v1/intelligence/findings?ruleKey=R-ACCESS-001&limit=50");
    assertThat(findings.status()).isEqualTo(200);
    assertThat(findings.list()).hasSizeGreaterThanOrEqualTo(4);
    var investigations = api().get(analyst, "/api/v1/investigations?limit=50").list();
    assertThat(investigations).extracting(i -> i.get("state")).contains("CLOSED");
    // Two from the signature scenario, one opened from the assurance finding.
    assertThat(investigations).hasSize(3);

    // AP-2: the AI-generated review that claims PASSED was independently tested; the leaver's
    // privileged account is found, the verdict is UNSUPPORTED and awaits a human decision.
    var runs = api().get(analyst, "/api/v1/assurance/runs?limit=10").list();
    assertThat(runs).hasSize(2);
    String runId = null;
    String uarRunId = null;
    for (var r : runs) {
      assertThat(r.get("verdict")).isEqualTo("UNSUPPORTED");
      assertThat(r.get("reviewState")).isEqualTo("UNREVIEWED");
      String body = api().get(analyst, "/api/v1/assurance/runs/" + r.get("runId")).body();
      if (body.contains("AR-06")) {
        uarRunId = (String) r.get("runId");
        // The recertification defects planted in the synthetic campaign are found from the data.
        assertThat(body).contains("AR-03", "AR-04", "AR-05", "AR-06", "arivera");
      } else {
        runId = (String) r.get("runId");
        assertThat(body).contains("arivera");
      }
    }
    assertThat(runId).isNotNull();
    assertThat(uarRunId).isNotNull();

    // The human decision: the approver (not the submitter) rejects, the decision is stored, and
    // the replay of the preserved run reproduces the same result.
    String approver = token(s, "approver");
    var review =
        api()
            .post(
                approver,
                "/api/v1/assurance/runs/" + runId + "/reviews",
                Map.of("disposition", "REJECT", "reason", "A leaver holds privileged access"));
    assertThat(review.status()).as(review.body()).isEqualTo(201);
    assertThat(review.map().get("verdictReviewed")).isEqualTo("UNSUPPORTED");
    assertThat(api().get(analyst, "/api/v1/assurance/runs/" + runId).map().get("run"))
        .extracting("reviewState")
        .isEqualTo("REJECT");
    var replay = api().post(analyst, "/api/v1/assurance/runs/" + runId + "/replay", Map.of());
    assertThat(replay.status()).as(replay.body()).isEqualTo(200);
    assertThat(replay.body()).contains("EQUIVALENT");

    // The controlled organisational change: HR republishes, every earlier run is stale for a stated
    // reason, and a person-started reassessment keeps the original run and the signed decision.
    assertThat(api().get(analyst, "/api/v1/assurance/runs/" + uarRunId + "/staleness").body())
        .contains("\"CURRENT\"");
    var change = api().post(analyst, "/api/v1/demo/org-change", Map.of());
    assertThat(change.status()).as(change.body()).isEqualTo(200);
    var stale = api().get(analyst, "/api/v1/assurance/runs/" + uarRunId + "/staleness");
    assertThat(stale.body()).contains("\"STALE\"").contains("NEWER_SNAPSHOT");
    var again =
        api()
            .post(
                analyst,
                "/api/v1/assurance/runs/" + uarRunId + "/reassess",
                Map.of("reason", "HR reported a further leaver"));
    assertThat(again.status()).as(again.body()).isEqualTo(201);
    assertThat(api().get(analyst, "/api/v1/assurance/runs/" + uarRunId).body())
        .contains("UNSUPPORTED");
    assertThat(api().get(analyst, "/api/v1/assurance/runs/" + uarRunId + "/reassessments").list())
        .hasSize(1);
    // Only a person who may import populations can publish: the auditor cannot.
    assertThat(api().post(token(s, "auditor"), "/api/v1/demo/org-change", Map.of()).status())
        .isIn(401, 403);

    // The secret buys a token only for a predefined person; a wrong secret is "not found".
    String id = (String) s.get("sandboxId");
    assertThat(
            api()
                .post(
                    null,
                    "/api/v1/demo/sandboxes/" + id + "/token",
                    Map.of("secret", "wrong", "persona", "analyst"))
                .status())
        .isEqualTo(404);
    assertThat(
            api()
                .post(
                    null,
                    "/api/v1/demo/sandboxes/" + id + "/token",
                    Map.of("secret", s.get("secret"), "persona", "superuser"))
                .status())
        .isEqualTo(404);
  }

  @Test
  void twoSandboxesAreIsolatedAndRolesStillApply() {
    Map<String, Object> a = sandbox();
    Map<String, Object> b = sandbox();
    String analystA = token(a, "analyst");
    String analystB = token(b, "analyst");
    String someInvestigationOfB =
        (String)
            api()
                .get(analystB, "/api/v1/investigations?limit=1")
                .list()
                .get(0)
                .get("investigationId");
    assertThat(api().get(analystA, "/api/v1/investigations/" + someInvestigationOfB).status())
        .isEqualTo(404);
    // A's secret does not open B.
    assertThat(
            api()
                .post(
                    null,
                    "/api/v1/demo/sandboxes/" + b.get("sandboxId") + "/token",
                    Map.of("secret", a.get("secret"), "persona", "analyst"))
                .status())
        .isEqualTo(404);
    // Roles are those of the persona: the auditor reads and cannot write.
    String auditorA = token(a, "auditor");
    assertThat(api().get(auditorA, "/api/v1/investigations?limit=1").status()).isEqualTo(200);
    String inv =
        (String)
            api()
                .get(auditorA, "/api/v1/investigations?limit=1")
                .list()
                .get(0)
                .get("investigationId");
    assertThat(api().post(auditorA, "/api/v1/investigations/" + inv + "/start", Map.of()).status())
        .isEqualTo(403);
  }

  @Test
  void onlyPeopleOfASandboxOperateItsIdentityProvider() {
    Map<String, Object> a = sandbox();
    Map<String, Object> b = sandbox();
    assertThat(api().get(null, "/api/v1/demo/idp/accounts").status()).isEqualTo(401);
    String iamA = token(a, "iam");
    String iamB = token(b, "iam");
    assertThat(api().post(iamA, "/api/v1/demo/idp/accounts/acct-alex/disable", Map.of()).status())
        .isEqualTo(200);
    assertThat(enabled(iamA, "acct-alex")).isFalse();
    assertThat(enabled(iamB, "acct-alex")).as("the other sandbox is untouched").isTrue();
    assertThat(api().post(iamA, "/api/v1/demo/idp/accounts/no-such/disable", Map.of()).status())
        .isEqualTo(404);
    // A token of an ordinary (non-sandbox) tenant cannot reach any demonstration identity provider.
    var other = newTenant();
    assertThat(
            api().get(other.tokenFor(other.adminSubject()), "/api/v1/demo/idp/accounts").status())
        .isEqualTo(404);
  }

  private boolean enabled(String token, String ref) {
    return api().get(token, "/api/v1/demo/idp/accounts").list().stream()
        .filter(r -> ref.equals(r.get("accountRef")))
        .map(r -> (Boolean) r.get("enabled"))
        .findFirst()
        .orElseThrow();
  }
}
