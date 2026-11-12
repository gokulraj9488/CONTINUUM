package com.continuum.integration.security;

import com.continuum.integration.config.IntegrationProperties;
import com.continuum.platform.secret.SecretProvider;
import com.continuum.platform.secret.SecretVersion;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Authenticates an inbound signed webhook before anything is persisted.
 *
 * <p>The request carries {@code X-Continuum-Timestamp} (epoch seconds) and {@code
 * X-Continuum-Signature: v1=<hex>}, where the signature is HMAC-SHA256 over {@code timestamp + "."
 * + body}. The secret is looked up by the source's identifier from the {@link SecretProvider}; any
 * configured version may verify, which allows rotation without downtime. A timestamp outside the
 * tolerance is refused, which bounds replay; an in-window replay carries the same body and so the
 * same dedup key and is recognised as a duplicate by ingestion. Rate limiting is a per-source token
 * bucket held in memory (single instance).
 */
@Component
public class WebhookAuthenticator {

  public record Verified(UUID tenantId, UUID sourceId, UUID actorId, String actorSubject) {}

  public static final String TIMESTAMP_HEADER = "X-Continuum-Timestamp";
  public static final String SIGNATURE_HEADER = "X-Continuum-Signature";

  private static final byte[] DUMMY = new byte[32];

  private final JdbcClient jdbc;
  private final SecretProvider secrets;
  private final IntegrationProperties properties;
  private final Clock clock;
  private final ConcurrentHashMap<String, double[]> buckets = new ConcurrentHashMap<>();

  public WebhookAuthenticator(
      JdbcClient jdbc, SecretProvider secrets, IntegrationProperties properties, Clock clock) {
    this.jdbc = jdbc;
    this.secrets = secrets;
    this.properties = properties;
    this.clock = clock;
  }

  /** True when the request may proceed; false when this source has exceeded its rate. */
  public boolean withinRate(String slug, String key) {
    double perMinute = properties.webhookRatePerMinute();
    long now = clock.millis();
    double[] state = buckets.computeIfAbsent(slug + "|" + key, k -> new double[] {perMinute, now});
    synchronized (state) {
      double elapsedMinutes = (now - state[1]) / 60_000.0;
      state[0] = Math.min(perMinute, state[0] + elapsedMinutes * perMinute);
      state[1] = now;
      if (state[0] < 1.0) {
        return false;
      }
      state[0] -= 1.0;
      return true;
    }
  }

  /** Empty for any failure: unknown tenant or source, stale timestamp, or a bad signature. */
  public Optional<Verified> authenticate(
      String slug, String key, String timestampHeader, String signatureHeader, byte[] body) {
    Instant now = clock.instant();
    long seconds;
    try {
      seconds = Long.parseLong(timestampHeader == null ? "" : timestampHeader.trim());
    } catch (NumberFormatException e) {
      return Optional.empty();
    }
    Duration skew = Duration.between(Instant.ofEpochSecond(seconds), now).abs();
    boolean fresh = skew.compareTo(properties.timestampTolerance()) <= 0;

    Optional<Verified> candidate =
        jdbc.sql(
                "SELECT tenant_id, source_id, actor_id, actor_subject FROM integration.resolve_webhook_source(:slug, :key)")
            .param("slug", slug)
            .param("key", key)
            .query(
                (rs, i) ->
                    new Verified(
                        rs.getObject(1, UUID.class),
                        rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class),
                        rs.getString(4)))
            .optional();

    String presented =
        signatureHeader != null && signatureHeader.startsWith("v1=")
            ? signatureHeader.substring(3).trim()
            : "";
    byte[] presentedBytes;
    try {
      presentedBytes = HexFormat.of().parseHex(presented);
    } catch (IllegalArgumentException e) {
      presentedBytes = new byte[0];
    }
    boolean ok = false;
    if (candidate.isPresent()) {
      for (SecretVersion v : secrets.versions("inbound-" + candidate.get().sourceId())) {
        byte[] expected = hmac(v.value(), seconds, body);
        ok |= MessageDigest.isEqual(expected, presentedBytes);
      }
    } else {
      // Do comparable work for an unknown target so timing does not reveal which sources exist.
      MessageDigest.isEqual(hmac(DUMMY, seconds, body), presentedBytes);
    }
    return ok && fresh ? candidate : Optional.empty();
  }

  /** Signature for a request. Used by the synthetic connector and by tests. */
  public static String sign(byte[] secret, long epochSeconds, byte[] body) {
    return "v1=" + HexFormat.of().formatHex(hmac(secret, epochSeconds, body));
  }

  private static byte[] hmac(byte[] secret, long seconds, byte[] body) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret, "HmacSHA256"));
      mac.update((seconds + ".").getBytes(StandardCharsets.US_ASCII));
      return mac.doFinal(body);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
