package com.continuum.platform.authz;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.tenancy.TenantTransactions;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Reads the policy rollouts applied to a tenant after provisioning. */
@Service
public class PolicyRolloutQueryService {

  public record PolicyRollout(
      UUID rolloutId,
      int fromVersion,
      int toVersion,
      int rulesAdded,
      String reason,
      OffsetDateTime performedAt,
      String performedBy) {}

  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final JdbcClient jdbc;

  public PolicyRolloutQueryService(
      TenantTransactions transactions, AuthorisationService authorisation, JdbcClient jdbc) {
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.jdbc = jdbc;
  }

  public List<PolicyRollout> list(CommandContext ctx) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.POLICY_READ);
          return jdbc.sql(
                  """
                  SELECT rollout_id, from_version, to_version, rules_added, reason, performed_at, performed_by
                    FROM platform.policy_rollout WHERE tenant_id = :tenant ORDER BY performed_at
                  """)
              .param("tenant", TenantContext.require())
              .query(
                  (rs, i) ->
                      new PolicyRollout(
                          rs.getObject(1, UUID.class),
                          rs.getInt(2),
                          rs.getInt(3),
                          rs.getInt(4),
                          rs.getString(5),
                          rs.getObject(6, OffsetDateTime.class),
                          rs.getString(7)))
              .list();
        });
  }
}
