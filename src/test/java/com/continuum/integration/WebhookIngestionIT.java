package com.continuum.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.integration.security.WebhookAuthenticator;
import com.continuum.testsupport.IntegrationFlowTest;
import com.continuum.testsupport.TenantFixture;
import com.continuum.testsupport.TestApi;
import com.continuum.testsupport.TestApi.Response;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Signed inbound webhooks (SEC-23): HMAC verification, bounded timestamps, replay, rotation, rate
 * limiting, and refusal of a bearer token as a substitute for the signature. Unauthenticated
 * requests are refused before anything is persisted.
 */
class WebhookIngestionIT extends IntegrationFlowTest {

  private static final Instant T = Instant.parse("2026-03-01T09:00:00Z");

  private String path(TenantFixture t, String key) {
    return "/api/v1/integration/webhooks/" + t.slug() + "/" + key;
  }

  private Response post(
      TenantFixture t, String key, String body, long timestamp, String signature) {
    return new TestApi(port)
        .postWithHeaders(
            null,
            path(t, key),
            body,
            WebhookAuthenticator.TIMESTAMP_HEADER,
            Long.toString(timestamp),
            WebhookAuthenticator.SIGNATURE_HEADER,
            signature);
  }

  private String body(Src s, String id, String ref) {
    return envelope(
        s,
        "person.employment.started",
        id,
        T,
        of("personRef", ref, "effectiveAt", T.toString(), "displayName", "Webhook " + ref));
  }

  private String sign(byte[] secret, long ts, String body) {
    return WebhookAuthenticator.sign(secret, ts, body.getBytes(StandardCharsets.UTF_8));
  }

  private long count(TenantFixture t) {
    return superuser()
        .sql("select count(*) from integration.raw_event where tenant_id = :t")
        .param("t", t.id())
        .query(Long.class)
        .single();
  }

  @Test
  void aCorrectlySignedWebhookIsAcceptedAndStoredAsWebhookIngress() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    byte[] secret = secrets.randomKey();
    secrets.put("inbound-" + hris.sourceId(), 1, secret);
    String body = body(hris, "w1", "W1");
    long ts = Instant.now().getEpochSecond();
    Response r = post(t, "hris", body, ts, sign(secret, ts, body));
    assertThat(r.status()).isEqualTo(202);
    String ingress =
        superuser()
            .sql("select ingress from integration.raw_event where tenant_id = :t")
            .param("t", t.id())
            .query(String.class)
            .single();
    assertThat(ingress).isEqualTo("WEBHOOK");
    drain();
    assertThat(integration.status(admin(t), eventIdOf(r)).status()).isEqualTo("NORMALISED");
  }

  @Test
  void
      badSignaturesStaleTimestampsAndUnknownTargetsAreIndistinguishablyRefusedAndNothingIsStored() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    byte[] secret = secrets.randomKey();
    secrets.put("inbound-" + hris.sourceId(), 1, secret);
    String body = body(hris, "w2", "W2");
    long now = Instant.now().getEpochSecond();

    Response wrongSecret = post(t, "hris", body, now, sign(secrets.randomKey(), now, body));
    Response tampered = post(t, "hris", body + " ", now, sign(secret, now, body));
    Response stale = post(t, "hris", body, now - 600, sign(secret, now - 600, body));
    Response future = post(t, "hris", body, now + 600, sign(secret, now + 600, body));
    Response noSignature = new TestApi(port).post(null, path(t, "hris"), body);
    Response unknownSource = post(t, "nope", body, now, sign(secret, now, body));
    Response unknownTenant =
        new TestApi(port)
            .postWithHeaders(
                null,
                "/api/v1/integration/webhooks/no-such-tenant/hris",
                body,
                WebhookAuthenticator.TIMESTAMP_HEADER,
                Long.toString(now),
                WebhookAuthenticator.SIGNATURE_HEADER,
                sign(secret, now, body));
    for (Response r :
        new Response[] {
          wrongSecret, tampered, stale, future, noSignature, unknownSource, unknownTenant
        }) {
      assertThat(r.status()).isEqualTo(401);
      assertThat(r.map()).containsEntry("code", "WEBHOOK_UNAUTHENTICATED");
    }
    assertThat(count(t)).as("nothing is persisted for an unauthenticated request").isZero();

    sources.setState(admin(t), hris.sourceId(), "SUSPENDED", "test");
    assertThat(post(t, "hris", body, now, sign(secret, now, body)).status())
        .as("a suspended source is refused like an unknown one")
        .isEqualTo(401);
  }

  @Test
  void aBearerTokenIsNotASubstituteForTheSignature() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    secrets.put("inbound-" + hris.sourceId(), 1, secrets.randomKey());
    Response r = new TestApi(port).post(ingestToken(hris), path(t, "hris"), body(hris, "w3", "W3"));
    assertThat(r.status()).isEqualTo(401);
    assertThat(count(t)).isZero();
  }

  @Test
  void aSecretOfAnotherTenantsSourceDoesNotAuthenticateHere() {
    TenantFixture a = newTenant();
    TenantFixture b = newTenant();
    Src srcA = registerSource(a, "hris", "HRIS");
    Src srcB = registerSource(b, "hris", "HRIS");
    byte[] secretA = secrets.randomKey();
    secrets.put("inbound-" + srcA.sourceId(), 1, secretA);
    secrets.put("inbound-" + srcB.sourceId(), 1, secrets.randomKey());
    String body = body(srcB, "w4", "W4");
    long now = Instant.now().getEpochSecond();
    assertThat(post(b, "hris", body, now, sign(secretA, now, body)).status()).isEqualTo(401);
    assertThat(count(b)).isZero();
  }

  @Test
  void aReplayInsideTheWindowIsADuplicateAndOutsideTheWindowIsRefused() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    byte[] secret = secrets.randomKey();
    secrets.put("inbound-" + hris.sourceId(), 1, secret);
    String body = body(hris, "w5", "W5");
    long ts = Instant.now().getEpochSecond();
    String sig = sign(secret, ts, body);
    assertThat(post(t, "hris", body, ts, sig).status()).isEqualTo(202);
    Response replay = post(t, "hris", body, ts, sig);
    assertThat(replay.status()).isEqualTo(200);
    assertThat(replay.map()).containsEntry("duplicate", true);
    assertThat(count(t)).isEqualTo(1L);
    long old = ts - 3600;
    assertThat(post(t, "hris", body, old, sign(secret, old, body)).status()).isEqualTo(401);
  }

  @Test
  void secretsRotateWithoutDowntimeAndARetiredSecretStopsWorking() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    String ref = "inbound-" + hris.sourceId();
    byte[] v1 = secrets.randomKey();
    byte[] v2 = secrets.randomKey();
    secrets.put(ref, 1, v1);
    long ts = Instant.now().getEpochSecond();
    String b1 = body(hris, "w6", "W6");
    assertThat(post(t, "hris", b1, ts, sign(v1, ts, b1)).status()).isEqualTo(202);

    secrets.put(ref, 2, v2); // both versions are valid during rotation
    String b2 = body(hris, "w7", "W7");
    assertThat(post(t, "hris", b2, ts, sign(v1, ts, b2)).status()).as("old secret").isEqualTo(202);
    String b3 = body(hris, "w8", "W8");
    assertThat(post(t, "hris", b3, ts, sign(v2, ts, b3)).status()).as("new secret").isEqualTo(202);

    secrets.remove(ref);
    secrets.put(ref, 2, v2); // v1 retired
    String b4 = body(hris, "w9", "W9");
    assertThat(post(t, "hris", b4, ts, sign(v1, ts, b4)).status())
        .as("retired secret")
        .isEqualTo(401);
    assertThat(post(t, "hris", b4, ts, sign(v2, ts, b4)).status()).isEqualTo(202);
  }

  @Test
  void aSignedWebhookCannotSendForAnotherSource() {
    TenantFixture t = newTenant();
    Src hris = registerSource(t, "hris", "HRIS");
    byte[] secret = secrets.randomKey();
    secrets.put("inbound-" + hris.sourceId(), 1, secret);
    String body =
        envelope(
            new Src(t, "other", hris.actorSubject(), hris.sourceId(), hris.actor()),
            "person.employment.started",
            "w10",
            T,
            of("personRef", "W10", "effectiveAt", T.toString()));
    long ts = Instant.now().getEpochSecond();
    assertThat(post(t, "hris", body, ts, sign(secret, ts, body)).status()).isEqualTo(403);
  }

  @Test
  void aSourceThatSendsTooManyRequestsIsRateLimited() {
    TenantFixture t = newTenant();
    registerSource(t, "hris", "HRIS");
    // Pin time: the bucket refills with the clock (600 a minute is 10 a second), so on a slow or
    // busy machine the 700 requests could otherwise refill as fast as they drain it. A pinned clock
    // makes the outcome exact: 600 requests are admitted, the rest are limited. (AP-4 A3.)
    clock.set(Instant.now());
    int limited = 0;
    int refused = 0;
    long ts = Instant.now().getEpochSecond();
    for (int i = 0; i < 700; i++) {
      Response r = post(t, "hris", "{}", ts, "v1=00");
      if (r.status() == 429) {
        limited++;
      } else if (r.status() == 401) {
        refused++;
      }
    }
    assertThat(refused).as("early requests are refused as unauthenticated").isGreaterThan(100);
    assertThat(limited).as("later requests are rate limited").isGreaterThan(0);
    Map<String, Object> problem = post(t, "hris", "{}", ts, "v1=00").map();
    assertThat(problem).containsEntry("code", "RATE_LIMITED");
  }
}
