package com.continuum.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.memory.app.FactCommandService.RecordFactResult;
import com.continuum.platform.actor.CommandContext;
import com.continuum.testsupport.MemoryIntegrationTest;
import com.continuum.testsupport.TenantFixture;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * P3-8: {@code memory.fact.recorded} is published transactionally beside {@code
 * memory.fact.superseded}. "Transactionally" is tested both ways: a successful write leaves both
 * events in the outbox, and a write that fails leaves neither the fact nor an event.
 */
class FactEventsOutboxIT extends MemoryIntegrationTest {

  private static final Instant T1 = Instant.parse("2026-03-01T09:00:00Z");
  private static final Instant T2 = Instant.parse("2026-03-10T09:00:00Z");

  private List<String[]> events(TenantFixture t) {
    return superuser()
        .sql(
            "select event_type, aggregate_id from platform.outbox where tenant_id = :t order by seq")
        .param("t", t.id())
        .query((rs, i) -> new String[] {rs.getString(1), rs.getString(2)})
        .list();
  }

  private long outboxRows(TenantFixture t) {
    return superuser()
        .sql("select count(*) from platform.outbox where tenant_id = :t")
        .param("t", t.id())
        .query(Long.class)
        .single();
  }

  private long factRows(TenantFixture t) {
    return superuser()
        .sql("select count(*) from memory.fact where tenant_id = :t")
        .param("t", t.id())
        .query(Long.class)
        .single();
  }

  @Test
  void recordedAndSupersededAreBothPublishedInTheSameTransactionAsTheFact() {
    TenantFixture t = newTenant();
    CommandContext idp = source(t, "svc-idp", "idp");
    UUID acct = entity(idp, "IDENTITY_ACCOUNT");
    clock.set(T1);
    RecordFactResult first = observed(idp, acct, "enabled", true, T1, null, "idp");
    clock.set(T2);
    RecordFactResult second = observed(idp, acct, "enabled", false, T2, null, "idp");
    assertThat(second.supersededFactIds()).contains(first.factId());

    List<String[]> published = events(t);
    assertThat(published)
        .as("one recorded event for each fact, keyed by the fact")
        .anyMatch(
            e -> e[0].equals("memory.fact.recorded") && e[1].equals(first.factId().toString()))
        .anyMatch(
            e -> e[0].equals("memory.fact.recorded") && e[1].equals(second.factId().toString()));
    assertThat(published)
        .as("the superseding write also announces what it superseded, keyed by the new fact")
        .anyMatch(
            e -> e[0].equals("memory.fact.superseded") && e[1].equals(second.factId().toString()));
  }

  @Test
  void aWriteThatFailsLeavesNeitherTheFactNorAnEvent() {
    TenantFixture t = newTenant();
    CommandContext idp = source(t, "svc-idp", "idp");
    UUID acct = entity(idp, "IDENTITY_ACCOUNT");
    clock.set(T1);
    observed(idp, acct, "enabled", true, T1, null, "idp");
    long facts = factRows(t);
    long events = outboxRows(t);

    assertThatThrownBy(() -> observed(idp, acct, "no_such_predicate", true, T2, null, "idp"))
        .isInstanceOf(RuntimeException.class);
    assertThat(factRows(t)).as("no fact").isEqualTo(facts);
    assertThat(outboxRows(t)).as("no event").isEqualTo(events);
  }
}
