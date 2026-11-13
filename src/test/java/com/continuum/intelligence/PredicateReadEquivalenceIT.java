package com.continuum.intelligence;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.intelligence.app.EvaluationService;
import com.continuum.intelligence.app.RuleService;
import com.continuum.intelligence.domain.EvaluationResult;
import com.continuum.intelligence.domain.Rule;
import com.continuum.intelligence.domain.RuleEvaluator;
import com.continuum.intelligence.domain.RuleParser;
import com.continuum.intelligence.domain.Snapshot;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.PointInTimeView;
import com.continuum.memory.domain.ResolvedEntry;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestDatabase;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The evaluation read path restricts a read to the one predicate a rule step asks for, and an index
 * on (tenant, object, predicate) serves it. This class proves that the restriction changes nothing
 * a rule can see, using the original behaviour (read everything about the entity, filter
 * afterwards) as an independent reference:
 *
 * <ul>
 *   <li>a hub asset with hundreds of incoming grants, a few controls that protect it (one ended,
 *       one learned later), and accounts whose state was superseded;
 *   <li>every (entity, direction, valid time, known time, predicate) combination in the matrix;
 *   <li>a second tenant with the same shape, which must not leak into the first;
 *   <li>the stored rule R-ACCESS-001 evaluated through the optimised snapshot and through the
 *       reference, with identical outcome, result hash, cited facts and trace;
 *   <li>the query plan: the predicate-restricted read of the hub uses the new index and filters out
 *       no rows, whereas the unrestricted read visits every incoming fact.
 * </ul>
 */
class PredicateReadEquivalenceIT extends MemoryIntegrationTest {

  private static final Instant T_FACTS = Instant.parse("2026-02-15T00:00:00Z");
  private static final Instant T_BASE = Instant.parse("2026-03-01T00:00:00Z");
  private static final Instant T_LEFT = Instant.parse("2026-03-02T00:00:00Z");
  private static final Instant T_ENDED = Instant.parse("2026-03-03T00:00:00Z");
  private static final Instant T_EVAL1 = Instant.parse("2026-03-04T00:00:00Z");
  private static final Instant T_DISABLED = Instant.parse("2026-03-05T00:00:00Z");
  private static final Instant T_LEARNED = Instant.parse("2026-03-07T00:00:00Z");
  private static final Instant T_EVAL2 = Instant.parse("2026-03-10T00:00:00Z");

  @Autowired TenantTransactions transactions;
  @Autowired RuleService rules;
  @Autowired EvaluationService evaluation;

  /** The ids of one tenant's synthetic organisation. */
  private record Org(
      TenantFixture tenant,
      CommandContext admin,
      CommandContext source,
      UUID person,
      UUID account,
      UUID hub,
      UUID smallAsset,
      UUID control,
      List<UUID> others) {}

  private Org build(String slug, int hubGrants) {
    TenantFixture t = newTenant();
    CommandContext admin = admin(t);
    CommandContext src = source(t, "svc-" + slug, "idp");
    CommandContext hris = source(t, "svc-hris-" + slug, "hris");
    clock.set(T_BASE);
    UUID person = entity(src, "PERSON");
    UUID account = entity(src, "IDENTITY_ACCOUNT");
    UUID hub = entity(src, "ASSET");
    UUID small = entity(src, "ASSET");
    UUID control = entity(src, "CONTROL");
    UUID endedControl = entity(src, "CONTROL");
    UUID lateControl = entity(src, "CONTROL");
    UUID risk = entity(src, "RISK");

    observed(hris, person, "employment_status", "ACTIVE", T_FACTS, null, "hris");
    facts.record(src, relationship(person, "holds", account, T_FACTS, null, Basis.OBSERVED, "idp"));
    observed(src, account, "enabled", true, T_FACTS, null, "idp");
    observed(src, account, "privileged", true, T_FACTS, null, "idp");
    facts.record(
        src, relationship(account, "grants_access_to", hub, T_FACTS, null, Basis.OBSERVED, "idp"));
    facts.record(
        src,
        relationship(account, "grants_access_to", small, T_FACTS, null, Basis.OBSERVED, "idp"));
    facts.record(src, relationship(control, "protects", hub, T_FACTS, null, Basis.OBSERVED, "idp"));
    facts.record(
        src, relationship(endedControl, "protects", hub, T_FACTS, T_ENDED, Basis.OBSERVED, "idp"));
    facts.record(
        src, relationship(control, "mitigates", risk, T_FACTS, null, Basis.OBSERVED, "idp"));

    // The person leaves (a later state supersedes the earlier one), recorded at T_LEFT.
    clock.set(T_LEFT);
    observed(hris, person, "employment_status", "TERMINATED", T_LEFT, null, "hris");
    // The account is disabled in the world from T_DISABLED but learned only then.
    clock.set(T_DISABLED);
    observed(src, account, "enabled", false, T_DISABLED, null, "idp");
    // A control that protects the hub since T_FACTS is recorded late (learned later than T_EVAL1).
    clock.set(T_LEARNED);
    facts.record(
        src, relationship(lateControl, "protects", hub, T_FACTS, null, Basis.OBSERVED, "idp"));

    List<UUID> others = new ArrayList<>();
    clock.set(T_BASE);
    for (int i = 0; i < hubGrants; i++) {
      UUID a = entity(src, "IDENTITY_ACCOUNT");
      others.add(a);
      observed(src, a, "enabled", i % 3 != 0, T_FACTS, null, "idp");
      facts.record(
          src, relationship(a, "grants_access_to", hub, T_FACTS, null, Basis.OBSERVED, "idp"));
    }
    return new Org(t, admin, src, person, account, hub, small, control, others);
  }

  /** Reference: the previous behaviour, read everything about the entity and filter afterwards. */
  private PointInTimeView unrestricted(
      Org o, UUID entity, boolean incoming, Instant valid, Instant known) {
    return transactions.executeReadOnly(
        o.tenant().id(),
        () -> queries.queryWithinCommand(o.admin(), entity, valid, known, incoming));
  }

  private PointInTimeView restricted(
      Org o, UUID entity, boolean incoming, Instant valid, Instant known, String predicate) {
    return transactions.executeReadOnly(
        o.tenant().id(),
        () -> queries.queryWithinCommand(o.admin(), entity, valid, known, incoming, predicate));
  }

  private int comparisons;

  private void assertEquivalent(Org o, UUID entity, boolean incoming, Instant v, Instant k) {
    PointInTimeView all = unrestricted(o, entity, incoming, v, k);
    Set<String> predicates = new LinkedHashSet<>(List.of("no_such_predicate"));
    all.entries().forEach(e -> predicates.add(e.predicate()));
    all.supersededFacts().forEach(f -> predicates.add(f.predicate()));
    all.learnedLaterFacts().forEach(f -> predicates.add(f.predicate()));
    for (String p : predicates) {
      PointInTimeView r = restricted(o, entity, incoming, v, k, p);
      List<ResolvedEntry> expected =
          all.entries().stream().filter(e -> e.predicate().equals(p)).toList();
      assertThat(r.entries())
          .as("entries of %s on %s (incoming=%s, valid=%s, known=%s)", p, entity, incoming, v, k)
          .isEqualTo(expected);
      assertThat(r.supersededFacts())
          .as("superseded facts of %s", p)
          .isEqualTo(all.supersededFacts().stream().filter(f -> f.predicate().equals(p)).toList());
      assertThat(r.learnedLaterFacts())
          .as("learned-later facts of %s", p)
          .isEqualTo(
              all.learnedLaterFacts().stream().filter(f -> f.predicate().equals(p)).toList());
      comparisons++;
    }
  }

  private void assertMatrix(Org o) {
    List<UUID> entities =
        new ArrayList<>(List.of(o.person(), o.account(), o.hub(), o.smallAsset(), o.control()));
    entities.addAll(o.others().subList(0, Math.min(3, o.others().size())));
    for (UUID e : entities) {
      for (boolean incoming : new boolean[] {false, true}) {
        for (Instant v : List.of(T_FACTS, T_LEFT, T_EVAL1, T_EVAL2)) {
          for (Instant k : List.of(T_BASE, T_EVAL1, T_LEARNED, T_EVAL2)) {
            assertEquivalent(o, e, incoming, v, k);
          }
        }
      }
    }
  }

  @Test
  void aPredicateRestrictedReadGivesExactlyTheEntriesOfTheUnrestrictedReadFilteredAfterwards() {
    Org a = build("a", 40);
    Org b = build("b", 40); // same shape, other tenant
    assertMatrix(a);
    assertMatrix(b);
    assertThat(comparisons).as("the matrix was actually exercised").isGreaterThan(1_000);

    // Increasing volume: the hub grows tenfold and the equivalence still holds.
    clock.set(T_BASE);
    for (int i = 0; i < 360; i++) {
      UUID x = entity(a.source(), "IDENTITY_ACCOUNT");
      facts.record(
          a.source(),
          relationship(x, "grants_access_to", a.hub(), T_FACTS, null, Basis.OBSERVED, "idp"));
    }
    for (Instant v : List.of(T_EVAL1, T_EVAL2)) {
      for (Instant k : List.of(T_EVAL1, T_EVAL2)) {
        assertEquivalent(a, a.hub(), true, v, k);
      }
    }

    // Tenant isolation: the hub in A counts only A's grants (41 + 360 + the small asset's grant is
    // elsewhere); none of B's 41 grants is visible, and vice versa.
    PointInTimeView hubA = restricted(a, a.hub(), true, T_EVAL2, T_EVAL2, "grants_access_to");
    PointInTimeView hubB = restricted(b, b.hub(), true, T_EVAL2, T_EVAL2, "grants_access_to");
    assertThat(hubA.entries()).hasSize(1 + 40 + 360);
    assertThat(hubB.entries()).hasSize(1 + 40);
    assertThat(hubA.entries().stream().map(e -> e.effective().factId()).toList())
        .doesNotContainAnyElementsOf(
            hubB.entries().stream().map(e -> e.effective().factId()).toList());
  }

  @Test
  void aReadAtAnEarlierKnownTimeDoesNotSeeALaterRecordingThroughTheRestrictedPath() {
    Org o = build("c", 5);
    // The late control was recorded at T_LEARNED: not known at T_EVAL1, known at T_EVAL2.
    assertThat(restricted(o, o.hub(), true, T_EVAL1, T_EVAL1, "protects").entries())
        .as(
            "at T_EVAL1: the open control only; the other ended at T_ENDED, the late one is unknown")
        .hasSize(1);
    assertThat(restricted(o, o.hub(), true, T_EVAL1, T_EVAL1, "protects").learnedLaterFacts())
        .hasSize(1);
    assertThat(restricted(o, o.hub(), true, T_EVAL2, T_EVAL2, "protects").entries())
        .as("at T_EVAL2: two different controls protect the hub, and both are visible")
        .hasSize(2);
    // And a supersession recorded later is not applied to an earlier known time.
    ResolvedEntry before =
        restricted(o, o.account(), false, T_EVAL1, T_EVAL1, "enabled").entries().get(0);
    ResolvedEntry after =
        restricted(o, o.account(), false, T_EVAL2, T_EVAL2, "enabled").entries().get(0);
    assertThat(before.effective().valueJson()).isEqualTo("true");
    assertThat(after.effective().valueJson()).isEqualTo("false");
  }

  @Test
  void theStoredRuleGivesTheSameResultThroughTheRestrictedSnapshotAndThroughTheReference() {
    Org o = build("d", 30);
    rules.installBuiltIns(o.admin());
    // R-ACCESS-001 (the stored built-in) needs the person's governance links to be unknowns only;
    // what matters is that the two read paths agree on every field of the result.
    Rule rule = new RuleParser(Set.of()).parse(rules.get(o.admin(), "R-ACCESS-001", 1).document());
    for (Instant at : List.of(T_EVAL1, T_EVAL2)) {
      EvaluationResult optimised =
          transactions.executeReadOnly(
              o.tenant().id(),
              () -> evaluation.evaluateAt(o.admin(), rule, o.person(), at, at, at));
      EvaluationResult reference =
          transactions.executeReadOnly(
              o.tenant().id(),
              () -> {
                // The original behaviour: only the two-argument read exists; filtering is done by
                // the default method of Snapshot.
                Snapshot original =
                    new Snapshot() {
                      @Override
                      public List<ResolvedEntry> entries(UUID entityId, boolean incoming) {
                        return queries
                            .queryWithinCommand(o.admin(), entityId, at, at, incoming)
                            .entries();
                      }

                      @Override
                      public int pendingReviews(UUID entityId) {
                        return 0;
                      }
                    };
                return RuleEvaluator.evaluate(rule, o.person(), original, at, Map.of());
              });
      assertThat(optimised.outcome()).isEqualTo(reference.outcome());
      assertThat(optimised.resultHash()).isEqualTo(reference.resultHash());
      assertThat(optimised.citedFactIds()).isEqualTo(reference.citedFactIds());
      assertThat(optimised.trace()).isEqualTo(reference.trace());
    }
    // The scenario is live: T_EVAL1 (account still enabled in the world's records at that time) is
    // a finding, T_EVAL2 (account disabled) is not, so the comparison covers both branches.
    EvaluationResult e1 =
        transactions.executeReadOnly(
            o.tenant().id(),
            () -> evaluation.evaluateAt(o.admin(), rule, o.person(), T_EVAL1, T_EVAL1, T_EVAL1));
    EvaluationResult e2 =
        transactions.executeReadOnly(
            o.tenant().id(),
            () -> evaluation.evaluateAt(o.admin(), rule, o.person(), T_EVAL2, T_EVAL2, T_EVAL2));
    assertThat(e1.outcome().name()).isEqualTo("MATCH");
    assertThat(e2.outcome().name()).isEqualTo("NO_MATCH");
  }

  @Test
  void theRestrictedReadOfAHubUsesTheNewIndexAndVisitsOnlyTheWantedPredicate() throws Exception {
    Org o = build("e", 400);
    superuser().sql("analyze memory.fact").update();
    String sql =
        com.continuum.memory.persistence.FactRepository.pointInTimeSql(true, true)
            .replace(":tenant", "'" + o.tenant().id() + "'::uuid")
            .replace(":entity", "'" + o.hub() + "'::uuid")
            .replace(":validAt", "'" + T_EVAL2 + "'")
            .replace(":knownAt", "'" + T_EVAL2 + "'")
            .replace(":predicate", "'protects'");
    String unrestricted =
        com.continuum.memory.persistence.FactRepository.pointInTimeSql(true, false)
            .replace(":tenant", "'" + o.tenant().id() + "'::uuid")
            .replace(":entity", "'" + o.hub() + "'::uuid")
            .replace(":validAt", "'" + T_EVAL2 + "'")
            .replace(":knownAt", "'" + T_EVAL2 + "'");
    String restrictedPlan = plan(sql);
    String unrestrictedPlan = plan(unrestricted);
    assertThat(restrictedPlan).contains("fact_by_object_predicate");
    // The index condition carries the predicate, so the scan visits only the three `protects` facts
    // (one of which has ended and is filtered by validity); none of the 400 grants is visited.
    assertThat(restrictedPlan).contains("predicate = 'protects'::text");
    java.util.regex.Matcher removed =
        java.util.regex.Pattern.compile("Rows Removed by Filter: (\\d+)").matcher(restrictedPlan);
    assertThat(removed.find()).isTrue();
    assertThat(Integer.parseInt(removed.group(1))).isLessThanOrEqualTo(3);
    assertThat(restrictedPlan).containsPattern("actual rows=2 loops=1");
    // The unrestricted read returns every incoming fact (the 400 grants and the controls).
    assertThat(unrestrictedPlan).containsPattern("rows=4\\d\\d ");
  }

  private String plan(String sql) throws Exception {
    try (Connection c = TestDatabase.superuserDataSource().getConnection();
        Statement st = c.createStatement()) {
      st.execute("set enable_seqscan = off");
      st.execute("set enable_bitmapscan = off");
      StringBuilder out = new StringBuilder();
      try (ResultSet rs = st.executeQuery("explain (analyze, buffers, timing off) " + sql)) {
        while (rs.next()) {
          out.append(rs.getString(1)).append('\n');
        }
      }
      return out.toString();
    }
  }
}
