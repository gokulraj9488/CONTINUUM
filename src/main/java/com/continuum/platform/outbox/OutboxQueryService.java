package com.continuum.platform.outbox;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * Failure visibility: events that exhausted their retries stay listed for the owning tenant's
 * administrators.
 */
@Service
public class OutboxQueryService {

  public record DeadEvent(
      UUID id,
      String eventType,
      String aggregateType,
      String aggregateId,
      int attempts,
      String lastError,
      Instant createdAt) {}

  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final JdbcClient jdbc;

  public OutboxQueryService(
      TenantTransactions transactions, AuthorisationService authorisation, JdbcClient jdbc) {
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.jdbc = jdbc;
  }

  public List<DeadEvent> listDead(CommandContext ctx, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.OUTBOX_READ);
          return jdbc.sql(
                  """
                  SELECT id, event_type, aggregate_type, aggregate_id, attempts, last_error, created_at
                    FROM platform.outbox
                   WHERE tenant_id = :tenant AND status = 'DEAD'
                   ORDER BY seq
                   LIMIT :limit
                  """)
              .param("tenant", TenantContext.require())
              .param("limit", Math.min(Math.max(limit, 1), 500))
              .query(
                  (rs, i) ->
                      new DeadEvent(
                          rs.getObject("id", UUID.class),
                          rs.getString("event_type"),
                          rs.getString("aggregate_type"),
                          rs.getString("aggregate_id"),
                          rs.getInt("attempts"),
                          rs.getString("last_error"),
                          TimeSupport.fromDb(
                              rs.getObject("created_at", java.time.OffsetDateTime.class))))
              .list();
        });
  }
}
