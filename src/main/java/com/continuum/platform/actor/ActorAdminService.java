package com.continuum.platform.actor;

import com.continuum.platform.actor.internal.ActorRepository;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Registers actors in a tenant. Actors are append-only in Phase 2: there is no update or
 * deactivation (deactivation is controlled by the identity provider that issues tokens), and the
 * internal {@code platform_system} role can never be granted through this service.
 */
@Service
public class ActorAdminService {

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
  private static final Set<String> SYSTEM_ROLES =
      Set.of("source_system", "derivation_engine", "inference_engine");
  private static final Pattern SOURCE_KEY = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,62}$");

  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final ActorRepository repository;

  public ActorAdminService(
      CommandRunner runner,
      TenantTransactions transactions,
      AuthorisationService authorisation,
      ActorRepository repository) {
    this.runner = runner;
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.repository = repository;
  }

  public record CreateActor(
      ActorType type,
      String subject,
      String displayName,
      List<String> roles,
      List<String> sourceSystemGrants) {}

  public ActorView create(CommandContext ctx, CreateActor cmd) {
    return runner.execute(
        ctx,
        "platform.actor.create",
        scope -> {
          authorisation.require(ctx, Action.ACTOR_CREATE);
          validate(cmd);
          scope.detail("actorType", cmd.type());
          scope.detail("roles", new TreeSet<>(cmd.roles()));
          if (repository.subjectExists(cmd.subject())) {
            throw new ConflictException(
                "ACTOR_EXISTS", "An actor with this subject already exists");
          }
          UUID id = UUID.randomUUID();
          scope.detail("actorId", id);
          repository.insertActor(
              id, cmd.type(), cmd.subject(), cmd.displayName(), ctx.actor().id());
          for (String role : new TreeSet<>(cmd.roles())) {
            repository.insertRole(id, role, ctx.actor().id());
          }
          for (String grant : new TreeSet<>(cmd.sourceSystemGrants())) {
            repository.insertSourceGrant(id, grant, ctx.actor().id());
          }
          return new ActorView(
              id,
              cmd.type(),
              cmd.subject(),
              cmd.displayName(),
              new TreeSet<>(cmd.roles()).stream().toList(),
              new TreeSet<>(cmd.sourceSystemGrants()).stream().toList());
        });
  }

  public List<ActorView> list(CommandContext ctx, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ACTOR_READ);
          return repository.list(Math.min(Math.max(limit, 1), 500));
        });
  }

  private static void validate(CreateActor c) {
    if (c.type() == null) {
      throw new ValidationException("ACTOR_TYPE_REQUIRED", "Actor type is required");
    }
    if (c.subject() == null || c.subject().isBlank() || c.subject().length() > 255) {
      throw new ValidationException("ACTOR_SUBJECT_INVALID", "Subject must be 1 to 255 characters");
    }
    if (c.subject().startsWith("system:")) {
      throw new ValidationException(
          "ACTOR_SUBJECT_RESERVED",
          "Subjects beginning with 'system:' are reserved for internal processes");
    }
    if (c.displayName() == null || c.displayName().isBlank() || c.displayName().length() > 200) {
      throw new ValidationException(
          "ACTOR_NAME_INVALID", "Display name must be 1 to 200 characters");
    }
    Set<String> allowed = c.type() == ActorType.HUMAN ? HUMAN_ROLES : SYSTEM_ROLES;
    for (String role : c.roles()) {
      if (!allowed.contains(role)) {
        throw new ValidationException(
            "ROLE_NOT_ALLOWED",
            "Role '" + role + "' cannot be granted to a " + c.type() + " actor");
      }
    }
    if (c.type() == ActorType.HUMAN && !c.sourceSystemGrants().isEmpty()) {
      throw new ValidationException(
          "GRANT_NOT_ALLOWED", "Source system grants are only for SYSTEM actors");
    }
    if (!c.sourceSystemGrants().isEmpty() && !c.roles().contains("source_system")) {
      throw new ValidationException(
          "GRANT_REQUIRES_ROLE", "Source system grants require the source_system role");
    }
    for (String grant : c.sourceSystemGrants()) {
      if (!SOURCE_KEY.matcher(grant).matches()) {
        throw new ValidationException("GRANT_INVALID", "Invalid source system key");
      }
    }
  }
}
