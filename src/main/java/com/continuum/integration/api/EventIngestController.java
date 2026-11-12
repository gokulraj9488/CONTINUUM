package com.continuum.integration.api;

import com.continuum.integration.app.EventIngestionService;
import com.continuum.integration.app.EventIngestionService.Ingress;
import com.continuum.integration.app.EventIngestionService.Receipt;
import com.continuum.integration.config.IntegrationProperties;
import com.continuum.integration.security.WebhookAuthenticator;
import com.continuum.platform.actor.Actor;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.security.ContinuumAuthentication;
import com.continuum.platform.web.CorrelationIdFilter;
import com.continuum.platform.web.Problems;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.util.function.Predicate;
import org.slf4j.MDC;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Event ingestion. Two entry points, two authentication methods:
 *
 * <ul>
 *   <li>{@code POST /api/v1/integration/events}: a connector authenticates with an OAuth2
 *       client-credentials bearer token. Besides signature, issuer, audience and expiry (enforced
 *       for every request), the token must carry the ingest scope and the scope of the source it
 *       sends for, and the actor must be that source's registered actor.
 *   <li>{@code POST /api/v1/integration/webhooks/{tenantSlug}/{sourceKey}}: a signed webhook. No
 *       bearer token; an HMAC signature with a bounded timestamp, verified before anything is
 *       stored.
 * </ul>
 */
@RestController
@RequestMapping(path = "/api/v1/integration", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Integration")
public class EventIngestController {

  private static final String CE_JSON = "application/cloudevents+json";

  private final EventIngestionService ingestion;
  private final WebhookAuthenticator webhooks;
  private final IntegrationProperties properties;

  public EventIngestController(
      EventIngestionService ingestion,
      WebhookAuthenticator webhooks,
      IntegrationProperties properties) {
    this.ingestion = ingestion;
    this.webhooks = webhooks;
    this.properties = properties;
  }

  @PostMapping(
      path = "/events",
      consumes = {MediaType.APPLICATION_JSON_VALUE, CE_JSON})
  @Operation(
      operationId = "ingestEvent",
      requestBody =
          @io.swagger.v3.oas.annotations.parameters.RequestBody(
              description =
                  "A CloudEvents 1.0 structured-mode JSON envelope with CONTINUUM attributes",
              content = {
                @io.swagger.v3.oas.annotations.media.Content(
                    mediaType = "application/json",
                    schema = @io.swagger.v3.oas.annotations.media.Schema(type = "object")),
                @io.swagger.v3.oas.annotations.media.Content(
                    mediaType = "application/cloudevents+json",
                    schema = @io.swagger.v3.oas.annotations.media.Schema(type = "object"))
              }),
      summary = "Accept a canonical event. Requires the ingest scope and the source scope.")
  @ApiResponses({
    @ApiResponse(responseCode = "202", description = "Accepted and durably recorded"),
    @ApiResponse(responseCode = "200", description = "Duplicate of an event already accepted")
  })
  public ResponseEntity<Receipt> ingest(
      CommandContext ctx, Authentication authentication, @RequestBody byte[] body) {
    ContinuumAuthentication auth = (ContinuumAuthentication) authentication;
    Predicate<String> allowed =
        key ->
            auth.hasScope(properties.ingestScope())
                && auth.hasScope(properties.sourceScopePrefix() + key);
    return respond(ingestion.ingest(ctx, body, Ingress.API, allowed));
  }

  @PostMapping(
      path = "/webhooks/{tenantSlug}/{sourceKey}",
      consumes = {MediaType.APPLICATION_JSON_VALUE, CE_JSON})
  @Operation(
      operationId = "receiveSignedWebhook",
      requestBody =
          @io.swagger.v3.oas.annotations.parameters.RequestBody(
              description =
                  "A CloudEvents 1.0 structured-mode JSON envelope with CONTINUUM attributes",
              content = {
                @io.swagger.v3.oas.annotations.media.Content(
                    mediaType = "application/json",
                    schema = @io.swagger.v3.oas.annotations.media.Schema(type = "object")),
                @io.swagger.v3.oas.annotations.media.Content(
                    mediaType = "application/cloudevents+json",
                    schema = @io.swagger.v3.oas.annotations.media.Schema(type = "object"))
              }),
      summary =
          "Accept a canonical event from a signed webhook. Authenticated by HMAC signature and a"
              + " bounded timestamp, not by a bearer token.")
  @ApiResponses({
    @ApiResponse(responseCode = "202", description = "Accepted and durably recorded"),
    @ApiResponse(responseCode = "200", description = "Duplicate of an event already accepted"),
    @ApiResponse(responseCode = "401", description = "Signature, timestamp or target not valid"),
    @ApiResponse(responseCode = "429", description = "Rate limit exceeded")
  })
  public ResponseEntity<?> webhook(
      @PathVariable String tenantSlug,
      @PathVariable String sourceKey,
      @RequestHeader(value = WebhookAuthenticator.TIMESTAMP_HEADER, required = false)
          String timestamp,
      @RequestHeader(value = WebhookAuthenticator.SIGNATURE_HEADER, required = false)
          String signature,
      @RequestBody byte[] body) {
    if (!webhooks.withinRate(tenantSlug, sourceKey)) {
      ProblemDetail p =
          Problems.of(
              HttpStatus.TOO_MANY_REQUESTS,
              "RATE_LIMITED",
              "Too many requests",
              "Rate limit exceeded");
      return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(p);
    }
    var verified = webhooks.authenticate(tenantSlug, sourceKey, timestamp, signature, body);
    if (verified.isEmpty()) {
      ProblemDetail p =
          Problems.of(
              HttpStatus.UNAUTHORIZED,
              "WEBHOOK_UNAUTHENTICATED",
              "Unauthenticated",
              "Not authenticated");
      return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(p);
    }
    var v = verified.get();
    CommandContext ctx =
        new CommandContext(
            v.tenantId(),
            new Actor(v.actorId(), ActorType.SYSTEM, v.actorSubject()),
            MDC.get(CorrelationIdFilter.MDC_KEY));
    return respond(ingestion.ingest(ctx, body, Ingress.WEBHOOK, key -> key.equals(sourceKey)));
  }

  private static ResponseEntity<Receipt> respond(Receipt receipt) {
    return ResponseEntity.status(receipt.duplicate() ? HttpStatus.OK : HttpStatus.ACCEPTED)
        .body(receipt);
  }
}
