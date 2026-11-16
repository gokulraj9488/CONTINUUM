package com.continuum.platform.ai.policy;

import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.ai.AiProperties;
import com.continuum.platform.ai.policy.internal.AiPolicyRepository;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The tenant AI policy (SEC-41): versioned and insert-only. A change is the audited command {@code
 * ai.policy.update}, by a human tenant administrator only; it records the version change and the
 * changed keys, never values. Switching a tenant's provider is a policy change and nothing else (no
 * code change, no restart: P5-AC-05).
 */
@Service
public class AiPolicyService {

  /** One policy version. Version 0 is the built-in default and was never stored. */
  public record PolicyVersion(int version, AiPolicy policy, Instant recordedAt, UUID recordedBy) {}

  private final TenantTransactions transactions;
  private final CommandRunner runner;
  private final AuthorisationService authorisation;
  private final AiPolicyRepository repository;
  private final ModelCatalogue catalogue;
  private final AiProperties properties;
  private final JsonMapper json;
  private final Clock clock;

  public AiPolicyService(
      TenantTransactions transactions,
      CommandRunner runner,
      AuthorisationService authorisation,
      AiPolicyRepository repository,
      ModelCatalogue catalogue,
      AiProperties properties,
      JsonMapper json,
      Clock clock) {
    this.transactions = transactions;
    this.runner = runner;
    this.authorisation = authorisation;
    this.repository = repository;
    this.catalogue = catalogue;
    this.properties = properties;
    this.json = json;
    this.clock = clock;
  }

  /**
   * The current policy of the tenant, for a caller inside a tenant transaction (the AI pipeline).
   */
  public PolicyVersion currentWithinCommand() {
    return repository
        .latest()
        .map(
            r ->
                new PolicyVersion(
                    r.version(),
                    parseStored(json.readTree(r.policyJson())),
                    r.recordedAt(),
                    r.recordedBy()))
        .orElseGet(() -> new PolicyVersion(0, AiPolicy.defaults(), null, null));
  }

  public PolicyVersion get(CommandContext ctx) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.AI_POLICY_READ);
          return currentWithinCommand();
        });
  }

  /**
   * Replaces the policy with {@code document} if {@code expectedVersion} is still current
   * (optimistic concurrency), as a new version.
   */
  public PolicyVersion update(CommandContext ctx, int expectedVersion, JsonNode document) {
    return runner.execute(
        ctx,
        "ai.policy.update",
        scope -> {
          authorisation.require(ctx, Action.AI_POLICY_MANAGE);
          if (ctx.actor().type() != ActorType.HUMAN) {
            throw new ValidationException(
                "AI_POLICY_HUMAN_ONLY", "Only a person can change the AI policy");
          }
          AiPolicy next =
              AiPolicy.parse(
                  document,
                  knownProviders(),
                  catalogue.keys(),
                  properties.freeTextInclusionPermitted());
          repository.lockTenantPolicy();
          PolicyVersion current = currentWithinCommand();
          scope.detail("fromVersion", current.version());
          if (current.version() != expectedVersion) {
            throw new ConflictException(
                "AI_POLICY_VERSION_CONFLICT",
                "The AI policy was changed by someone else; reload it and apply your change again");
          }
          List<String> changed =
              AiPolicy.changedKeys(current.policy().toJson(json), next.toJson(json));
          int version = current.version() + 1;
          Instant now = TimeSupport.now(clock);
          repository.insert(
              version,
              json.writeValueAsString(next.toJson(json)),
              changed,
              ctx.actor().id(),
              now,
              scope.commandId());
          scope.detail("toVersion", version);
          scope.detail("changedKeys", changed);
          scope.detail("enabled", next.enabled());
          return new PolicyVersion(version, next, now, ctx.actor().id());
        });
  }

  /** Providers a policy may name: those that appear in the model catalogue. */
  public Set<String> knownProviders() {
    Set<String> out = new TreeSet<>();
    catalogue.all().forEach(e -> out.add(e.providerId()));
    return out;
  }

  /**
   * A stored policy is re-read leniently on catalogue changes: a route key that a later deployment
   * removed is kept and simply never routes (the router reports it). Free-text options are kept as
   * stored, because the packager enforces the operator switch again when it builds a package.
   */
  private AiPolicy parseStored(JsonNode stored) {
    Set<String> keys = new TreeSet<>(catalogue.keys());
    stored.path("routes").forEach(list -> list.forEach(k -> keys.add(k.asString(""))));
    Set<String> providers = new TreeSet<>(knownProviders());
    stored.path("allowedProviders").forEach(p -> providers.add(p.asString("")));
    return AiPolicy.parse(stored, providers, keys, true);
  }
}
