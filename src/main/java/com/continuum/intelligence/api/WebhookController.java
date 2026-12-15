package com.continuum.intelligence.api;

import com.continuum.intelligence.app.WebhookService;
import com.continuum.intelligence.app.WebhookService.DeliveryView;
import com.continuum.intelligence.app.WebhookService.SubscriptionView;
import com.continuum.platform.actor.CommandContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * Outbound webhook subscriptions for finding and investigation changes (FR-X-05). Destinations must
 * be on the configured allowlist.
 */
@RestController
@RequestMapping(path = "/api/v1/intelligence/webhooks", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Intelligence")
public class WebhookController {

  /** {@code events}: FINDING and/or INVESTIGATION; omitted means finding changes only. */
  public record SubscribeRequest(
      @NotBlank String name,
      @NotBlank String url,
      @NotBlank String secretRef,
      @Size(max = 2) List<String> events) {}

  private final WebhookService webhooks;

  public WebhookController(WebhookService webhooks) {
    this.webhooks = webhooks;
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(
      operationId = "createWebhookSubscription",
      summary =
          "Subscribe an allowlisted HTTPS destination to finding changes, investigation changes or both. The signing secret is referenced, never supplied.")
  public SubscriptionView subscribe(CommandContext ctx, @Valid @RequestBody SubscribeRequest r) {
    return webhooks.subscribe(ctx, r.name(), r.url(), r.secretRef(), r.events());
  }

  @GetMapping
  @Operation(operationId = "listWebhookSubscriptions", summary = "List webhook subscriptions")
  public List<SubscriptionView> list(CommandContext ctx) {
    return webhooks.list(ctx);
  }

  @PostMapping("/{subscriptionId}/disable")
  @Operation(
      operationId = "disableWebhookSubscription",
      summary = "Stop deliveries to a subscription")
  public SubscriptionView disable(CommandContext ctx, @PathVariable UUID subscriptionId) {
    return webhooks.disable(ctx, subscriptionId);
  }

  @GetMapping("/{subscriptionId}/deliveries")
  @Operation(
      operationId = "listWebhookDeliveries",
      summary = "Recent delivery attempts and their status")
  public List<DeliveryView> deliveries(
      CommandContext ctx,
      @PathVariable UUID subscriptionId,
      @RequestParam(defaultValue = "50") int limit) {
    return webhooks.deliveries(ctx, subscriptionId, limit);
  }
}
