package com.continuum.benchmark;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.intelligence.app.ReplayService;
import com.continuum.intelligence.app.RuleService;
import com.continuum.platform.actor.CommandContext;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestDatabase;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * P3-AC-04 at full volume (benchmark, not part of the normal build): a dry-run of a NEW version of
 * R-ACCESS-001 against 90 days of synthetic history at 100,000 events a day for one tenant, which
 * is 9,000,000 events.
 *
 * <pre>
 *   mvn verify -Pbenchmark -Dtest=NoSuchTest -Dsurefire.failIfNoSpecifiedTests=false \
 *       -Dit.test=FullVolumeDryRunIT -Dbench.events=9000000 -Dbench.days=90
 * </pre>
 *
 * <p>The history is loaded with COPY in the exact shapes the normalisation handler writes (see
 * {@link SyntheticOrganisation#loadChangeHistory}); it contains facts, entities and relationships,
 * not raw events, because rule evaluation reads memory only. The dry-run is evaluated by the real
 * {@link ReplayService} in time slices, several at a time, as audited commands.
 */
@Tag("benchmark")
class FullVolumeDryRunIT extends IntegrationFlowTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired RuleService rules;
  @Autowired ReplayService replayService;

  private final StringBuilder report = new StringBuilder();

  private void say(String line) {
    System.out.println(line);
    report.append(line).append('\n');
  }

  private long scalar(String sql) {
    return superuser().sql(sql).query(Long.class).single();
  }

  private Instant sliceFrom(Instant end, int days) {
    return end.minus(Duration.ofDays(days));
  }

  /** Statement profile and query plans for the evaluation read path (diagnosis, not acceptance). */
  private void profileStatements(UUID tid, Instant at) {
    say("### Statement profile (pg_stat_statements, this comparison only), by total time");
    for (var row :
        superuser()
            .sql(
                "select calls, rows, round(total_exec_time::numeric) as total_ms,"
                    + " round(mean_exec_time::numeric, 2) as mean_ms, shared_blks_hit, shared_blks_read,"
                    + " left(regexp_replace(query, '\s+', ' ', 'g'), 170) as q"
                    + " from pg_stat_statements where query not like '%pg_stat_statements%'"
                    + " order by total_exec_time desc limit 8")
            .query()
            .listOfRows()) {
      say("  " + row);
    }
    var hub =
        superuser()
            .sql(
                "select object_entity_id::text as e, count(*) as n from memory.fact where tenant_id = '"
                    + tid
                    + "' and predicate = 'grants_access_to' group by 1 order by 2 desc limit 1")
            .query()
            .singleRow();
    String entity = hub.get("e").toString();
    say("Largest asset fan-in (grants_access_to facts pointing at one asset): " + hub.get("n"));
    String sql =
        com.continuum.memory.persistence.FactRepository.pointInTimeSql(true)
            .replace(":tenant", "'" + tid + "'::uuid")
            .replace(":entity", "'" + entity + "'::uuid")
            .replace(":validAt", "'" + at + "'")
            .replace(":knownAt", "'" + at + "'");
    say("EXPLAIN (ANALYZE, BUFFERS) of the incoming point-in-time read on that asset:");
    for (var row :
        superuser().sql("explain (analyze, buffers, timing off) " + sql).query().listOfRows()) {
      say("  " + row.values().iterator().next());
    }
  }

  @Test
  void dryRunOfANewRuleVersionAgainstNinetyDaysAtTheAgreedProfile() throws Exception {
    long events = Long.getLong("bench.events", 9_000_000L);
    int days = Integer.getInteger("bench.days", 90);
    int basePersons = Integer.getInteger("bench.basePersons", 100_000);
    int parallelism = Integer.getInteger("bench.parallelism", 8);
    int sliceHours = Integer.getInteger("bench.sliceHours", 6);
    String label = System.getProperty("bench.label", "fullvolume");
    Instant end = SyntheticOrganisation.END;

    say("## P3-AC-04 full-volume dry-run: " + events + " events over " + days + " days");
    say(
        "Date: "
            + Instant.now()
            + "   JVM max heap: "
            + Runtime.getRuntime().maxMemory() / (1 << 20)
            + " MB");

    boolean reuse = TestDatabase.EXTERNAL_URL != null;
    TenantFixture tenant;
    CommandContext ctx;
    int newVersion;
    long facts;
    double loadSeconds = 0;
    SyntheticOrganisation.ChangeHistory h;
    if (reuse) {
      // The history was loaded by an earlier run of this same test and survives in the database
      // this run attached to. Nothing is loaded. The generator is run again from the same seed
      // WITHOUT writing, so the expectations (matches, oracle, counts) are the generator's own,
      // and the stored history is compared with them below.
      say(
          "REUSING an already loaded history (BENCH_EXTERNAL_DB_URL): the generator re-derives its expectations from the seed and writes nothing");
      UUID tid0 =
          superuser().sql("select tenant_id from memory.fact limit 1").query(UUID.class).single();
      String slug =
          superuser()
              .sql("select slug from platform.tenant where id = :i")
              .param("i", tid0)
              .query(String.class)
              .single();
      tenant = new TenantFixture(tid0, slug, TenantFixture.ISSUER, slug, "admin@" + slug);
      ctx = admin(tenant);
      newVersion =
          superuser()
              .sql(
                  "select max(version) from intelligence.rule_version where tenant_id = :t and rule_key = 'R-ACCESS-001'")
              .param("t", tid0)
              .query(Integer.class)
              .single();
      assertThat(newVersion)
          .as("the modified rule version created by the loading run")
          .isEqualTo(2);
      long g0 = System.nanoTime();
      h =
          new SyntheticOrganisation(20260101L, true)
              .loadChangeHistory(tenant, 0, events, days, basePersons, end, 400);
      say(
          String.format(
              "Expectations re-derived in %.1f s (no rows written)",
              (System.nanoTime() - g0) / 1e9));
      facts = scalar("select count(*) from memory.fact where tenant_id = '" + tenant.id() + "'");
      long entities0 =
          scalar("select count(*) from memory.entity where tenant_id = '" + tenant.id() + "'");
      long supersessions0 =
          scalar(
              "select count(*) from memory.fact_supersession where tenant_id = '"
                  + tenant.id()
                  + "'");
      say(
          String.format(
              "Stored history: %d facts, %d entities, %d supersessions; generator expects %d, %d and %d; database size %.2f GB",
              facts,
              entities0,
              supersessions0,
              h.facts(),
              h.entities(),
              h.supersessions(),
              scalar("select pg_database_size(current_database())") / 1e9));
      assertThat(entities0).as("stored entities equal the generator's").isEqualTo(h.entities());
      assertThat(supersessions0)
          .as("stored supersessions equal the generator's")
          .isEqualTo(h.supersessions());
    } else {
      tenant = newTenant();
      ctx = admin(tenant);
      rules.installBuiltIns(ctx);
      JsonNode doc = rules.get(ctx, "R-ACCESS-001", 1).document();
      newVersion =
          rules
              .createVersion(
                  ctx,
                  JSON.readTree(doc.toString().replace("\"base\":\"HIGH\"", "\"base\":\"MEDIUM\"")))
              .version();

      // The first full attempt spent 3.5 hours loading 14 million facts with the container's
      // default
      // write-ahead-log settings (1 GB max_wal_size: a checkpoint every few seconds). The settings
      // below are reloadable, apply to the LOAD ONLY, and are reset before the dry-run, so the
      // evaluation runs on the same PostgreSQL configuration as every other benchmark.
      String[][] loadTuning = {
        {"max_wal_size", "'16GB'"},
        {"checkpoint_timeout", "'30min'"},
        {"synchronous_commit", "'off'"},
        {"full_page_writes", "'off'"},
        {"wal_compression", "'on'"},
      };
      for (String[] t : loadTuning) {
        superuser().sql("alter system set " + t[0] + " = " + t[1]).update();
      }
      superuser().sql("select pg_reload_conf()").query().listOfRows();
      say(
          "Load-only PostgreSQL settings applied: max_wal_size 16GB, checkpoint_timeout 30min, synchronous_commit off, full_page_writes off, wal_compression on");

      long t0 = System.nanoTime();
      h =
          new SyntheticOrganisation(20260101L)
              .loadChangeHistory(tenant, 0, events, days, basePersons, end, 400);
      loadSeconds = (System.nanoTime() - t0) / 1e9;
      for (String[] t : loadTuning) {
        superuser().sql("alter system reset " + t[0]).update();
      }
      superuser().sql("select pg_reload_conf()").query().listOfRows();
      long a0 = System.nanoTime();
      superuser().sql("checkpoint").update();
      for (String table : List.of("memory.fact", "memory.fact_supersession", "memory.entity")) {
        superuser().sql("analyze " + table).update();
      }
      say(
          String.format(
              "Load-only settings reset; CHECKPOINT and ANALYZE of the loaded tables took %.1f s (planner statistics for the evaluation)",
              (System.nanoTime() - a0) / 1e9));
      facts = scalar("select count(*) from memory.fact where tenant_id = '" + tenant.id() + "'");
      long entities =
          scalar("select count(*) from memory.entity where tenant_id = '" + tenant.id() + "'");
      long dbBytes = scalar("select pg_database_size(current_database())");
      say(
          String.format(
              "History loaded in %.1f s: %d persons, %d entities, %d facts (%.3f per event), %d supersessions, %d terminations; database size %.2f GB",
              loadSeconds,
              h.persons(),
              entities,
              facts,
              (double) facts / events,
              h.supersessions(),
              h.terminations(),
              dbBytes / 1e9));
    }
    assertThat(facts).isEqualTo(h.facts());
    assertThat(h.facts() / (double) events)
        .as("facts per event near the measured 1.5")
        .isBetween(1.2, 1.8);

    UUID tid = tenant.id();
    long factsBefore = scalar("select count(*) from memory.fact where tenant_id = '" + tid + "'");
    long findingVersionsBefore =
        scalar("select count(*) from intelligence.finding_version where tenant_id = '" + tid + "'");
    long findingsBefore =
        scalar("select count(*) from intelligence.finding where tenant_id = '" + tid + "'");
    long outboxBefore =
        scalar("select count(*) from platform.outbox where tenant_id = '" + tid + "'");
    long auditBefore =
        scalar("select count(*) from platform.audit_record where tenant_id = '" + tid + "'");
    long conclusionsBefore =
        scalar(
            "select count(*) from memory.fact where tenant_id = '"
                + tid
                + "' and basis = 'DERIVED'");

    Instant from = sliceFrom(end, days);
    long slices = (long) Math.ceil(Duration.between(from, end).toMinutes() / (sliceHours * 60.0));
    say(
        String.format(
            "Dry-run of R-ACCESS-001 version %d over [%s, %s): %d slices of %d h, %d at a time",
            newVersion, from, end, slices, sliceHours, parallelism));

    int compareDays = Integer.getInteger("bench.compareDays", 0);
    if (compareDays > 0) {
      // Throughput comparison only: the same slice of the history evaluated at several levels of
      // parallelism. No acceptance assertions are made on a partial window.
      Instant cFrom = from.plus(Duration.ofDays(Integer.getInteger("bench.compareFromDay", 0)));
      Instant cTo = cFrom.plus(Duration.ofDays(compareDays));
      boolean profile = Boolean.getBoolean("bench.profile");
      if (profile) {
        superuser().sql("create extension if not exists pg_stat_statements").update();
        superuser().sql("select pg_stat_statements_reset()").query().listOfRows();
      }
      for (String level : System.getProperty("bench.parallelismList", "6,12,16").split(",")) {
        int par = Integer.parseInt(level.trim());
        long c0 = System.nanoTime();
        ReplayService.RunView cv =
            replayService.dryRunSliced(
                ctx, "R-ACCESS-001", newVersion, cFrom, cTo, Duration.ofHours(sliceHours), par);
        double cs = (System.nanoTime() - c0) / 1e9;
        long ev = cv.report().get("evaluations").asLong();
        say(
            String.format(
                "Parallelism %2d over the first %d days: %d evaluations in %.1f s = %.1f evaluations/s (%.2f ms each, wall)",
                par, compareDays, ev, cs, ev / cs, cs * 1000 / Math.max(1, ev)));
      }
      if (profile) {
        profileStatements(tid, cTo);
      }
      Path cOut = Path.of("benchmark-output");
      Files.createDirectories(cOut);
      Files.writeString(cOut.resolve("p3-fullvolume-" + label + ".txt"), report.toString());
      return;
    }

    Runtime rt = Runtime.getRuntime();
    long r0 = System.nanoTime();
    ReplayService.RunView run =
        replayService.dryRunSliced(
            ctx, "R-ACCESS-001", newVersion, from, end, Duration.ofHours(sliceHours), parallelism);
    double runSeconds = (System.nanoTime() - r0) / 1e9;
    JsonNode rep = run.report();
    long evaluations = rep.get("evaluations").asLong();
    say(
        String.format(
            "Dry-run finished in %.1f s (%.2f h): %d trigger facts, %d evaluations (%.1f per second, %.2f ms each), outcomes %s",
            runSeconds,
            runSeconds / 3600,
            rep.get("triggerFactsConsidered").asLong(),
            evaluations,
            evaluations / runSeconds,
            runSeconds * 1000 / Math.max(1, evaluations),
            rep.get("outcomes")));
    say(
        "Would create "
            + rep.get("wouldCreateFindings").asLong()
            + " findings; "
            + rep.get("alreadyHaveALiveFinding").asLong()
            + " already live; unknowns "
            + rep.get("unknownCounts")
            + "; truncated="
            + rep.get("truncated").asBoolean());
    say(
        "JVM heap in use at the end: "
            + (rt.totalMemory() - rt.freeMemory()) / (1 << 20)
            + " MB of "
            + rt.maxMemory() / (1 << 20)
            + " MB");

    // ---- zero live mutation
    long factsAfter = scalar("select count(*) from memory.fact where tenant_id = '" + tid + "'");
    long findingVersionsAfter =
        scalar("select count(*) from intelligence.finding_version where tenant_id = '" + tid + "'");
    long findingsAfter =
        scalar("select count(*) from intelligence.finding where tenant_id = '" + tid + "'");
    long outboxAfter =
        scalar("select count(*) from platform.outbox where tenant_id = '" + tid + "'");
    long auditAfter =
        scalar("select count(*) from platform.audit_record where tenant_id = '" + tid + "'");
    long conclusionsAfter =
        scalar(
            "select count(*) from memory.fact where tenant_id = '"
                + tid
                + "' and basis = 'DERIVED'");
    say(
        String.format(
            "Live state before -> after: facts %d -> %d, derived conclusions %d -> %d, findings %d -> %d, finding versions %d -> %d, outbox rows %d -> %d; audit records %d -> %d (%d dry-run commands expected)",
            factsBefore,
            factsAfter,
            conclusionsBefore,
            conclusionsAfter,
            findingsBefore,
            findingsAfter,
            findingVersionsBefore,
            findingVersionsAfter,
            outboxBefore,
            outboxAfter,
            auditBefore,
            auditAfter,
            slices + 2));
    assertThat(factsAfter).as("zero live fact mutations").isEqualTo(factsBefore);
    assertThat(conclusionsAfter).as("no derived conclusion written").isEqualTo(conclusionsBefore);
    assertThat(findingsAfter).as("zero live findings created").isEqualTo(findingsBefore);
    assertThat(findingVersionsAfter)
        .as("zero live finding versions")
        .isEqualTo(findingVersionsBefore);
    assertThat(outboxAfter).as("no outbox event written by a dry-run").isEqualTo(outboxBefore);
    assertThat(auditAfter - auditBefore)
        .as("one audit record per dry-run command: start, each slice, finish")
        .isEqualTo(slices + 2);
    assertThat(rep.get("liveFindingVersionsBefore").asLong())
        .isEqualTo(rep.get("liveFindingVersionsAfter").asLong());
    assertThat(rep.get("truncated").asBoolean()).isFalse();
    assertThat(
            scalar(
                "select count(*) from intelligence.run_result where tenant_id = '"
                    + tid
                    + "' and run_id = '"
                    + run.runId()
                    + "' and live_findings_before = live_findings_after"))
        .isEqualTo(1);

    // ---- independent oracle: the generator knows who should match
    List<UUID> oraclePersons = new ArrayList<>();
    for (var e : h.oracle()) {
      oraclePersons.add(e.personId());
    }
    List<UUID> matched =
        superuser()
            .sql(
                "select distinct root_entity_id from intelligence.evaluation where tenant_id = :t and run_id = :r and result = 'MATCH' and root_entity_id = any(:ids)")
            .param("t", tid)
            .param("r", run.runId())
            .param("ids", oraclePersons.toArray(new UUID[0]))
            .query(UUID.class)
            .list();
    int agree = 0;
    List<String> disagree = new ArrayList<>();
    for (var e : h.oracle()) {
      boolean did = matched.contains(e.personId());
      if (did == e.accountEnabledThen()) {
        agree++;
      } else if (disagree.size() < 5) {
        disagree.add(e.personId() + " expected=" + e.accountEnabledThen() + " matched=" + did);
      }
    }
    say(
        "Independent oracle (generator's own knowledge of "
            + h.oracle().size()
            + " terminations): "
            + agree
            + " agree, "
            + (h.oracle().size() - agree)
            + " disagree "
            + disagree);
    // ---- every discrepancy between the generator's expectation and the dry-run, explained
    java.util.Set<UUID> matchedRoots =
        new java.util.HashSet<>(
            superuser()
                .sql(
                    "select distinct root_entity_id from intelligence.evaluation where tenant_id = :t and run_id = :r and result = 'MATCH'")
                .param("t", tid)
                .param("r", run.runId())
                .query(UUID.class)
                .list());
    List<UUID> expectedNotMatched = new ArrayList<>();
    for (UUID p : h.expectedMatchPersons()) {
      if (!matchedRoots.contains(p)) {
        expectedNotMatched.add(p);
      }
    }
    List<UUID> matchedNotExpected = new ArrayList<>();
    for (UUID r : matchedRoots) {
      if (!h.expectedMatchPersons().contains(r)) {
        matchedNotExpected.add(r);
      }
    }
    long explainedAmbiguous = 0;
    List<UUID> unexplained = new ArrayList<>();
    for (UUID u : expectedNotMatched) {
      if (h.ambiguousPersons().contains(u)) {
        explainedAmbiguous++;
      } else {
        unexplained.add(u);
      }
    }
    for (UUID u : matchedNotExpected) {
      if (h.ambiguousPersons().contains(u)) {
        explainedAmbiguous++;
      } else {
        unexplained.add(u);
      }
    }
    say(
        "Generator expectation (terminations recorded inside the window whose account was still enabled when the termination was recorded): "
            + h.expectedMatches()
            + "; terminations the generator placed BEFORE the window start (not inputs to this dry-run): "
            + h.terminationsRecordedBeforeTheWindow()
            + "; the dry-run would create "
            + rep.get("wouldCreateFindings").asLong()
            + " findings");
    say(
        "Discrepancies: expected but not matched = "
            + expectedNotMatched.size()
            + ", matched but not expected = "
            + matchedNotExpected.size()
            + "; explained by a flip within seconds of the termination or of the window start (ordering decided by random recording lag) = "
            + explainedAmbiguous
            + "; UNEXPLAINED = "
            + unexplained.size()
            + (unexplained.isEmpty()
                ? ""
                : " e.g. " + unexplained.subList(0, Math.min(5, unexplained.size()))));
    assertThat(unexplained).as("every discrepancy is explained").isEmpty();
    assertThat(agree).as("oracle agreement").isEqualTo(h.oracle().size());

    // ---- determinism: a second, differently sliced run over a slice of the window gives the
    // same report as the same slice run again
    Instant sf = from;
    Instant st = from.plus(Duration.ofDays(1));
    var a =
        replayService.dryRunSliced(
            ctx, "R-ACCESS-001", newVersion, sf, st, Duration.ofHours(6), parallelism);
    var b =
        replayService.dryRunSliced(ctx, "R-ACCESS-001", newVersion, sf, st, Duration.ofHours(4), 3);
    var single = replayService.dryRun(ctx, "R-ACCESS-001", newVersion, sf, st, 100_000);
    String ha = deterministicPart(a.report());
    String hb = deterministicPart(b.report());
    String hs = deterministicPart(single.report());
    say(
        "Determinism over the first day ("
            + a.report().get("evaluations").asLong()
            + " evaluations): 6 h slices x"
            + parallelism
            + " == 4 h slices x3: "
            + ha.equals(hb)
            + "; == single-transaction dry-run: "
            + ha.equals(hs));
    assertThat(hb).isEqualTo(ha);
    assertThat(hs).isEqualTo(ha);
    assertThat(
            scalar(
                "select count(*) from intelligence.finding_version where tenant_id = '"
                    + tid
                    + "'"))
        .isEqualTo(findingVersionsBefore);

    say(
        String.format(
            "Resource note: database size after the run %.2f GB",
            scalar("select pg_database_size(current_database())") / 1e9));

    Path out = Path.of("benchmark-output");
    Files.createDirectories(out);
    Files.writeString(out.resolve("p3-fullvolume-" + label + ".txt"), report.toString());
  }

  /** The report without timing: what makes a run reproducible. */
  private static String deterministicPart(JsonNode report) {
    var copy = (tools.jackson.databind.node.ObjectNode) report.deepCopy();
    copy.remove("elapsedMillis");
    return copy.toString();
  }
}
