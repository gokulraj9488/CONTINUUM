package com.continuum.platform.ai.policy.internal;

import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.time.TimeSupport;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The insert-only AI usage ledger. Usage of a period is the settled amounts plus every reservation
 * without a terminal entry; a reservation is the conservative stand-in for a call whose cost is not
 * known yet.
 */
@Repository
public class AiUsageRepository {

  public record Totals(
      long tokens, long costMicroUsd, int openReservations, int conservativeCharges) {}

  public record Reservation(
      LocalDate period, int inputTokens, int outputTokens, long costMicroUsd, boolean terminal) {}

  private final JdbcClient jdbc;

  public AiUsageRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Serialises budget reservations of one tenant for the rest of the transaction. */
  public void lockTenantBudget() {
    jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('continuum.ai.budget:' || :tenant, 0))")
        .param("tenant", TenantContext.require().toString())
        .query((rs, i) -> 1)
        .single();
  }

  public Totals totals(LocalDate period) {
    return jdbc.sql(
            """
            SELECT count(*) FILTER (WHERE t.kind IS NULL) AS open_reservations,
                   count(*) FILTER (WHERE t.basis = 'ESTIMATED_CONSERVATIVE') AS conservative,
                   coalesce(sum(CASE WHEN t.kind IS NULL THEN r.input_tokens + r.output_tokens
                                     WHEN t.kind = 'SETTLE' THEN t.input_tokens + t.output_tokens
                                     ELSE 0 END), 0) AS tokens,
                   coalesce(sum(CASE WHEN t.kind IS NULL THEN r.cost_micro_usd
                                     WHEN t.kind = 'SETTLE' THEN t.cost_micro_usd
                                     ELSE 0 END), 0) AS cost
              FROM platform.ai_usage_entry r
              LEFT JOIN platform.ai_usage_entry t
                ON t.tenant_id = r.tenant_id AND t.invocation_id = r.invocation_id
               AND t.kind IN ('SETTLE', 'RELEASE')
             WHERE r.tenant_id = :tenant AND r.kind = 'RESERVE' AND r.period = :period
            """)
        .param("tenant", TenantContext.require())
        .param("period", period)
        .query(
            (rs, i) ->
                new Totals(
                    rs.getLong("tokens"),
                    rs.getLong("cost"),
                    rs.getInt("open_reservations"),
                    rs.getInt("conservative")))
        .single();
  }

  public Optional<Reservation> reservation(UUID invocationId) {
    return jdbc.sql(
            """
            SELECT r.period, r.input_tokens, r.output_tokens, r.cost_micro_usd,
                   EXISTS (SELECT 1 FROM platform.ai_usage_entry t
                            WHERE t.tenant_id = r.tenant_id AND t.invocation_id = r.invocation_id
                              AND t.kind IN ('SETTLE', 'RELEASE')) AS terminal
              FROM platform.ai_usage_entry r
             WHERE r.tenant_id = :tenant AND r.invocation_id = :inv AND r.kind = 'RESERVE'
            """)
        .param("tenant", TenantContext.require())
        .param("inv", invocationId)
        .query(
            (rs, i) ->
                new Reservation(
                    rs.getObject("period", LocalDate.class),
                    rs.getInt("input_tokens"),
                    rs.getInt("output_tokens"),
                    rs.getLong("cost_micro_usd"),
                    rs.getBoolean("terminal")))
        .optional();
  }

  /**
   * Inserts an entry. Terminal entries are idempotent: a second SETTLE or RELEASE for the same
   * invocation is ignored and {@code false} is returned.
   */
  public boolean insert(
      LocalDate period,
      String kind,
      UUID invocationId,
      int inputTokens,
      int outputTokens,
      long costMicroUsd,
      String basis,
      Instant at,
      UUID commandId) {
    return jdbc.sql(
                """
                INSERT INTO platform.ai_usage_entry
                  (tenant_id, entry_id, period, kind, invocation_id, input_tokens, output_tokens,
                   cost_micro_usd, basis, recorded_at, command_id)
                VALUES (:tenant, :id, :period, :kind, :inv, :in, :out, :cost, :basis, :at, :command)
                ON CONFLICT DO NOTHING
                """)
            .param("tenant", TenantContext.require())
            .param("id", UUID.randomUUID())
            .param("period", period)
            .param("kind", kind)
            .param("inv", invocationId)
            .param("in", inputTokens)
            .param("out", outputTokens)
            .param("cost", costMicroUsd)
            .param("basis", basis)
            .param("at", TimeSupport.toDb(at))
            .param("command", commandId)
            .update()
        == 1;
  }
}
