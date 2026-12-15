package com.continuum.intelligence.app;

import com.continuum.intelligence.persistence.IntelligenceRepository;
import com.continuum.intelligence.persistence.IntelligenceRepository.DeliveryRow;
import com.continuum.intelligence.persistence.IntelligenceRepository.SubscriptionRow;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.secret.SecretProvider;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Outbound finding webhook subscriptions. A subscription names an allowlisted destination and a
 * reference to a signing secret; the secret itself is never stored or returned. Creating one is an
 * audited command, validated against the same destination policy that is applied again at every
 * delivery.
 */
@Service
public class WebhookService {

  private static final Pattern SECRET_REF = Pattern.compile("^[a-z0-9][a-z0-9_-]{0,63}$");

  public record SubscriptionView(
      UUID subscriptionId,
      String name,
      String url,
      String secretRef,
      String state,
      List<String> events) {
    static SubscriptionView of(SubscriptionRow r) {
      return new SubscriptionView(
          r.subscriptionId(), r.name(), r.url(), r.secretRef(), r.state(), r.eventKinds());
    }
  }

  /** The kinds of change a subscription can receive (FR-X-05). */
  public static final List<String> EVENT_KINDS = List.of("FINDING", "INVESTIGATION");

  public record DeliveryView(
      String deliveryKey, int attempt, String status, Integer httpStatus, String errorClass) {
    static DeliveryView of(DeliveryRow r) {
      return new DeliveryView(
          r.deliveryKey(), r.attempt(), r.status(), r.httpStatus(), r.errorClass());
    }
  }

  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final IntelligenceRepository repository;
  private final WebhookDestinationPolicy policy;
  private final SecretProvider secrets;
  private final Clock clock;

  public WebhookService(
      CommandRunner runner,
      TenantTransactions transactions,
      AuthorisationService authorisation,
      IntelligenceRepository repository,
      WebhookDestinationPolicy policy,
      SecretProvider secrets,
      Clock clock) {
    this.runner = runner;
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.repository = repository;
    this.policy = policy;
    this.secrets = secrets;
    this.clock = clock;
  }

  public SubscriptionView subscribe(CommandContext ctx, String name, String url, String secretRef) {
    return subscribe(ctx, name, url, secretRef, null);
  }

  /**
   * Subscribes a destination to the given kinds of change; none given means finding changes only,
   * as before investigation webhooks existed.
   */
  public SubscriptionView subscribe(
      CommandContext ctx, String name, String url, String secretRef, List<String> events) {
    List<String> kinds =
        events == null || events.isEmpty()
            ? List.of("FINDING")
            : EVENT_KINDS.stream().filter(events::contains).toList();
    return runner.execute(
        ctx,
        "intelligence.webhook.subscribe",
        scope -> {
          authorisation.require(ctx, Action.WEBHOOK_MANAGE);
          if (name == null || name.isBlank() || name.length() > 100) {
            throw new ValidationException("WEBHOOK_NAME_INVALID", "The name is required and short");
          }
          if (secretRef == null || !SECRET_REF.matcher(secretRef).matches()) {
            throw new ValidationException(
                "WEBHOOK_SECRET_REF_INVALID", "The secret reference is invalid");
          }
          if (events != null && (kinds.size() != new java.util.HashSet<>(events).size())) {
            throw new ValidationException(
                "WEBHOOK_EVENTS_INVALID", "events may contain FINDING and INVESTIGATION only");
          }
          policy.validate(url);
          if (secrets.current(secretRef).isEmpty()) {
            throw new ValidationException(
                "WEBHOOK_SECRET_MISSING", "No signing secret is configured for that reference");
          }
          UUID id = UUID.randomUUID();
          var now = TimeSupport.now(clock);
          repository.insertSubscription(
              id, name, url, secretRef, kinds, now, ctx.actor().id(), scope.commandId());
          scope.detail("events", String.join(",", kinds));
          repository.insertSubscriptionState(id, "ACTIVE", now, ctx.actor().id());
          scope.detail("subscriptionId", id);
          return SubscriptionView.of(repository.findSubscription(id).orElseThrow());
        });
  }

  public SubscriptionView disable(CommandContext ctx, UUID id) {
    return runner.execute(
        ctx,
        "intelligence.webhook.disable",
        scope -> {
          authorisation.require(ctx, Action.WEBHOOK_MANAGE);
          SubscriptionRow row =
              repository
                  .findSubscription(id)
                  .orElseThrow(() -> new NotFoundException("Subscription not found"));
          if (row.state().equals("DISABLED")) {
            scope.outcome(AuditOutcome.DUPLICATE);
            return SubscriptionView.of(row);
          }
          repository.insertSubscriptionState(
              id, "DISABLED", TimeSupport.now(clock), ctx.actor().id());
          scope.detail("subscriptionId", id);
          return SubscriptionView.of(repository.findSubscription(id).orElseThrow());
        });
  }

  public List<SubscriptionView> list(CommandContext ctx) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.WEBHOOK_MANAGE);
          return repository.listSubscriptions().stream().map(SubscriptionView::of).toList();
        });
  }

  public List<DeliveryView> deliveries(CommandContext ctx, UUID id, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.WEBHOOK_MANAGE);
          repository
              .findSubscription(id)
              .orElseThrow(() -> new NotFoundException("Subscription not found"));
          return repository.deliveriesOf(id, Math.max(1, Math.min(limit, 200))).stream()
              .map(DeliveryView::of)
              .toList();
        });
  }
}
