package com.continuum.platform.authz.internal;

import com.continuum.platform.tenancy.TenantContext;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** Loads policy-as-data (roles, grants, the active rule set) for the current tenant. */
@Repository
public class PolicyRepository {

  public record ActivePolicy(int version, List<PolicyRule> rules) {}

  private final JdbcClient jdbc;
  private final JsonMapper json;

  public PolicyRepository(JdbcClient jdbc, JsonMapper json) {
    this.jdbc = jdbc;
    this.json = json;
  }

  public Set<String> roles(UUID actorId) {
    UUID tenant = TenantContext.require();
    return new HashSet<>(
        jdbc.sql(
                """
                SELECT r.role FROM platform.actor_role r
                 WHERE r.tenant_id = :tenant AND r.actor_id = :actor
                   AND COALESCE((SELECT e.event FROM platform.actor_role_event e
                                  WHERE e.tenant_id = r.tenant_id AND e.actor_id = r.actor_id
                                    AND e.role = r.role
                                  ORDER BY e.id DESC LIMIT 1), 'GRANT') = 'GRANT'
                """)
            .param("tenant", tenant)
            .param("actor", actorId)
            .query((rs, i) -> rs.getString("role"))
            .list());
  }

  public Set<String> sourceGrants(UUID actorId) {
    UUID tenant = TenantContext.require();
    return new HashSet<>(
        jdbc.sql(
                """
                SELECT grant_value FROM platform.actor_grant
                 WHERE tenant_id = :tenant AND actor_id = :actor AND grant_type = 'SOURCE_SYSTEM'
                """)
            .param("tenant", tenant)
            .param("actor", actorId)
            .query((rs, i) -> rs.getString("grant_value"))
            .list());
  }

  /** The active policy is the tenant's highest version. */
  public ActivePolicy activePolicy() {
    UUID tenant = TenantContext.require();
    Optional<Integer> latest =
        jdbc.sql(
                """
                SELECT version FROM platform.policy_version
                 WHERE tenant_id = :tenant
                 ORDER BY version DESC
                 LIMIT 1
                """)
            .param("tenant", tenant)
            .query(Integer.class)
            .optional();
    if (latest.isEmpty()) {
      return new ActivePolicy(0, List.of());
    }
    int version = latest.get();
    List<PolicyRule> rules =
        jdbc.sql(
                """
                SELECT rule_no, role, action, effect, condition::text AS condition
                  FROM platform.policy_rule
                 WHERE tenant_id = :tenant AND policy_version = :version
                 ORDER BY rule_no
                """)
            .param("tenant", tenant)
            .param("version", version)
            .query(
                (rs, i) ->
                    new PolicyRule(
                        rs.getInt("rule_no"),
                        rs.getString("role"),
                        rs.getString("action"),
                        PolicyRule.Effect.valueOf(rs.getString("effect")),
                        parseCondition(rs.getString("condition"))))
            .list();
    return new ActivePolicy(version, rules);
  }

  @SuppressWarnings("unchecked")
  private PolicyRule.Condition parseCondition(String text) {
    Map<String, Object> m = json.readValue(text, Map.class);
    return new PolicyRule.Condition(
        strings(m.get("basis")),
        strings(m.get("actorType")),
        Boolean.TRUE.equals(m.get("requireSourceGrant")));
  }

  private static Set<String> strings(Object value) {
    if (value == null) {
      return Set.of();
    }
    List<String> out = new ArrayList<>();
    for (Object o : (List<?>) value) {
      out.add(String.valueOf(o));
    }
    return Set.copyOf(out);
  }
}
