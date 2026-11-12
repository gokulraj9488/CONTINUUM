package com.continuum.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.memory.app.MemoryQueryService.Mode;
import com.continuum.platform.actor.CommandContext;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi.Response;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

/**
 * Many events from many threads, in arbitrary arrival order: everything is accepted exactly once,
 * every event is normalised with the expected facts, and the final state of each person depends on
 * the events' valid times, never on the order they arrived.
 */
class ConcurrentIngestionIT extends IntegrationFlowTest {

  private static final Instant DAY0 = Instant.parse("2026-02-01T00:00:00Z");
  private static final Instant DAY10 = Instant.parse("2026-02-11T00:00:00Z");

  @Test
  void concurrentDistinctEventsAreAllAcceptedAndNormalisedExactlyOnce() throws Exception {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    int n = 80;
    ExecutorService pool = Executors.newFixedThreadPool(8);
    List<Future<Response>> futures = new ArrayList<>();
    for (int i = 0; i < n; i++) {
      String body =
          envelope(
              hris,
              "person.employment.started",
              "c-" + i,
              DAY0,
              of(
                  "personRef",
                  "E" + i,
                  "effectiveAt",
                  DAY0.toString(),
                  "displayName",
                  "P " + i,
                  "email",
                  "p" + i + "@example.test"));
      Callable<Response> call = () -> send(hris, body);
      futures.add(pool.submit(call));
    }
    List<UUID> ids = new ArrayList<>();
    for (Future<Response> f : futures) {
      Response r = f.get();
      assertThat(r.status()).isEqualTo(202);
      ids.add(eventIdOf(r));
    }
    pool.shutdown();
    assertThat(ids).doesNotHaveDuplicates();
    drain();
    CommandContext admin = admin(t);
    for (UUID id : ids) {
      var status = integration.status(admin, id);
      assertThat(status.status()).isEqualTo("NORMALISED");
      assertThat(status.factIds()).as("source id, status, start, name and email").hasSize(5);
    }
    assertThat(
            superuser()
                .sql("select count(*) from integration.event_fact_link where tenant_id = :t")
                .param("t", t.id())
                .query(Long.class)
                .single())
        .isEqualTo(5L * n);
    assertThat(
            superuser()
                .sql(
                    "select count(*) from platform.outbox where tenant_id = :t and status = 'DEAD'")
                .param("t", t.id())
                .query(Long.class)
                .single())
        .isZero();
  }

  @Test
  void eventsForTheSamePersonArrivingInAnyOrderConvergeOnTheSameHistory() throws Exception {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    int people = 24;
    List<Callable<Response>> calls = new ArrayList<>();
    for (int i = 0; i < people; i++) {
      String ref = "O" + i;
      calls.add(
          () ->
              send(
                  hris,
                  envelope(
                      hris,
                      "person.employment.started",
                      "s-" + ref,
                      DAY0,
                      of("personRef", ref, "effectiveAt", DAY0.toString()))));
      calls.add(
          () ->
              send(
                  hris,
                  envelope(
                      hris,
                      "person.employment.terminated",
                      "t-" + ref,
                      DAY10,
                      of("personRef", ref, "effectiveAt", DAY10.toString()))));
    }
    Collections.shuffle(calls, new Random(7));
    ExecutorService pool = Executors.newFixedThreadPool(8);
    for (Future<Response> f : pool.invokeAll(calls)) {
      assertThat(f.get().status()).isEqualTo(202);
    }
    pool.shutdown();
    drain();

    CommandContext admin = admin(t);
    var persons =
        superuser()
            .sql(
                "select distinct subject_entity_id from memory.fact where tenant_id = :t and predicate = 'employment_status'")
            .param("t", t.id())
            .query(UUID.class)
            .list();
    assertThat(persons).hasSize(people);
    for (UUID person : persons) {
      var during =
          queries.query(
              admin, person, Mode.WORLD_AT, Instant.parse("2026-02-05T00:00:00Z"), null, false);
      var after =
          queries.query(
              admin, person, Mode.WORLD_AT, Instant.parse("2026-02-12T00:00:00Z"), null, false);
      assertThat(entry(during, "employment_status").effective().valueJson()).contains("ACTIVE");
      assertThat(entry(after, "employment_status").effective().valueJson()).contains("TERMINATED");
    }
  }
}
