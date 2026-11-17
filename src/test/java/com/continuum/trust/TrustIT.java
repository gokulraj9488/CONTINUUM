package com.continuum.trust;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.secret.EcKeys;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TestDatabase;
import com.continuum.testsupport.TestTokens;
import com.continuum.trust.app.SigningKeys;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Cryptographic trust end to end, on a demonstration sandbox seeded through the real pipeline:
 * records are signed as they are written, verification detects tampering, decision records are
 * captured for approvals and outcomes and replay re-checks them, and key rotation and revocation
 * behave as documented.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class TrustIT extends IntegrationFlowTest {

  @DynamicPropertySource
  static void demo(DynamicPropertyRegistry r) {
    r.add("continuum.demo.enabled", () -> "true");
    r.add("continuum.demo.provisioner.url", TestDatabase::jdbcUrl);
    r.add("continuum.demo.provisioner.username", () -> "continuum_provisioner");
    r.add("continuum.demo.provisioner.password", () -> TestDatabase.PROVISIONER_PASSWORD);
  }

  @Autowired SigningKeys keys;

  static Map<String, Object> sandbox;
  static String firstKid;

  private Map<String, Object> newSandbox() {
    secrets.put("demo-signing", 1, TestTokens.privateKeyPkcs8());
    clock.useSystemTime();
    var r = api().post(null, "/api/v1/demo/sandboxes", Map.of());
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    drain();
    return r.map();
  }

  /**
   * The approver decides the sandbox's pending approval (the critical action awaiting approval).
   */
  private void approvePending(Map<String, Object> s) throws Exception {
    @SuppressWarnings("unchecked")
    String actorId = (String) ((List<Map<String, Object>>) s.get("personas")).get(0).get("actorId");
    String requestId;
    try (Connection c = TestDatabase.superuserConnection();
        Statement st = c.createStatement()) {
      var rs =
          st.executeQuery(
              "SELECT r.request_id FROM investigation.approval_request r WHERE r.tenant_id ="
                  + " (SELECT tenant_id FROM platform.actor WHERE id = '"
                  + actorId
                  + "') AND NOT EXISTS (SELECT 1 FROM investigation.approval a"
                  + " WHERE a.tenant_id = r.tenant_id AND a.request_id = r.request_id)"
                  + " ORDER BY r.requested_at DESC LIMIT 1");
      assertThat(rs.next()).as("a pending approval request of this sandbox").isTrue();
      requestId = rs.getString(1);
    }
    String approver = token(s, "approver");
    var req = api().get(approver, "/api/v1/investigations/approval-requests/" + requestId);
    assertThat(req.status()).as(req.body()).isEqualTo(200);
    var decided =
        api()
            .post(
                approver,
                "/api/v1/investigations/approval-requests/" + requestId + "/decision",
                Map.of(
                    "decision",
                    "APPROVED",
                    "justification",
                    "Reviewed the decision package",
                    "packageHash",
                    req.map().get("packageHash")));
    assertThat(decided.status()).as(decided.body()).isEqualTo(200);
    drain();
  }

  private String token(Map<String, Object> s, String persona) {
    var r =
        api()
            .post(
                null,
                "/api/v1/demo/sandboxes/" + s.get("sandboxId") + "/token",
                Map.of("secret", s.get("secret"), "persona", persona));
    assertThat(r.status()).as(r.body()).isEqualTo(200);
    return (String) r.map().get("token");
  }

  private Map<String, Object> verify(String token, String type, String id) {
    var r = api().post(token, "/api/v1/trust/verify", Map.of("recordType", type, "recordId", id));
    assertThat(r.status()).as(r.body()).isEqualTo(200);
    return r.map();
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> decisionOfType(String token, String type) {
    var r = api().get(token, "/api/v1/trust/decisions?type=" + type);
    assertThat(r.status()).as(r.body()).isEqualTo(200);
    List<Map<String, Object>> list = r.list();
    assertThat(list).as("decision records of type " + type).isNotEmpty();
    return list.get(0);
  }

  @Test
  @Order(1)
  @SuppressWarnings("unchecked")
  void recordsAreSignedAsTheyAreWrittenAndVerify() throws Exception {
    sandbox = newSandbox();
    approvePending(sandbox);
    String auditor = token(sandbox, "auditor");
    var summary = api().get(auditor, "/api/v1/trust/summary");
    assertThat(summary.status()).as(summary.body()).isEqualTo(200);
    Map<String, Object> signed = (Map<String, Object>) summary.map().get("signedRecords");
    assertThat(signed)
        .containsKeys(
            "investigation.approval",
            "investigation.outcome",
            "investigation.claim",
            "investigation.verification_result",
            "trust.decision_record");
    var sigs =
        api().get(auditor, "/api/v1/trust/signatures?recordType=investigation.approval").list();
    assertThat(sigs).isNotEmpty();
    Map<String, Object> sig = sigs.get(0);
    firstKid = (String) sig.get("kid");
    var v = verify(auditor, "investigation.approval", (String) sig.get("recordId"));
    assertThat(v.get("status")).isEqualTo("VALID");
    assertThat(v.get("signatureValid")).isEqualTo(true);
    assertThat((String) v.get("meaning")).contains("does not show that the record is correct");
    // Public keys are published without authentication.
    var publicKeys = api().get(null, "/api/v1/trust/public-keys");
    assertThat(publicKeys.status()).isEqualTo(200);
    assertThat(publicKeys.body()).contains(firstKid).contains("BEGIN PUBLIC KEY");
  }

  @Test
  @Order(2)
  @SuppressWarnings("unchecked")
  void decisionRecordsAreCapturedWithTheirProvenanceAndReplayIntact() {
    String analyst = token(sandbox, "analyst");
    Map<String, Object> approval = decisionOfType(analyst, "APPROVAL_DECISION");
    assertThat(approval.get("disposition")).isNotNull();
    assertThat((List<Object>) approval.get("rules")).isNotEmpty();
    assertThat(((Map<String, Object>) approval.get("context")).get("approverSawRequestedPackage"))
        .isEqualTo(true);
    Map<String, Object> outcome = decisionOfType(analyst, "INVESTIGATION_OUTCOME");
    assertThat(outcome.get("decisionType")).isEqualTo("INVESTIGATION_OUTCOME");

    var one = api().get(analyst, "/api/v1/trust/decisions/" + approval.get("decisionId"));
    assertThat(one.status()).isEqualTo(200);
    assertThat(((Map<String, Object>) one.map().get("signature")).get("status")).isEqualTo("VALID");

    var replay =
        api()
            .post(
                analyst,
                "/api/v1/trust/decisions/" + approval.get("decisionId") + "/replay",
                Map.of());
    assertThat(replay.status()).as(replay.body()).isEqualTo(200);
    assertThat(replay.map().get("verdict")).as(replay.body()).isEqualTo("INTACT");
    List<Map<String, Object>> checks = (List<Map<String, Object>>) replay.map().get("checks");
    assertThat(checks)
        .extracting(c -> c.get("check"))
        .contains("decision snapshot fingerprint", "decision record signature");
    assertThat(checks).anySatisfy(c -> assertThat((String) c.get("check")).contains("re-run"));
    assertThat((String) replay.map().get("statement")).contains("did not ask an AI model again");
  }

  @Test
  @Order(3)
  @SuppressWarnings("unchecked")
  void tamperingIsDetectedAndReplayReportsTheDecisionAltered() throws Exception {
    String auditor = token(sandbox, "auditor");
    Map<String, Object> approval = decisionOfType(auditor, "APPROVAL_DECISION");
    String approvalId = (String) approval.get("subjectId");
    // Someone with database superuser rights rewrites the approval, bypassing the append-only
    // trigger.
    try (Connection c = TestDatabase.superuserConnection();
        Statement s = c.createStatement()) {
      s.execute("SET session_replication_role = replica");
      s.executeUpdate(
          "UPDATE investigation.approval SET justification = 'rewritten afterwards' WHERE approval_id = '"
              + approvalId
              + "'");
    }
    var v = verify(auditor, "investigation.approval", approvalId);
    assertThat(v.get("status")).isEqualTo("TAMPERED");
    assertThat(v.get("signatureValid")).isEqualTo(true);
    assertThat(v.get("digestMatches")).isEqualTo(false);
    var replay =
        api()
            .post(
                auditor,
                "/api/v1/trust/decisions/" + approval.get("decisionId") + "/replay",
                Map.of());
    assertThat(replay.map().get("verdict")).isEqualTo("ALTERED");
    // A forged signature byte is detected too.
    var sigs = api().get(auditor, "/api/v1/trust/signatures?recordType=investigation.claim").list();
    String claimId = (String) sigs.get(0).get("recordId");
    try (Connection c = TestDatabase.superuserConnection();
        Statement s = c.createStatement()) {
      s.execute("SET session_replication_role = replica");
      s.executeUpdate(
          "UPDATE trust.signature SET signature = set_byte(signature, 10, (get_byte(signature, 10) + 1) % 256)"
              + " WHERE record_type = 'investigation.claim' AND record_id = '"
              + claimId
              + "'");
    }
    assertThat(verify(auditor, "investigation.claim", claimId).get("status"))
        .isEqualTo("SIGNATURE_INVALID");
  }

  @Test
  @Order(4)
  void rotationKeepsOldSignaturesValidAndSignsNewRecordsWithTheNewKey() {
    secrets.put("trustsigning", 2, EcKeys.generate().getPrivate().getEncoded());
    keys.register();
    String newKid = keys.active().orElseThrow().kid();
    assertThat(newKid).isNotEqualTo(firstKid);
    assertThat(keys.keys())
        .anySatisfy(
            k -> {
              assertThat(k.kid()).isEqualTo(firstKid);
              assertThat(k.status()).isEqualTo("RETIRED");
            });
    // An old record still verifies with its retired key.
    String auditor = token(sandbox, "auditor");
    var old =
        api().get(auditor, "/api/v1/trust/signatures?recordType=investigation.outcome").list();
    var v = verify(auditor, "investigation.outcome", (String) old.get(0).get("recordId"));
    assertThat(v.get("status")).isEqualTo("VALID");
    assertThat(v.get("keyStatus")).isEqualTo("RETIRED");
    // New records are signed with the new key.
    Map<String, Object> second = newSandbox();
    var fresh =
        api()
            .get(
                token(second, "auditor"),
                "/api/v1/trust/signatures?recordType=investigation.approval")
            .list();
    assertThat(fresh).allSatisfy(s -> assertThat(s.get("kid")).isEqualTo(newKid));
  }

  @Test
  @Order(5)
  void aCompromisedKeysSignaturesAreNotTrusted() {
    keys.revoke(firstKid, "COMPROMISED", "test");
    String auditor = token(sandbox, "auditor");
    var old =
        api().get(auditor, "/api/v1/trust/signatures?recordType=investigation.outcome").list();
    var v = verify(auditor, "investigation.outcome", (String) old.get(0).get("recordId"));
    assertThat(v.get("status")).isEqualTo("KEY_COMPROMISED");
    // Another organisation cannot see or verify this sandbox's records.
    Map<String, Object> other = newSandbox();
    var foreign =
        verify(
            token(other, "auditor"), "investigation.outcome", (String) old.get(0).get("recordId"));
    assertThat(foreign.get("status")).isEqualTo("RECORD_MISSING");
  }
}
