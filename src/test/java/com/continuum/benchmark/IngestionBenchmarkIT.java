package com.continuum.benchmark;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.intelligence.app.RuleService;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi.Response;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * NFR-06 ingestion benchmark (WP9). NOT part of the normal build: run with {@code -Pbenchmark}.
 *
 * <p>100,000 events a day per tenant is an INGESTION RATE (about 1.16 events a second per tenant).
 * This harness measures what the system actually does with a stream of synthetic events pushed
 * through the real HTTP endpoint and the real outbox worker, and reports measured events per
 * second, facts per event, database growth, latency, outbox lag and failure counts. It never
 * assumes one event is one fact.
 *
 * <p>The event mix is a synthetic ASSUMPTION (stated in the report). It is not a measurement of any
 * real organisation. This benchmark does not test five-year query performance; that is a
 * pilot-readiness item.
 *
 * <pre>
 *   mvn verify -Pbenchmark -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false -Dit.test=IngestionBenchmarkIT \
 *       -Dbench.phases=steady,burst -Dbench.tenants=10 -Dbench.steadySeconds=600 -Dbench.burstEvents=20000
 * </pre>
 */
@Tag("benchmark")
class IngestionBenchmarkIT extends IntegrationFlowTest {

  private static int intProp(String n, int d) {
    return Integer.getInteger(n, d);
  }

  private static String strProp(String n, String d) {
    return System.getProperty(n, d);
  }

  @Autowired RuleService rules;
  @Autowired com.continuum.intelligence.app.ReplayService replayService;

  private final StringBuilder report = new StringBuilder();

  private void say(String line) {
    System.out.println(line);
    report.append(line).append('\n');
  }

  /** Everything one benchmark tenant needs. */
  private static final class Bench {
    final TenantFixture tenant;
    final Src hris;
    final Src idp;
    final List<String> persons = new ArrayList<>();
    final List<String> accounts = new ArrayList<>();
    final List<String> active = new ArrayList<>();
    final AtomicInteger seq = new AtomicInteger();

    Bench(TenantFixture tenant, Src hris, Src idp) {
      this.tenant = tenant;
      this.hris = hris;
      this.idp = idp;
    }
  }

  private Bench newBench(int index) {
    TenantFixture t = newTenant();
    rules.installBuiltIns(admin(t));
    Src hris = registerSource(t, "hris", "HRIS");
    Src idp = registerSource(t, "idp", "IDP");
    return new Bench(t, hris, idp);
  }

  // ---------------------------------------------------------------- event generation
  // (deterministic)

  private static String time() {
    return Instant.now().toString();
  }

  private String hire(Bench b, SplittableRandom rnd, List<String> out) {
    int n = b.seq.incrementAndGet();
    String ref = "E" + n;
    String acct = "A" + n;
    String now = time();
    out.add(
        envelope(
            b.hris,
            "person.employment.started",
            "h-" + n,
            Instant.parse(now),
            of(
                "personRef",
                ref,
                "effectiveAt",
                now,
                "displayName",
                "Person " + n,
                "email",
                "p" + n + "@example.test")));
    out.add(
        envelope(
            b.idp,
            "identity.account.created",
            "a-" + n,
            Instant.parse(now),
            of(
                "accountRef",
                acct,
                "accountIdentifier",
                "user" + n,
                "effectiveAt",
                now,
                "enabled",
                true,
                "privileged",
                rnd.nextInt(20) == 0,
                "employeeId",
                ref)));
    out.add(
        envelope(
            b.idp,
            "identity.account.entitlement_changed",
            "g-" + n,
            Instant.parse(now),
            of(
                "accountRef",
                acct,
                "assetRef",
                "asset-" + rnd.nextInt(20),
                "granted",
                true,
                "effectiveAt",
                now)));
    b.persons.add(ref);
    b.accounts.add(acct);
    b.active.add(ref);
    return ref;
  }

  /** The next event of the steady mix. Returns the list of envelopes to send in order. */
  private List<String> nextEvents(Bench b, SplittableRandom rnd) {
    List<String> out = new ArrayList<>();
    int n = b.seq.incrementAndGet();
    int pick = rnd.nextInt(100);
    String now = time();
    Instant at = Instant.parse(now);
    if (b.persons.isEmpty() || pick < 6) {
      hire(b, rnd, out);
    } else if (pick < 46) {
      String acct = b.accounts.get(rnd.nextInt(b.accounts.size()));
      out.add(
          envelope(
              b.idp,
              "identity.account.state_changed",
              "s-" + n,
              at,
              of("accountRef", acct, "enabled", rnd.nextBoolean(), "effectiveAt", now)));
    } else if (pick < 71) {
      String acct = b.accounts.get(rnd.nextInt(b.accounts.size()));
      out.add(
          envelope(
              b.idp,
              "identity.account.entitlement_changed",
              "g-" + n,
              at,
              of(
                  "accountRef",
                  acct,
                  "assetRef",
                  "asset-" + rnd.nextInt(20),
                  "granted",
                  true,
                  "effectiveAt",
                  now)));
    } else if (pick < 91) {
      String ref = b.persons.get(rnd.nextInt(b.persons.size()));
      out.add(
          envelope(
              b.hris,
              "person.employment.changed",
              "c-" + n,
              at,
              of(
                  "personRef",
                  ref,
                  "effectiveAt",
                  now,
                  "employmentType",
                  rnd.nextBoolean() ? "EMPLOYEE" : "CONTRACTOR")));
    } else if (pick < 96 && !b.active.isEmpty()) {
      String ref = b.active.remove(rnd.nextInt(b.active.size()));
      out.add(
          envelope(
              b.hris,
              "person.employment.terminated",
              "t-" + n,
              at,
              of("personRef", ref, "effectiveAt", now, "reason", "synthetic")));
    } else {
      String acct = b.accounts.get(rnd.nextInt(b.accounts.size()));
      out.add(
          envelope(
              b.idp,
              "identity.account.state_changed",
              "s-" + n,
              at,
              of("accountRef", acct, "enabled", true, "effectiveAt", now)));
    }
    return out;
  }

  // ---------------------------------------------------------------- measurement helpers

  private record Sample(double lagSeconds, long depth) {}

  private static double pct(List<Double> sorted, double p) {
    if (sorted.isEmpty()) {
      return Double.NaN;
    }
    int idx = (int) Math.min(sorted.size() - 1, Math.ceil(p / 100.0 * sorted.size()) - 1);
    return sorted.get(Math.max(0, idx));
  }

  private String stats(String name, List<Double> values) {
    List<Double> s = new ArrayList<>(values);
    Collections.sort(s);
    return String.format(
        "%-46s n=%-6d p50=%9.2f  p95=%9.2f  p99=%9.2f  max=%9.2f",
        name,
        s.size(),
        pct(s, 50),
        pct(s, 95),
        pct(s, 99),
        s.isEmpty() ? Double.NaN : s.get(s.size() - 1));
  }

  private long scalar(String sql) {
    return superuser().sql(sql).query(Long.class).single();
  }

  private Map<String, Long> sizes() {
    Map<String, Long> m = new LinkedHashMap<>();
    for (String t :
        List.of(
            "integration.raw_event",
            "integration.event_processing",
            "integration.event_fact_link",
            "memory.fact",
            "memory.fact_supersession",
            "memory.entity",
            "memory.identity_key",
            "memory.entity_match",
            "memory.conclusion_dependency",
            "intelligence.evaluation",
            "intelligence.finding",
            "intelligence.finding_version",
            "platform.outbox",
            "platform.audit_record",
            "platform.processed_event")) {
      m.put(t, scalar("select pg_total_relation_size('" + t + "')"));
    }
    return m;
  }

  private void hardware() {
    say("## Environment");
    say("Date: " + Instant.now());
    say(
        "OS: "
            + System.getProperty("os.name")
            + " "
            + System.getProperty("os.version")
            + ", Java "
            + System.getProperty("java.version"));
    say(
        "CPU threads available to the JVM: "
            + Runtime.getRuntime().availableProcessors()
            + ", JVM max heap: "
            + Runtime.getRuntime().maxMemory() / (1024 * 1024)
            + " MB");
    for (String setting :
        List.of(
            "server_version",
            "shared_buffers",
            "work_mem",
            "max_connections",
            "effective_cache_size",
            "synchronous_commit",
            "wal_level",
            "max_wal_size")) {
      String v = superuser().sql("show " + setting).query(String.class).single();
      say("PostgreSQL " + setting + " = " + v);
    }
    say(
        "Database role used by the application: continuum_app (non-owner, non-superuser). Outbox: one worker instance, batch "
            + intProp("bench.batch", 100)
            + ", driven in mode '"
            + strProp("bench.worker", "drain")
            + "'.");
    say("");
  }

  /**
   * Drives the single outbox worker like production: single (one batch per second) or drain (loop
   * until empty).
   */
  private Thread startWorker(AtomicBoolean stop, String mode) {
    Thread t =
        new Thread(
            () -> {
              while (!stop.get()) {
                try {
                  int n = worker.pollOnce();
                  if (mode.equals("single")) {
                    Thread.sleep(1000);
                  } else if (n == 0) {
                    Thread.sleep(100);
                  }
                } catch (InterruptedException e) {
                  return;
                } catch (RuntimeException e) {
                  System.out.println("worker poll failed: " + e.getClass().getSimpleName());
                }
              }
            },
            "bench-outbox-worker");
    t.setDaemon(true);
    t.start();
    return t;
  }

  private Thread startLagSampler(AtomicBoolean stop, List<Sample> samples) {
    Thread t =
        new Thread(
            () -> {
              while (!stop.get()) {
                try {
                  var row =
                      superuser()
                          .sql(
                              "select count(*), COALESCE(extract(epoch from (now() - min(created_at))), 0) from platform.outbox"
                                  + " where status in ('PENDING','PROCESSING') and available_at <= now()")
                          .query((rs, i) -> new Sample(rs.getDouble(2), rs.getLong(1)))
                          .single();
                  samples.add(row);
                  Thread.sleep(1000);
                } catch (InterruptedException e) {
                  return;
                } catch (RuntimeException e) {
                  // sampling must never fail the run
                }
              }
            },
            "bench-lag-sampler");
    t.setDaemon(true);
    t.start();
    return t;
  }

  private boolean drained() {
    return scalar(
            "select count(*) from platform.outbox where status in ('PENDING','PROCESSING') and available_at <= now()")
        == 0;
  }

  // ---------------------------------------------------------------- the run

  private record Run(
      String name,
      long sentEvents,
      long accepted,
      long duplicates,
      long rejected,
      long sendErrors,
      double sendSeconds,
      double drainSeconds,
      List<Double> httpMs,
      List<Sample> lag) {}

  private Run run(
      String phase,
      List<Bench> benches,
      int totalEvents,
      double ratePerTenant,
      int seconds,
      int threads,
      String workerMode)
      throws Exception {
    // Prime each tenant (not measured): a population of persons with accounts.
    int prime = intProp("bench.persons", 100);
    for (Bench b : benches) {
      SplittableRandom r = new SplittableRandom(b.tenant.hashCode());
      List<String> envelopes = new ArrayList<>();
      for (int i = 0; i < prime; i++) {
        hire(b, r, envelopes);
      }
      int[] i = {0};
      envelopes.forEach(e -> send(e.contains("\"sourcesystem\":\"hris\"") ? b.hris : b.idp, e));
    }
    AtomicBoolean stopWorker = new AtomicBoolean(false);
    Thread w = startWorker(stopWorker, workerMode);
    while (!drained()) {
      Thread.sleep(500);
    }

    say("### " + phase);
    Map<String, Long> before = sizes();
    long eventsBefore = scalar("select count(*) from integration.raw_event");
    long factsBefore = scalar("select count(*) from memory.fact");
    long outboxBefore = scalar("select count(*) from platform.outbox");
    long auditBefore = scalar("select count(*) from platform.audit_record");

    // Weighted tenant shares (unequal volumes on purpose).
    double[] share = new double[benches.size()];
    double sum = 0;
    for (int i = 0; i < share.length; i++) {
      share[i] = 1.0 / (i + 1);
      sum += share[i];
    }
    for (int i = 0; i < share.length; i++) {
      share[i] /= sum;
    }

    // Pre-generate the schedule: list of (tenant index, envelope, source).
    List<Object[]> plan = new ArrayList<>();
    SplittableRandom rnd = new SplittableRandom(20260301);
    int target =
        totalEvents > 0 ? totalEvents : (int) Math.round(ratePerTenant * benches.size() * seconds);
    while (plan.size() < target) {
      double x = rnd.nextDouble();
      int ti = 0;
      double acc = 0;
      for (; ti < share.length - 1; ti++) {
        acc += share[ti];
        if (x < acc) {
          break;
        }
      }
      Bench b = benches.get(ti);
      for (String e : nextEvents(b, rnd)) {
        boolean fromHris = e.contains("\"sourcesystem\":\"hris\"");
        plan.add(new Object[] {ti, e, fromHris ? b.hris : b.idp});
      }
      if (rnd.nextInt(100) < 3 && !plan.isEmpty()) {
        Object[] dup = plan.get(plan.size() - 1);
        plan.add(new Object[] {dup[0], dup[1], dup[2]}); // redelivery of the previous event
      }
      if (rnd.nextInt(100) < 1) {
        Bench vb = benches.get(ti);
        plan.add(
            new Object[] {
              ti, "{\"specversion\":\"1.0\",\"type\":\"made.up\"}", vb.hris
            }); // invalid
      }
    }
    // The schedule must be timestamped at send time, so re-render time-dependent events lazily is
    // unnecessary
    // here: envelopes carry the generation time, which is within the accepted tolerance for the run
    // length.

    AtomicInteger next = new AtomicInteger();
    AtomicLong accepted = new AtomicLong();
    AtomicLong dups = new AtomicLong();
    AtomicLong rejected = new AtomicLong();
    AtomicLong errors = new AtomicLong();
    List<Double> httpMs = new CopyOnWriteArrayList<>();
    ConcurrentLinkedQueue<Long> sendTimes = new ConcurrentLinkedQueue<>();

    List<Sample> lag = new CopyOnWriteArrayList<>();
    AtomicBoolean stopSampler = new AtomicBoolean(false);
    Thread sampler = startLagSampler(stopSampler, lag);

    Instant measureStart = Instant.now();
    long startNanos = System.nanoTime();
    long intervalNanos =
        totalEvents > 0 ? 0 : (long) (1_000_000_000.0 / (ratePerTenant * benches.size()));
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    for (int t = 0; t < threads; t++) {
      pool.submit(
          () -> {
            while (true) {
              int i = next.getAndIncrement();
              if (i >= plan.size()) {
                return;
              }
              if (intervalNanos > 0) {
                long due = startNanos + i * intervalNanos;
                long wait = due - System.nanoTime();
                if (wait > 0) {
                  try {
                    TimeUnit.NANOSECONDS.sleep(wait);
                  } catch (InterruptedException e) {
                    return;
                  }
                }
              }
              Object[] e = plan.get(i);
              long t0 = System.nanoTime();
              try {
                Response r = send((Src) e[2], (String) e[1]);
                httpMs.add((System.nanoTime() - t0) / 1e6);
                if (r.status() == 202) {
                  accepted.incrementAndGet();
                } else if (r.status() == 200) {
                  dups.incrementAndGet();
                } else if (r.status() == 400) {
                  rejected.incrementAndGet();
                } else {
                  errors.incrementAndGet();
                }
              } catch (RuntimeException ex) {
                errors.incrementAndGet();
              }
            }
          });
    }
    pool.shutdown();
    pool.awaitTermination(2, TimeUnit.HOURS);
    double sendSeconds = (System.nanoTime() - startNanos) / 1e9;
    long drainStart = System.nanoTime();
    while (!drained()) {
      Thread.sleep(500);
      if ((System.nanoTime() - drainStart) / 1e9 > 3600) {
        break;
      }
    }
    double drainSeconds = (System.nanoTime() - drainStart) / 1e9;
    stopSampler.set(true);
    stopWorker.set(true);
    sampler.interrupt();
    w.interrupt();

    // ---- results
    long events = scalar("select count(*) from integration.raw_event") - eventsBefore;
    long facts = scalar("select count(*) from memory.fact") - factsBefore;
    long outbox = scalar("select count(*) from platform.outbox") - outboxBefore;
    long audit = scalar("select count(*) from platform.audit_record") - auditBefore;
    Map<String, Long> after = sizes();

    say(
        String.format(
            "Planned requests: %d (accepted %d, duplicate %d, rejected as invalid %d, errors %d)",
            plan.size(), accepted.get(), dups.get(), rejected.get(), errors.get()));
    say(
        String.format(
            "Send phase: %.1f s  ->  %.2f events/s accepted (%.0f events/day equivalent)",
            sendSeconds, accepted.get() / sendSeconds, accepted.get() / sendSeconds * 86400));
    say(
        String.format(
            "Backlog after the last request took %.1f s to drain; end-to-end sustained: %.2f events/s (%.0f/day)",
            drainSeconds,
            accepted.get() / (sendSeconds + drainSeconds),
            accepted.get() / (sendSeconds + drainSeconds) * 86400));
    say(
        String.format(
            "Average per tenant at the NFR-06 mean: %.2f events/s; measured per-tenant mean over the run: %.2f events/s for %d tenants",
            100000.0 / 86400, accepted.get() / sendSeconds / benches.size(), benches.size()));
    say(stats("HTTP accept latency (ms)", httpMs));

    List<Double> lagSeconds = new ArrayList<>();
    List<Double> depth = new ArrayList<>();
    for (Sample s : lag) {
      lagSeconds.add(s.lagSeconds());
      depth.add((double) s.depth());
    }
    say(stats("Outbox lag: age of oldest due event (s)", lagSeconds));
    say(stats("Outbox queue depth (events)", depth));
    int buckets = Math.min(60, Math.max(1, lag.size() / 10));
    say(
        "Queue depth and lag over time ("
            + buckets
            + " equal windows of the run, max in each window):");
    StringBuilder series = new StringBuilder();
    for (int b = 0; b < buckets; b++) {
      int from = (int) ((long) lag.size() * b / buckets);
      int to = (int) ((long) lag.size() * (b + 1) / buckets);
      double md = 0;
      double ml = 0;
      for (int i = from; i < to; i++) {
        md = Math.max(md, lag.get(i).depth());
        ml = Math.max(ml, lag.get(i).lagSeconds());
      }
      series.append(String.format("  window %2d: depth<=%.0f lag<=%.1fs%n", b + 1, md, ml));
    }
    say(series.toString().stripTrailing());

    say("");
    say(
        String.format(
            "Events stored: %d   Facts created: %d   Outbox rows: %d   Audit records: %d",
            events, facts, outbox, audit));
    say(
        String.format(
            "**Facts per accepted event (all facts, including derived finding conclusions): %.3f**",
            events == 0 ? Double.NaN : (double) facts / events));
    long linked = scalar("select count(*) from integration.event_fact_link");
    say(
        String.format(
            "Facts linked to events by the mapping: %d (%.3f per event; the rest are derived conclusions and links created by resolution)",
            linked,
            events == 0
                ? Double.NaN
                : (double) linked / scalar("select count(*) from integration.raw_event")));
    say("Facts per event by canonical type (mapped facts only):");
    superuser()
        .sql(
            "select e.canonical_type, count(distinct e.event_id) as events, count(l.fact_id) as facts,"
                + " round(count(l.fact_id)::numeric / count(distinct e.event_id), 3) as ratio"
                + " from integration.raw_event e left join integration.event_fact_link l"
                + " on l.tenant_id = e.tenant_id and l.event_id = e.event_id where e.received_at >= :s group by e.canonical_type order by e.canonical_type")
        .param("s", java.sql.Timestamp.from(measureStart))
        .query(
            (rs, i) ->
                String.format(
                    "  %-40s events=%-7d facts=%-7d facts/event=%s",
                    rs.getString(1), rs.getLong(2), rs.getLong(3), rs.getString(4)))
        .list()
        .forEach(this::say);
    say(
        String.format(
            "Outbox rows per accepted event: %.2f   Audit records per accepted event: %.2f",
            events == 0 ? Double.NaN : (double) outbox / events,
            events == 0 ? Double.NaN : (double) audit / events));

    say("Database growth (bytes, incl. indexes), and per accepted event:");
    long totalGrowth = 0;
    for (var e : after.entrySet()) {
      long g = e.getValue() - before.getOrDefault(e.getKey(), 0L);
      totalGrowth += g;
      say(
          String.format(
              "  %-38s %12d  (%8.1f per event)",
              e.getKey(), g, events == 0 ? Double.NaN : (double) g / events));
    }
    say(
        String.format(
            "  %-38s %12d  (%8.1f per event; %.1f MB per 100,000 events)",
            "TOTAL of listed tables",
            totalGrowth,
            events == 0 ? Double.NaN : (double) totalGrowth / events,
            events == 0 ? Double.NaN : (double) totalGrowth / events * 100000 / (1024 * 1024)));

    long statuses =
        scalar("select count(*) from integration.event_processing where status = 'NORMALISED'");
    say("Processing outcomes (events of the measured window):");
    superuser()
        .sql(
            "select status, count(*) from (select distinct on (event_id) event_id, status from integration.event_processing order by event_id, seq desc) s group by status order by status")
        .query((rs, i) -> "  " + rs.getString(1) + " = " + rs.getLong(2))
        .list()
        .forEach(this::say);
    say(
        "Retries (outbox rows that needed more than one attempt): "
            + scalar("select count(*) from platform.outbox where attempts > 1"));
    say(
        "Dead outbox events: "
            + scalar("select count(*) from platform.outbox where status = 'DEAD'"));
    say(
        "Rejected events recorded (metadata only): "
            + scalar("select count(*) from integration.event_rejection"));

    // event -> finding latency for terminations that produced a finding
    List<Double> findingLatency =
        superuser()
            .sql(
                "select extract(epoch from (fv.recorded_at - e.received_at)) from intelligence.finding f"
                    + " join intelligence.finding_version fv on fv.tenant_id = f.tenant_id and fv.finding_id = f.finding_id and fv.version = 1"
                    + " join intelligence.finding_trigger ft on ft.tenant_id = f.tenant_id and ft.finding_id = f.finding_id and ft.event_id is not null"
                    + " join integration.raw_event e on e.tenant_id = ft.tenant_id and e.event_id = ft.event_id"
                    + " where f.rule_key = 'R-ACCESS-001' and e.canonical_type = 'person.employment.terminated' and e.received_at >= :s")
            .param("s", java.sql.Timestamp.from(measureStart))
            .query(Double.class)
            .list();
    say(stats("Event-to-finding latency, terminations (s)", findingLatency));
    List<Double> normaliseLatency =
        superuser()
            .sql(
                "select extract(epoch from (p.recorded_at - e.received_at)) from integration.event_processing p"
                    + " join integration.raw_event e on e.tenant_id = p.tenant_id and e.event_id = p.event_id where p.status in ('NORMALISED','REVIEW_REQUIRED','NO_FACTS') and e.received_at >= :s")
            .param("s", java.sql.Timestamp.from(measureStart))
            .query(Double.class)
            .list();
    say(stats("Event-to-normalised latency (s)", normaliseLatency));
    say(String.format("Findings created: %d", scalar("select count(*) from intelligence.finding")));
    say("Per-tenant events accepted (unequal shares on purpose):");
    superuser()
        .sql(
            "select t.slug, count(*) from integration.raw_event e join platform.tenant t on t.id = e.tenant_id group by t.slug order by 2 desc")
        .query((rs, i) -> "  " + rs.getString(1) + " = " + rs.getLong(2))
        .list()
        .forEach(this::say);
    say("");
    assertThat(errors.get()).as("transport or server errors").isZero();
    return new Run(
        phase,
        plan.size(),
        accepted.get(),
        dups.get(),
        rejected.get(),
        errors.get(),
        sendSeconds,
        drainSeconds,
        httpMs,
        lag);
  }

  /** P3-AC-04 evidence: a dry-run and a replay over the history this run created, timed. */
  private void dryRunAndReplay(Bench b, long eventsInTenant) {
    com.continuum.platform.actor.CommandContext ctx = admin(b.tenant);
    Instant from = Instant.now().minus(Duration.ofDays(2));
    Instant to = Instant.now().plus(Duration.ofDays(1));
    int windows = intProp("bench.dryrunWindows", 6);
    long step = Duration.between(from, to).toMillis() / windows;
    long triggers = 0;
    long evaluations = 0;
    long matches = 0;
    long t0 = System.nanoTime();
    for (int i = 0; i < windows; i++) {
      Instant wf = from.plusMillis(step * i);
      Instant wt = i == windows - 1 ? to : from.plusMillis(step * (i + 1));
      var run = replayService.dryRun(ctx, "R-ACCESS-001", 1, wf, wt, 100_000);
      triggers += run.report().get("triggerFactsConsidered").asLong();
      evaluations += run.report().get("evaluations").asLong();
      matches += run.report().get("outcomes").get("MATCH").asLong();
      assertThat(run.report().get("liveFindingVersionsBefore").asLong())
          .isEqualTo(run.report().get("liveFindingVersionsAfter").asLong());
    }
    double secs = (System.nanoTime() - t0) / 1e9;
    say("");
    say(
        "### Dry-run and replay over this run's history (one tenant: "
            + eventsInTenant
            + " events)");
    say(
        String.format(
            "Dry-run of R-ACCESS-001: %d trigger facts considered, %d evaluations, %d matches in %.1f s -> %.1f evaluations/s, %.2f ms per evaluation. Live finding versions unchanged in every window.",
            triggers,
            evaluations,
            matches,
            secs,
            evaluations / secs,
            secs * 1000 / Math.max(1, evaluations)));
    if (eventsInTenant > 0 && triggers > 0) {
      double triggersPerEvent = (double) triggers / eventsInTenant;
      double estSeconds = 9_000_000.0 * triggersPerEvent / Math.max(1e-9, triggers / secs);
      say(
          String.format(
              "ARITHMETIC, NOT MEASURED: 9,000,000 events (90 days at 100,000/day) at %.3f trigger facts per event would take about %.1f hours at this single-tenant rate.",
              triggersPerEvent, estSeconds / 3600));
    }
    long r0 = System.nanoTime();
    var replay = replayService.replay(ctx, "R-ACCESS-001", 1, 100_000);
    double rs = (System.nanoTime() - r0) / 1e9;
    say(
        String.format(
            "Replay of R-ACCESS-001: %d stored evaluations re-evaluated in %.1f s (%.1f/s); identical=%d different=%d; finding content checked=%d identical=%d.",
            replay.report().get("evaluations").asLong(),
            rs,
            replay.report().get("evaluations").asLong() / Math.max(1e-9, rs),
            replay.report().get("identical").asLong(),
            replay.report().get("different").asLong(),
            replay.report().get("findingContentChecked").asLong(),
            replay.report().get("findingContentIdentical").asLong()));
    assertThat(replay.report().get("different").asLong()).isZero();
  }

  /**
   * The database in these runs is a container behind Docker Desktop's port forwarding. A worker
   * that runs a sequence of dependent queries is bound by the round trip of each one, so the round
   * trip is measured and reported next to the throughput it explains.
   */
  @Test
  void measureDatabaseRoundTrip() {
    for (int i = 0; i < 300; i++) {
      jdbc.sql("select 1").query(Integer.class).single();
    }
    List<Double> ms = new ArrayList<>();
    for (int i = 0; i < 3000; i++) {
      long t0 = System.nanoTime();
      jdbc.sql("select 1").query(Integer.class).single();
      ms.add((System.nanoTime() - t0) / 1e6);
    }
    Collections.sort(ms);
    String line =
        String.format(
            "Database round trip (select 1, application connection, n=%d): p50=%.3f ms  p95=%.3f ms  p99=%.3f ms  max=%.3f ms",
            ms.size(), pct(ms, 50), pct(ms, 95), pct(ms, 99), ms.get(ms.size() - 1));
    System.out.println(line);
    try {
      Path out = Path.of("benchmark-output");
      Files.createDirectories(out);
      Files.writeString(out.resolve("p3-roundtrip.txt"), line + "\n");
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  @Test
  void measureIngestionAndAmplification() throws Exception {
    hardware();
    boolean profile = Boolean.getBoolean("bench.profile");
    if (profile) {
      superuser().sql("create extension if not exists pg_stat_statements").update();
      superuser().sql("select pg_stat_statements_reset()").query().listOfRows();
    }
    int tenants = intProp("bench.tenants", 10);
    int threads = intProp("bench.threads", 8);
    String workerMode = strProp("bench.worker", "drain");
    for (String phase : strProp("bench.phases", "steady,burst").split(",")) {
      List<Bench> benches = new ArrayList<>();
      for (int i = 0;
          i
              < (phase.equals("steady")
                  ? tenants
                  : Math.min(tenants, intProp("bench.burstTenants", 4)));
          i++) {
        benches.add(newBench(i));
      }
      switch (phase) {
        case "steady" ->
            run(
                "Phase: steady state at the NFR-06 mean rate ("
                    + benches.size()
                    + " tenants x 1.157 events/s)",
                benches,
                0,
                100000.0 / 86400,
                intProp("bench.steadySeconds", 600),
                threads,
                workerMode);
        case "burst" ->
            run(
                "Phase: burst, maximum accepted rate ("
                    + benches.size()
                    + " tenants, "
                    + intProp("bench.burstEvents", 20000)
                    + " events, "
                    + threads
                    + " client threads, worker mode "
                    + workerMode
                    + ")",
                benches,
                intProp("bench.burstEvents", 20000),
                0,
                0,
                threads,
                workerMode);
        default -> throw new IllegalArgumentException(phase);
      }
      if (phase.equals("burst") && Boolean.getBoolean("bench.dryrun")) {
        long ev =
            scalar(
                "select count(*) from integration.raw_event where tenant_id = '"
                    + benches.get(0).tenant.id()
                    + "'");
        dryRunAndReplay(benches.get(0), ev);
      }
    }
    if (profile) {
      profileReport();
    }
    integrityReport();
    Path out = Path.of("benchmark-output");
    Files.createDirectories(out);
    Files.writeString(
        out.resolve("p3-ingest-report-" + strProp("bench.label", "run") + ".txt"),
        report.toString());
  }

  /** Statement statistics for the whole run: where the worker's time and round trips go. */
  private void profileReport() {
    long done = scalar("select count(*) from platform.outbox where status = 'DONE'");
    long totalCalls = scalar("select coalesce(sum(calls),0) from pg_stat_statements");
    say("");
    say("### Statement profile (pg_stat_statements, whole run)");
    say(
        "Outbox rows DONE: "
            + done
            + "; statements executed: "
            + totalCalls
            + "; statements per outbox row (all traffic): "
            + String.format("%.1f", totalCalls / (double) Math.max(1, done)));
    say("calls/row | ms total/row | mean ms | statement");
    for (var row :
        superuser()
            .sql(
                "select calls, total_exec_time, mean_exec_time, left(regexp_replace(query, '\s+', ' ', 'g'), 110) q"
                    + " from pg_stat_statements order by calls desc limit 30")
            .query()
            .listOfRows()) {
      double calls = ((Number) row.get("calls")).doubleValue();
      double total = ((Number) row.get("total_exec_time")).doubleValue();
      say(
          String.format(
              "%8.2f | %8.3f | %7.3f | %s",
              calls / Math.max(1, done),
              total / Math.max(1, done),
              ((Number) row.get("mean_exec_time")).doubleValue(),
              row.get("q")));
    }
  }

  /** Whole-database checks after the run: nothing lost, nothing doubled, nothing crossed. */
  private void integrityReport() {
    say("");
    say("### Integrity checks after the run (each must be 0)");
    record Check(String name, String sql) {}
    List<Check> checks =
        List.of(
            new Check(
                "events whose latest processing status is still RECEIVED or RETRYING (lost or stuck)",
                "select count(*) from (select distinct on (tenant_id, event_id) status from integration.event_processing order by tenant_id, event_id, seq desc) s where status in ('RECEIVED', 'RETRYING')"),
            new Check(
                "events stored with no processing record at all",
                "select count(*) from integration.raw_event r where not exists (select 1 from integration.event_processing p where p.tenant_id = r.tenant_id and p.event_id = r.event_id)"),
            new Check(
                "outbox rows not DONE (pending, processing or dead)",
                "select count(*) from platform.outbox where status <> 'DONE'"),
            new Check(
                "outbox rows that needed more than one attempt",
                "select count(*) from platform.outbox where attempts > 1"),
            new Check(
                "duplicate events (same tenant, source and dedup key)",
                "select count(*) from (select 1 from integration.raw_event group by tenant_id, source_id, dedup_key having count(*) > 1) d"),
            new Check(
                "duplicate findings (two first episodes for the same root, rule and type)",
                "select count(*) from (select 1 from intelligence.finding where episode = 1 group by tenant_id, root_entity_id, rule_key, finding_type having count(*) > 1) d"),
            new Check(
                "facts whose subject entity is not in the fact's own tenant",
                "select count(*) from memory.fact f where not exists (select 1 from memory.entity e where e.tenant_id = f.tenant_id and e.id = f.subject_entity_id)"),
            new Check(
                "event-to-fact links whose fact is in another tenant than the event",
                "select count(*) from integration.event_fact_link l join integration.raw_event r on r.tenant_id = l.tenant_id and r.event_id = l.event_id where not exists (select 1 from memory.fact f where f.tenant_id = r.tenant_id and f.fact_id = l.fact_id)"),
            new Check(
                "processed-event records with no outbox row of the same tenant (cross-tenant handling)",
                "select count(*) from platform.processed_event p where not exists (select 1 from platform.outbox o where o.tenant_id = p.tenant_id and o.id = p.event_id)"),
            new Check(
                "ordering violations: an outbox row finished before an earlier row of the same tenant and partition",
                "select count(*) from (select processed_at, lag(processed_at) over (partition by tenant_id, partition_key order by seq) prev from platform.outbox where status = 'DONE') x where prev > processed_at"));
    for (Check c : checks) {
      long n = scalar(c.sql());
      say(String.format("  %-100s %d", c.name(), n));
    }
  }
}
