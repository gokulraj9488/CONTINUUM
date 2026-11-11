package com.continuum.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.memory.app.MemoryQueryService.Mode;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.PointInTimeView;
import com.continuum.memory.domain.ResolvedEntry;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.error.ValidationException;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * WP5/WP7: valid-time queries, recorded-time queries, overlapping intervals, supersession,
 * boundaries and historical reads after supersession. The scenario mirrors DOMAIN_MODEL section
 * 5.2: the account was disabled in the world before CONTINUUM learned it, and a human claim arrived
 * first.
 */
class BitemporalQueryIT extends MemoryIntegrationTest {

  // Valid-time axis (the world).
  private static final Instant ENABLED_SINCE = Instant.parse("2026-03-01T09:00:00Z");
  private static final Instant DISABLED_AT = Instant.parse("2026-03-10T14:30:00Z");
  // Transaction-time axis (what CONTINUUM knew and when).
  private static final Instant SNAPSHOT_AT = Instant.parse("2026-03-10T08:00:00Z");
  private static final Instant CLAIM_AT = Instant.parse("2026-03-10T14:40:00Z");
  private static final Instant VERIFIED_AT = Instant.parse("2026-03-10T15:05:00Z");

  private TenantFixture tenant;
  private CommandContext analyst;
  private CommandContext hris;
  private CommandContext admin;
  private UUID acct;

  @BeforeEach
  void setUp() {
    tenant = newTenant();
    admin = admin(tenant);
    analyst = analyst(tenant, "analyst");
    hris = source(tenant, "svc-idp", "idp");
    acct = entity(hris, "IDENTITY_ACCOUNT");

    clock.set(SNAPSHOT_AT);
    observed(hris, acct, "enabled", true, ENABLED_SINCE, null, "idp"); // snapshot: still enabled
    clock.set(CLAIM_AT);
    asserted(analyst, acct, "enabled", false, DISABLED_AT, null); // "I disabled it"
    clock.set(VERIFIED_AT);
    observed(
        hris,
        acct,
        "enabled",
        false,
        DISABLED_AT,
        null,
        "idp"); // read-back confirms, valid from 14:30
  }

  private static String value(PointInTimeView v) {
    return entry(v, "enabled").effective().valueJson();
  }

  @Test
  void whatWeBelievedAt1450WasThatTheAccountWasStillEnabledWithAnUnverifiedClaimPending() {
    Instant t = Instant.parse("2026-03-10T14:50:00Z");
    PointInTimeView v = queries.query(analyst, acct, Mode.KNEW_AT, t, null, false);
    ResolvedEntry e = entry(v, "enabled");
    assertThat(v.mode()).isEqualTo("KNEW_AT");
    assertThat(e.status()).isEqualTo(ResolvedEntry.Status.RESOLVED);
    assertThat(e.effective().valueJson()).isEqualTo("true");
    assertThat(e.effective().basis()).isEqualTo(Basis.OBSERVED);
    assertThat(e.contested()).as("the unverified claim is visible but does not win").hasSize(1);
    assertThat(e.contested().get(0).basis()).isEqualTo(Basis.ASSERTED);
    assertThat(v.learnedLaterFacts()).as("the 15:05 observation was not yet known").hasSize(1);
    assertThat(v.learnedLaterFacts().get(0).recordedAt()).isEqualTo(VERIFIED_AT);
  }

  @Test
  void whatWasTrueInTheWorldAt1450UsingEverythingWeKnowNowIsThatItWasDisabled() {
    Instant t = Instant.parse("2026-03-10T14:50:00Z");
    PointInTimeView v = queries.query(analyst, acct, Mode.WORLD_AT, t, null, false);
    assertThat(v.mode()).isEqualTo("WORLD_AT");
    assertThat(value(v)).isEqualTo("false");
    assertThat(entry(v, "enabled").effective().basis()).isEqualTo(Basis.OBSERVED);
    assertThat(v.supersededFacts())
        .as("the earlier observation and the claim were superseded for that instant")
        .hasSize(2);
  }

  @Test
  void currentStateIsTheVerifiedObservation() {
    PointInTimeView v = current(analyst, acct);
    assertThat(v.mode()).isEqualTo("CURRENT");
    assertThat(value(v)).isEqualTo("false");
  }

  @Test
  void aQueryBeforeTheAccountWasObservedFindsNothingAndNoSupersededHistory() {
    PointInTimeView v =
        queries.query(analyst, acct, Mode.WORLD_AT, ENABLED_SINCE.minusSeconds(1), null, false);
    assertThat(v.entries()).isEmpty();
    assertThat(v.supersededFacts()).isEmpty();
  }

  @Test
  void historicalReadsAfterSupersessionStillReturnTheOriginalFact() {
    Instant knownAt = Instant.parse("2026-03-10T10:00:00Z");

    // For an instant inside the overlap (after 14:30) the first observation was effective at 10:00
    // and was
    // superseded LATER, which a point-in-time reader can see.
    PointInTimeView inOverlap = asOf(analyst, acct, Instant.parse("2026-03-10T14:45:00Z"), knownAt);
    assertThat(value(inOverlap)).isEqualTo("true");
    assertThat(entry(inOverlap, "enabled").effective().supersededLaterAt()).isEqualTo(VERIFIED_AT);

    // For an instant before 14:30 the later observation displaced nothing: supersession only
    // removes the
    // valid time it overlaps, so the first observation is never superseded there.
    PointInTimeView beforeOverlap =
        asOf(analyst, acct, Instant.parse("2026-03-05T00:00:00Z"), knownAt);
    assertThat(value(beforeOverlap)).isEqualTo("true");
    assertThat(entry(beforeOverlap, "enabled").effective().supersededLaterAt()).isNull();
  }

  @Test
  void asOfCombinesAnyValidTimeWithAnyKnownTime() {
    Instant validAt = Instant.parse("2026-03-10T14:45:00Z");
    // Known at 14:45: the first observation, with the 14:40 claim contested.
    PointInTimeView at1445 = asOf(analyst, acct, validAt, Instant.parse("2026-03-10T14:45:00Z"));
    assertThat(value(at1445)).isEqualTo("true");
    // Known at 15:10: the verified observation.
    PointInTimeView at1510 = asOf(analyst, acct, validAt, Instant.parse("2026-03-10T15:10:00Z"));
    assertThat(value(at1510)).isEqualTo("false");
  }

  @Test
  void validTimeBoundariesAreHalfOpen() {
    // The disabled observation is valid FROM 14:30 inclusive. One microsecond earlier it is the old
    // state.
    Instant known = Instant.parse("2026-03-11T00:00:00Z");
    assertThat(value(asOf(analyst, acct, DISABLED_AT, known))).isEqualTo("false");
    assertThat(value(asOf(analyst, acct, DISABLED_AT.minusNanos(1_000), known))).isEqualTo("true");
  }

  @Test
  void recordedTimeBoundariesAreInclusive() {
    Instant validAt = Instant.parse("2026-03-10T14:50:00Z");
    assertThat(value(asOf(analyst, acct, validAt, VERIFIED_AT)))
        .as("known exactly at the moment it was recorded")
        .isEqualTo("false");
    assertThat(value(asOf(analyst, acct, validAt, VERIFIED_AT.minusNanos(1_000))))
        .isEqualTo("true");
  }

  @Test
  void aFactValidOnlyInTheFutureIsNotEffectiveNow() {
    clock.set(Instant.parse("2026-03-12T00:00:00Z"));
    UUID other = entity(hris, "IDENTITY_ACCOUNT");
    observed(hris, other, "enabled", true, Instant.parse("2026-04-01T00:00:00Z"), null, "idp");
    assertThat(queries.query(analyst, other, Mode.CURRENT, null, null, false).entries()).isEmpty();
    assertThat(
            value(
                queries.query(
                    analyst,
                    other,
                    Mode.WORLD_AT,
                    Instant.parse("2026-04-02T00:00:00Z"),
                    null,
                    false)))
        .isEqualTo("true");
  }

  @Test
  void aFactWithAnEndIsNotEffectiveAfterIt() {
    UUID other = entity(hris, "IDENTITY_ACCOUNT");
    observed(hris, other, "enabled", true, T0, T0.plus(Duration.ofDays(1)), "idp");
    assertThat(
            queries
                .query(analyst, other, Mode.WORLD_AT, T0.plus(Duration.ofDays(1)), null, false)
                .entries())
        .isEmpty();
    assertThat(
            queries
                .query(analyst, other, Mode.WORLD_AT, T0.plus(Duration.ofHours(23)), null, false)
                .entries())
        .hasSize(1);
  }

  @Test
  void aDisputeIsExposedAtThePointInTimeItExisted() {
    clock.set(Instant.parse("2026-03-20T00:00:00Z"));
    UUID other = entity(hris, "IDENTITY_ACCOUNT");
    CommandContext second = source(tenant, "svc-hris", "hris");
    observed(hris, other, "enabled", true, T0, null, "idp");
    clock.set(Instant.parse("2026-03-21T00:00:00Z"));
    observed(second, other, "enabled", false, T0, null, "hris");
    PointInTimeView before =
        asOf(analyst, other, T0.plusSeconds(60), Instant.parse("2026-03-20T12:00:00Z"));
    PointInTimeView after =
        asOf(analyst, other, T0.plusSeconds(60), Instant.parse("2026-03-22T00:00:00Z"));
    assertThat(before.disputedCount()).isZero();
    assertThat(after.disputedCount()).isEqualTo(1);
    assertThat(entry(after, "enabled").competing()).hasSize(2);
  }

  @Test
  void modeParametersAreValidated() {
    assertThatThrownBy(() -> queries.query(analyst, acct, Mode.WORLD_AT, null, null, false))
        .isInstanceOf(ValidationException.class);
    assertThatThrownBy(() -> queries.query(analyst, acct, Mode.AS_OF, Instant.now(), null, false))
        .isInstanceOf(ValidationException.class);
  }
}
