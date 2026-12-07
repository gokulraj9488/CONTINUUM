package com.continuum.assurance;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.demo.EntraStubServer;
import com.continuum.demo.EntraStubServer.Mode;
import com.continuum.demo.EntraStubServer.StubRole;
import com.continuum.demo.EntraStubServer.StubUser;
import com.continuum.platform.actor.ActorType;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi.Response;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * The Entra ID read-only source (AP-3 M4) through the real HTTP API against the in-process Graph
 * stub: configuration, a complete read becoming an ordinary identity snapshot, every failure
 * leaving no snapshot, health and lag, no secret or token anywhere, and tenant isolation.
 */
@ExtendWith(OutputCaptureExtension.class)
class EntraSourceIT extends IntegrationFlowTest {

  static final String SECRET = "synthetic-entra-secret-for-tests-0001";
  static final String DIR = "11111111-1111-1111-1111-111111111111";
  static final String CLIENT = "22222222-2222-2222-2222-222222222222";

  static final EntraStubServer STUB;

  static {
    List<StubUser> users = new ArrayList<>();
    for (int i = 1; i <= 5; i++) {
      users.add(
          new StubUser(
              String.format("00000000-0000-0000-0000-%012d", i),
              "user" + i + "@synthetic.test",
              i != 3,
              "EMP-" + i));
    }
    STUB =
        EntraStubServer.start(
            SECRET,
            users,
            List.of(
                new StubRole(
                    "00000000-0000-0000-0000-000000000900",
                    "Global Administrator",
                    List.of("00000000-0000-0000-0000-000000000001"))),
            2);
  }

  @DynamicPropertySource
  static void entra(DynamicPropertyRegistry r) {
    r.add("continuum.assurance.entra.enabled", () -> "true");
    r.add("continuum.assurance.entra.graph-base-url", STUB::baseUrl);
    r.add("continuum.assurance.entra.login-base-url", STUB::baseUrl);
    r.add("continuum.assurance.entra.max-attempts", () -> "3");
    r.add("continuum.assurance.entra.base-backoff-millis", () -> "1");
    r.add("continuum.assurance.entra.max-retry-after-seconds", () -> "1");
  }

  @AfterAll
  static void stop() {
    STUB.close();
  }

  record World(TenantFixture t, String admin, String analyst, String auditor) {}

  private World world() {
    TenantFixture t = newTenant();
    actor(t, "ana", ActorType.HUMAN, List.of("analyst"), List.of());
    actor(t, "aud", ActorType.HUMAN, List.of("auditor_readonly"), List.of());
    secrets.put("entrasecret", 1, SECRET.getBytes(StandardCharsets.UTF_8));
    return new World(t, t.tokenFor(t.adminSubject()), t.tokenFor("ana"), t.tokenFor("aud"));
  }

  private static final String SRC = "/api/v1/assurance/sources";

  private Response configure(World w) {
    return api()
        .put(
            w.admin(),
            SRC + "/entra-id",
            Map.of("directoryId", DIR, "clientId", CLIENT, "secretRef", "entrasecret"));
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> first(Response r) {
    return ((List<Map<String, Object>>) (List<?>) r.list()).get(0);
  }

  @Test
  void unconfiguredIsReportedAndNothingRuns() {
    STUB.mode(Mode.NORMAL);
    World w = world();
    assertThat(first(api().get(w.analyst(), SRC)).get("health")).isEqualTo("NOT_CONFIGURED");
    Response sync = api().post(w.analyst(), SRC + "/entra-id/sync", Map.of());
    assertThat(sync.status()).isEqualTo(409);
    assertThat(sync.map().get("code")).isEqualTo("SOURCE_NOT_CONFIGURED");
    // Only an administrator configures; an analyst and an auditor may not.
    assertThat(
            api()
                .put(
                    w.analyst(),
                    SRC + "/entra-id",
                    Map.of("directoryId", DIR, "clientId", CLIENT, "secretRef", "entrasecret"))
                .status())
        .isEqualTo(403);
    assertThat(api().post(w.auditor(), SRC + "/entra-id/sync", Map.of()).status()).isEqualTo(403);
    assertThat(api().get(w.auditor(), SRC).status()).isEqualTo(200);
    // A reference the deployment does not hold, or a malformed id, is refused.
    assertThat(
            api()
                .put(
                    w.admin(),
                    SRC + "/entra-id",
                    Map.of("directoryId", DIR, "clientId", CLIENT, "secretRef", "no-such-secret"))
                .status())
        .isEqualTo(400);
    assertThat(
            api()
                .put(
                    w.admin(),
                    SRC + "/entra-id",
                    Map.of("directoryId", "nope", "clientId", CLIENT, "secretRef", "entrasecret"))
                .status())
        .isEqualTo(400);
  }

  @Test
  void aCompleteReadBecomesAnOrdinaryIdentitySnapshotWithProvenance(CapturedOutput log) {
    STUB.mode(Mode.NORMAL);
    World w = world();
    assertThat(configure(w).status()).isEqualTo(200);
    Response sync = api().post(w.analyst(), SRC + "/entra-id/sync", Map.of());
    assertThat(sync.status()).as(sync.body()).isEqualTo(200);
    Map<String, Object> f = sync.map();
    assertThat(f.get("status")).isEqualTo("SUCCEEDED");
    assertThat(f.get("users")).isEqualTo(5);
    assertThat(f.get("snapshotUsable")).isEqualTo(true);
    String snapshotId = (String) f.get("snapshotId");

    Response snap = api().get(w.analyst(), "/api/v1/assurance/snapshots/" + snapshotId);
    assertThat(snap.status()).as(snap.body()).isEqualTo(200);
    assertThat(snap.map().get("kind")).isEqualTo("IDENTITY");
    assertThat(snap.map().get("sourceSystem")).isEqualTo("entra-id");
    assertThat(snap.map().get("rowsAccepted")).isEqualTo(5);

    Map<String, Object> status = first(api().get(w.analyst(), SRC));
    assertThat(status.get("health")).isEqualTo("HEALTHY");
    assertThat(status.get("lastSnapshotId")).isEqualTo(snapshotId);
    assertThat(api().get(w.analyst(), SRC + "/entra-id/fetches").list()).hasSize(1);

    // Neither the secret nor the token appears in any response seen here or in the application log.
    assertThat(sync.body() + snap.body() + log.getAll())
        .doesNotContain(SECRET)
        .doesNotContain(STUB.issuedToken());
  }

  @Test
  void everyFailureLeavesNoSnapshotAndRecoveryClearsTheHealthWarning() {
    World w = world();
    configure(w);
    long before = api().get(w.analyst(), "/api/v1/assurance/snapshots?limit=200").list().size();

    for (Object[] c :
        new Object[][] {
          {Mode.SERVER_ERROR_ON_PAGE_2, "UNAVAILABLE"},
          {Mode.EXPIRED_SECRET, "CREDENTIAL_EXPIRED"},
          {Mode.BAD_SECRET, "AUTH_FAILED"},
          {Mode.FORBIDDEN, "FORBIDDEN"},
          {Mode.EMPTY, "INVALID_DATA"},
          {Mode.UNTRUSTED_LINK, "UNTRUSTED_LINK"},
          {Mode.THROTTLE_ALWAYS, "RATE_LIMITED"}
        }) {
      STUB.mode((Mode) c[0]);
      Response sync = api().post(w.analyst(), SRC + "/entra-id/sync", Map.of());
      assertThat(sync.status()).as(sync.body()).isEqualTo(200);
      assertThat(sync.map().get("status")).as(c[0].toString()).isEqualTo("FAILED");
      assertThat(sync.map().get("failureClass")).as(c[0].toString()).isEqualTo(c[1]);
      assertThat(sync.map().get("snapshotId")).isNull();
      assertThat(sync.body()).doesNotContain(SECRET).doesNotContain(STUB.issuedToken());
    }
    assertThat(api().get(w.analyst(), "/api/v1/assurance/snapshots?limit=200").list())
        .as("no failed or partial read produced a snapshot")
        .hasSize((int) before);
    Map<String, Object> failing = first(api().get(w.analyst(), SRC));
    assertThat(failing.get("health")).isEqualTo("FAILING");
    assertThat(failing.get("consecutiveFailures")).isEqualTo(7);

    STUB.mode(Mode.NORMAL);
    Response ok = api().post(w.analyst(), SRC + "/entra-id/sync", Map.of());
    assertThat(ok.map().get("status")).isEqualTo("SUCCEEDED");
    Map<String, Object> healthy = first(api().get(w.analyst(), SRC));
    assertThat(healthy.get("health")).isEqualTo("HEALTHY");
    assertThat(healthy.get("consecutiveFailures")).isEqualTo(0);
    assertThat(api().get(w.analyst(), SRC + "/entra-id/fetches").list()).hasSize(8);
  }

  @Test
  void aSecretThatIsNoLongerAvailableFailsClosedWithoutAnyRequest() {
    STUB.mode(Mode.NORMAL);
    World w = world();
    configure(w);
    secrets.remove("entrasecret");
    int before = STUB.requestCount();
    Response sync = api().post(w.analyst(), SRC + "/entra-id/sync", Map.of());
    assertThat(sync.map().get("status")).isEqualTo("FAILED");
    assertThat(sync.map().get("failureClass")).isEqualTo("AUTH_FAILED");
    assertThat(STUB.requestCount()).isEqualTo(before);
  }

  @Test
  void anotherTenantSeesNoConfigurationFetchOrSnapshotOfThisOne() {
    STUB.mode(Mode.NORMAL);
    World a = world();
    World b = world();
    configure(a);
    Response sync = api().post(a.analyst(), SRC + "/entra-id/sync", Map.of());
    String snapshotId = (String) sync.map().get("snapshotId");
    assertThat(first(api().get(b.analyst(), SRC)).get("health")).isEqualTo("NOT_CONFIGURED");
    assertThat(api().get(b.analyst(), SRC + "/entra-id/fetches").list()).isEmpty();
    assertThat(api().post(b.analyst(), SRC + "/entra-id/sync", Map.of()).status()).isEqualTo(409);
    assertThat(api().get(b.analyst(), "/api/v1/assurance/snapshots/" + snapshotId).status())
        .isEqualTo(404);
  }
}
