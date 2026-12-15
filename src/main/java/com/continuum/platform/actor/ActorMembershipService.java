package com.continuum.platform.actor;

import com.continuum.platform.actor.internal.ActorRepository;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.authz.TenantPolicyService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * The tenant side of organisation membership (V026): the actor that represents a member, the policy
 * roles of their product role, and suspension. Grants are append-only rows; a removal is a REVOKE
 * event and a suspension a status event, so history is never rewritten. Every change is an audited
 * command in the tenant's hash-chained log.
 */
@Service
public class ActorMembershipService {

  public static final String SYSTEM_SUBJECT = "system:continuum";

  private static final Set<String> HUMAN_ROLES =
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

  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final ActorRepository repository;
  private final TenantPolicyService policies;

  public ActorMembershipService(
      CommandRunner runner,
      TenantTransactions transactions,
      AuthorisationService authorisation,
      ActorRepository repository,
      TenantPolicyService policies) {
    this.policies = policies;
    this.runner = runner;
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.repository = repository;
  }

  /** The tenant's internal system actor, for changes no member performs (joining by invitation). */
  public CommandContext systemContext(UUID tenantId, String correlationId) {
    Actor system =
        transactions
            .executeReadOnly(tenantId, () -> repository.findBySubject(SYSTEM_SUBJECT))
            .orElseThrow(() -> new IllegalStateException("The tenant has no system actor"));
    return new CommandContext(tenantId, system, correlationId);
  }

  public Actor actor(UUID tenantId, String subject) {
    return findActor(tenantId, subject)
        .orElseThrow(() -> new IllegalStateException("No actor " + subject));
  }

  public Optional<Actor> findActor(UUID tenantId, String subject) {
    return transactions.executeReadOnly(tenantId, () -> repository.findBySubject(subject));
  }

  /**
   * A new member joins (an accepted invitation). Runs as the system actor: the authorisation was
   * the inviting administrator's, checked when the invitation was made.
   */
  public UUID join(CommandContext system, String subject, String displayName, Set<String> roles) {
    requireSystem(system);
    validate(roles);
    return runner.execute(
        system,
        "organisation.member.join",
        scope -> {
          var existing = repository.findBySubject(subject);
          UUID id = existing.map(Actor::id).orElseGet(UUID::randomUUID);
          if (existing.isEmpty()) {
            repository.insertActor(id, ActorType.HUMAN, subject, displayName, system.actor().id());
          } else if (repository.isSuspended(id)) {
            repository.insertStatusEvent(id, "ACTIVE", "rejoined", system.actor().id());
          }
          applyRoles(id, roles, system.actor().id(), "joined");
          scope.detail("actorId", id);
          scope.detail("roles", new TreeSet<>(roles));
          return id;
        });
  }

  /**
   * Changes a member's built-in roles to exactly the given set (a product-role change). The
   * member's custom roles (FR-A-02) are kept; they change only through {@link #setCustomRoles}.
   */
  public void setRoles(CommandContext ctx, UUID actorId, Set<String> roles, String reason) {
    validate(roles);
    runner.execute(
        ctx,
        "organisation.member.role.change",
        scope -> {
          authorisation.require(ctx, Action.MEMBER_MANAGE);
          scope.detail("actorId", actorId);
          scope.detail("roles", new TreeSet<>(roles));
          Set<String> target = new TreeSet<>(roles);
          repository.effectiveRoles(actorId).stream()
              .filter(TenantPolicyService::isCustomRole)
              .forEach(target::add);
          applyRoles(actorId, target, ctx.actor().id(), reason);
          return null;
        });
  }

  /**
   * FR-A-02: sets a person's custom roles to exactly the given set, keeping their built-in roles.
   * Each custom role must exist in the tenant's active policy; system actors cannot hold one.
   */
  public Set<String> setCustomRoles(
      CommandContext ctx, UUID actorId, Set<String> customRoles, String reason) {
    if (reason == null || reason.isBlank() || reason.length() > 300) {
      throw new ValidationException(
          "REASON_REQUIRED", "A reason of at most 300 characters is required");
    }
    for (String role : customRoles) {
      if (!TenantPolicyService.isCustomRole(role)) {
        throw new ValidationException("ROLE_NOT_CUSTOM", "'" + role + "' is not a custom role");
      }
    }
    return runner.execute(
        ctx,
        "organisation.member.custom_roles.change",
        scope -> {
          authorisation.require(ctx, Action.MEMBER_MANAGE);
          scope.detail("actorId", actorId);
          scope.detail("customRoles", new TreeSet<>(customRoles));
          Actor target =
              repository
                  .findById(actorId)
                  .orElseThrow(() -> new NotFoundException("Member not found"));
          if (target.type() != ActorType.HUMAN) {
            throw new ValidationException(
                "ROLE_NOT_ALLOWED", "A custom role can be held by a person only");
          }
          Set<String> existing = policies.customRoles();
          for (String role : customRoles) {
            if (!existing.contains(role)) {
              throw new ValidationException(
                  "CUSTOM_ROLE_UNKNOWN",
                  "'" + role + "' has no permissions in the tenant's policy; define it first");
            }
          }
          Set<String> wanted = new TreeSet<>(customRoles);
          repository.effectiveRoles(actorId).stream()
              .filter(r -> !TenantPolicyService.isCustomRole(r))
              .forEach(wanted::add);
          applyRoles(actorId, wanted, ctx.actor().id(), reason.strip());
          return repository.effectiveRoles(actorId);
        });
  }

  /** Suspends (true) or reactivates (false) a member; a suspended actor's tokens are refused. */
  public void setSuspended(CommandContext ctx, UUID actorId, boolean suspended, String reason) {
    runner.execute(
        ctx,
        suspended ? "organisation.member.suspend" : "organisation.member.reactivate",
        scope -> {
          authorisation.require(ctx, Action.MEMBER_MANAGE);
          scope.detail("actorId", actorId);
          if (repository.isSuspended(actorId) != suspended) {
            repository.insertStatusEvent(
                actorId, suspended ? "SUSPENDED" : "ACTIVE", reason, ctx.actor().id());
          }
          return null;
        });
  }

  /** Removal: every role revoked and the actor suspended. The actor and its history remain. */
  public void remove(CommandContext ctx, UUID actorId, String reason) {
    runner.execute(
        ctx,
        "organisation.member.remove",
        scope -> {
          authorisation.require(ctx, Action.MEMBER_MANAGE);
          scope.detail("actorId", actorId);
          applyRoles(actorId, Set.of(), ctx.actor().id(), reason);
          if (!repository.isSuspended(actorId)) {
            repository.insertStatusEvent(actorId, "SUSPENDED", reason, ctx.actor().id());
          }
          return null;
        });
  }

  public Set<String> effectiveRoles(UUID tenantId, UUID actorId) {
    return transactions.executeReadOnly(tenantId, () -> repository.effectiveRoles(actorId));
  }

  public boolean suspended(UUID tenantId, UUID actorId) {
    return transactions.executeReadOnly(tenantId, () -> repository.isSuspended(actorId));
  }

  /** Must run inside a tenant transaction. */
  private void applyRoles(UUID actorId, Set<String> target, UUID by, String reason) {
    Set<String> granted = repository.grantedRoles(actorId);
    Set<String> effective = repository.effectiveRoles(actorId);
    for (String role : new TreeSet<>(target)) {
      if (!granted.contains(role)) {
        repository.insertRole(actorId, role, by);
      } else if (!effective.contains(role)) {
        repository.insertRoleEvent(actorId, role, "GRANT", reason, by);
      }
    }
    for (String role : effective) {
      if (!target.contains(role)) {
        repository.insertRoleEvent(actorId, role, "REVOKE", reason, by);
      }
    }
  }

  private static void validate(Set<String> roles) {
    for (String r : roles) {
      if (!HUMAN_ROLES.contains(r)) {
        throw new ValidationException("ROLE_NOT_ALLOWED", "Role '" + r + "' cannot be granted");
      }
    }
  }

  private static void requireSystem(CommandContext ctx) {
    if (ctx.actor().type() != ActorType.SYSTEM || !SYSTEM_SUBJECT.equals(ctx.actor().subject())) {
      throw new IllegalStateException("join runs as the tenant's system actor only");
    }
  }
}
