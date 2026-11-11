package com.continuum.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.memory.app.FactCommandService.RecordFactCommand;
import com.continuum.memory.app.FactCommandService.RecordFactResult;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.StaleConclusion;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.error.ValidationException;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestDatabase;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * P2-AC-04 and FR-M-05/06: conclusions record their inputs; superseding an input flags every
 * dependent conclusion as stale, through the outbox, within seconds, exactly once, without
 * recomputing or deleting anything.
 */
class StalenessIT extends MemoryIntegrationTest {

  private TenantFixture tenant;
  private CommandContext admin;
  private CommandContext analyst;
  private CommandContext hris;
  private CommandContext rules;

  @BeforeEach
  void setUp() {
    superuser()
        .sql("update platform.outbox set status = 'DONE' where status in ('PENDING', 'PROCESSING')")
        .update();
    tenant = newTenant();
    admin = admin(tenant);
    analyst = analyst(tenant, "analyst");
    hris = source(tenant, "svc-hris", "hris");
    rules = actor(tenant, "svc-rules", ActorType.SYSTEM, List.of("derivation_engine"), List.of());
  }

  private UUID conclude(UUID subject, UUID... inputs) {
    return facts
        .record(
            rules,
            new RecordFactCommand(
                subject,
                "privileged",
                null,
                true,
                T0,
                null,
                Basis.DERIVED,
                null,
                null,
                null,
                null,
                null,
                List.of(),
                List.of(inputs)))
        .factId();
  }

  private long flags() {
    return superuser()
        .sql("select count(*) from memory.conclusion_stale_flag where tenant_id = :t")
        .param("t", tenant.id())
        .query(Long.class)
        .single();
  }

  @Test
  void aThousandDependentConclusionsAreFlaggedWithinFiveSecondsOfTheSupersession()
      throws Exception {
    UUID inputAccount = entity(hris, "IDENTITY_ACCOUNT");
    RecordFactResult input = observed(hris, inputAccount, "enabled", true, T0, null, "hris");

    List<UUID> conclusions = new ArrayList<>();
    for (int i = 0; i < 1_000; i++) {
      conclusions.add(conclude(entity(hris, "IDENTITY_ACCOUNT"), input.factId()));
    }
    // An unrelated conclusion on a different, never-superseded input must NOT be flagged.
    UUID otherAccount = entity(hris, "IDENTITY_ACCOUNT");
    RecordFactResult otherInput = observed(hris, otherAccount, "enabled", true, T0, null, "hris");
    UUID unrelated = conclude(entity(hris, "IDENTITY_ACCOUNT"), otherInput.factId());

    // Setup events (none are expected) must not be mistaken for the one under test.
    superuser()
        .sql("update platform.outbox set status = 'DONE' where status in ('PENDING', 'PROCESSING')")
        .update();
    assertThat(flags()).isZero();

    worker.start();
    long superseded;
    RecordFactResult superseding;
    try {
      clock.set(Instant.now().plusSeconds(1));
      long start = System.nanoTime();
      superseding =
          observed(hris, inputAccount, "enabled", false, T0.plusSeconds(3600), null, "hris");
      assertThat(superseding.supersededFactIds()).containsExactly(input.factId());

      long deadline = start + Duration.ofSeconds(30).toNanos();
      while (flags() < 1_000 && System.nanoTime() < deadline) {
        Thread.sleep(10);
      }
      superseded = (System.nanoTime() - start) / 1_000_000;
    } finally {
      worker.stop();
    }
    System.out.printf(
        "P2-AC-04 evidence: 1000 dependents flagged %d ms after the supersession command%n",
        superseded);

    assertThat(flags()).isEqualTo(1_000);
    assertThat(superseded)
        .as("P2-AC-04 requires flagging within 5 seconds")
        .isLessThanOrEqualTo(5_000);

    List<StaleConclusion> stale = queries.staleConclusions(analyst, 1_000);
    assertThat(stale).hasSize(1_000);
    assertThat(stale)
        .extracting(StaleConclusion::conclusionFactId)
        .containsExactlyInAnyOrderElementsOf(conclusions);
    assertThat(stale).extracting(StaleConclusion::causeFactId).containsOnly(superseding.factId());
    assertThat(stale).extracting(StaleConclusion::conclusionFactId).doesNotContain(unrelated);
  }

  @Test
  void flaggingIsExactlyOnceUnderRedeliveryAndNothingIsRecomputedOrDeleted() {
    UUID acct = entity(hris, "IDENTITY_ACCOUNT");
    RecordFactResult input = observed(hris, acct, "enabled", true, T0, null, "hris");
    UUID c1 = conclude(entity(hris, "IDENTITY_ACCOUNT"), input.factId());
    UUID c2 = conclude(entity(hris, "IDENTITY_ACCOUNT"), input.factId());
    superuser()
        .sql("update platform.outbox set status = 'DONE' where status in ('PENDING', 'PROCESSING')")
        .update();

    RecordFactResult next =
        observed(hris, acct, "enabled", false, T0.plusSeconds(60), null, "hris");
    for (int i = 0; i < 5 && worker.pollOnce() > 0; i++) {
      /* drain */
    }
    assertThat(flags()).isEqualTo(2);

    // Redeliver the same event: a handler-level duplicate, no extra flags.
    superuser()
        .sql(
            "update platform.outbox set status = 'PENDING', locked_until = null where tenant_id = :t and event_type = 'memory.fact.superseded'")
        .param("t", tenant.id())
        .update();
    for (int i = 0; i < 5 && worker.pollOnce() > 0; i++) {
      /* drain */
    }
    assertThat(flags()).as("a conclusion is flagged at most once per cause").isEqualTo(2);
    assertThat(
            auditRecords(admin).stream()
                .filter(r -> r.commandType().equals("memory.conclusion.flag_stale"))
                .map(r -> r.outcome()))
        .contains(AuditOutcome.SUCCESS, AuditOutcome.DUPLICATE);

    // The conclusions and the superseded input still exist and are unchanged: flagging deletes and
    // rewrites nothing.
    assertThat(queries.factDetail(admin, c1).dependsOn()).containsExactly(input.factId());
    assertThat(queries.factDetail(admin, input.factId()).supersessions()).hasSize(1);
    assertThat(queries.factDetail(admin, input.factId()).supersessions().get(0).supersedingFactId())
        .isEqualTo(next.factId());
    assertThat(queries.staleConclusions(analyst, 10))
        .extracting(StaleConclusion::conclusionFactId)
        .containsExactlyInAnyOrder(c1, c2);
  }

  @Test
  void aPartialSupersessionOfAnInputStillFlagsTheConclusion() {
    UUID acct = entity(hris, "IDENTITY_ACCOUNT");
    RecordFactResult input =
        observed(hris, acct, "enabled", true, T0, T0.plusSeconds(86_400 * 30L), "hris");
    UUID c = conclude(entity(hris, "IDENTITY_ACCOUNT"), input.factId());
    superuser()
        .sql("update platform.outbox set status = 'DONE' where status in ('PENDING', 'PROCESSING')")
        .update();
    observed(
        hris,
        acct,
        "enabled",
        false,
        T0.plusSeconds(86_400 * 10L),
        T0.plusSeconds(86_400 * 11L),
        "hris"); // overlaps one day only
    for (int i = 0; i < 5 && worker.pollOnce() > 0; i++) {
      /* drain */
    }
    assertThat(queries.staleConclusions(analyst, 10))
        .extracting(StaleConclusion::conclusionFactId)
        .containsExactly(c);
  }

  @Test
  void aConclusionWithTwoInputsIsFlaggedOncePerCausingFact() {
    UUID a1 = entity(hris, "IDENTITY_ACCOUNT");
    UUID a2 = entity(hris, "IDENTITY_ACCOUNT");
    RecordFactResult i1 = observed(hris, a1, "enabled", true, T0, null, "hris");
    RecordFactResult i2 = observed(hris, a2, "enabled", true, T0, null, "hris");
    UUID c = conclude(entity(hris, "IDENTITY_ACCOUNT"), i1.factId(), i2.factId());
    superuser()
        .sql("update platform.outbox set status = 'DONE' where status in ('PENDING', 'PROCESSING')")
        .update();
    observed(hris, a1, "enabled", false, T0.plusSeconds(10), null, "hris");
    observed(hris, a2, "enabled", false, T0.plusSeconds(10), null, "hris");
    for (int i = 0; i < 5 && worker.pollOnce() > 0; i++) {
      /* drain */
    }
    assertThat(flags()).isEqualTo(2);
    assertThat(queries.staleConclusions(analyst, 10))
        .extracting(StaleConclusion::conclusionFactId)
        .containsOnly(c);
  }

  @Test
  void supersessionThatDoesNotTouchAnInputsValidTimeDoesNotFlag() {
    UUID acct = entity(hris, "IDENTITY_ACCOUNT");
    RecordFactResult input =
        observed(hris, acct, "enabled", true, T0, T0.plusSeconds(86_400), "hris");
    conclude(entity(hris, "IDENTITY_ACCOUNT"), input.factId());
    superuser()
        .sql("update platform.outbox set status = 'DONE' where status in ('PENDING', 'PROCESSING')")
        .update();
    RecordFactResult later =
        observed(hris, acct, "enabled", false, T0.plusSeconds(86_400 * 5L), null, "hris");
    assertThat(later.supersededFactIds()).as("no overlap, so nothing superseded").isEmpty();
    for (int i = 0; i < 5 && worker.pollOnce() > 0; i++) {
      /* drain */
    }
    assertThat(flags()).isZero();
  }

  @Test
  void onlyDerivedOrInferredFactsMayDeclareDependencies() {
    UUID acct = entity(hris, "IDENTITY_ACCOUNT");
    RecordFactResult input = observed(hris, acct, "enabled", true, T0, null, "hris");
    assertThatThrownBy(
            () ->
                facts.record(
                    analyst,
                    new RecordFactCommand(
                        acct,
                        "privileged",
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
                        List.of(input.factId()))))
        .isInstanceOf(ValidationException.class);
    // And the database enforces the same invariant independently of the application.
    UUID someObserved = input.factId();
    assertThatThrownBy(
            () -> {
              try (Connection c = TestDatabase.superuserConnection();
                  Statement s = c.createStatement()) {
                s.execute(
                    "insert into memory.conclusion_dependency (tenant_id, conclusion_fact_id, input_fact_id, recorded_at) values ('"
                        + tenant.id()
                        + "', '"
                        + someObserved
                        + "', '"
                        + someObserved
                        + "', now())");
              }
            })
        .isInstanceOf(SQLException.class);
  }

  @Test
  void aDependencyOnAMissingFactIsRejected() {
    UUID acct = entity(hris, "IDENTITY_ACCOUNT");
    assertThatThrownBy(() -> conclude(acct, UUID.randomUUID()))
        .isInstanceOf(ValidationException.class);
  }
}
