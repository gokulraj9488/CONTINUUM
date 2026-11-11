package com.continuum.testsupport;

import com.continuum.memory.app.EntityService;
import com.continuum.memory.app.ErasureService;
import com.continuum.memory.app.EvidenceService;
import com.continuum.memory.app.FactCommandService;
import com.continuum.memory.app.FactCommandService.RecordFactCommand;
import com.continuum.memory.app.FactCommandService.RecordFactResult;
import com.continuum.memory.app.MemoryQueryService;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.Confidence;
import com.continuum.memory.domain.PointInTimeView;
import com.continuum.memory.domain.ResolvedEntry;
import com.continuum.memory.domain.TimePrecision;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditQueryService;
import com.continuum.platform.audit.AuditRecordView;
import com.continuum.platform.outbox.OutboxWorker;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Convenience layer over the real services for memory-focused integration tests. */
public abstract class MemoryIntegrationTest extends IntegrationTest {

  protected static final Instant T0 = Instant.parse("2026-03-01T00:00:00Z");

  @Autowired protected EntityService entities;
  @Autowired protected FactCommandService facts;
  @Autowired protected MemoryQueryService queries;
  @Autowired protected EvidenceService evidence;
  @Autowired protected ErasureService erasure;
  @Autowired protected AuditQueryService audit;
  @Autowired protected OutboxWorker worker;
  @Autowired protected JdbcClient jdbc;

  protected UUID entity(CommandContext ctx, String type) {
    return entities.create(ctx, type, null).id();
  }

  protected RecordFactResult observed(
      CommandContext ctx,
      UUID entity,
      String predicate,
      Object value,
      Instant from,
      Instant to,
      String source) {
    return facts.record(ctx, attribute(entity, predicate, value, from, to, Basis.OBSERVED, source));
  }

  protected RecordFactResult asserted(
      CommandContext ctx, UUID entity, String predicate, Object value, Instant from, Instant to) {
    return facts.record(ctx, attribute(entity, predicate, value, from, to, Basis.ASSERTED, null));
  }

  protected RecordFactCommand attribute(
      UUID entity,
      String predicate,
      Object value,
      Instant from,
      Instant to,
      Basis basis,
      String source) {
    return new RecordFactCommand(
        entity,
        predicate,
        null,
        value,
        from,
        to,
        basis,
        Confidence.CERTAIN,
        TimePrecision.INSTANT,
        source,
        null,
        null,
        List.of(),
        List.of());
  }

  protected RecordFactCommand relationship(
      UUID subject,
      String predicate,
      UUID object,
      Instant from,
      Instant to,
      Basis basis,
      String source) {
    return new RecordFactCommand(
        subject,
        predicate,
        object,
        null,
        from,
        to,
        basis,
        Confidence.CERTAIN,
        TimePrecision.INSTANT,
        source,
        null,
        null,
        List.of(),
        List.of());
  }

  protected PointInTimeView current(CommandContext ctx, UUID entity) {
    return queries.query(ctx, entity, MemoryQueryService.Mode.CURRENT, null, null, false);
  }

  protected PointInTimeView asOf(
      CommandContext ctx, UUID entity, Instant validAt, Instant knownAt) {
    return queries.query(ctx, entity, MemoryQueryService.Mode.AS_OF, validAt, knownAt, false);
  }

  protected static ResolvedEntry entry(PointInTimeView v, String predicate) {
    return v.entries().stream()
        .filter(e -> e.predicate().equals(predicate))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no entry for " + predicate + " in " + v.entries()));
  }

  protected List<AuditRecordView> auditRecords(CommandContext adminCtx) {
    return audit.list(adminCtx, 0, 1_000);
  }

  /** Superuser-only helper for physical inspection and tamper simulation. */
  protected JdbcClient superuser() {
    return JdbcClient.create(TestDatabase.superuserDataSource());
  }
}
