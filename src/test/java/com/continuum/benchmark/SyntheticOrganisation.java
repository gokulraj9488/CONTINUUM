package com.continuum.benchmark;

import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.Confidence;
import com.continuum.memory.domain.FactContentHash;
import com.continuum.memory.domain.TimePrecision;
import com.continuum.memory.domain.ValidPeriod;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestDatabase;
import java.io.StringReader;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.TreeMap;
import java.util.UUID;
import org.postgresql.PGConnection;
import org.postgresql.copy.CopyManager;

/**
 * A deterministic synthetic organisation with a five-year, internally consistent history. NO real
 * data is used.
 *
 * <p>Rows are bulk-loaded with COPY, but they have EXACTLY the shapes the real write path produces:
 * observed series where each newer report from the same source supersedes the previous one over the
 * overlap, ended relationships, lower-ranked claims that are preserved as conflicts, and equal-rank
 * disputes between two sources. The benchmark proves the loaded data is read correctly by the real
 * query service by checking a sample of accounts against the generator's own expected state.
 *
 * <p>Same seed, same data: every identifier, timestamp and value derives from {@link
 * SplittableRandom}.
 */
public final class SyntheticOrganisation {

  /** Scale of one tenant. */
  public record TenantScale(int persons, int accounts, int assets, int orgUnits) {}

  /**
   * What the generator remembers about sampled accounts so results can be checked independently.
   */
  public record SampledAccount(
      UUID tenantId,
      UUID accountId,
      List<Instant> enabledFrom,
      List<Boolean> enabledValue,
      Instant createdRecordedAt) {}

  public record Loaded(
      TenantFixture tenant,
      List<UUID> persons,
      List<UUID> accounts,
      List<UUID> assets,
      List<SampledAccount> samples,
      long entities,
      long facts,
      long supersessions,
      long conflicts) {}

  public static final Instant END = Instant.parse("2026-11-01T00:00:00Z");
  public static final Instant START = END.minus(Duration.ofDays(5 * 365));
  private static final String AUTH = "v1:r26";
  private static final long DAY = 86_400L;

  private final long seed;
  private final boolean discardWrites;

  public SyntheticOrganisation(long seed) {
    this(seed, false);
  }

  /**
   * With {@code discardWrites} the generator runs exactly as it would to load, derives the same
   * identifiers and expectations from the same seed, and writes nothing. It exists so a benchmark
   * can re-attach to a history that was already loaded and still know what the generator expected
   * (the oracle, the expected matches and the counts to compare the stored history against).
   */
  public SyntheticOrganisation(long seed, boolean discardWrites) {
    this.seed = seed;
    this.discardWrites = discardWrites;
  }

  public Loaded load(TenantFixture tenant, int tenantIndex, TenantScale scale, int sampleSize)
      throws Exception {
    SplittableRandom rnd = new SplittableRandom(seed * 1_000_003L + tenantIndex);
    UUID tenantId = tenant.id();
    UUID actorSystem = uuid(rnd);
    UUID actorHuman = uuid(rnd);
    Counter counter = new Counter();

    try (Connection c = TestDatabase.superuserConnection()) {
      c.setAutoCommit(false);
      try (Statement s = c.createStatement()) {
        // A privileged bulk load: with replica role, row triggers and foreign-key triggers do not
        // fire, which is
        // much faster. The generator is internally consistent, and every CHECK constraint still
        // applies.
        s.execute("set local session_replication_role = replica");
      }
      CopyManager copy = c.unwrap(PGConnection.class).getCopyAPI();
      Sinks sink = new Sinks(copy, tenantId, discardWrites);

      List<UUID> assets = entities(sink, rnd, "ASSET", scale.assets(), counter);
      List<UUID> orgUnits = entities(sink, rnd, "ORGANISATIONAL_UNIT", scale.orgUnits(), counter);
      List<UUID> persons = entities(sink, rnd, "PERSON", scale.persons(), counter);
      List<UUID> accounts = entities(sink, rnd, "IDENTITY_ACCOUNT", scale.accounts(), counter);
      List<UUID> controls =
          entities(sink, rnd, "CONTROL", Math.max(20, scale.assets() * 3 / 2), counter);
      List<UUID> risks = entities(sink, rnd, "RISK", Math.max(10, scale.assets()), counter);
      List<UUID> policies = entities(sink, rnd, "POLICY", Math.max(5, scale.assets() / 4), counter);
      List<UUID> obligations =
          entities(sink, rnd, "OBLIGATION", Math.max(5, scale.assets() / 2), counter);

      for (int i = 0; i < assets.size(); i++) {
        series(
            sink,
            counter,
            rnd,
            assets.get(i),
            "ASSET",
            "name",
            "STRING",
            Basis.OBSERVED,
            "cmdb",
            actorSystem,
            List.of(START),
            List.of("Asset-" + i));
        series(
            sink,
            counter,
            rnd,
            assets.get(i),
            "ASSET",
            "criticality",
            "STRING",
            Basis.OBSERVED,
            "cmdb",
            actorSystem,
            List.of(START),
            List.of(i % 5 == 0 ? "HIGH" : "MEDIUM"));
      }
      for (int i = 0; i < orgUnits.size(); i++) {
        series(
            sink,
            counter,
            rnd,
            orgUnits.get(i),
            "ORGANISATIONAL_UNIT",
            "name",
            "STRING",
            Basis.OBSERVED,
            "hris",
            actorSystem,
            List.of(START),
            List.of("Unit-" + i));
      }
      for (int i = 0; i < controls.size(); i++) {
        UUID ctl = controls.get(i);
        Instant t1 = START.plusSeconds(rnd.nextLong(DAY * 400));
        Instant t2 = t1.plusSeconds(DAY * (30 + rnd.nextLong(600)));
        series(
            sink,
            counter,
            rnd,
            ctl,
            "CONTROL",
            "implementation_status",
            "STRING",
            Basis.OBSERVED,
            "grc",
            actorSystem,
            List.of(t1, t2),
            List.of("DESIGNED", "OPERATING"));
        relationship(
            sink,
            counter,
            rnd,
            ctl,
            "CONTROL",
            "mitigates",
            risks.get(i % risks.size()),
            "RISK",
            "grc",
            actorSystem,
            t1,
            null);
        relationship(
            sink,
            counter,
            rnd,
            ctl,
            "CONTROL",
            "protects",
            assets.get(i % assets.size()),
            "ASSET",
            "grc",
            actorSystem,
            t1,
            null);
        relationship(
            sink,
            counter,
            rnd,
            ctl,
            "CONTROL",
            "implements",
            policies.get(i % policies.size()),
            "POLICY",
            "grc",
            actorSystem,
            t1,
            null);
      }
      for (int i = 0; i < policies.size(); i++) {
        relationship(
            sink,
            counter,
            rnd,
            policies.get(i),
            "POLICY",
            "satisfies",
            obligations.get(i % obligations.size()),
            "OBLIGATION",
            "grc",
            actorSystem,
            START,
            null);
      }

      for (int p = 0; p < persons.size(); p++) {
        UUID person = persons.get(p);
        Instant hired = START.plusSeconds(rnd.nextLong(DAY * 1_640L));
        series(
            sink,
            counter,
            rnd,
            person,
            "PERSON",
            "display_name",
            "STRING",
            Basis.OBSERVED,
            "hris",
            actorSystem,
            List.of(hired),
            List.of("Person-" + p));
        series(
            sink,
            counter,
            rnd,
            person,
            "PERSON",
            "employment_start",
            "DATE",
            Basis.OBSERVED,
            "hris",
            actorSystem,
            List.of(hired),
            List.of(LocalDate.ofInstant(hired, ZoneOffset.UTC).toString()));
        boolean leaver = rnd.nextInt(100) < 15;
        if (leaver) {
          Instant left = hired.plusSeconds(DAY * (60 + rnd.nextLong(900)));
          if (left.isAfter(END)) left = END.minusSeconds(DAY);
          series(
              sink,
              counter,
              rnd,
              person,
              "PERSON",
              "employment_status",
              "STRING",
              Basis.OBSERVED,
              "hris",
              actorSystem,
              List.of(hired, left),
              List.of("ACTIVE", "TERMINATED"));
          series(
              sink,
              counter,
              rnd,
              person,
              "PERSON",
              "employment_end",
              "DATE",
              Basis.OBSERVED,
              "hris",
              actorSystem,
              List.of(left),
              List.of(LocalDate.ofInstant(left, ZoneOffset.UTC).toString()));
        } else {
          series(
              sink,
              counter,
              rnd,
              person,
              "PERSON",
              "employment_status",
              "STRING",
              Basis.OBSERVED,
              "hris",
              actorSystem,
              List.of(hired),
              List.of("ACTIVE"));
        }
        int moves = 1 + rnd.nextInt(3);
        relationshipSeries(
            sink,
            counter,
            rnd,
            person,
            "PERSON",
            "member_of",
            orgUnits,
            "ORGANISATIONAL_UNIT",
            "hris",
            actorSystem,
            hired,
            moves);
        if (p > 0) {
          relationshipSeries(
              sink,
              counter,
              rnd,
              person,
              "PERSON",
              "reports_to",
              persons.subList(0, Math.min(p, 200)),
              "PERSON",
              "hris",
              actorSystem,
              hired,
              1 + rnd.nextInt(2));
        }
      }

      List<SampledAccount> samples = new ArrayList<>();
      for (int a = 0; a < accounts.size(); a++) {
        UUID account = accounts.get(a);
        Instant created = START.plusSeconds(rnd.nextLong(DAY * 1_640L));
        series(
            sink,
            counter,
            rnd,
            account,
            "IDENTITY_ACCOUNT",
            "account_identifier",
            "STRING",
            Basis.OBSERVED,
            "idp",
            actorSystem,
            List.of(created),
            List.of("acct-" + a));
        series(
            sink,
            counter,
            rnd,
            account,
            "IDENTITY_ACCOUNT",
            "account_type",
            "STRING",
            Basis.OBSERVED,
            "idp",
            actorSystem,
            List.of(created),
            List.of(a % 17 == 0 ? "SERVICE" : "USER"));
        series(
            sink,
            counter,
            rnd,
            account,
            "IDENTITY_ACCOUNT",
            "privileged",
            "BOOLEAN",
            Basis.OBSERVED,
            "idp",
            actorSystem,
            List.of(created),
            List.of(rnd.nextInt(100) < 8));

        int toggles = weightedToggles(rnd);
        List<Instant> from = new ArrayList<>();
        List<Object> values = new ArrayList<>();
        from.add(created);
        values.add(Boolean.TRUE);
        Instant cursor = created;
        for (int k = 0; k < toggles; k++) {
          long remaining = Math.max(DAY, END.getEpochSecond() - cursor.getEpochSecond() - DAY);
          cursor =
              cursor.plusSeconds(DAY + rnd.nextLong(Math.max(1, remaining / (toggles - k + 1))));
          if (!cursor.isBefore(END)) break;
          from.add(cursor);
          values.add(k % 2 == 0 ? Boolean.FALSE : Boolean.TRUE);
        }
        List<F> factIds =
            series(
                sink,
                counter,
                rnd,
                account,
                "IDENTITY_ACCOUNT",
                "enabled",
                "BOOLEAN",
                Basis.OBSERVED,
                "idp",
                actorSystem,
                from,
                values);

        // Frequent attribute: last_login observed on a fixed number of days.
        List<Instant> logins = new ArrayList<>();
        List<Object> loginValues = new ArrayList<>();
        Instant t = created;
        for (int k = 0; k < 12; k++) {
          t =
              t.plusSeconds(
                  DAY
                      + rnd.nextLong(
                          Math.max(1, (END.getEpochSecond() - t.getEpochSecond()) / (12 - k + 1))));
          if (!t.isBefore(END)) break;
          logins.add(t);
          loginValues.add(t.toString());
        }
        if (!logins.isEmpty()) {
          series(
              sink,
              counter,
              rnd,
              account,
              "IDENTITY_ACCOUNT",
              "last_login",
              "TIMESTAMP",
              Basis.OBSERVED,
              "idp",
              actorSystem,
              logins,
              loginValues);
        }

        for (int g = 0; g < 3; g++) {
          Instant until =
              rnd.nextInt(100) < 20 ? created.plusSeconds(DAY * (30 + rnd.nextLong(400))) : null;
          if (until != null && !until.isBefore(END)) until = null;
          relationship(
              sink,
              counter,
              rnd,
              account,
              "IDENTITY_ACCOUNT",
              "grants_access_to",
              assets.get(rnd.nextInt(assets.size())),
              "ASSET",
              "idp",
              actorSystem,
              created,
              until);
        }
        relationship(
            sink,
            counter,
            rnd,
            persons.get(a % persons.size()),
            "PERSON",
            "holds",
            account,
            "IDENTITY_ACCOUNT",
            "hris",
            actorSystem,
            created,
            null);

        // Disagreements, only on accounts with a single enabled report so exactly one conflict row
        // is correct.
        if (from.size() == 1) {
          int roll = rnd.nextInt(1_000);
          if (roll < 20) { // a human claim contradicting the observation
            Instant claimAt = created.plusSeconds(DAY * (1 + rnd.nextLong(300)));
            if (claimAt.isBefore(END)) {
              F claim =
                  fact(
                      sink,
                      counter,
                      rnd,
                      account,
                      "IDENTITY_ACCOUNT",
                      "enabled",
                      "BOOLEAN",
                      Basis.ASSERTED,
                      "manual",
                      "manual:" + actorHuman,
                      actorHuman,
                      "HUMAN",
                      Boolean.FALSE,
                      claimAt,
                      null,
                      null);
              conflict(
                  sink,
                  counter,
                  factIds.get(0).id(),
                  claim.id(),
                  claimAt,
                  claim.recorded(),
                  "NEW_LOWER_RANK");
            }
          } else if (roll < 25) { // a second observing source that disagrees
            Instant at = created.plusSeconds(DAY * (1 + rnd.nextLong(300)));
            if (at.isBefore(END)) {
              F other =
                  fact(
                      sink,
                      counter,
                      rnd,
                      account,
                      "IDENTITY_ACCOUNT",
                      "enabled",
                      "BOOLEAN",
                      Basis.OBSERVED,
                      "idp2",
                      "idp2",
                      actorSystem,
                      "SYSTEM",
                      Boolean.FALSE,
                      at,
                      null,
                      null);
              conflict(
                  sink,
                  counter,
                  factIds.get(0).id(),
                  other.id(),
                  at,
                  other.recorded(),
                  "EQUAL_RANK_DIFFERENT_SOURCE");
            }
          }
        }

        if (a < sampleSize) {
          List<Boolean> expected = new ArrayList<>();
          values.forEach(v -> expected.add((Boolean) v));
          samples.add(new SampledAccount(tenantId, account, new ArrayList<>(from), expected, null));
        }
      }
      sink.flushAll();
      c.commit();

      try (Statement s = c.createStatement()) {
        s.execute(
            "analyze memory.entity, memory.fact, memory.fact_supersession, memory.fact_conflict");
      }
      return new Loaded(
          tenant,
          persons,
          accounts,
          assets,
          samples,
          counter.entities,
          counter.facts,
          counter.supersessions,
          counter.conflicts);
    }
  }

  // ----------------------------------------------------------------------------------------
  // generation helpers

  private static int weightedToggles(SplittableRandom rnd) {
    int r = rnd.nextInt(100);
    if (r < 55) return 0;
    if (r < 75) return 1;
    if (r < 90) return 2;
    if (r < 97) return 3;
    return 4;
  }

  /** A termination the generator knows the answer for, to check the evaluated result against. */
  public record ExpectedTermination(
      UUID personId, UUID accountId, Instant terminationRecordedAt, boolean accountEnabledThen) {}

  /** What a change-history load created. */
  public record ChangeHistory(
      long events,
      long persons,
      long entities,
      long facts,
      long supersessions,
      long terminations,
      long expectedMatches,
      long terminationsRecordedBeforeTheWindow,
      java.util.Set<UUID> expectedMatchPersons,
      java.util.Set<UUID> ambiguousPersons,
      List<ExpectedTermination> oracle,
      Instant from,
      Instant to) {}

  private static final Basis OBSERVED = Basis.OBSERVED;

  /**
   * A change history shaped by the measured event mix of the ingestion benchmark (6 percent joiners
   * with an account, 5 percent terminations, 40 percent account state changes, 25 percent
   * entitlement changes, 20 percent employment changes, normalised to events that produce facts)
   * and the mapped facts per event type, over {@code days} days that end at {@code end}. Each fact
   * has exactly the shape the normalisation handler writes (same predicates, observed, superseding
   * series, recorded a minute after it became valid). It does not create raw events or processing
   * rows: rule evaluation reads memory only.
   *
   * <p>Deterministic for a given seed. Rows are loaded with COPY in committed batches.
   */
  public ChangeHistory loadChangeHistory(
      TenantFixture tenant,
      int tenantIndex,
      long events,
      int days,
      int basePersons,
      Instant end,
      int oracleSize)
      throws Exception {
    SplittableRandom rnd = new SplittableRandom(seed * 7_919L + tenantIndex);
    UUID tenantId = tenant.id();
    UUID actorHris = uuid(rnd);
    UUID actorIdp = uuid(rnd);
    Counter counter = new Counter();
    counter.fixedLagSeconds = 60;
    Instant start = end.minus(Duration.ofDays(days));
    long window = Duration.ofDays(days).toSeconds();
    long weights = 96;
    long joiners = events * 6 / weights;
    long terminations = events * 5 / weights;
    long stateChanges = events * 40 / weights;
    long entitlements = events * 25 / weights;
    long employmentChanges = events * 20 / weights;
    int persons = Math.toIntExact(basePersons + joiners);

    int[] stateChangesOf = new int[persons];
    int[] entitlementsOf = new int[persons];
    int[] employmentChangesOf = new int[persons];
    boolean[] terminated = new boolean[persons];
    for (long i = 0; i < stateChanges; i++) {
      stateChangesOf[rnd.nextInt(persons)]++;
    }
    for (long i = 0; i < entitlements; i++) {
      entitlementsOf[rnd.nextInt(persons)]++;
    }
    for (long i = 0; i < employmentChanges; i++) {
      employmentChangesOf[rnd.nextInt(persons)]++;
    }
    for (long done = 0; done < terminations; ) {
      int p = rnd.nextInt(persons);
      if (!terminated[p]) {
        terminated[p] = true;
        done++;
      }
    }

    try (Connection c = TestDatabase.superuserConnection()) {
      c.setAutoCommit(false);
      try (Statement s = c.createStatement()) {
        // Privileged bulk load, as in the Phase 2 generator: row and foreign-key triggers are
        // skipped, every CHECK constraint still applies.
        s.execute("set session_replication_role = replica");
      }
      CopyManager copy = c.unwrap(PGConnection.class).getCopyAPI();
      Sinks sink = new Sinks(copy, tenantId, discardWrites);

      List<UUID> assets = entities(sink, rnd, "ASSET", 300, counter);
      List<UUID> risks = entities(sink, rnd, "RISK", 300, counter);
      List<UUID> policies = entities(sink, rnd, "POLICY", 75, counter);
      List<UUID> obligations = entities(sink, rnd, "OBLIGATION", 150, counter);
      List<UUID> controls = entities(sink, rnd, "CONTROL", 450, counter);
      for (int i = 0; i < controls.size(); i++) {
        UUID ctl = controls.get(i);
        series(
            sink,
            counter,
            rnd,
            ctl,
            "CONTROL",
            "implementation_status",
            "STRING",
            OBSERVED,
            "grc",
            actorHris,
            List.of(start.minus(Duration.ofDays(400))),
            List.of("OPERATING"));
        relationship(
            sink,
            counter,
            rnd,
            ctl,
            "CONTROL",
            "mitigates",
            risks.get(i % 300),
            "RISK",
            "grc",
            actorHris,
            start.minus(Duration.ofDays(400)),
            null);
        relationship(
            sink,
            counter,
            rnd,
            ctl,
            "CONTROL",
            "protects",
            assets.get(i % 300),
            "ASSET",
            "grc",
            actorHris,
            start.minus(Duration.ofDays(400)),
            null);
        relationship(
            sink,
            counter,
            rnd,
            ctl,
            "CONTROL",
            "implements",
            policies.get(i % 75),
            "POLICY",
            "grc",
            actorHris,
            start.minus(Duration.ofDays(400)),
            null);
      }
      for (int i = 0; i < policies.size(); i++) {
        relationship(
            sink,
            counter,
            rnd,
            policies.get(i),
            "POLICY",
            "satisfies",
            obligations.get(i % 150),
            "OBLIGATION",
            "grc",
            actorHris,
            start.minus(Duration.ofDays(400)),
            null);
      }
      sink.flushAll();
      c.commit();

      List<ExpectedTermination> oracle = new ArrayList<>();
      long terminatedStillEnabled = 0;
      long terminationCount = 0;
      long beforeWindow = 0;
      java.util.Set<UUID> expectedMatchPersons = new java.util.HashSet<>();
      java.util.Set<UUID> ambiguousPersons = new java.util.HashSet<>();
      long lastCommitFacts = counter.facts;
      for (int p = 0; p < persons; p++) {
        boolean joiner = p >= basePersons;
        Instant t0 =
            joiner
                ? start.plusSeconds(rnd.nextLong(window - 3_600))
                : start.minus(Duration.ofDays(1));
        UUID person = uuid(rnd);
        UUID account = uuid(rnd);
        appendEntity(sink, counter, person, "PERSON", t0, uuid(rnd));
        appendEntity(sink, counter, account, "IDENTITY_ACCOUNT", t0, uuid(rnd));
        Instant a0 = t0.plusSeconds(60 + rnd.nextLong(600));
        Instant tt = null;
        if (terminated[p]) {
          long room = Duration.between(a0, end).toSeconds() - 7_200;
          if (room > 3_600) {
            tt = a0.plusSeconds(3_600 + rnd.nextLong(room - 3_600));
          }
        }
        // person: employment status, with a termination when there is one
        if (tt == null) {
          series(
              sink,
              counter,
              rnd,
              person,
              "PERSON",
              "employment_status",
              "STRING",
              OBSERVED,
              "hris",
              actorHris,
              List.of(t0),
              List.of("ACTIVE"));
        } else {
          series(
              sink,
              counter,
              rnd,
              person,
              "PERSON",
              "employment_status",
              "STRING",
              OBSERVED,
              "hris",
              actorHris,
              List.of(t0, tt),
              List.of("ACTIVE", "TERMINATED"));
          series(
              sink,
              counter,
              rnd,
              person,
              "PERSON",
              "employment_end",
              "DATE",
              OBSERVED,
              "hris",
              actorHris,
              List.of(tt),
              List.of(tt.toString().substring(0, 10)));
          terminationCount++;
        }
        if (joiner) {
          series(
              sink,
              counter,
              rnd,
              person,
              "PERSON",
              "source_identifier",
              "STRING",
              OBSERVED,
              "hris",
              actorHris,
              List.of(t0),
              List.of("E" + p));
          series(
              sink,
              counter,
              rnd,
              person,
              "PERSON",
              "employment_start",
              "DATE",
              OBSERVED,
              "hris",
              actorHris,
              List.of(t0),
              List.of(t0.toString().substring(0, 10)));
          series(
              sink,
              counter,
              rnd,
              person,
              "PERSON",
              "display_name",
              "STRING",
              OBSERVED,
              "hris",
              actorHris,
              List.of(t0),
              List.of("Person " + p));
          series(
              sink,
              counter,
              rnd,
              person,
              "PERSON",
              "email",
              "STRING",
              OBSERVED,
              "hris",
              actorHris,
              List.of(t0),
              List.of("p" + p + "@example.test"));
        }
        // employment changes
        if (employmentChangesOf[p] > 0) {
          Instant horizon = tt == null ? end : tt;
          List<Instant> times =
              sortedTimes(rnd, t0.plusSeconds(120), horizon, employmentChangesOf[p]);
          List<String> values = new ArrayList<>();
          for (int i = 0; i < times.size(); i++) {
            values.add(i % 2 == 0 ? "CONTRACTOR" : "EMPLOYEE");
          }
          series(
              sink,
              counter,
              rnd,
              person,
              "PERSON",
              "employment_type",
              "STRING",
              OBSERVED,
              "hris",
              actorHris,
              times,
              values);
        }
        // account: identity, holds, enabled series
        if (joiner) {
          series(
              sink,
              counter,
              rnd,
              account,
              "IDENTITY_ACCOUNT",
              "account_identifier",
              "STRING",
              OBSERVED,
              "idp",
              actorIdp,
              List.of(a0),
              List.of("user" + p));
          series(
              sink,
              counter,
              rnd,
              account,
              "IDENTITY_ACCOUNT",
              "privileged",
              "BOOLEAN",
              OBSERVED,
              "idp",
              actorIdp,
              List.of(a0),
              List.of(rnd.nextInt(20) == 0));
        }
        relationship(
            sink,
            counter,
            rnd,
            person,
            "PERSON",
            "holds",
            account,
            "IDENTITY_ACCOUNT",
            "idp",
            actorIdp,
            a0,
            null);
        List<Instant> flips = new ArrayList<>();
        flips.add(a0);
        int randomFlips = stateChangesOf[p];
        boolean disableAfterTermination = tt != null && rnd.nextInt(100) < 85;
        if (disableAfterTermination && randomFlips > 0) {
          randomFlips--; // the follow-up disable is one of this account's state changes
        }
        if (randomFlips > 0) {
          // random flips fall before the termination, so that "still enabled" afterwards is decided
          // only by the follow-up disable
          Instant bound = tt == null ? end : tt;
          flips.addAll(sortedTimes(rnd, a0.plusSeconds(120), bound, randomFlips));
        }
        flips.sort(Instant::compareTo);
        List<Boolean> states = new ArrayList<>();
        for (int i = 0; i < flips.size(); i++) {
          states.add(i % 2 == 0);
        }
        if (disableAfterTermination && states.get(states.size() - 1)) {
          flips.add(tt.plusSeconds(300 + rnd.nextLong(3 * 86_400)));
          states.add(false);
        }
        series(
            sink,
            counter,
            rnd,
            account,
            "IDENTITY_ACCOUNT",
            "enabled",
            "BOOLEAN",
            OBSERVED,
            "idp",
            actorIdp,
            flips,
            states);
        if (tt != null) {
          // the account's state when the termination was recorded; skipped when a flip is too
          // close to the termination for the generator to be sure which came first
          boolean enabledThen = true;
          boolean clear = true;
          for (int i = 0; i < flips.size(); i++) {
            long gap = Duration.between(flips.get(i), tt).getSeconds();
            if (Math.abs(gap) < 30) {
              clear = false;
            }
            if (gap > 0) {
              enabledThen = states.get(i);
            }
          }
          // A dry-run over the window evaluates only facts recorded inside it. A termination
          // recorded before the window start is history, not an input; a flip within a few
          // seconds of the termination can fall on either side of it, depending on the random
          // recording lag, so those persons are reported as ambiguous instead of guessed.
          boolean inWindow = !tt.isBefore(start);
          if (!inWindow) {
            beforeWindow++;
          }
          if (enabledThen && inWindow) {
            terminatedStillEnabled++;
            expectedMatchPersons.add(person);
          }
          if (!clear || Math.abs(Duration.between(start, tt).getSeconds()) <= 5) {
            ambiguousPersons.add(person);
          }
          if (clear && inWindow && oracle.size() < oracleSize) {
            oracle.add(new ExpectedTermination(person, account, tt, enabledThen));
          }
        }
        // entitlements
        if (entitlementsOf[p] > 0) {
          for (Instant at : sortedTimes(rnd, a0.plusSeconds(60), end, entitlementsOf[p])) {
            relationship(
                sink,
                counter,
                rnd,
                account,
                "IDENTITY_ACCOUNT",
                "grants_access_to",
                assets.get(rnd.nextInt(assets.size())),
                "ASSET",
                "idp",
                actorIdp,
                at,
                null);
          }
        }
        if (counter.facts - lastCommitFacts > 500_000) {
          sink.flushAll();
          c.commit();
          lastCommitFacts = counter.facts;
        }
      }
      sink.flushAll();
      c.commit();
      return new ChangeHistory(
          events,
          persons,
          counter.entities,
          counter.facts,
          counter.supersessions,
          terminationCount,
          terminatedStillEnabled,
          beforeWindow,
          expectedMatchPersons,
          ambiguousPersons,
          oracle,
          start,
          end);
    }
  }

  private static List<Instant> sortedTimes(SplittableRandom rnd, Instant from, Instant to, int n) {
    long span = Math.max(1, Duration.between(from, to).toSeconds());
    List<Instant> out = new ArrayList<>(n);
    for (int i = 0; i < n; i++) {
      out.add(from.plusSeconds(rnd.nextLong(span)));
    }
    out.sort(Instant::compareTo);
    // strictly increasing, so each fact supersedes the previous one
    for (int i = 1; i < out.size(); i++) {
      if (!out.get(i).isAfter(out.get(i - 1))) {
        out.set(i, out.get(i - 1).plusSeconds(1));
      }
    }
    return out;
  }

  private static void appendEntity(
      Sinks sink, Counter counter, UUID id, String type, Instant createdAt, UUID by)
      throws Exception {
    sink.entity
        .append(sink.tenant)
        .append(',')
        .append(id)
        .append(',')
        .append(type)
        .append(',')
        .append(createdAt)
        .append(',')
        .append(by)
        .append(',')
        .append(by)
        .append('\n');
    counter.entities++;
    sink.maybeFlush(
        sink.entity,
        "memory.entity (tenant_id, id, entity_type, created_at, created_by, command_id)");
  }

  private static UUID uuid(SplittableRandom rnd) {
    return new UUID(rnd.nextLong(), rnd.nextLong());
  }

  private static List<UUID> entities(
      Sinks sink, SplittableRandom rnd, String type, int n, Counter counter) throws Exception {
    List<UUID> ids = new ArrayList<>(n);
    for (int i = 0; i < n; i++) {
      UUID id = uuid(rnd);
      ids.add(id);
      sink.entity
          .append(sink.tenant)
          .append(',')
          .append(id)
          .append(',')
          .append(type)
          .append(',')
          .append(START)
          .append(',')
          .append(uuid(rnd))
          .append(',')
          .append(uuid(rnd))
          .append('\n');
      counter.entities++;
      sink.maybeFlush(
          sink.entity,
          "memory.entity (tenant_id, id, entity_type, created_at, created_by, command_id)");
    }
    sink.flush(
        sink.entity,
        "memory.entity (tenant_id, id, entity_type, created_at, created_by, command_id)");
    return ids;
  }

  /**
   * A same-source observed series: each fact supersedes the previous over [its start, infinity).
   */
  private static List<F> series(
      Sinks sink,
      Counter counter,
      SplittableRandom rnd,
      UUID subject,
      String subjectType,
      String predicate,
      String valueType,
      Basis basis,
      String source,
      UUID actor,
      List<Instant> from,
      List<?> values)
      throws Exception {
    List<F> ids = new ArrayList<>(from.size());
    F previous = null;
    for (int i = 0; i < from.size(); i++) {
      F f =
          fact(
              sink,
              counter,
              rnd,
              subject,
              subjectType,
              predicate,
              valueType,
              basis,
              source,
              source,
              actor,
              "SYSTEM",
              values.get(i),
              from.get(i),
              null,
              null);
      if (previous != null) {
        supersession(sink, counter, rnd, previous.id(), f.id(), from.get(i), f.recorded());
      }
      ids.add(f);
      previous = f;
    }
    return ids;
  }

  private static void relationshipSeries(
      Sinks sink,
      Counter counter,
      SplittableRandom rnd,
      UUID subject,
      String subjectType,
      String predicate,
      List<UUID> objects,
      String objectType,
      String source,
      UUID actor,
      Instant start,
      int steps)
      throws Exception {
    Instant at = start;
    F previous = null;
    for (int i = 0; i < steps; i++) {
      if (i > 0) {
        at = at.plusSeconds(DAY * (30 + rnd.nextLong(500)));
        if (!at.isBefore(END)) break;
      }
      F f =
          relationship(
              sink,
              counter,
              rnd,
              subject,
              subjectType,
              predicate,
              objects.get(rnd.nextInt(objects.size())),
              objectType,
              source,
              actor,
              at,
              null);
      if (previous != null) {
        supersession(sink, counter, rnd, previous.id(), f.id(), at, f.recorded());
      }
      previous = f;
    }
  }

  private static F relationship(
      Sinks sink,
      Counter counter,
      SplittableRandom rnd,
      UUID subject,
      String subjectType,
      String predicate,
      UUID object,
      String objectType,
      String source,
      UUID actor,
      Instant from,
      Instant to)
      throws Exception {
    return fact(
        sink,
        counter,
        rnd,
        subject,
        subjectType,
        predicate,
        null,
        Basis.OBSERVED,
        source,
        source,
        actor,
        "SYSTEM",
        null,
        from,
        to,
        new Object[] {object, objectType});
  }

  private static F fact(
      Sinks sink,
      Counter counter,
      SplittableRandom rnd,
      UUID subject,
      String subjectType,
      String predicate,
      String valueType,
      Basis basis,
      String source,
      String sourceRelationship,
      UUID actor,
      String actorType,
      Object value,
      Instant from,
      Instant to,
      Object[] objectInfo)
      throws Exception {
    UUID id = uuid(rnd);
    boolean rel = objectInfo != null;
    UUID object = rel ? (UUID) objectInfo[0] : null;
    String objectType = rel ? (String) objectInfo[1] : null;
    String valueJson = rel ? null : json(value);
    Instant recorded =
        counter.fixedLagSeconds >= 0
            ? from.plusSeconds(counter.fixedLagSeconds + rnd.nextLong(5))
            : from.plusSeconds(3_600 + rnd.nextLong(2 * DAY));
    byte[] hash =
        FactContentHash.compute(
            sink.tenantId,
            subject,
            predicate,
            object,
            valueJson,
            new ValidPeriod(from, to),
            basis,
            source,
            null,
            Confidence.CERTAIN,
            TimePrecision.INSTANT);
    StringBuilder b = sink.fact;
    b.append(sink.tenant)
        .append(',')
        .append(id)
        .append(',')
        .append(rel ? "RELATIONSHIP" : "ATTRIBUTE")
        .append(',')
        .append(subject)
        .append(',')
        .append(subjectType)
        .append(',')
        .append(predicate)
        .append(',')
        .append(object == null ? "" : object.toString())
        .append(',')
        .append(objectType == null ? "" : objectType)
        .append(',')
        .append(valueJson == null ? "" : q(valueJson))
        .append(',')
        .append(q("[" + from + "," + (to == null ? "" : to.toString()) + ")"))
        .append(',')
        .append(recorded)
        .append(',')
        .append(basis.name())
        .append(',')
        .append(basis.rank())
        .append(',')
        .append("CERTAIN,INSTANT,")
        .append(source)
        .append(',')
        .append(sourceRelationship)
        .append(",,,")
        .append(actor)
        .append(',')
        .append(actorType)
        .append(',')
        .append(AUTH)
        .append(',')
        .append(uuid(rnd))
        .append(',')
        .append(q("\\x" + HexFormat.of().formatHex(hash)))
        .append('\n');
    counter.facts++;
    sink.maybeFlush(sink.fact, FACT_COPY);
    return new F(id, recorded);
  }

  private static void supersession(
      Sinks sink,
      Counter counter,
      SplittableRandom rnd,
      UUID superseded,
      UUID superseding,
      Instant from,
      Instant recorded)
      throws Exception {
    sink.supersession
        .append(sink.tenant)
        .append(',')
        .append(uuid(rnd))
        .append(',')
        .append(superseded)
        .append(',')
        .append(superseding)
        .append(',')
        .append(q("[" + from + ",)"))
        .append(",SAME_SOURCE_RELATIONSHIP,")
        .append(recorded)
        .append(',')
        .append(uuid(rnd))
        .append(',')
        .append(AUTH)
        .append(',')
        .append(uuid(rnd))
        .append('\n');
    counter.supersessions++;
    sink.maybeFlush(sink.supersession, SUPERSESSION_COPY);
  }

  private static void conflict(
      Sinks sink,
      Counter counter,
      UUID existing,
      UUID created,
      Instant from,
      Instant recorded,
      String kind)
      throws Exception {
    sink.conflict
        .append(sink.tenant)
        .append(',')
        .append(UUID.nameUUIDFromBytes((existing + "|" + created).getBytes()))
        .append(',')
        .append(existing)
        .append(',')
        .append(created)
        .append(',')
        .append(q("[" + from + ",)"))
        .append(',')
        .append(kind)
        .append(',')
        .append(recorded)
        .append(',')
        .append(UUID.nameUUIDFromBytes(created.toString().getBytes()))
        .append('\n');
    counter.conflicts++;
    sink.maybeFlush(sink.conflict, CONFLICT_COPY);
  }

  private static String json(Object value) {
    if (value instanceof Boolean || value instanceof Number) {
      return value.toString();
    }
    return "\"" + value.toString().replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
  }

  private static String q(String s) {
    return "\"" + s.replace("\"", "\"\"") + "\"";
  }

  /** A generated fact: its id and the time CONTINUUM recorded it. */
  private record F(UUID id, Instant recorded) {}

  private static final class Counter {
    long entities;
    long facts;
    long supersessions;
    long conflicts;
    int fixedLagSeconds = -1;
  }

  private static final String FACT_COPY =
      "memory.fact (tenant_id, fact_id, kind, subject_entity_id, subject_type, predicate, object_entity_id, object_type, value, "
          + "valid_period, recorded_at, basis, basis_rank, confidence, time_precision, source_system_key, source_relationship, "
          + "source_record_ref, idempotency_key, actor_id, actor_type, authorisation_ref, command_id, content_hash)";
  private static final String SUPERSESSION_COPY =
      "memory.fact_supersession (tenant_id, supersession_id, superseded_fact_id, superseding_fact_id, overlap, reason, recorded_at, actor_id, authorisation_ref, command_id)";
  private static final String CONFLICT_COPY =
      "memory.fact_conflict (tenant_id, conflict_id, existing_fact_id, new_fact_id, overlap, kind, recorded_at, command_id)";

  /** Buffers CSV and streams it to PostgreSQL with COPY in large batches. */
  private static final class Sinks {
    final CopyManager copy;
    final UUID tenantId;
    final String tenant;
    final StringBuilder entity = new StringBuilder();
    final StringBuilder fact = new StringBuilder();
    final StringBuilder supersession = new StringBuilder();
    final StringBuilder conflict = new StringBuilder();

    final boolean discard;

    Sinks(CopyManager copy, UUID tenantId, boolean discard) {
      this.copy = copy;
      this.discard = discard;
      this.tenantId = tenantId;
      this.tenant = tenantId.toString();
    }

    void maybeFlush(StringBuilder b, String target) throws Exception {
      if (b.length() > 8_000_000) {
        flush(b, target);
      }
    }

    void flush(StringBuilder b, String target) throws Exception {
      if (b.length() == 0) {
        return;
      }
      if (discard) {
        b.setLength(0);
        return;
      }
      copy.copyIn(
          "COPY " + target + " FROM STDIN WITH (FORMAT csv)", new StringReader(b.toString()));
      b.setLength(0);
    }

    void flushAll() throws Exception {
      flush(
          entity, "memory.entity (tenant_id, id, entity_type, created_at, created_by, command_id)");
      flush(fact, FACT_COPY);
      flush(supersession, SUPERSESSION_COPY);
      flush(conflict, CONFLICT_COPY);
    }
  }

  /** For tests that want a quick summary without touching the database. */
  public static Map<String, Long> summarise(Loaded l) {
    Map<String, Long> m = new TreeMap<>();
    m.put("entities", l.entities());
    m.put("facts", l.facts());
    m.put("supersessions", l.supersessions());
    m.put("conflicts", l.conflicts());
    return m;
  }
}
