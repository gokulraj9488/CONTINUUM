package com.continuum.platform.authz;

import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.tenancy.TenantTransactions;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/**
 * FR-A-02: a tenant administrator configures what the tenant's roles may do (V039).
 *
 * <p>A change grants a human role, or a custom role of the tenant's own ({@code custom_<name>}), a
 * permission that some human role holds in the default template, or takes such a permission away.
 * Each change publishes the next version of the tenant's policy: every earlier version stays as it
 * was. Guards: system roles and {@code ai_system} cannot be changed; a granted rule is always ALLOW
 * for people only; DENY rules are never removed; the tenant administrator keeps the permissions
 * that administer policy and members; a reason is required. Separation-of-duty rules (SEC-50 to
 * SEC-52) are checked on every case in code and are not affected by any role's permissions.
 */
@Service
public class TenantPolicyService {

  /** The roles a tenant may change, besides its custom roles. */
  public static final Set<String> HUMAN_ROLES =
      Set.of(
          "tenant_admin",
          "analyst",
          "auditor_readonly",
          "privacy_admin",
          "integration_admin",
          "action_owner",
          "verifier",
          "approver",
          "risk_acceptor");

  public static final Pattern CUSTOM_ROLE = Pattern.compile("^custom_[a-z][a-z0-9_]{2,39}$");

  /** The tenant administrator cannot lose these: they are how policy and members are run. */
  public static final Set<String> LOCKED_FOR_TENANT_ADMIN =
      Set.of(
          "platform.policy.read",
          "platform.policy.manage",
          "platform.actor.read",
          "platform.actor.create",
          "organisation.member.read",
          "organisation.member.manage",
          "audit.read",
          "audit.verify");

  private static final String HUMAN_ONLY = "{\"actorType\":[\"HUMAN\"]}";
  private static final int MAX_CHANGES = 100;

  public record RoleAction(String role, String action) {}

  public record ChangeCommand(String reason, List<RoleAction> grant, List<RoleAction> revoke) {}

  public record RoleView(String role, boolean custom, List<String> allowed, List<String> denied) {}

  public record ChangeView(
      long changeId,
      int policyVersion,
      String role,
      String action,
      String change,
      String reason,
      OffsetDateTime recordedAt,
      UUID recordedBy) {}

  public record PolicyView(
      int version,
      List<RoleView> roles,
      List<String> delegableActions,
      List<String> lockedForTenantAdmin,
      List<ChangeView> changes) {}

  private record Rule(int ruleNo, String role, String action, String effect, String condition) {}

  private final TenantTransactions transactions;
  private final CommandRunner runner;
  private final AuthorisationService authorisation;
  private final JdbcClient jdbc;

  public TenantPolicyService(
      TenantTransactions transactions,
      CommandRunner runner,
      AuthorisationService authorisation,
      JdbcClient jdbc) {
    this.transactions = transactions;
    this.runner = runner;
    this.authorisation = authorisation;
    this.jdbc = jdbc;
  }

  /** True for a well-formed custom role name. */
  public static boolean isCustomRole(String role) {
    return role != null && CUSTOM_ROLE.matcher(role).matches();
  }

  /** The active policy as roles and permissions, what may be handed out, and the change history. */
  public PolicyView view(CommandContext ctx) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.POLICY_READ);
          return currentView();
        });
  }

  /** The custom roles that exist in the tenant's active policy (they hold at least one rule). */
  public Set<String> customRoles() {
    int version = activeVersion();
    return new TreeSet<>(
        jdbc.sql(
                """
                SELECT DISTINCT role FROM platform.policy_rule
                 WHERE tenant_id = :t AND policy_version = :v AND role LIKE 'custom\\_%'
                """)
            .param("t", TenantContext.require())
            .param("v", version)
            .query(String.class)
            .list());
  }

  /** Publishes the next policy version with the requested grants and revocations. */
  public PolicyView change(CommandContext ctx, ChangeCommand cmd) {
    validateShape(cmd);
    return runner.execute(
        ctx,
        "platform.policy.change",
        scope -> {
          authorisation.require(ctx, Action.POLICY_MANAGE);
          if (ctx.actor().type() != ActorType.HUMAN) {
            throw new AuthorisationDeniedException(
                Action.POLICY_MANAGE.code(), "Only a person can change the tenant's policy");
          }
          apply(ctx, scope, cmd);
          return currentView();
        });
  }

  private void validateShape(ChangeCommand cmd) {
    if (cmd == null
        || cmd.reason() == null
        || cmd.reason().isBlank()
        || cmd.reason().length() > 300) {
      throw new ValidationException(
          "REASON_REQUIRED", "A reason of at most 300 characters is required");
    }
    List<RoleAction> grant = cmd.grant() == null ? List.of() : cmd.grant();
    List<RoleAction> revoke = cmd.revoke() == null ? List.of() : cmd.revoke();
    if (grant.isEmpty() && revoke.isEmpty()) {
      throw new ValidationException("NO_CHANGE", "Grant or revoke at least one permission");
    }
    if (grant.size() + revoke.size() > MAX_CHANGES) {
      throw new ValidationException(
          "TOO_MANY_CHANGES", "At most " + MAX_CHANGES + " changes at once");
    }
    Set<String> seen = new TreeSet<>();
    for (RoleAction ra : concat(grant, revoke)) {
      if (ra == null || ra.role() == null || ra.action() == null) {
        throw new ValidationException(
            "ROLE_ACTION_REQUIRED", "Each change needs a role and an action");
      }
      if (!HUMAN_ROLES.contains(ra.role()) && !isCustomRole(ra.role())) {
        throw new ValidationException(
            "ROLE_NOT_CONFIGURABLE",
            "Role '"
                + ra.role()
                + "' cannot be configured: only people's roles and custom roles"
                + " (custom_ followed by 3 to 40 lower-case letters, digits or underscores)");
      }
      if (!seen.add(ra.role() + "|" + ra.action())) {
        throw new ValidationException(
            "DUPLICATE_CHANGE", "Each role and action may appear once in a change");
      }
    }
  }

  private void apply(CommandContext ctx, CommandScope scope, ChangeCommand cmd) {
    List<RoleAction> grant = cmd.grant() == null ? List.of() : cmd.grant();
    List<RoleAction> revoke = cmd.revoke() == null ? List.of() : cmd.revoke();
    UUID tenant = TenantContext.require();
    int from = activeVersion();
    List<Rule> rules = rules(from);
    Set<String> delegable = delegableActions();

    for (RoleAction g : grant) {
      if (!delegable.contains(g.action())) {
        throw new ValidationException(
            "ACTION_NOT_DELEGABLE",
            "'"
                + g.action()
                + "' is not a permission that can be handed out: it belongs to system processes"
                + " or does not exist");
      }
      if (allows(rules, g.role(), g.action())) {
        throw new ConflictException(
            "ALREADY_GRANTED", "Role '" + g.role() + "' already has '" + g.action() + "'");
      }
    }
    for (RoleAction r : revoke) {
      if (r.role().equals("tenant_admin") && LOCKED_FOR_TENANT_ADMIN.contains(r.action())) {
        throw new ConflictException(
            "PERMISSION_LOCKED",
            "The tenant administrator keeps '"
                + r.action()
                + "' so that policy and members can"
                + " still be administered");
      }
      if (!allows(rules, r.role(), r.action())) {
        throw new ConflictException(
            "NOT_GRANTED", "Role '" + r.role() + "' does not have '" + r.action() + "'");
      }
    }

    int to = from + 1;
    jdbc.sql(
            "INSERT INTO platform.policy_version (tenant_id, version, description, created_by)"
                + " VALUES (:t, :v, :d, :by)")
        .param("t", tenant)
        .param("v", to)
        .param("d", ("Tenant change: " + cmd.reason().strip()))
        .param("by", ctx.actor().id())
        .update();
    int ruleNo = 0;
    int max = 0;
    for (Rule rule : rules) {
      max = Math.max(max, rule.ruleNo());
      // A revoked permission drops its ALLOW rules for that role; DENY rules always stay.
      if (rule.effect().equals("ALLOW") && revoked(revoke, rule.role(), rule.action())) {
        continue;
      }
      insertRule(
          tenant, to, rule.ruleNo(), rule.role(), rule.action(), rule.effect(), rule.condition());
      ruleNo++;
    }
    for (RoleAction g : grant) {
      max++;
      insertRule(tenant, to, max, g.role(), g.action(), "ALLOW", HUMAN_ONLY);
      ruleNo++;
    }
    String reason = cmd.reason().strip();
    for (RoleAction g : grant) {
      recordChange(ctx, scope, to, g, "GRANT", reason);
    }
    for (RoleAction r : revoke) {
      recordChange(ctx, scope, to, r, "REVOKE", reason);
    }
    scope.detail("fromVersion", from);
    scope.detail("toVersion", to);
    scope.detail("rules", ruleNo);
    scope.detail("grant", grant.stream().map(g -> g.role() + ":" + g.action()).toList());
    scope.detail("revoke", revoke.stream().map(r -> r.role() + ":" + r.action()).toList());
  }

  private static boolean revoked(List<RoleAction> revoke, String role, String action) {
    for (RoleAction r : revoke) {
      if (r.role().equals(role) && r.action().equals(action)) {
        return true;
      }
    }
    return false;
  }

  private static boolean allows(List<Rule> rules, String role, String action) {
    return rules.stream()
        .anyMatch(
            r -> r.role().equals(role) && r.action().equals(action) && r.effect().equals("ALLOW"));
  }

  private void insertRule(
      UUID tenant,
      int version,
      int ruleNo,
      String role,
      String action,
      String effect,
      String cond) {
    jdbc.sql(
            """
            INSERT INTO platform.policy_rule (tenant_id, policy_version, rule_no, role, action, effect, condition)
            VALUES (:t, :v, :n, :role, :action, :effect, CAST(:cond AS jsonb))
            """)
        .param("t", tenant)
        .param("v", version)
        .param("n", ruleNo)
        .param("role", role)
        .param("action", action)
        .param("effect", effect)
        .param("cond", cond)
        .update();
  }

  private void recordChange(
      CommandContext ctx,
      CommandScope scope,
      int version,
      RoleAction ra,
      String change,
      String reason) {
    jdbc.sql(
            """
            INSERT INTO platform.policy_change
              (policy_version, role, action, change, reason, recorded_by, command_id)
            VALUES (:v, :role, :action, :change, :reason, :by, :cmd)
            """)
        .param("v", version)
        .param("role", ra.role())
        .param("action", ra.action())
        .param("change", change)
        .param("reason", reason)
        .param("by", ctx.actor().id())
        .param("cmd", scope.commandId())
        .update();
  }

  private int activeVersion() {
    return jdbc.sql("SELECT max(version) FROM platform.policy_version WHERE tenant_id = :t")
        .param("t", TenantContext.require())
        .query(Integer.class)
        .optional()
        .orElseThrow(() -> new IllegalStateException("The tenant has no policy"));
  }

  private List<Rule> rules(int version) {
    return jdbc.sql(
            """
            SELECT rule_no, role, action, effect, condition::text AS condition
              FROM platform.policy_rule
             WHERE tenant_id = :t AND policy_version = :v
             ORDER BY rule_no
            """)
        .param("t", TenantContext.require())
        .param("v", version)
        .query(
            (rs, i) ->
                new Rule(
                    rs.getInt("rule_no"),
                    rs.getString("role"),
                    rs.getString("action"),
                    rs.getString("effect"),
                    rs.getString("condition")))
        .list();
  }

  /**
   * Permissions a tenant may hand out: those the default template allows to at least one human
   * role, for people. Actions only system processes hold are not among them.
   */
  private Set<String> delegableActions() {
    List<String> roles = new ArrayList<>(HUMAN_ROLES);
    return new TreeSet<>(
        jdbc.sql(
                """
                SELECT DISTINCT action FROM platform.policy_template_rule
                 WHERE effect = 'ALLOW' AND role IN (:roles)
                   AND NOT (jsonb_exists(condition, 'actorType')
                            AND NOT jsonb_exists(condition -> 'actorType', 'HUMAN'))
                """)
            .param("roles", roles)
            .query(String.class)
            .list());
  }

  private PolicyView currentView() {
    int version = activeVersion();
    Map<String, TreeSet<String>> allowed = new TreeMap<>();
    Map<String, TreeSet<String>> denied = new TreeMap<>();
    for (String role : HUMAN_ROLES) {
      allowed.put(role, new TreeSet<>());
      denied.put(role, new TreeSet<>());
    }
    for (Rule r : rules(version)) {
      if (!HUMAN_ROLES.contains(r.role()) && !isCustomRole(r.role())) {
        continue;
      }
      allowed.computeIfAbsent(r.role(), k -> new TreeSet<>());
      denied.computeIfAbsent(r.role(), k -> new TreeSet<>());
      (r.effect().equals("ALLOW") ? allowed : denied).get(r.role()).add(r.action());
    }
    List<RoleView> roles = new ArrayList<>();
    for (Map.Entry<String, TreeSet<String>> entry : allowed.entrySet()) {
      String role = entry.getKey();
      roles.add(
          new RoleView(
              role,
              isCustomRole(role),
              List.copyOf(entry.getValue()),
              List.copyOf(denied.get(role))));
    }
    List<ChangeView> changes =
        jdbc.sql(
                """
                SELECT change_id, policy_version, role, action, change, reason, recorded_at, recorded_by
                  FROM platform.policy_change WHERE tenant_id = :t ORDER BY change_id DESC LIMIT 200
                """)
            .param("t", TenantContext.require())
            .query(
                (rs, i) ->
                    new ChangeView(
                        rs.getLong(1),
                        rs.getInt(2),
                        rs.getString(3),
                        rs.getString(4),
                        rs.getString(5),
                        rs.getString(6),
                        rs.getObject(7, OffsetDateTime.class),
                        rs.getObject(8, UUID.class)))
            .list();
    return new PolicyView(
        version,
        roles,
        List.copyOf(delegableActions()),
        List.copyOf(new TreeSet<>(LOCKED_FOR_TENANT_ADMIN)),
        changes);
  }

  private static List<RoleAction> concat(List<RoleAction> a, List<RoleAction> b) {
    List<RoleAction> all = new ArrayList<>(a);
    all.addAll(b);
    return all;
  }
}
