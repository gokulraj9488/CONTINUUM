package com.continuum.benchmark;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.benchmark.SyntheticOrganisation.Loaded;
import com.continuum.benchmark.SyntheticOrganisation.SampledAccount;
import com.continuum.benchmark.SyntheticOrganisation.TenantScale;
import com.continuum.memory.app.MemoryQueryService.Mode;
import com.continuum.memory.domain.PointInTimeView;
import com.continuum.memory.domain.ResolvedEntry;
import com.continuum.memory.persistence.FactRepository;
import com.continuum.platform.actor.CommandContext;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import java.util.UUID;
import java.util.function.IntConsumer;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * P2-AC-05 benchmark harness (WP12). NOT part of the normal build: run with {@code -Pbenchmark}.
 *
 * <pre>
 *   mvn verify -Pbenchmark -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false \
 *       -Dbench.tenants=10 -Dbench.fullTenants=1 -Dbench.persons=10000 -Dbench.accounts=50000 -Dbench.smallFactor=0.1
 * </pre>
 *
 * It loads a deterministic synthetic organisation (five-year history, conflicts, supersessions),
 * verifies the loaded data is read correctly through the real service, then measures point-in-time
 * latency and write-path latency THROUGH THE REAL SERVICE (authorisation, transaction, RLS) and
 * records query plans. Every figure it reports is measured in that run on that machine; nothing is
 * estimated.
 */
@Tag("benchmark")
class MemoryBenchmarkIT extends MemoryIntegrationTest {

  private static int intProp(String name, int dflt) {
    return Integer.getInteger(name, dflt);
  }

  private record Stats(
      String name, int n, double p50, double p95, double p99, double max, double mean) {
    String row() {
      return String.format(
          "%-44s n=%-5d p50=%8.2f ms  p95=%8.2f ms  p99=%8.2f ms  max=%8.2f ms  mean=%8.2f ms",
          name, n, p50, p95, p99, max, mean);
    }
  }

  private static Stats stats(String name, long[] nanos) {
    long[] sorted = nanos.clone();
    Arrays.sort(sorted);
    java.util.function.IntToDoubleFunction pct =
        p ->
            sorted[(int) Math.min(sorted.length - 1, Math.ceil(sorted.length * p / 100.0) - 1)]
                / 1e6;
    return new Stats(
        name,
        sorted.length,
        pct.applyAsDouble(50),
        pct.applyAsDouble(95),
        pct.applyAsDouble(99),
        sorted[sorted.length - 1] / 1e6,
        Arrays.stream(sorted).average().orElse(0) / 1e6);
  }

  private static long[] measure(int warmup, int runs, IntConsumer op) {
    for (int i = 0; i < warmup; i++) {
      op.accept(i);
    }
    long[] t = new long[runs];
    for (int i = 0; i < runs; i++) {
      long start = System.nanoTime();
      op.accept(warmup + i);
      t[i] = System.nanoTime() - start;
    }
    return t;
  }

  @Test
  void benchmarkPointInTimeQueriesAtScale() throws Exception {
    int tenants = intProp("bench.tenants", 10);
    int fullTenants = intProp("bench.fullTenants", 1);
    int persons = intProp("bench.persons", 10_000);
    int accounts = intProp("bench.accounts", 50_000);
    double smallFactor = Double.parseDouble(System.getProperty("bench.smallFactor", "0.1"));
    long seed = Long.getLong("bench.seed", 20_260_301L);
    int runs = intProp("bench.runs", 2_000);

    StringBuilder report = new StringBuilder();
    report.append("P2-AC-05 benchmark report\n");
    report.append("=========================\n");
    report
        .append("seed=")
        .append(seed)
        .append(" tenants=")
        .append(tenants)
        .append(" fullTenants=")
        .append(fullTenants)
        .append(" persons/full=")
        .append(persons)
        .append(" accounts/full=")
        .append(accounts)
        .append(" smallFactor=")
        .append(smallFactor)
        .append('\n');
    report
        .append("postgres=")
        .append(com.continuum.testsupport.TestDatabase.serverVersion())
        .append('\n');
    report
        .append("docker image=")
        .append(com.continuum.testsupport.TestDatabase.IMAGE)
        .append(", JVM=")
        .append(System.getProperty("java.version"))
        .append('\n');
    report
        .append("history window=")
        .append(SyntheticOrganisation.START)
        .append(" .. ")
        .append(SyntheticOrganisation.END)
        .append(" (5 years)\n\n");

    // ---------------------------------------------------------------- load
    SyntheticOrganisation generator = new SyntheticOrganisation(seed);
    List<Loaded> loaded = new ArrayList<>();
    List<CommandContext> readers = new ArrayList<>();
    long totalFacts = 0, totalSup = 0, totalConf = 0, totalEntities = 0;
    long loadStart = System.nanoTime();
    for (int i = 0; i < tenants; i++) {
      boolean full = i < fullTenants;
      TenantScale scale =
          full
              ? new TenantScale(persons, accounts, 200, 50)
              : new TenantScale(
                  Math.max(10, (int) (persons * smallFactor)),
                  Math.max(50, (int) (accounts * smallFactor)),
                  Math.max(20, (int) (200 * smallFactor)),
                  20);
      TenantFixture tenant = TenantFixture.provision("bench");
      long t0 = System.nanoTime();
      Loaded l = generator.load(tenant, i, scale, 300);
      loaded.add(l);
      readers.add(analyst(tenant, "bench-analyst"));
      totalFacts += l.facts();
      totalSup += l.supersessions();
      totalConf += l.conflicts();
      totalEntities += l.entities();
      report.append(
          String.format(
              "load tenant %2d (%s): persons=%d accounts=%d entities=%d facts=%d supersessions=%d conflicts=%d in %d ms%n",
              i,
              full ? "FULL " : "small",
              scale.persons(),
              scale.accounts(),
              l.entities(),
              l.facts(),
              l.supersessions(),
              l.conflicts(),
              (System.nanoTime() - t0) / 1_000_000));
    }
    report.append(
        String.format(
            "TOTAL: tenants=%d entities=%d facts=%d supersessions=%d conflicts=%d, load time %d s%n%n",
            tenants,
            totalEntities,
            totalFacts,
            totalSup,
            totalConf,
            (System.nanoTime() - loadStart) / 1_000_000_000));

    try (Connection c = com.continuum.testsupport.TestDatabase.superuserConnection();
        Statement s = c.createStatement()) {
      ResultSet rs =
          s.executeQuery(
              "select relname, pg_size_pretty(pg_total_relation_size(c.oid)), pg_size_pretty(pg_relation_size(c.oid)) from pg_class c join pg_namespace n on n.oid = c.relnamespace "
                  + "where n.nspname = 'memory' and relname in ('fact', 'fact_supersession', 'fact_conflict', 'entity') and relkind = 'r' order by relname");
      report.append("table sizes (total incl. indexes / heap):\n");
      while (rs.next()) {
        report.append(
            String.format(
                "  %-20s %10s / %10s%n", rs.getString(1), rs.getString(2), rs.getString(3)));
      }
      report.append('\n');
    }

    // ---------------------------------------------------------------- the loaded data is read
    // correctly
    SplittableRandom rnd = new SplittableRandom(seed ^ 0x5DEECE66DL);
    int checked = 0;
    for (int round = 0; round < 600; round++) {
      int ti = rnd.nextInt(loaded.size());
      Loaded l = loaded.get(ti);
      SampledAccount sample = l.samples().get(rnd.nextInt(l.samples().size()));
      long span =
          SyntheticOrganisation.END.getEpochSecond() - SyntheticOrganisation.START.getEpochSecond();
      Instant validAt = SyntheticOrganisation.START.plusSeconds(rnd.nextLong(span));
      Boolean expected = null;
      for (int k = 0; k < sample.enabledFrom().size(); k++) {
        if (!sample.enabledFrom().get(k).isAfter(validAt)) {
          expected = sample.enabledValue().get(k);
        }
      }
      PointInTimeView v =
          queries.query(
              readers.get(ti), sample.accountId(), Mode.AS_OF, validAt, Instant.now(), false);
      var entry = v.entries().stream().filter(e -> e.predicate().equals("enabled")).findFirst();
      if (expected == null) {
        assertThat(entry).as("before the account existed").isEmpty();
      } else {
        assertThat(entry).as("account %s at %s", sample.accountId(), validAt).isPresent();
        ResolvedEntry e = entry.get();
        if (e.status() == ResolvedEntry.Status.RESOLVED) {
          assertThat(e.effective().valueJson()).isEqualTo(expected.toString());
        } else {
          assertThat(e.competing()).extracting(f -> f.valueJson()).contains(expected.toString());
        }
      }
      checked++;
    }
    report
        .append("consistency: ")
        .append(checked)
        .append(
            " random (account, valid time) probes of the BULK-LOADED data matched the generator's expected state when read through the real service\n\n");

    // ---------------------------------------------------------------- latency through the real
    // service
    List<Stats> results = new ArrayList<>();
    int warmup = 300;
    results.add(
        stats(
            "point-in-time CURRENT (account)",
            measure(
                warmup,
                runs,
                i -> {
                  int ti = i % loaded.size();
                  Loaded l = loaded.get(ti);
                  queries.query(
                      readers.get(ti),
                      l.accounts().get(((i * 7919) & 0x7fffffff) % l.accounts().size()),
                      Mode.CURRENT,
                      null,
                      null,
                      false);
                })));
    results.add(
        stats(
            "point-in-time CURRENT (person)",
            measure(
                warmup,
                runs,
                i -> {
                  int ti = i % loaded.size();
                  Loaded l = loaded.get(ti);
                  queries.query(
                      readers.get(ti),
                      l.persons().get(((i * 104729) & 0x7fffffff) % l.persons().size()),
                      Mode.CURRENT,
                      null,
                      null,
                      false);
                })));
    long span =
        SyntheticOrganisation.END.getEpochSecond() - SyntheticOrganisation.START.getEpochSecond();
    SplittableRandom r2 = new SplittableRandom(seed + 1);
    long[] ts = new long[warmup + runs];
    for (int i = 0; i < ts.length; i++) {
      ts[i] = SyntheticOrganisation.START.getEpochSecond() + r2.nextLong(span);
    }
    results.add(
        stats(
            "point-in-time WORLD_AT(T) (account)",
            measure(
                warmup,
                runs,
                i -> {
                  int ti = i % loaded.size();
                  Loaded l = loaded.get(ti);
                  queries.query(
                      readers.get(ti),
                      l.accounts().get(((i * 7919) & 0x7fffffff) % l.accounts().size()),
                      Mode.WORLD_AT,
                      Instant.ofEpochSecond(ts[i]),
                      null,
                      false);
                })));
    results.add(
        stats(
            "point-in-time KNEW_AT(T) (account)",
            measure(
                warmup,
                runs,
                i -> {
                  int ti = i % loaded.size();
                  Loaded l = loaded.get(ti);
                  queries.query(
                      readers.get(ti),
                      l.accounts().get(((i * 7919) & 0x7fffffff) % l.accounts().size()),
                      Mode.KNEW_AT,
                      Instant.ofEpochSecond(ts[i]),
                      null,
                      false);
                })));
    results.add(
        stats(
            "point-in-time AS_OF(T, T+3d) (person)",
            measure(
                warmup,
                runs,
                i -> {
                  int ti = i % loaded.size();
                  Loaded l = loaded.get(ti);
                  queries.query(
                      readers.get(ti),
                      l.persons().get(((i * 104729) & 0x7fffffff) % l.persons().size()),
                      Mode.AS_OF,
                      Instant.ofEpochSecond(ts[i]),
                      Instant.ofEpochSecond(ts[i] + 3 * 86_400),
                      false);
                })));
    // Supplementary: "who has access to this asset at T" reads every account granting access to the
    // asset.
    Stats incoming =
        stats(
            "SUPPLEMENTARY incoming WORLD_AT(T) (asset)",
            measure(
                100,
                500,
                i -> {
                  int ti = 0;
                  Loaded l = loaded.get(ti);
                  queries.query(
                      readers.get(ti),
                      l.assets().get(i % l.assets().size()),
                      Mode.WORLD_AT,
                      Instant.ofEpochSecond(ts[i]),
                      null,
                      true);
                }));

    report.append(
        "latency through the real service (authorisation + read-only repeatable-read transaction + RLS + SQL + resolution):\n");
    results.forEach(s -> report.append("  ").append(s.row()).append('\n'));
    report.append("  ").append(incoming.row()).append('\n');

    // Persist what has been measured so far: a failure in a later stage must not lose these
    // results.
    Path partialDir = Path.of("benchmark-output");
    Files.createDirectories(partialDir);
    Files.writeString(partialDir.resolve("p2-ac-05-partial.txt"), report.toString());
    System.out.println("\n" + report);

    // ---------------------------------------------------------------- write path at scale
    Loaded big = loaded.get(0);
    CommandContext idp = source(big.tenant(), "bench-idp", "idp");
    clock.set(Instant.now());
    long[] writes =
        measure(
            100,
            1_000,
            i ->
                facts.record(
                    idp,
                    attribute(
                        big.accounts().get((i * 31) % big.accounts().size()),
                        "last_login",
                        SyntheticOrganisation.END.plusSeconds(i * 60L + 1).toString(),
                        SyntheticOrganisation.END.plusSeconds(i * 60L + 1),
                        null,
                        com.continuum.memory.domain.Basis.OBSERVED,
                        "idp")));
    Stats writeStats = stats("write path: observed fact superseding the previous", writes);
    report
        .append(
            "\nwrite path at this data volume (authorisation, validation, insert, supersession, outbox, audit):\n  ")
        .append(writeStats.row())
        .append('\n');

    // ---------------------------------------------------------------- query plans
    report.append("\nEXPLAIN (ANALYZE, BUFFERS) of the production point-in-time SQL:\n");
    try (Connection c = com.continuum.testsupport.TestDatabase.superuserConnection();
        Statement s = c.createStatement()) {
      explain(
          s,
          report,
          "typical account (outgoing)",
          false,
          big,
          big.accounts().get(12_345 % big.accounts().size()));
      explain(
          s, report, "asset with many incoming grants (incoming)", true, big, big.assets().get(0));
    }

    String text = report.toString();
    System.out.println("\n" + text);
    Path out = Path.of("benchmark-output");
    Files.createDirectories(out);
    Files.writeString(out.resolve("p2-ac-05.txt"), text);
    if (!report.isEmpty()) {
      writeOutputs(out, results, incoming, writeStats);
    }

    for (Stats s : results) {
      assertThat(s.p95())
          .as(
              "P2-AC-05 requires p95 < 2000 ms for entity-centric point-in-time queries: %s",
              s.name())
          .isLessThan(2_000);
    }
  }

  private void explain(
      Statement s, StringBuilder report, String label, boolean incoming, Loaded l, UUID entity)
      throws Exception {
    String sql =
        FactRepository.pointInTimeSql(incoming)
            .replace(":tenant", "'" + l.tenant().id() + "'")
            .replace(":entity", "'" + entity + "'")
            .replace(":validAt", "'2025-06-01T00:00:00Z'")
            .replace(":knownAt", "'2026-11-01T00:00:00Z'");
    s.execute("select set_config('app.tenant_id', '" + l.tenant().id() + "', false)");
    report.append("--- ").append(label).append('\n');
    ResultSet rs = s.executeQuery("explain (analyze, buffers) " + sql);
    while (rs.next()) {
      report.append("    ").append(rs.getString(1)).append('\n');
    }
  }

  private static void writeOutputs(Path out, List<Stats> results, Stats incoming, Stats write)
      throws IOException {
    StringBuilder json = new StringBuilder("{\n");
    List<Stats> all = new ArrayList<>(results);
    all.add(incoming);
    all.add(write);
    for (int i = 0; i < all.size(); i++) {
      Stats s = all.get(i);
      json.append(
          String.format(
              "  \"%s\": {\"n\": %d, \"p50_ms\": %.3f, \"p95_ms\": %.3f, \"p99_ms\": %.3f, \"max_ms\": %.3f}%s%n",
              s.name(), s.n(), s.p50(), s.p95(), s.p99(), s.max(), i < all.size() - 1 ? "," : ""));
    }
    json.append("}\n");
    Files.writeString(out.resolve("p2-ac-05.json"), json.toString());
  }
}
