package com.continuum.intelligence;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.intelligence.app.RuleService;
import com.continuum.intelligence.app.WebhookHandlers;
import com.continuum.platform.actor.CommandContext;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi;
import com.continuum.testsupport.TestApi.Response;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * Outbound finding webhooks against a real local HTTP listener: signatures, headers, idempotency,
 * retry with backoff, redirects, destination policy and SSRF protection.
 */
class WebhookDeliveryIT extends IntegrationFlowTest {

  private static final Instant START = Instant.parse("2026-03-01T09:00:00Z");
  private static final Instant END = Instant.parse("2026-03-10T17:00:00Z");

  @DynamicPropertySource
  static void webhookPolicy(DynamicPropertyRegistry r) {
    r.add("continuum.webhooks.allowed-hosts", () -> "hooks.example.test,localhost");
    r.add("continuum.webhooks.insecure-hosts", () -> "127.0.0.1");
    r.add("continuum.webhooks.max-attempts", () -> "3");
    r.add("continuum.webhooks.retry-base", () -> "PT2S");
    r.add("continuum.webhooks.timeout", () -> "PT3S");
  }

  record Received(Map<String, String> headers, String body) {}

  @Autowired RuleService rules;
  @Autowired com.continuum.investigation.app.InvestigationService investigations;

  private HttpServer server;
  private final List<Received> received = new CopyOnWriteArrayList<>();
  private final AtomicInteger respondWith = new AtomicInteger(200);
  private final AtomicInteger failuresLeft = new AtomicInteger(0);
  private String url;

  @BeforeEach
  void startReceiver() throws IOException {
    server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
    server.createContext(
        "/hook",
        exchange -> {
          byte[] body = exchange.getRequestBody().readAllBytes();
          Map<String, String> headers = new java.util.HashMap<>();
          exchange.getRequestHeaders().forEach((k, v) -> headers.put(k.toLowerCase(), v.get(0)));
          received.add(new Received(headers, new String(body, StandardCharsets.UTF_8)));
          int status =
              failuresLeft.getAndUpdate(n -> Math.max(0, n - 1)) > 0 ? 500 : respondWith.get();
          if (status == 302) {
            exchange.getResponseHeaders().add("Location", "http://127.0.0.1:1/elsewhere");
          }
          exchange.sendResponseHeaders(status, -1);
          exchange.close();
        });
    server.start();
    url = "http://127.0.0.1:" + server.getAddress().getPort() + "/hook";
    // Every test runs on simulated time: a failed delivery's retry (retry-base 2 s) must become due
    // only when a test advances the clock, never because a slow runner let real time pass.
    clock.set(Instant.now());
  }

  @AfterEach
  void stopReceiver() {
    server.stop(0);
    clock.useSystemTime();
  }

  private TenantFixture tenant;
  private String token;
  private byte[] secret;
  private String subscriptionId;

  private void seed(String secretRef) {
    seed(secretRef, null);
  }

  private void seed(String secretRef, List<String> events) {
    tenant = newTenant();
    CommandContext admin = admin(tenant);
    rules.installBuiltIns(admin);
    token = tenant.tokenFor(tenant.adminSubject());
    secret = secrets.randomKey();
    secrets.put(secretRef, 1, secret);
    Response r =
        new TestApi(port)
            .post(
                token,
                "/api/v1/intelligence/webhooks",
                events == null
                    ? Map.of("name", "siem", "url", url, "secretRef", secretRef)
                    : Map.of("name", "siem", "url", url, "secretRef", secretRef, "events", events));
    assertThat(r.status()).as(r.body()).isEqualTo(201);
    subscriptionId = JSON.readTree(r.body()).get("subscriptionId").asString();
  }

  private void produceFinding() {
    Src hris = registerSource(tenant, "hris", "HRIS");
    Src idp = registerSource(tenant, "idp", "IDP");
    send(
        hris,
        envelope(
            hris,
            "person.employment.started",
            "s",
            START,
            of("personRef", "E1", "effectiveAt", START.toString())));
    send(
        idp,
        envelope(
            idp,
            "identity.account.created",
            "a",
            START,
            of(
                "accountRef",
                "acct-1",
                "accountIdentifier",
                "x",
                "effectiveAt",
                START.toString(),
                "enabled",
                true,
                "employeeId",
                "E1")));
    send(
        hris,
        envelope(
            hris,
            "person.employment.terminated",
            "t",
            END,
            of("personRef", "E1", "effectiveAt", END.toString())));
    drain();
  }

  private JsonNode deliveries() {
    return JSON.readTree(
        new TestApi(port)
            .get(token, "/api/v1/intelligence/webhooks/" + subscriptionId + "/deliveries")
            .body());
  }

  @Test
  void aFindingIsDeliveredOnceWithAValidSignatureAndIdempotencyKey() {
    seed("outbound-siem");
    produceFinding();
    assertThat(received).hasSize(1);
    Received r = received.get(0);
    JsonNode body = JSON.readTree(r.body());
    assertThat(body.get("type").asString()).isEqualTo("com.continuum.finding.changed");
    assertThat(body.get("data").get("ruleKey").asString()).isEqualTo("R-ACCESS-001");
    assertThat(body.get("data").get("assessment").asString()).isEqualTo("OPEN_ASSESSED");
    assertThat(r.body())
        .as("no personal data and no tenant identifier")
        .doesNotContain("E1")
        .doesNotContain(tenant.id().toString());

    long ts = Long.parseLong(r.headers().get("x-continuum-timestamp"));
    assertThat(r.headers().get("x-continuum-signature"))
        .isEqualTo(WebhookHandlers.sign(secret, ts, r.body().getBytes(StandardCharsets.UTF_8)));
    assertThat(Math.abs(ts - clock.instant().getEpochSecond())).isLessThan(60);
    assertThat(r.headers().get("x-continuum-delivery-id"))
        .isEqualTo(subscriptionId + ":" + body.get("data").get("findingId").asString() + ":1");
    assertThat(deliveries().get(0).get("status").asString()).isEqualTo("DELIVERED");

    // A wrong secret does not verify: the signature really is bound to the secret.
    assertThat(
            WebhookHandlers.sign(
                secrets.randomKey(), ts, r.body().getBytes(StandardCharsets.UTF_8)))
        .isNotEqualTo(r.headers().get("x-continuum-signature"));

    // Nothing more is sent for the same version, however often the pipeline runs.
    drain();
    worker.pollOnce();
    assertThat(received).hasSize(1);
  }

  @Test
  void aFailingReceiverIsRetriedWithBackoffAndEveryAttemptIsRecorded() {
    seed("outbound-retry");
    failuresLeft.set(2);
    produceFinding();
    assertThat(received).as("first attempt").hasSize(1);
    assertThat(deliveries().get(0).get("status").asString()).isEqualTo("FAILED");

    drain();
    assertThat(received).as("the retry is not due yet (backoff)").hasSize(1);
    clock.advance(Duration.ofMillis(1_900));
    drain();
    assertThat(received).as("still not due just before the 2 s backoff ends").hasSize(1);
    clock.advance(Duration.ofSeconds(3));
    drain();
    assertThat(received).as("second attempt after the first backoff").hasSize(2);
    clock.advance(Duration.ofSeconds(5));
    drain();
    assertThat(received).as("third attempt succeeds").hasSize(3);

    JsonNode d = deliveries();
    assertThat(d).hasSize(3);
    assertThat(d.get(0).get("status").asString()).isEqualTo("DELIVERED");
    assertThat(d.get(1).get("status").asString()).isEqualTo("FAILED");
    assertThat(d.get(0).get("attempt").asInt()).isEqualTo(3);
    assertThat(received.get(2).headers().get("x-continuum-attempt")).isEqualTo("3");
    assertThat(received.get(0).headers().get("x-continuum-delivery-id"))
        .as("retries carry the same idempotency key")
        .isEqualTo(received.get(2).headers().get("x-continuum-delivery-id"));
  }

  @Test
  void aReceiverThatNeverSucceedsIsGivenUpOnAfterTheMaximumAttempts() {
    seed("outbound-giveup");
    respondWith.set(503);
    produceFinding();
    for (int i = 0; i < 6; i++) {
      clock.advance(Duration.ofSeconds(10));
      drain();
    }
    assertThat(received).hasSize(3);
    JsonNode d = deliveries();
    assertThat(d).hasSize(3);
    assertThat(d.get(0).get("status").asString()).isEqualTo("FAILED");
    assertThat(d.get(0).get("errorClass").asString()).isEqualTo("HTTP_503");
  }

  @Test
  void redirectsAreNeverFollowed() {
    seed("outbound-redirect");
    respondWith.set(302);
    failuresLeft.set(0);
    produceFinding();
    assertThat(received).hasSize(1);
    assertThat(deliveries().get(0).get("status").asString()).isEqualTo("FAILED");
    assertThat(deliveries().get(0).get("httpStatus").asInt()).isEqualTo(302);
  }

  /**
   * FR-X-05: a subscription that asks for investigation changes receives every state change of an
   * investigation, signed and idempotent, with identifiers and state codes only; a subscription
   * that did not ask (the default) receives finding changes only.
   */
  @Test
  void investigationChangesReachOnlySubscriptionsThatAskedForThem() {
    seed("outbound-grc", List.of("FINDING", "INVESTIGATION"));
    Response other =
        new TestApi(port)
            .post(
                token,
                "/api/v1/intelligence/webhooks",
                Map.of(
                    "name", "findings-only", "url", url + "/other", "secretRef", "outbound-grc"));
    assertThat(JSON.readTree(other.body()).get("events").toString()).isEqualTo("[\"FINDING\"]");
    assertThat(
            new TestApi(port)
                .post(
                    token,
                    "/api/v1/intelligence/webhooks",
                    Map.of(
                        "name",
                        "bad",
                        "url",
                        url,
                        "secretRef",
                        "outbound-grc",
                        "events",
                        List.of("EVERYTHING")))
                .status())
        .isEqualTo(400);
    produceFinding();
    String findingId =
        received.stream()
            .map(r -> JSON.readTree(r.body()))
            .filter(b -> b.get("type").asString().equals("com.continuum.finding.changed"))
            .findFirst()
            .orElseThrow()
            .get("data")
            .get("findingId")
            .asString();
    received.clear();

    CommandContext lead = humanWithRole(tenant, "lead-1", "analyst");
    var inv =
        investigations.create(
            lead,
            new com.continuum.investigation.app.InvestigationService.CreateCommand(
                java.util.UUID.fromString(findingId),
                null,
                lead.actor().id(),
                null,
                "Leaver kept access",
                null));
    drain();
    worker.pollOnce();
    List<Received> toGrc =
        received.stream().filter(r -> r.headers().get("x-continuum-delivery-id") != null).toList();
    assertThat(toGrc).as("only the subscription that asked for investigation changes").hasSize(1);
    Received r = toGrc.get(0);
    JsonNode body = JSON.readTree(r.body());
    assertThat(body.get("type").asString()).isEqualTo("com.continuum.investigation.changed");
    assertThat(body.get("source").asString()).isEqualTo("urn:continuum:investigations");
    assertThat(body.get("data").get("investigationId").asString())
        .isEqualTo(inv.investigationId().toString());
    assertThat(body.get("data").get("from").asString()).isEqualTo("PROPOSED");
    assertThat(body.get("data").get("to").asString()).isEqualTo("OPEN");
    assertThat(r.body())
        .as("identifiers and codes only: no title, no reason, no tenant")
        .doesNotContain("Leaver kept access")
        .doesNotContain("owner assigned")
        .doesNotContain(tenant.id().toString());
    long ts = Long.parseLong(r.headers().get("x-continuum-timestamp"));
    assertThat(r.headers().get("x-continuum-signature"))
        .isEqualTo(WebhookHandlers.sign(secret, ts, r.body().getBytes(StandardCharsets.UTF_8)));
    assertThat(r.headers().get("x-continuum-delivery-id"))
        .startsWith(subscriptionId + ":investigation:" + inv.investigationId() + ":");

    // Idempotent: running the pipeline again sends nothing more.
    drain();
    worker.pollOnce();
    assertThat(received).hasSize(1);
  }

  @Test
  void aDisabledSubscriptionReceivesNothing() {
    seed("outbound-off");
    assertThat(
            new TestApi(port)
                .post(token, "/api/v1/intelligence/webhooks/" + subscriptionId + "/disable", null)
                .status())
        .isEqualTo(200);
    produceFinding();
    assertThat(received).isEmpty();
  }

  @Test
  void anAllowlistedHostThatResolvesToALoopbackAddressIsBlockedAtDeliveryTime() {
    tenant = newTenant();
    rules.installBuiltIns(admin(tenant));
    token = tenant.tokenFor(tenant.adminSubject());
    secrets.put("outbound-ssrf", 1, secrets.randomKey());
    Response r =
        new TestApi(port)
            .post(
                token,
                "/api/v1/intelligence/webhooks",
                Map.of(
                    "name",
                    "internal",
                    "url",
                    "https://localhost:8443/hook",
                    "secretRef",
                    "outbound-ssrf"));
    assertThat(r.status())
        .as("localhost is on the allowlist, so the static check passes")
        .isEqualTo(201);
    subscriptionId = JSON.readTree(r.body()).get("subscriptionId").asString();
    produceFinding();
    assertThat(received).isEmpty();
    JsonNode d = deliveries();
    assertThat(d.get(0).get("status").asString()).isEqualTo("BLOCKED");
    assertThat(d.get(0).get("errorClass").asString()).isEqualTo("DESTINATION_REJECTED");
  }

  @Test
  void subscriptionsToForbiddenDestinationsAreRefused() {
    tenant = newTenant();
    token = tenant.tokenFor(tenant.adminSubject());
    secrets.put("outbound-ok", 1, secrets.randomKey());
    TestApi api = new TestApi(port);
    Map<String, String> bad =
        new java.util.LinkedHashMap<>(
            Map.of(
                "http://hooks.example.test/x", "plain HTTP to a non-insecure host",
                "https://evil.example.test/x", "host not on the allowlist",
                "https://169.254.169.254/latest/meta-data", "cloud metadata address",
                "https://10.0.0.5/x", "private IP literal",
                "https://user:pw@hooks.example.test/x", "credentials in the URL",
                "https://hooks.example.test:9999/x", "unusual port",
                "ftp://hooks.example.test/x", "wrong scheme",
                "not a url", "not a URL",
                "https://hooks.example.test#frag", "fragment"));
    bad.forEach(
        (u, why) -> {
          Response r =
              api.post(
                  token,
                  "/api/v1/intelligence/webhooks",
                  Map.of("name", "n", "url", u, "secretRef", "outbound-ok"));
          assertThat(r.status()).as(why).isEqualTo(400);
          assertThat(JSON.readTree(r.body()).get("code").asString())
              .as(why)
              .isEqualTo("WEBHOOK_DESTINATION_REJECTED");
        });
    assertThat(
            api.post(
                    token,
                    "/api/v1/intelligence/webhooks",
                    Map.of(
                        "name",
                        "n",
                        "url",
                        "https://hooks.example.test/x",
                        "secretRef",
                        "no-such-secret"))
                .status())
        .as("a subscription needs a configured signing secret")
        .isEqualTo(400);
    assertThat(
            api.post(
                    token,
                    "/api/v1/intelligence/webhooks",
                    Map.of(
                        "name",
                        "n",
                        "url",
                        "https://hooks.example.test/x",
                        "secretRef",
                        "outbound-ok"))
                .status())
        .as("a legitimate destination is accepted")
        .isEqualTo(201);
    assertThat(api.get(token, "/api/v1/intelligence/webhooks").list()).hasSize(1);
  }

  @Test
  void onlyAuthorisedHumansManageSubscriptionsAndRotatedSecretsAreUsedForTheNextDelivery() {
    seed("outbound-rotate");
    humanWithRole(tenant, "an-hook", "analyst");
    assertThat(
            new TestApi(port)
                .get(tenant.tokenFor("an-hook"), "/api/v1/intelligence/webhooks")
                .status())
        .isEqualTo(403);
    byte[] v2 = secrets.randomKey();
    secrets.put("outbound-rotate", 2, v2);
    produceFinding();
    Received r = received.get(0);
    long ts = Long.parseLong(r.headers().get("x-continuum-timestamp"));
    assertThat(r.headers().get("x-continuum-signature"))
        .as("the newest secret version signs")
        .isEqualTo(WebhookHandlers.sign(v2, ts, r.body().getBytes(StandardCharsets.UTF_8)));
  }
}
