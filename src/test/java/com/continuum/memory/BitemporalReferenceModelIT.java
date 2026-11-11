package com.continuum.memory;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.memory.app.MemoryQueryService.Mode;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.PointInTimeView;
import com.continuum.memory.domain.ResolvedEntry;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * P2-AC-02: {@code current()}, {@code worldAt(T)} and {@code knewAt(T)} (and the general as-of
 * query) are correct over a history with at least 10,000 supersessions, verified against an
 * independent reference model.
 *
 * <p>A seeded generator issues thousands of overlapping writes of mixed basis and source through
 * the REAL write path on real PostgreSQL. A separate in-memory model, written from the approved
 * precedence rule using plain interval arithmetic (no SQL, no shared code with the system under
 * test), applies the same writes. Afterwards random (valid time, known time) probes must produce
 * identical sets of effective, superseded and learned-later facts. Seeds are fixed, so any failure
 * is reproducible.
 */
class BitemporalReferenceModelIT extends MemoryIntegrationTest {

  private static final long OPEN = Long.MAX_VALUE;
  private static final Instant EPOCH = Instant.parse("2020-01-01T00:00:00Z");
  private static final Instant RECORD_EPOCH = Instant.parse("2026-01-01T00:00:00Z");

  private static Instant at(long minutes) {
    return EPOCH.plusSeconds(60 * minutes);
  }

  private static Instant recordedAt(long step) {
    return RECORD_EPOCH.plusSeconds(60 * step);
  }

  // ---------------------------------------------------------------------------- reference model

  /**
   * Independent model of the approved semantics. Times are whole minutes; OPEN is an unbounded end.
   */
  static final class Model {
    record Fact(
        int id, int key, int rank, String sourceRelationship, long from, long to, long recorded) {}

    record Supersession(int superseded, int superseding, long from, long to, long recorded) {}

    final List<Fact> facts = new ArrayList<>();
    final List<Supersession> supersessions = new ArrayList<>();

    void write(Fact incoming) {
      for (Fact existing : facts) {
        if (existing.key() != incoming.key()) {
          continue;
        }
        List<long[]> effective = new ArrayList<>();
        effective.add(new long[] {existing.from(), existing.to()});
        for (Supersession s : supersessions) {
          if (s.superseded() == existing.id()) {
            effective = subtract(effective, s.from(), s.to());
          }
        }
        for (long[] piece : intersect(effective, incoming.from(), incoming.to())) {
          boolean supersedes =
              incoming.rank() > existing.rank()
                  || (incoming.rank() == existing.rank()
                      && incoming.sourceRelationship().equals(existing.sourceRelationship()));
          if (supersedes) {
            supersessions.add(
                new Supersession(
                    existing.id(), incoming.id(), piece[0], piece[1], incoming.recorded()));
          }
        }
      }
      facts.add(incoming);
    }

    private static List<long[]> subtract(List<long[]> ranges, long from, long to) {
      List<long[]> out = new ArrayList<>();
      for (long[] r : ranges) {
        if (to <= r[0] || from >= r[1]) {
          out.add(r);
          continue;
        }
        if (from > r[0]) {
          out.add(new long[] {r[0], from});
        }
        if (to < r[1]) {
          out.add(new long[] {to, r[1]});
        }
      }
      return out;
    }

    private static List<long[]> intersect(List<long[]> ranges, long from, long to) {
      List<long[]> out = new ArrayList<>();
      for (long[] r : ranges) {
        long lo = Math.max(r[0], from);
        long hi = Math.min(r[1], to);
        if (lo < hi) {
          out.add(new long[] {lo, hi});
        }
      }
      return out;
    }

    private boolean supersededFor(Fact f, long validAt, long knownAt) {
      for (Supersession s : supersessions) {
        if (s.superseded() == f.id()
            && s.recorded() <= knownAt
            && s.from() <= validAt
            && validAt < s.to()) {
          return true;
        }
      }
      return false;
    }

    private static boolean valid(Fact f, long validAt) {
      return f.from() <= validAt && validAt < f.to();
    }

    Set<Integer> effective(int key, long validAt, long knownAt) {
      Set<Integer> ids = new HashSet<>();
      for (Fact f : facts) {
        if (f.key() == key
            && f.recorded() <= knownAt
            && valid(f, validAt)
            && !supersededFor(f, validAt, knownAt)) {
          ids.add(f.id());
        }
      }
      return ids;
    }

    Set<Integer> superseded(int key, long validAt, long knownAt) {
      Set<Integer> ids = new HashSet<>();
      for (Fact f : facts) {
        if (f.key() == key
            && f.recorded() <= knownAt
            && valid(f, validAt)
            && supersededFor(f, validAt, knownAt)) {
          ids.add(f.id());
        }
      }
      return ids;
    }

    Set<Integer> learnedLater(int key, long validAt, long knownAt) {
      Set<Integer> ids = new HashSet<>();
      for (Fact f : facts) {
        if (f.key() == key && f.recorded() > knownAt && valid(f, validAt)) {
          ids.add(f.id());
        }
      }
      return ids;
    }
  }

  // ---------------------------------------------------------------------------- the experiment

  private record Result(long writes, long supersessions, long probes) {}

  private Result runScenario(long seed, int writes, int probesPerKey) {
    Random random = new Random(seed);
    TenantFixture tenant = newTenant();
    CommandContext analyst1 = analyst(tenant, "analyst-1");
    CommandContext analyst2 = analyst(tenant, "analyst-2");
    CommandContext hris = source(tenant, "svc-hris", "hris");
    CommandContext idp = source(tenant, "svc-idp", "idp");
    CommandContext rules =
        actor(tenant, "svc-rules", ActorType.SYSTEM, List.of("derivation_engine"), List.of());
    CommandContext infer =
        actor(tenant, "svc-infer", ActorType.SYSTEM, List.of("inference_engine"), List.of());
    CommandContext adminCtx = admin(tenant);

    // Writer table: basis, context, source key, source relationship (what "same source" means).
    record Writer(Basis basis, CommandContext ctx, String sourceKey, String relationship) {}
    List<Writer> writers =
        List.of(
            new Writer(Basis.OBSERVED, hris, "hris", "hris"),
            new Writer(Basis.OBSERVED, idp, "idp", "idp"),
            new Writer(Basis.ASSERTED, analyst1, null, "manual:" + analyst1.actor().id()),
            new Writer(Basis.ASSERTED, analyst2, null, "manual:" + analyst2.actor().id()),
            new Writer(Basis.DERIVED, rules, null, "continuum.derivation"),
            new Writer(Basis.INFERRED, infer, null, "continuum.inference"));

    List<UUID> entities = new ArrayList<>();
    for (int i = 0; i < 2; i++) {
      entities.add(entity(hris, "IDENTITY_ACCOUNT"));
    }
    String[] predicates = {"enabled", "privileged"};
    int keyCount = entities.size() * predicates.length;

    Model model = new Model();
    Map<Integer, UUID> dbId = new HashMap<>();
    Map<UUID, Integer> modelId = new HashMap<>();

    for (int step = 0; step < writes; step++) {
      int key = random.nextInt(keyCount);
      UUID entity = entities.get(key / predicates.length);
      String predicate = predicates[key % predicates.length];
      Writer w = writers.get(random.nextInt(writers.size()));
      long from = random.nextInt(3_000);
      long to = random.nextInt(100) < 35 ? OPEN : from + 1 + random.nextInt(1_500);
      boolean value = random.nextBoolean();

      clock.set(recordedAt(step));
      var result =
          facts.record(
              w.ctx(),
              attribute(
                  entity,
                  predicate,
                  value,
                  at(from),
                  to == OPEN ? null : at(to),
                  w.basis(),
                  w.sourceKey()));
      model.write(new Model.Fact(step, key, w.basis().rank(), w.relationship(), from, to, step));
      dbId.put(step, result.factId());
      modelId.put(result.factId(), step);
    }

    long dbSupersessions =
        superuser()
            .sql("select count(*) from memory.fact_supersession where tenant_id = :t")
            .param("t", tenant.id())
            .query(Long.class)
            .single();
    assertThat(dbSupersessions)
        .as(
            "the system and the reference model create the same number of supersession pieces (seed %d)",
            seed)
        .isEqualTo(model.supersessions.size());

    long probes = 0;
    for (int key = 0; key < keyCount; key++) {
      UUID entity = entities.get(key / predicates.length);
      String predicate = predicates[key % predicates.length];
      for (int p = 0; p < probesPerKey; p++) {
        long validAt = random.nextInt(5_000) - 200;
        long knownStep = random.nextInt(writes + 20) - 5;
        Instant knownAt = recordedAt(knownStep);
        long knownMinutesForModel = knownStep; // model 'recorded' uses the same step counter
        PointInTimeView view =
            queries.query(analyst1, entity, Mode.AS_OF, at(validAt), knownAt, false);

        Set<Integer> actualEffective = new HashSet<>();
        for (ResolvedEntry e : view.entries()) {
          if (!e.predicate().equals(predicate)) {
            continue;
          }
          if (e.effective() != null) actualEffective.add(modelId.get(e.effective().factId()));
          e.competing().forEach(f -> actualEffective.add(modelId.get(f.factId())));
          e.corroborating().forEach(f -> actualEffective.add(modelId.get(f.factId())));
          e.contested().forEach(f -> actualEffective.add(modelId.get(f.factId())));
        }
        Set<Integer> actualSuperseded = new HashSet<>();
        view.supersededFacts().stream()
            .filter(f -> f.predicate().equals(predicate))
            .forEach(f -> actualSuperseded.add(modelId.get(f.factId())));
        Set<Integer> actualLater = new HashSet<>();
        view.learnedLaterFacts().stream()
            .filter(f -> f.predicate().equals(predicate))
            .forEach(f -> actualLater.add(modelId.get(f.factId())));

        String where =
            "seed=" + seed + " key=" + key + " validAt=" + validAt + " knownStep=" + knownStep;
        assertThat(actualEffective)
            .as("effective facts, " + where)
            .isEqualTo(model.effective(key, validAt, knownMinutesForModel));
        assertThat(actualSuperseded)
            .as("superseded facts, " + where)
            .isEqualTo(model.superseded(key, validAt, knownMinutesForModel));
        assertThat(actualLater)
            .as("learned-later facts, " + where)
            .isEqualTo(model.learnedLater(key, validAt, knownMinutesForModel));
        probes++;
      }
    }
    assertThat(auditRecords(adminCtx)).isNotEmpty();
    return new Result(writes, dbSupersessions, probes);
  }

  @Test
  void largeHistoryMatchesTheReferenceModelWithMoreThanTenThousandSupersessions() {
    Result r = runScenario(20_260_301L, 4_000, 150);
    System.out.printf(
        "P2-AC-02 evidence: seed=20260301 writes=%d supersessions=%d probes=%d%n",
        r.writes(), r.supersessions(), r.probes());
    assertThat(r.supersessions())
        .as("history size required by P2-AC-02")
        .isGreaterThanOrEqualTo(10_000);
  }

  @Test
  void aSecondIndependentSeedAlsoMatches() {
    Result r = runScenario(7L, 1_500, 100);
    System.out.printf(
        "P2-AC-02 evidence: seed=7 writes=%d supersessions=%d probes=%d%n",
        r.writes(), r.supersessions(), r.probes());
  }
}
