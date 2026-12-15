package com.continuum.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.memory.app.FactCommandService.RecordFactCommand;
import com.continuum.memory.app.MemoryQueryService;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.Confidence;
import com.continuum.memory.domain.PointInTimeView;
import com.continuum.memory.domain.ResolvedEntry;
import com.continuum.memory.domain.TimePrecision;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.error.ValidationException;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * FR-M-08 and ADR-003: relationships are first-class, typed, directional and temporal facts (there
 * is no graph database). The predicate catalogue fixes each relationship's subject and object types
 * and its direction; a relationship holds only within its validity period; it can be read from
 * either end; and it carries no value.
 */
class RelationshipSemanticsIT extends MemoryIntegrationTest {

  private static final Instant KNOWN = Instant.parse("2100-01-01T00:00:00Z");

  private static List<ResolvedEntry> entries(PointInTimeView v, String predicate) {
    return v.entries().stream().filter(e -> e.predicate().equals(predicate)).toList();
  }

  @Test
  void aRelationshipIsTypedDirectionalAndHoldsOnlyWithinItsValidityPeriod() {
    TenantFixture t = newTenant();
    CommandContext a = analyst(t, "analyst-rel");
    UUID control = entity(a, "CONTROL");
    UUID policy = entity(a, "POLICY");
    UUID risk = entity(a, "RISK");
    Instant from = T0;
    Instant to = T0.plus(Duration.ofDays(30));

    facts.record(a, relationship(control, "implements", policy, from, to, Basis.ASSERTED, null));

    // Direction: "implements" runs from a control to a policy, never the other way.
    assertThatThrownBy(
            () ->
                facts.record(
                    a,
                    relationship(policy, "implements", control, from, null, Basis.ASSERTED, null)))
        .isInstanceOf(ValidationException.class)
        .extracting(e -> ((ValidationException) e).code())
        .isEqualTo("PREDICATE_UNKNOWN");
    // Type: a control does not "implement" a risk (it mitigates one).
    assertThatThrownBy(
            () ->
                facts.record(
                    a, relationship(control, "implements", risk, from, null, Basis.ASSERTED, null)))
        .isInstanceOf(ValidationException.class)
        .extracting(e -> ((ValidationException) e).code())
        .isEqualTo("PREDICATE_UNKNOWN");
    // A relationship carries no value.
    assertThatThrownBy(
            () ->
                facts.record(
                    a,
                    new RecordFactCommand(
                        control,
                        "implements",
                        policy,
                        "strongly",
                        from,
                        null,
                        Basis.ASSERTED,
                        Confidence.CERTAIN,
                        TimePrecision.INSTANT,
                        null,
                        null,
                        null,
                        List.of(),
                        List.of())))
        .isInstanceOf(ValidationException.class)
        .extracting(e -> ((ValidationException) e).code())
        .isEqualTo("VALUE_NOT_ALLOWED");

    // Temporal: it holds within its period and not before or after.
    List<ResolvedEntry> during =
        entries(asOf(a, control, from.plus(Duration.ofDays(1)), KNOWN), "implements");
    assertThat(during).hasSize(1);
    assertThat(during.get(0).objectEntityId()).isEqualTo(policy);
    assertThat(entries(asOf(a, control, from.minus(Duration.ofDays(1)), KNOWN), "implements"))
        .isEmpty();
    assertThat(entries(asOf(a, control, to.plus(Duration.ofDays(1)), KNOWN), "implements"))
        .isEmpty();

    // Readable from the other end: the policy's incoming relationships name the control.
    PointInTimeView incoming =
        queries.query(
            a, policy, MemoryQueryService.Mode.AS_OF, from.plus(Duration.ofDays(1)), KNOWN, true);
    assertThat(incoming.entries())
        .filteredOn(e -> e.predicate().equals("implements"))
        .extracting(e -> e.effective().subjectEntityId())
        .containsExactly(control);
  }
}
