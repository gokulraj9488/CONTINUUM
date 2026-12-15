package com.continuum.assurance;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.assurance.app.SnapshotSourceScheduler;
import com.continuum.demo.EntraStubServer;
import com.continuum.demo.EntraStubServer.Mode;
import com.continuum.demo.EntraStubServer.StubRole;
import com.continuum.demo.EntraStubServer.StubUser;
import com.continuum.platform.actor.ActorType;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi.Response;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Scheduled Entra synchronisation (AP3-R5c, ADR-032): the scheduler visits every active tenant,
 * each in its own tenant context; a tenant syncs only when its own schedule says so; a failure
 * records a failure and no snapshot, is retried with back-off, and never stops another tenant;
 * every fetch says whether it was scheduled or manual. Driven by calling the scheduler's pass
 * directly with a movable clock (the background thread is off in tests).
 */
class ScheduledEntraSyncIT extends IntegrationFlowTest {

  static final String SECRET = "synthetic-entra-secret-for-tests-0002";
  static final String DIR = "11111111-1111-1111-1111-111111111111";
  static final String CLIENT = "22222222-2222-2222-2222-222222222222";
  static final String SRC = "/api/v1/assurance/sources";

  static final EntraStubServer STUB;

  static {
    List<StubUser> users = new ArrayList<>();
    for (int i = 1; i <= 4; i++) {
      users.add(
          new StubUser(
              String.format("00000000-0000-0000-0000-%012d", i),
              "user" + i + "@synthetic.test",
              true,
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
    r.add("continuum.assurance.entra.max-attempts", () -> "2");
    r.add("continuum.assurance.entra.base-backoff-millis", () -> "1");
    r.add("continuum.assurance.entra.max-retry-after-seconds", () -> "1");
  }

  @AfterAll
  static void stop() {
    STUB.close();
  }

  @AfterEach
  void realTime() {
    clock.set(Instant.now());
    STUB.mode(Mode.NORMAL);
  }

  @Autowired SnapshotSourceScheduler scheduler;

  record World(TenantFixture t, String admin, String analyst) {}

  private World world(boolean configured) {
    TenantFixture t = newTenant();
    actor(t, "ana", ActorType.HUMAN, List.of("analyst"), List.of());
    secrets.put("entrasecret", 1, SECRET.getBytes(StandardCharsets.UTF_8));
    World w = new World(t, t.tokenFor(t.adminSubject()), t.tokenFor("ana"));
    if (configured) {
      Response r =
          api()
              .put(
                  w.admin(),
                  SRC + "/entra-id",
                  Map.of("directoryId", DIR, "clientId", CLIENT, "secretRef", "entrasecret"));
      assertThat(r.status()).as(r.body()).isEqualTo(200);
    }
    return w;
  }

  private Response schedule(World w, String token, int hours) {
    return api().put(token, SRC + "/entra-id/schedule", Map.of("intervalHours", hours));
  }

  private List<Map<String, Object>> fetches(World w) {
    return api().get(w.analyst(), SRC + "/entra-id/fetches").list();
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> status(World w) {
    return ((List<Map<String, Object>>) (List<?>) api().get(w.analyst(), SRC).list()).get(0);
  }

  @Test
  void aScheduleIsOffUntilAnAdministratorSetsOne() {
    World w = world(true);
    assertThat(status(w).get("scheduleState")).isEqualTo("OFF");
    scheduler.runCycle();
    assertThat(fetches(w)).as("nothing ran without a schedule").isEmpty();
  }

  @Test
  void onlyAnAdministratorSchedulesAndOnlyAValidIntervalOnAConfiguredSource() {
    World w = world(true);
    assertThat(schedule(w, w.analyst(), 6).status()).isEqualTo(403);
    assertThat(schedule(w, w.admin(), 5).status()).isEqualTo(400);
    Response ok = schedule(w, w.admin(), 6);
    assertThat(ok.status()).as(ok.body()).isEqualTo(200);
    assertThat(ok.map().get("scheduleIntervalHours")).isEqualTo(6);
    World bare = world(false);
    Response refused = schedule(bare, bare.admin(), 6);
    assertThat(refused.status()).isEqualTo(409);
    assertThat(refused.map().get("code")).isEqualTo("SOURCE_NOT_CONFIGURED");
  }

  @Test
  void aDueTenantSyncsAsTheSystemActorAndWaitsForItsInterval() {
    World w = world(true);
    World other = world(true); // configured, but no schedule: must not be touched
    assertThat(schedule(w, w.admin(), 6).status()).isEqualTo(200);

    scheduler.runCycle();
    var first = fetches(w);
    assertThat(first).hasSize(1);
    assertThat(first.get(0).get("status")).isEqualTo("SUCCEEDED");
    assertThat(first.get(0).get("triggerKind")).isEqualTo("SCHEDULED");
    assertThat(first.get(0).get("snapshotId")).isNotNull();
    assertThat(fetches(other)).as("another tenant's schedule is its own").isEmpty();

    scheduler.runCycle();
    assertThat(fetches(w)).as("not due again within the interval").hasSize(1);
    assertThat(status(w).get("scheduleState")).isEqualTo("WAITING");

    clock.set(Instant.now().plus(Duration.ofHours(6)).plusSeconds(60));
    scheduler.runCycle();
    assertThat(fetches(w)).hasSize(2);

    // A person may still sync by hand; the history tells the two apart.
    Response manual = api().post(w.analyst(), SRC + "/entra-id/sync", Map.of());
    assertThat(manual.status()).isEqualTo(200);
    assertThat(manual.map().get("triggerKind")).isEqualTo("MANUAL");
  }

  @Test
  void aFailureLeavesNoSnapshotIsRetriedWithBackOffAndNeverStopsAnotherTenant() {
    World failing = world(true);
    World healthy = world(true);
    assertThat(schedule(failing, failing.admin(), 24).status()).isEqualTo(200);
    assertThat(schedule(healthy, healthy.admin(), 24).status()).isEqualTo(200);

    STUB.mode(Mode.SERVER_ERROR_ON_PAGE_2);
    scheduler.runCycle();
    var bad = fetches(failing);
    assertThat(bad).hasSize(1);
    assertThat(bad.get(0).get("status")).isEqualTo("FAILED");
    assertThat(bad.get(0).get("snapshotId")).isNull();
    assertThat(bad.get(0).get("triggerKind")).isEqualTo("SCHEDULED");
    // The other tenant was visited in the same pass and recorded its own result (also a failure
    // here).
    assertThat(fetches(healthy)).hasSize(1);

    // Retried sooner than the interval, but not in a tight loop.
    scheduler.runCycle();
    assertThat(fetches(failing)).as("inside the 15 minute back-off").hasSize(1);
    STUB.mode(Mode.NORMAL);
    clock.set(Instant.now().plus(Duration.ofMinutes(16)));
    scheduler.runCycle();
    var after = fetches(failing);
    assertThat(after).hasSize(2);
    assertThat(after.get(0).get("status")).isEqualTo("SUCCEEDED");
    assertThat(status(failing).get("health")).isEqualTo("HEALTHY");
  }

  @Test
  void repeatedFailuresPauseTheScheduleUntilItIsSavedAgain() {
    World w = world(true);
    assertThat(schedule(w, w.admin(), 1).status()).isEqualTo(200);
    STUB.mode(Mode.SERVER_ERROR_ON_PAGE_2);
    Instant t = Instant.now();
    for (int i = 0; i < 5; i++) {
      clock.set(t);
      scheduler.runCycle();
      t = t.plus(Duration.ofHours(2));
    }
    assertThat(fetches(w)).hasSize(5);
    clock.set(t);
    scheduler.runCycle();
    assertThat(fetches(w)).as("paused after five failures in a row").hasSize(5);
    assertThat(status(w).get("scheduleState")).isEqualTo("PAUSED");

    // Saving the schedule again resumes it.
    STUB.mode(Mode.NORMAL);
    clock.set(t.plusSeconds(60));
    assertThat(schedule(w, w.admin(), 1).status()).isEqualTo(200);
    clock.set(t.plus(Duration.ofHours(2)));
    scheduler.runCycle();
    assertThat(fetches(w)).hasSize(6);
    assertThat(fetches(w).get(0).get("status")).isEqualTo("SUCCEEDED");
  }
}
