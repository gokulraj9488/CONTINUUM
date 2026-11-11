package com.continuum.platform.audit.internal;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.actor.ActorType;
import com.continuum.platform.audit.AuditOutcome;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AuditHasherTest {

  private static final UUID TENANT = UUID.fromString("00000000-0000-0000-0000-000000000001");
  private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000002");
  private static final UUID ACTOR = UUID.fromString("00000000-0000-0000-0000-000000000003");
  private static final Instant AT = Instant.parse("2026-03-10T14:30:00.123456Z");

  private static byte[] base(String commandType, String details, byte[] previous) {
    return AuditHasher.hash(
        TENANT,
        1,
        ID,
        AT,
        ACTOR,
        ActorType.HUMAN,
        commandType,
        AuditOutcome.SUCCESS,
        "corr",
        details,
        previous);
  }

  @Test
  void hashIsDeterministicAndThirtyTwoBytes() {
    byte[] a = base("memory.fact.record", "{}", null);
    assertThat(a).hasSize(32).isEqualTo(base("memory.fact.record", "{}", null));
  }

  @Test
  void everyFieldChangesTheHash() {
    byte[] reference = base("c", "{}", null);
    assertThat(base("d", "{}", null)).isNotEqualTo(reference);
    assertThat(base("c", "{\"a\":1}", null)).isNotEqualTo(reference);
    assertThat(base("c", "{}", new byte[32])).isNotEqualTo(reference);
    assertThat(
            AuditHasher.hash(
                TENANT,
                2,
                ID,
                AT,
                ACTOR,
                ActorType.HUMAN,
                "c",
                AuditOutcome.SUCCESS,
                "corr",
                "{}",
                null))
        .isNotEqualTo(reference);
    assertThat(
            AuditHasher.hash(
                TENANT,
                1,
                ID,
                AT.plusNanos(1_000),
                ACTOR,
                ActorType.HUMAN,
                "c",
                AuditOutcome.SUCCESS,
                "corr",
                "{}",
                null))
        .isNotEqualTo(reference);
    assertThat(
            AuditHasher.hash(
                TENANT,
                1,
                ID,
                AT,
                ACTOR,
                ActorType.SYSTEM,
                "c",
                AuditOutcome.SUCCESS,
                "corr",
                "{}",
                null))
        .isNotEqualTo(reference);
    assertThat(
            AuditHasher.hash(
                TENANT,
                1,
                ID,
                AT,
                ACTOR,
                ActorType.HUMAN,
                "c",
                AuditOutcome.DENIED,
                "corr",
                "{}",
                null))
        .isNotEqualTo(reference);
    assertThat(
            AuditHasher.hash(
                TENANT,
                1,
                ID,
                AT,
                ACTOR,
                ActorType.HUMAN,
                "c",
                AuditOutcome.SUCCESS,
                null,
                "{}",
                null))
        .isNotEqualTo(reference);
  }

  @Test
  void lengthPrefixingPreventsFieldBoundaryAmbiguity() {
    // "ab" + "{}" versus "a" + "b{}" would collide under naive concatenation.
    assertThat(base("ab", "{}", null)).isNotEqualTo(base("a", "b{}", null));
  }

  @Test
  void aNullCorrelationIdIsDistinctFromAnEmptyOne() {
    byte[] empty =
        AuditHasher.hash(
            TENANT, 1, ID, AT, ACTOR, ActorType.HUMAN, "c", AuditOutcome.SUCCESS, "", "{}", null);
    byte[] none =
        AuditHasher.hash(
            TENANT, 1, ID, AT, ACTOR, ActorType.HUMAN, "c", AuditOutcome.SUCCESS, null, "{}", null);
    assertThat(empty).isNotEqualTo(none);
  }

  @Test
  void sub_microsecondPrecisionDoesNotAffectTheHash() {
    byte[] a =
        AuditHasher.hash(
            TENANT,
            1,
            ID,
            AT.plusNanos(1),
            ACTOR,
            ActorType.HUMAN,
            "c",
            AuditOutcome.SUCCESS,
            "x",
            "{}",
            null);
    byte[] b =
        AuditHasher.hash(
            TENANT, 1, ID, AT, ACTOR, ActorType.HUMAN, "c", AuditOutcome.SUCCESS, "x", "{}", null);
    assertThat(a).as("PostgreSQL stores microseconds, so hashing must too").isEqualTo(b);
  }
}
