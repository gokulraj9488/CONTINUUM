package com.continuum.intelligence.app;

import com.continuum.intelligence.persistence.IntelligenceRepository;
import com.continuum.intelligence.persistence.IntelligenceRepository.SubscriptionRow;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.outbox.OutboxEvent;
import com.continuum.platform.outbox.OutboxHandler;
import com.continuum.platform.outbox.OutboxPublisher;
import com.continuum.platform.secret.SecretProvider;
import com.continuum.platform.secret.SecretVersion;
import com.continuum.platform.time.TimeSupport;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Outbound webhooks for finding changes and, for subscriptions that ask for them, investigation
 * changes (FR-X-05), driven by the outbox.
 *
 * <p>Delivery is idempotent per (subscription, subject, version): a delivered key is never sent
 * twice, and the same key is sent as {@code X-Continuum-Delivery-Id} so a receiver can deduplicate.
 * Every request is signed with HMAC-SHA256 over {@code timestamp + "." + body} using the current
 * version of the subscription's secret, and carries the timestamp so a receiver can bound replays.
 * Failures are retried with exponential backoff through delayed outbox events, up to a maximum
 * number of attempts; every attempt is recorded. The destination is re-validated before every
 * delivery, redirects are never followed, and the response body is never read.
 */
public final class WebhookHandlers {

  private WebhookHandlers() {}

  public static final String TIMESTAMP_HEADER = "X-Continuum-Timestamp";
  public static final String SIGNATURE_HEADER = "X-Continuum-Signature";
  public static final String DELIVERY_HEADER = "X-Continuum-Delivery-Id";
  public static final String ATTEMPT_HEADER = "X-Continuum-Attempt";

  /** HMAC-SHA256 signature over timestamp, a dot, and the body. */
  public static String sign(byte[] secret, long epochSeconds, byte[] body) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret, "HmacSHA256"));
      mac.update((epochSeconds + ".").getBytes(StandardCharsets.US_ASCII));
      return "v1=" + HexFormat.of().formatHex(mac.doFinal(body));
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Fans a finding change out to every active subscription. */
  @Component
  public static class FindingChanged implements OutboxHandler {
    private final IntelligenceRepository repository;
    private final OutboxPublisher outbox;
    private final JsonMapper json;

    public FindingChanged(
        IntelligenceRepository repository, OutboxPublisher outbox, JsonMapper json) {
      this.repository = repository;
      this.outbox = outbox;
      this.json = json;
    }

    @Override
    public String consumer() {
      return "intelligence.webhook-fanout";
    }

    @Override
    public String eventType() {
      return "intelligence.finding.changed";
    }

    @Override
    public String commandType() {
      return "intelligence.webhook.fanout";
    }

    @Override
    public Action requiredAction() {
      return Action.WEBHOOK_DELIVER;
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope) {
      throw new UnsupportedOperationException("needs the command context");
    }

    @Override
    @SuppressWarnings("unchecked")
    public void handle(OutboxEvent event, CommandScope scope, CommandContext ctx) {
      Map<String, Object> payload =
          new LinkedHashMap<>(json.readValue(event.payloadJson(), Map.class));
      payload.put("kind", "FINDING");
      scope.detail("subscriptionsQueued", fanOut(repository, outbox, ctx, payload, "FINDING"));
    }
  }

  /** Queues one delivery per active subscription that receives the given kind of change. */
  static int fanOut(
      IntelligenceRepository repository,
      OutboxPublisher outbox,
      CommandContext ctx,
      Map<String, Object> payload,
      String kind) {
    int queued = 0;
    for (SubscriptionRow s : repository.listSubscriptions()) {
      if (!s.state().equals("ACTIVE") || !s.receives(kind)) {
        continue;
      }
      Map<String, Object> deliver = new LinkedHashMap<>(payload);
      deliver.put("subscriptionId", s.subscriptionId().toString());
      deliver.put("attempt", 1);
      outbox.publish(
          ctx.correlationId(),
          "webhook",
          s.subscriptionId().toString(),
          "intelligence.webhook.deliver",
          s.subscriptionId().toString(),
          deliver,
          null);
      queued++;
    }
    return queued;
  }

  /**
   * Fans an investigation state change out to every active subscription that asked for
   * investigation changes (FR-X-05). The payload holds identifiers and state codes only.
   */
  @Component
  public static class InvestigationChanged implements OutboxHandler {
    private final IntelligenceRepository repository;
    private final OutboxPublisher outbox;
    private final JsonMapper json;

    public InvestigationChanged(
        IntelligenceRepository repository, OutboxPublisher outbox, JsonMapper json) {
      this.repository = repository;
      this.outbox = outbox;
      this.json = json;
    }

    @Override
    public String consumer() {
      return "intelligence.webhook-fanout-investigation";
    }

    @Override
    public String eventType() {
      return "investigation.changed";
    }

    @Override
    public String commandType() {
      return "intelligence.webhook.fanout_investigation";
    }

    @Override
    public Action requiredAction() {
      return Action.WEBHOOK_DELIVER;
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope) {
      throw new UnsupportedOperationException("needs the command context");
    }

    @Override
    @SuppressWarnings("unchecked")
    public void handle(OutboxEvent event, CommandScope scope, CommandContext ctx) {
      Map<String, Object> in = json.readValue(event.payloadJson(), Map.class);
      Map<String, Object> payload = new LinkedHashMap<>();
      for (String f : new String[] {"investigationId", "from", "to", "outcome", "version"}) {
        if (in.get(f) != null) {
          payload.put(f, in.get(f));
        }
      }
      payload.put("kind", "INVESTIGATION");
      scope.detail(
          "subscriptionsQueued", fanOut(repository, outbox, ctx, payload, "INVESTIGATION"));
    }
  }

  /** Sends one signed delivery attempt. */
  @Component
  public static class Deliver implements OutboxHandler {
    private final IntelligenceRepository repository;
    private final WebhookDestinationPolicy policy;
    private final WebhookProperties properties;
    private final SecretProvider secrets;
    private final OutboxPublisher outbox;
    private final JsonMapper json;
    private final Clock clock;
    private final HttpClient client;

    public Deliver(
        IntelligenceRepository repository,
        WebhookDestinationPolicy policy,
        WebhookProperties properties,
        SecretProvider secrets,
        OutboxPublisher outbox,
        JsonMapper json,
        Clock clock) {
      this.repository = repository;
      this.policy = policy;
      this.properties = properties;
      this.secrets = secrets;
      this.outbox = outbox;
      this.json = json;
      this.clock = clock;
      this.client =
          HttpClient.newBuilder()
              .followRedirects(HttpClient.Redirect.NEVER)
              .connectTimeout(properties.timeout())
              .build();
    }

    @Override
    public String consumer() {
      return "intelligence.webhook-deliver";
    }

    @Override
    public String eventType() {
      return "intelligence.webhook.deliver";
    }

    /** Waits on a subscriber's endpoint, so it must never delay deterministic processing. */
    @Override
    public com.continuum.platform.outbox.OutboxLane lane() {
      return com.continuum.platform.outbox.OutboxLane.EXTERNAL;
    }

    @Override
    public String commandType() {
      return "intelligence.webhook.deliver";
    }

    @Override
    public Action requiredAction() {
      return Action.WEBHOOK_DELIVER;
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope) {
      throw new UnsupportedOperationException("needs the command context");
    }

    @Override
    public void handle(OutboxEvent event, CommandScope scope, CommandContext ctx) {
      JsonNode p = json.readTree(event.payloadJson());
      UUID subscriptionId = UUID.fromString(p.get("subscriptionId").asString());
      boolean investigation = "INVESTIGATION".equals(p.path("kind").asString(""));
      String subjectId =
          investigation ? p.get("investigationId").asString() : p.get("findingId").asString();
      long version = p.get("version").asLong();
      int attempt = p.get("attempt").asInt();
      // Finding keys keep their original form, so a delivery recorded earlier is still recognised.
      String key =
          investigation
              ? subscriptionId + ":investigation:" + subjectId + ":" + version
              : subscriptionId + ":" + subjectId + ":" + version;
      scope.detail("deliveryKey", key);
      scope.detail("attempt", attempt);

      Optional<SubscriptionRow> sub = repository.findSubscription(subscriptionId);
      if (sub.isEmpty() || !sub.get().state().equals("ACTIVE")) {
        return;
      }
      var previous = repository.latestDelivery(key);
      if (previous.isPresent() && previous.get().status().equals("DELIVERED")) {
        return; // idempotent: this version was already delivered to this subscription
      }
      Instant now = TimeSupport.now(clock);

      URI uri;
      try {
        uri = policy.validate(sub.get().url());
        policy.checkResolved(uri);
      } catch (ValidationException e) {
        repository.insertDelivery(
            subscriptionId, key, attempt, "BLOCKED", null, "DESTINATION_REJECTED", now);
        scope.detail("status", "BLOCKED");
        return;
      }
      Optional<SecretVersion> secret = secrets.current(sub.get().secretRef());
      if (secret.isEmpty()) {
        repository.insertDelivery(
            subscriptionId, key, attempt, "BLOCKED", null, "SECRET_MISSING", now);
        scope.detail("status", "BLOCKED");
        return;
      }

      byte[] body = investigation ? investigationBody(key, p, now) : body(key, p, now);
      long ts = now.getEpochSecond();
      HttpRequest request =
          HttpRequest.newBuilder(uri)
              .timeout(properties.timeout())
              .header("Content-Type", "application/json")
              .header(TIMESTAMP_HEADER, Long.toString(ts))
              .header(SIGNATURE_HEADER, sign(secret.get().value(), ts, body))
              .header(DELIVERY_HEADER, key)
              .header(ATTEMPT_HEADER, Integer.toString(attempt))
              .POST(HttpRequest.BodyPublishers.ofByteArray(body))
              .build();
      String status;
      Integer http = null;
      String error = null;
      try {
        HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
        http = response.statusCode();
        status = http >= 200 && http < 300 ? "DELIVERED" : "FAILED";
        if (!status.equals("DELIVERED")) {
          error = "HTTP_" + http;
        }
      } catch (IOException e) {
        status = "FAILED";
        error = e.getClass().getSimpleName();
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        status = "FAILED";
        error = "Interrupted";
      }
      repository.insertDelivery(subscriptionId, key, attempt, status, http, error, now);
      scope.detail("status", status);
      if (status.equals("FAILED") && attempt < properties.maxAttempts()) {
        Duration backoff = properties.retryBase().multipliedBy(1L << Math.min(attempt - 1, 10));
        Map<String, Object> retry = new LinkedHashMap<>();
        p.propertyNames().forEach(n -> retry.put(n, scalar(p.get(n))));
        retry.put("attempt", attempt + 1);
        outbox.publish(
            ctx.correlationId(),
            "webhook",
            subscriptionId.toString(),
            "intelligence.webhook.deliver",
            subscriptionId.toString(),
            retry,
            now.plus(backoff));
      }
    }

    private static Object scalar(JsonNode n) {
      return n.isNumber() ? (Object) n.asLong() : n.asString();
    }

    private byte[] investigationBody(String key, JsonNode p, Instant now) {
      Map<String, Object> data = new LinkedHashMap<>();
      for (String f : new String[] {"investigationId", "from", "to", "outcome"}) {
        if (p.has(f)) {
          data.put(f, p.get(f).asString());
        }
      }
      data.put("version", p.get("version").asLong());
      Map<String, Object> envelope = new LinkedHashMap<>();
      envelope.put("specversion", "1.0");
      envelope.put("id", key);
      envelope.put("source", "urn:continuum:investigations");
      envelope.put("type", "com.continuum.investigation.changed");
      envelope.put("time", now.toString());
      envelope.put("datacontenttype", "application/json");
      envelope.put("data", data);
      return json.writeValueAsString(envelope).getBytes(StandardCharsets.UTF_8);
    }

    private byte[] body(String key, JsonNode p, Instant now) {
      Map<String, Object> data = new LinkedHashMap<>();
      for (String f :
          new String[] {
            "findingId", "assessment", "severity", "ruleKey", "findingType", "rootEntityId"
          }) {
        if (p.has(f)) {
          data.put(f, p.get(f).asString());
        }
      }
      data.put("version", p.get("version").asInt());
      Map<String, Object> envelope = new LinkedHashMap<>();
      envelope.put("specversion", "1.0");
      envelope.put("id", key);
      envelope.put("source", "urn:continuum:findings");
      envelope.put("type", "com.continuum.finding.changed");
      envelope.put("time", now.toString());
      envelope.put("datacontenttype", "application/json");
      envelope.put("data", data);
      return json.writeValueAsString(envelope).getBytes(StandardCharsets.UTF_8);
    }
  }
}
