package com.continuum.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.memory.app.FactCommandService.RecordFactCommand;
import com.continuum.memory.app.FactCommandService.RecordFactResult;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.Confidence;
import com.continuum.memory.domain.PointInTimeView;
import com.continuum.memory.domain.ResolvedEntry;
import com.continuum.memory.domain.TimePrecision;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * WP5/WP6: the validated fact write path, authorisation by basis and source, and precedence end to
 * end.
 */
class FactWriteIT extends MemoryIntegrationTest {

  private TenantFixture tenant;
  private CommandContext admin;
  private CommandContext analyst;
  private CommandContext otherAnalyst;
  private CommandContext hris;
  private CommandContext idp;
  private CommandContext derivation;
  private CommandContext inference;

  @BeforeEach
  void setUp() {
    tenant = newTenant();
    admin = admin(tenant);
    analyst = analyst(tenant, "analyst-1");
    otherAnalyst = analyst(tenant, "analyst-2");
    hris = source(tenant, "svc-hris", "hris");
    idp = source(tenant, "svc-idp", "idp");
    derivation =
        actor(tenant, "svc-rules", ActorType.SYSTEM, List.of("derivation_engine"), List.of());
    inference =
        actor(tenant, "svc-infer", ActorType.SYSTEM, List.of("inference_engine"), List.of());
  }

  private long factRows() {
    return superuser()
        .sql("select count(*) from memory.fact where tenant_id = :t")
        .param("t", tenant.id())
        .query(Long.class)
        .single();
  }

  private boolean auditHas(String command, AuditOutcome outcome) {
    return auditRecords(admin).stream()
        .anyMatch(r -> r.commandType().equals(command) && r.outcome() == outcome);
  }

  private UUID account() {
    return entity(hris, "IDENTITY_ACCOUNT");
  }

  // ------------------------------------------------------------------ authorisation and provenance

  @Test
  void aHumanCannotWriteAnObservedFactAndTheDenialIsAudited() {
    UUID acct = account();
    long before = factRows();
    assertThatThrownBy(
            () ->
                facts.record(
                    analyst, attribute(acct, "enabled", true, T0, null, Basis.OBSERVED, "hris")))
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThat(factRows()).isEqualTo(before);
    assertThat(auditHas("memory.fact.record", AuditOutcome.DENIED)).isTrue();
  }

  @Test
  void aHumanCannotWriteDerivedOrInferredFactsEither() {
    UUID acct = account();
    for (Basis b : List.of(Basis.DERIVED, Basis.INFERRED)) {
      assertThatThrownBy(
              () -> facts.record(analyst, attribute(acct, "enabled", true, T0, null, b, null)))
          .as("human writing %s", b)
          .isInstanceOf(AuthorisationDeniedException.class);
    }
  }

  @Test
  void aSourceSystemActorCannotWriteForASourceItHasNoGrantFor() {
    UUID acct = account();
    assertThatThrownBy(
            () ->
                facts.record(
                    hris, attribute(acct, "enabled", true, T0, null, Basis.OBSERVED, "idp")))
        .isInstanceOf(AuthorisationDeniedException.class);
  }

  @Test
  void aSystemActorCannotAssertBecauseClaimsComeFromHumans() {
    UUID acct = account();
    assertThatThrownBy(
            () ->
                facts.record(
                    hris, attribute(acct, "enabled", true, T0, null, Basis.ASSERTED, null)))
        .isInstanceOf(AuthorisationDeniedException.class);
  }

  @Test
  void anActorWithoutTheRoleCannotWriteAnything() {
    CommandContext auditor =
        actor(tenant, "aud", ActorType.HUMAN, List.of("auditor_readonly"), List.of());
    UUID acct = account();
    assertThatThrownBy(
            () ->
                facts.record(
                    auditor, attribute(acct, "enabled", true, T0, null, Basis.ASSERTED, null)))
        .isInstanceOf(AuthorisationDeniedException.class);
  }

  @Test
  void everyFactRetainsActorSourceAuthorisationAndTimeProvenance() {
    UUID acct = account();
    Instant at = Instant.parse("2026-04-01T10:00:00Z");
    clock.set(at);
    RecordFactResult r =
        facts.record(
            hris,
            new RecordFactCommand(
                acct,
                "enabled",
                null,
                true,
                T0,
                Instant.parse("2026-06-01T00:00:00Z"),
                Basis.OBSERVED,
                Confidence.HIGH,
                TimePrecision.DAY,
                "hris",
                "hr-record-77",
                "evt-1",
                List.of(),
                List.of()));
    var d = queries.factDetail(admin, r.factId()).fact();
    assertThat(d.basis()).isEqualTo(Basis.OBSERVED);
    assertThat(d.actorId()).isEqualTo(hris.actor().id());
    assertThat(d.actorType()).isEqualTo(ActorType.SYSTEM);
    assertThat(d.sourceSystemKey()).isEqualTo("hris");
    assertThat(d.sourceRecordRef()).isEqualTo("hr-record-77");
    assertThat(d.authorisationRef()).isEqualTo("v1:r26");
    assertThat(d.recordedAt()).isEqualTo(at);
    assertThat(d.validFrom()).isEqualTo(T0);
    assertThat(d.validTo()).isEqualTo(Instant.parse("2026-06-01T00:00:00Z"));
    assertThat(d.confidence()).isEqualTo(Confidence.HIGH);
    assertThat(d.timePrecision()).isEqualTo(TimePrecision.DAY);
    assertThat(d.commandId()).isNotNull();
  }

  @Test
  void aHumanAssertionIsStoredAsAssertedNeverAsObserved() {
    UUID acct = account();
    RecordFactResult r = asserted(analyst, acct, "enabled", false, T0, null);
    var d = queries.factDetail(admin, r.factId()).fact();
    assertThat(d.basis()).isEqualTo(Basis.ASSERTED);
    assertThat(d.actorType()).isEqualTo(ActorType.HUMAN);
    assertThat(d.sourceSystemKey()).isEqualTo("manual");
  }

  @Test
  void aCompletionClaimDoesNotChangeTheObservedState() {
    UUID acct = account();
    observed(hris, acct, "enabled", true, T0, null, "hris");
    asserted(analyst, acct, "enabled", false, T0.plusSeconds(3600), null); // "I disabled it"
    PointInTimeView v = current(analyst, acct);
    assertThat(entry(v, "enabled").effective().valueJson()).isEqualTo("true");
    assertThat(entry(v, "enabled").contested()).hasSize(1);
  }

  @Test
  void derivationAndInferenceEnginesWriteTheirOwnBasesOnly() {
    UUID acct = account();
    facts.record(derivation, attribute(acct, "privileged", true, T0, null, Basis.DERIVED, null));
    facts.record(
        inference, attribute(acct, "account_type", "SERVICE", T0, null, Basis.INFERRED, null));
    assertThatThrownBy(
            () ->
                facts.record(
                    derivation, attribute(acct, "enabled", true, T0, null, Basis.INFERRED, null)))
        .isInstanceOf(AuthorisationDeniedException.class);
    assertThatThrownBy(
            () ->
                facts.record(
                    inference, attribute(acct, "enabled", true, T0, null, Basis.OBSERVED, "hris")))
        .isInstanceOf(AuthorisationDeniedException.class);
  }

  // ------------------------------------------------------------------ validation

  @Test
  void invalidRequestsAreRejectedWithoutWritingAnythingAndAreAudited() {
    UUID acct = account();
    UUID person = entity(analyst, "PERSON");
    UUID asset = entity(hris, "ASSET");
    long before = factRows();

    record Bad(
        String name, RecordFactCommand cmd, Class<? extends RuntimeException> type, String code) {}
    List<Bad> cases =
        List.of(
            new Bad(
                "unknown predicate",
                attribute(acct, "no_such_predicate", 1, T0, null, Basis.ASSERTED, null),
                ValidationException.class,
                "PREDICATE_UNKNOWN"),
            new Bad(
                "predicate of another entity type",
                attribute(person, "enabled", true, T0, null, Basis.ASSERTED, null),
                ValidationException.class,
                "PREDICATE_UNKNOWN"),
            new Bad(
                "value type mismatch",
                attribute(acct, "enabled", "yes", T0, null, Basis.ASSERTED, null),
                ValidationException.class,
                "VALUE_TYPE_MISMATCH"),
            new Bad(
                "missing value",
                attribute(acct, "enabled", null, T0, null, Basis.ASSERTED, null),
                ValidationException.class,
                "VALUE_REQUIRED"),
            new Bad(
                "relationship with a value",
                new RecordFactCommand(
                    person,
                    "holds",
                    acct,
                    "x",
                    T0,
                    null,
                    Basis.ASSERTED,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null),
                ValidationException.class,
                "VALUE_NOT_ALLOWED"),
            new Bad(
                "relationship to the wrong type",
                relationship(person, "holds", asset, T0, null, Basis.ASSERTED, null),
                ValidationException.class,
                "PREDICATE_UNKNOWN"),
            new Bad(
                "end before start",
                attribute(acct, "enabled", true, T0, T0.minusSeconds(1), Basis.ASSERTED, null),
                ValidationException.class,
                "VALID_PERIOD_INVALID"),
            new Bad(
                "missing start",
                attribute(acct, "enabled", true, null, null, Basis.ASSERTED, null),
                ValidationException.class,
                "VALID_FROM_REQUIRED"),
            new Bad(
                "observed without source",
                attribute(acct, "enabled", true, T0, null, Basis.OBSERVED, null),
                ValidationException.class,
                "SOURCE_KEY_REQUIRED"),
            new Bad(
                "malformed source key",
                attribute(acct, "enabled", true, T0, null, Basis.OBSERVED, "Bad Key!"),
                ValidationException.class,
                "SOURCE_KEY_REQUIRED"),
            new Bad(
                "missing basis",
                attribute(acct, "enabled", true, T0, null, null, null),
                ValidationException.class,
                "BASIS_REQUIRED"),
            new Bad(
                "dependency on an observation",
                new RecordFactCommand(
                    acct,
                    "enabled",
                    null,
                    true,
                    T0,
                    null,
                    Basis.ASSERTED,
                    null,
                    null,
                    null,
                    null,
                    null,
                    List.of(),
                    List.of(UUID.randomUUID())),
                ValidationException.class,
                "DEPENDENCY_NOT_ALLOWED"),
            new Bad(
                "unknown evidence",
                new RecordFactCommand(
                    acct,
                    "enabled",
                    null,
                    true,
                    T0,
                    null,
                    Basis.ASSERTED,
                    null,
                    null,
                    null,
                    null,
                    null,
                    List.of(UUID.randomUUID()),
                    List.of()),
                ValidationException.class,
                "EVIDENCE_NOT_FOUND"),
            new Bad(
                "unknown entity",
                attribute(UUID.randomUUID(), "enabled", true, T0, null, Basis.ASSERTED, null),
                NotFoundException.class,
                null));
    for (Bad c : cases) {
      // Observed facts need a source-system actor; everything else here is written by a human
      // analyst.
      CommandContext actor = c.cmd().basis() == Basis.OBSERVED ? hris : analyst;
      assertThatThrownBy(() -> facts.record(actor, c.cmd())).as(c.name()).isInstanceOf(c.type());
      if (c.code() != null) {
        assertThatThrownBy(() -> facts.record(actor, c.cmd()))
            .as(c.name())
            .extracting(e -> ((ValidationException) e).code())
            .isEqualTo(c.code());
      }
    }
    assertThat(factRows()).as("a rejected request writes no fact").isEqualTo(before);
    assertThat(auditHas("memory.fact.record", AuditOutcome.REJECTED)).isTrue();
  }

  @Test
  void aMaliciousPredicateIsTreatedAsDataNotSql() {
    UUID acct = account();
    asserted(analyst, acct, "enabled", true, T0, null);
    long before = factRows();
    assertThatThrownBy(
            () ->
                facts.record(
                    analyst,
                    attribute(
                        acct,
                        "x'; DROP TABLE memory.fact; --",
                        true,
                        T0,
                        null,
                        Basis.ASSERTED,
                        null)))
        .isInstanceOf(ValidationException.class);
    // A hostile source record reference is bound as a parameter: it is stored as text and executes
    // nothing.
    RecordFactResult withHostileKey =
        facts.record(
            analyst,
            new RecordFactCommand(
                acct,
                "enabled",
                null,
                true,
                T0,
                null,
                Basis.ASSERTED,
                null,
                null,
                null,
                "x'); DELETE FROM memory.fact; --",
                null,
                null,
                null));
    assertThat(withHostileKey.duplicate()).isFalse();
    assertThat(
            superuser()
                .sql("select to_regclass('memory.fact') is not null")
                .query(Boolean.class)
                .single())
        .isTrue();
    assertThat(factRows()).isGreaterThanOrEqualTo(before);
  }

  @Test
  void sqlMetacharactersInStoredTextRoundTripUnchanged() {
    UUID person = entity(analyst, "PERSON");
    String nasty = "O'Brien \"; -- \\ é € %s";
    asserted(analyst, person, "display_name", nasty, T0, null);
    assertThat(entry(current(analyst, person), "display_name").effective().valueJson())
        .isEqualTo("\"O'Brien \\\"; -- \\\\ é € %s\"");
  }

  // ------------------------------------------------------------------ idempotency

  @Test
  void aRepeatedSourceEventIsRecognisedAndIgnored() {
    UUID acct = account();
    RecordFactCommand cmd =
        new RecordFactCommand(
            acct,
            "enabled",
            null,
            true,
            T0,
            null,
            Basis.OBSERVED,
            null,
            null,
            "hris",
            "r1",
            "evt-42",
            List.of(),
            List.of());
    RecordFactResult first = facts.record(hris, cmd);
    long rows = factRows();
    RecordFactResult second = facts.record(hris, cmd);
    assertThat(second.duplicate()).isTrue();
    assertThat(second.factId()).isEqualTo(first.factId());
    assertThat(factRows()).isEqualTo(rows);
    assertThat(auditHas("memory.fact.record", AuditOutcome.DUPLICATE)).isTrue();
  }

  @Test
  void anIdempotencyKeyReusedForDifferentContentIsAConflict() {
    UUID acct = account();
    facts.record(
        hris,
        new RecordFactCommand(
            acct,
            "enabled",
            null,
            true,
            T0,
            null,
            Basis.OBSERVED,
            null,
            null,
            "hris",
            "r1",
            "evt-9",
            List.of(),
            List.of()));
    assertThatThrownBy(
            () ->
                facts.record(
                    hris,
                    new RecordFactCommand(
                        acct,
                        "enabled",
                        null,
                        false,
                        T0,
                        null,
                        Basis.OBSERVED,
                        null,
                        null,
                        "hris",
                        "r1",
                        "evt-9",
                        List.of(),
                        List.of())))
        .isInstanceOf(ConflictException.class)
        .extracting(e -> ((ConflictException) e).code())
        .isEqualTo("IDEMPOTENCY_KEY_REUSED");
  }

  @Test
  void theSameKeyFromADifferentSourceIsIndependent() {
    UUID acct = account();
    RecordFactCommand byHris =
        new RecordFactCommand(
            acct,
            "enabled",
            null,
            true,
            T0,
            null,
            Basis.OBSERVED,
            null,
            null,
            "hris",
            null,
            "evt-1",
            List.of(),
            List.of());
    RecordFactCommand byIdp =
        new RecordFactCommand(
            acct,
            "enabled",
            null,
            true,
            T0,
            null,
            Basis.OBSERVED,
            null,
            null,
            "idp",
            null,
            "evt-1",
            List.of(),
            List.of());
    assertThat(facts.record(hris, byHris).duplicate()).isFalse();
    assertThat(facts.record(idp, byIdp).duplicate()).isFalse();
  }

  @Test
  void entityCreationWithAnExplicitIdIsIdempotent() {
    UUID id = UUID.randomUUID();
    var first = entities.create(analyst, "PERSON", id);
    var second = entities.create(analyst, "PERSON", id);
    assertThat(second.id()).isEqualTo(first.id());
    assertThatThrownBy(() -> entities.create(analyst, "ASSET", id))
        .isInstanceOf(ConflictException.class);
  }

  // ------------------------------------------------------------------ precedence, end to end

  @Test
  void anObservationSupersedesAnEarlierAssertion() {
    UUID acct = account();
    RecordFactResult claim = asserted(analyst, acct, "enabled", false, T0, null);
    RecordFactResult obs = observed(hris, acct, "enabled", true, T0, null, "hris");
    assertThat(obs.supersededFactIds()).containsExactly(claim.factId());
    ResolvedEntry e = entry(current(analyst, acct), "enabled");
    assertThat(e.effective().factId()).isEqualTo(obs.factId());
    assertThat(current(analyst, acct).supersededFacts())
        .extracting(f -> f.factId())
        .containsExactly(claim.factId());
  }

  @Test
  void aLaterAssertionDoesNotSupersedeAnObservationAndIsRecordedAsAConflict() {
    UUID acct = account();
    RecordFactResult obs = observed(hris, acct, "enabled", true, T0, null, "hris");
    RecordFactResult claim = asserted(analyst, acct, "enabled", false, T0, null);
    assertThat(claim.supersededFactIds()).isEmpty();
    assertThat(claim.conflictingFactIds()).containsExactly(obs.factId());
    var detail = queries.factDetail(admin, claim.factId());
    assertThat(detail.conflicts()).hasSize(1);
    assertThat(detail.conflicts().get(0).kind()).isEqualTo("NEW_LOWER_RANK");
    assertThat(detail.supersessions()).isEmpty();
    ResolvedEntry e = entry(current(analyst, acct), "enabled");
    assertThat(e.status()).isEqualTo(ResolvedEntry.Status.RESOLVED);
    assertThat(e.effective().factId()).isEqualTo(obs.factId());
    assertThat(e.contested()).extracting(f -> f.factId()).containsExactly(claim.factId());
  }

  @Test
  void aLowerRankedAgreeingAssertionCreatesNoConflict() {
    UUID acct = account();
    observed(hris, acct, "enabled", true, T0, null, "hris");
    RecordFactResult claim = asserted(analyst, acct, "enabled", true, T0, null);
    assertThat(claim.conflictingFactIds()).isEmpty();
  }

  @Test
  void equalRankFromTwoSourcesThatDisagreeIsPreservedAndDisputed() {
    UUID acct = account();
    RecordFactResult a = observed(hris, acct, "enabled", true, T0, null, "hris");
    RecordFactResult b = observed(idp, acct, "enabled", false, T0, null, "idp");
    assertThat(b.supersededFactIds()).isEmpty();
    assertThat(b.conflictingFactIds()).containsExactly(a.factId());
    ResolvedEntry e = entry(current(analyst, acct), "enabled");
    assertThat(e.status()).isEqualTo(ResolvedEntry.Status.DISPUTED);
    assertThat(e.effective()).isNull();
    assertThat(e.competing())
        .extracting(f -> f.factId())
        .containsExactlyInAnyOrder(a.factId(), b.factId());
    assertThat(queries.factDetail(admin, b.factId()).conflicts().get(0).kind())
        .isEqualTo("EQUAL_RANK_DIFFERENT_SOURCE");
  }

  @Test
  void equalRankFromTwoSourcesThatAgreeIsNotAConflict() {
    UUID acct = account();
    observed(hris, acct, "enabled", true, T0, null, "hris");
    RecordFactResult b = observed(idp, acct, "enabled", true, T0, null, "idp");
    assertThat(b.conflictingFactIds()).isEmpty();
    assertThat(entry(current(analyst, acct), "enabled").status())
        .isEqualTo(ResolvedEntry.Status.RESOLVED);
  }

  @Test
  void aNewerObservationFromTheSameSourceSupersedes() {
    UUID acct = account();
    RecordFactResult a = observed(hris, acct, "enabled", true, T0, null, "hris");
    clock.set(Instant.now().plusSeconds(5));
    RecordFactResult b =
        observed(hris, acct, "enabled", false, T0.plusSeconds(86_400), null, "hris");
    assertThat(b.supersededFactIds()).containsExactly(a.factId());
    assertThat(queries.factDetail(admin, a.factId()).supersessions().get(0).reason())
        .isEqualTo("SAME_SOURCE_RELATIONSHIP");
  }

  @Test
  void twoAnalystsWhoDisagreeAreBothPreservedButOneAnalystCorrectsTheirOwnAssertion() {
    UUID person = entity(analyst, "PERSON");
    RecordFactResult a1 = asserted(analyst, person, "employment_status", "ACTIVE", T0, null);
    RecordFactResult b1 =
        asserted(otherAnalyst, person, "employment_status", "TERMINATED", T0, null);
    assertThat(b1.supersededFactIds()).isEmpty();
    assertThat(b1.conflictingFactIds()).containsExactly(a1.factId());
    assertThat(entry(current(analyst, person), "employment_status").status())
        .isEqualTo(ResolvedEntry.Status.DISPUTED);
    RecordFactResult a2 = asserted(analyst, person, "employment_status", "ON_LEAVE", T0, null);
    assertThat(a2.supersededFactIds()).containsExactly(a1.factId());
  }

  @Test
  void anInferenceNeverSupersedesAnythingButAnInferenceFromTheSameSource() {
    UUID acct = account();
    RecordFactResult obs = observed(hris, acct, "account_type", "USER", T0, null, "hris");
    RecordFactResult inf1 =
        facts.record(
            inference, attribute(acct, "account_type", "SERVICE", T0, null, Basis.INFERRED, null));
    assertThat(inf1.supersededFactIds()).isEmpty();
    assertThat(inf1.conflictingFactIds()).containsExactly(obs.factId());
    RecordFactResult inf2 =
        facts.record(
            inference, attribute(acct, "account_type", "BOT", T0, null, Basis.INFERRED, null));
    assertThat(inf2.supersededFactIds()).containsExactly(inf1.factId());
    assertThat(entry(current(analyst, acct), "account_type").effective().factId())
        .isEqualTo(obs.factId());
  }

  @Test
  void aDerivedFactSupersedesAnAssertionButCoexistsWithAnObservation() {
    UUID acct = account();
    RecordFactResult claim = asserted(analyst, acct, "privileged", false, T0, null);
    RecordFactResult derived =
        facts.record(
            derivation, attribute(acct, "privileged", true, T0, null, Basis.DERIVED, null));
    assertThat(derived.supersededFactIds()).containsExactly(claim.factId());
    RecordFactResult obs = observed(hris, acct, "privileged", false, T0, null, "hris");
    assertThat(obs.supersededFactIds()).containsExactly(derived.factId());
  }

  @Test
  void aSupersedingFactOnlyDisplacesTheValidTimeItOverlaps() {
    UUID acct = account();
    Instant t1 = T0.plusSeconds(10 * 86_400L);
    Instant t2 = T0.plusSeconds(20 * 86_400L);
    Instant t3 = T0.plusSeconds(30 * 86_400L);
    observed(hris, acct, "enabled", true, T0, t3, "hris"); // A over [t0,t3)
    clock.set(Instant.now().plusSeconds(5));
    observed(hris, acct, "enabled", false, t1, t2, "hris"); // B over [t1,t2) punches a hole
    assertThat(
            entry(
                    asOf(analyst, acct, T0.plusSeconds(86_400), Instant.now().plusSeconds(60)),
                    "enabled")
                .effective()
                .valueJson())
        .isEqualTo("true");
    assertThat(
            entry(asOf(analyst, acct, t1.plusSeconds(1), Instant.now().plusSeconds(60)), "enabled")
                .effective()
                .valueJson())
        .isEqualTo("false");
    assertThat(
            entry(asOf(analyst, acct, t2.plusSeconds(1), Instant.now().plusSeconds(60)), "enabled")
                .effective()
                .valueJson())
        .as("A is still true after the hole: only the overlap was superseded")
        .isEqualTo("true");
  }

  // ------------------------------------------------------------------ relationships

  @Test
  void aManyCardinalityRelationshipKeepsEveryRelatedObject() {
    UUID person = entity(analyst, "PERSON");
    UUID a1 = account();
    UUID a2 = account();
    RecordFactResult r1 =
        facts.record(hris, relationship(person, "holds", a1, T0, null, Basis.OBSERVED, "hris"));
    RecordFactResult r2 =
        facts.record(hris, relationship(person, "holds", a2, T0, null, Basis.OBSERVED, "hris"));
    assertThat(r2.supersededFactIds()).isEmpty();
    assertThat(r2.conflictingFactIds()).isEmpty();
    assertThat(current(analyst, person).entries()).hasSize(2);
    assertThat(r1.factId()).isNotEqualTo(r2.factId());
  }

  @Test
  void aOneCardinalityRelationshipFromTheSameSourceIsReplacedAndFromAnotherIsDisputed() {
    UUID person = entity(analyst, "PERSON");
    UUID unit1 = entity(hris, "ORGANISATIONAL_UNIT");
    UUID unit2 = entity(hris, "ORGANISATIONAL_UNIT");
    RecordFactResult first =
        facts.record(
            hris, relationship(person, "member_of", unit1, T0, null, Basis.OBSERVED, "hris"));
    RecordFactResult second =
        facts.record(
            hris, relationship(person, "member_of", unit2, T0, null, Basis.OBSERVED, "hris"));
    assertThat(second.supersededFactIds()).containsExactly(first.factId());
    RecordFactResult fromIdp =
        facts.record(
            idp, relationship(person, "member_of", unit1, T0, null, Basis.OBSERVED, "idp"));
    assertThat(fromIdp.conflictingFactIds()).containsExactly(second.factId());
    assertThat(entry(current(analyst, person), "member_of").status())
        .isEqualTo(ResolvedEntry.Status.DISPUTED);
  }

  @Test
  void incomingRelationshipsAreReadableFromTheObjectSide() {
    UUID person = entity(analyst, "PERSON");
    UUID acct = account();
    facts.record(hris, relationship(person, "holds", acct, T0, null, Basis.OBSERVED, "hris"));
    PointInTimeView incoming =
        queries.query(
            analyst,
            acct,
            com.continuum.memory.app.MemoryQueryService.Mode.CURRENT,
            null,
            null,
            true);
    assertThat(incoming.entries()).hasSize(1);
    assertThat(incoming.entries().get(0).predicate()).isEqualTo("holds");
  }
}
