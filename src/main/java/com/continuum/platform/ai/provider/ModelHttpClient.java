package com.continuum.platform.ai.provider;

import java.io.IOException;
import java.io.InputStream;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;

/**
 * The only class that calls model providers over the network (ArchUnit rule A6, next to webhook
 * delivery). One instance serves one provider and can reach exactly one destination: the scheme,
 * host and port of that provider's configured base URL. It never follows redirects, caps response
 * bodies at 1 MiB, and never logs headers or bodies (keys travel in headers; prompts and outputs in
 * bodies).
 *
 * <p>Hosted providers must use HTTPS (certificate verification is the JDK default and is not
 * disabled anywhere). Plain HTTP is accepted only for the local provider, and only to a loopback or
 * private address.
 */
final class ModelHttpClient {

  static final int MAX_RESPONSE_BYTES = 1 << 20;
  static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(5);

  /** Ends response-body reads that outlive the request deadline (one daemon thread). */
  private static final java.util.concurrent.ScheduledExecutorService WATCHDOG =
      java.util.concurrent.Executors.newSingleThreadScheduledExecutor(
          r -> {
            Thread t = new Thread(r, "continuum-model-http-deadline");
            t.setDaemon(true);
            return t;
          });

  record HttpResult(int status, String body, String requestIdHeader, Duration latency) {
    @Override
    public String toString() {
      return "HttpResult[status=" + status + "]";
    }
  }

  private final URI base;
  private final HttpClient client;

  private ModelHttpClient(URI base) {
    this.base = base;
    this.client =
        HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(CONNECT_TIMEOUT)
            .build();
  }

  /** A client for a hosted provider: HTTPS only. */
  static ModelHttpClient hosted(String baseUrl) {
    URI uri = parse(baseUrl);
    if (!"https".equals(uri.getScheme())) {
      throw new IllegalStateException("a hosted model provider must be reached over HTTPS");
    }
    return new ModelHttpClient(uri);
  }

  /** A client for the local provider: loopback or private address only, HTTP or HTTPS. */
  static ModelHttpClient local(String baseUrl) {
    URI uri = parse(baseUrl);
    if (!"http".equals(uri.getScheme()) && !"https".equals(uri.getScheme())) {
      throw new IllegalStateException("the local model provider needs an http(s) URL");
    }
    if (!isLoopbackOrPrivate(uri.getHost())) {
      throw new IllegalStateException(
          "the local model provider must be on a loopback or private address");
    }
    return new ModelHttpClient(uri);
  }

  private static URI parse(String baseUrl) {
    URI uri;
    try {
      uri = URI.create(baseUrl.trim());
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException("invalid model provider base URL", e);
    }
    if (uri.getHost() == null || uri.getHost().isBlank() || uri.getRawUserInfo() != null) {
      throw new IllegalStateException("invalid model provider base URL");
    }
    if (uri.getRawQuery() != null || uri.getRawFragment() != null) {
      throw new IllegalStateException("a model provider base URL has no query or fragment");
    }
    return uri;
  }

  static boolean isLoopbackOrPrivate(String host) {
    try {
      InetAddress a = InetAddress.getByName(host);
      if (a.isLoopbackAddress() || a.isSiteLocalAddress()) {
        return true;
      }
      byte[] b = a.getAddress();
      // IPv6 unique local addresses fc00::/7
      return b.length == 16 && (b[0] & 0xFE) == 0xFC;
    } catch (UnknownHostException e) {
      return false;
    }
  }

  /** The destination this client is bound to, for the egress record. */
  String destinationHost() {
    return base.getHost();
  }

  /**
   * POSTs JSON to {@code path} under the base URL. Throws a {@link ProviderFailure} for transport
   * failures; the caller maps HTTP statuses.
   */
  HttpResult postJson(String path, Map<String, String> headers, String body, Duration timeout)
      throws ProviderFailure {
    URI target = resolve(path);
    HttpRequest.Builder request =
        HttpRequest.newBuilder(target)
            .timeout(timeout)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
    headers.forEach(request::header);
    long started = System.nanoTime();
    HttpResponse<InputStream> response;
    try {
      response = client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
    } catch (HttpConnectTimeoutException e) {
      throw new ProviderFailure(
          ProviderFailure.Kind.TRANSIENT, "CONNECT_TIMEOUT", ProviderFailure.Billing.NOT_BILLED);
    } catch (HttpTimeoutException e) {
      throw new ProviderFailure(
          ProviderFailure.Kind.TRANSIENT, "TIMEOUT", ProviderFailure.Billing.POSSIBLY_BILLED);
    } catch (ConnectException e) {
      throw new ProviderFailure(
          ProviderFailure.Kind.TRANSIENT, "CONNECT_FAILED", ProviderFailure.Billing.NOT_BILLED);
    } catch (IOException e) {
      throw new ProviderFailure(
          ProviderFailure.Kind.TRANSIENT, "IO_ERROR", ProviderFailure.Billing.POSSIBLY_BILLED);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ProviderFailure(
          ProviderFailure.Kind.TRANSIENT, "INTERRUPTED", ProviderFailure.Billing.POSSIBLY_BILLED);
    }
    // The client's request timeout ends when the headers arrive; the body gets the rest of the
    // same deadline. A watchdog closes the stream when it passes, which ends a stalled read
    // (reviewer finding D6).
    long remainingNanos = timeout.toNanos() - (System.nanoTime() - started);
    byte[] bytes;
    java.util.concurrent.atomic.AtomicBoolean expired =
        new java.util.concurrent.atomic.AtomicBoolean(false);
    try (InputStream in = response.body()) {
      if (remainingNanos <= 0) {
        throw new ProviderFailure(
            ProviderFailure.Kind.TRANSIENT, "TIMEOUT", ProviderFailure.Billing.POSSIBLY_BILLED);
      }
      java.util.concurrent.ScheduledFuture<?> watchdog =
          WATCHDOG.schedule(
              () -> {
                expired.set(true);
                try {
                  in.close();
                } catch (IOException ignored) {
                  // the read fails either way
                }
              },
              remainingNanos,
              java.util.concurrent.TimeUnit.NANOSECONDS);
      try {
        bytes = in.readNBytes(MAX_RESPONSE_BYTES + 1);
      } finally {
        watchdog.cancel(false);
      }
      if (expired.get()) {
        throw new ProviderFailure(
            ProviderFailure.Kind.TRANSIENT, "TIMEOUT", ProviderFailure.Billing.POSSIBLY_BILLED);
      }
    } catch (IOException e) {
      throw new ProviderFailure(
          ProviderFailure.Kind.TRANSIENT,
          expired.get() ? "TIMEOUT" : "IO_ERROR",
          ProviderFailure.Billing.POSSIBLY_BILLED);
    }
    if (bytes.length > MAX_RESPONSE_BYTES) {
      throw new ProviderFailure(
          ProviderFailure.Kind.MALFORMED,
          "RESPONSE_TOO_LARGE",
          ProviderFailure.Billing.POSSIBLY_BILLED);
    }
    Duration latency = Duration.ofNanos(System.nanoTime() - started);
    String requestId =
        response
            .headers()
            .firstValue("x-request-id")
            .or(() -> response.headers().firstValue("x-goog-request-id"))
            .orElse(null);
    return new HttpResult(
        response.statusCode(), new String(bytes, StandardCharsets.UTF_8), requestId, latency);
  }

  private URI resolve(String path) {
    String basePath = base.getRawPath() == null ? "" : base.getRawPath();
    if (basePath.endsWith("/")) {
      basePath = basePath.substring(0, basePath.length() - 1);
    }
    URI target =
        URI.create(
            base.getScheme()
                + "://"
                + base.getRawAuthority()
                + basePath
                + (path.startsWith("/") ? path : "/" + path));
    // Defence in depth: the request can only go where this client is bound.
    if (!target.getScheme().equals(base.getScheme())
        || !target
            .getHost()
            .toLowerCase(Locale.ROOT)
            .equals(base.getHost().toLowerCase(Locale.ROOT))
        || target.getPort() != base.getPort()) {
      throw new IllegalStateException("model provider destination outside the configured host");
    }
    return target;
  }

  /** Maps a non-2xx HTTP status to a failure. Never includes the response body. */
  static ProviderFailure statusFailure(int status) {
    if (status == 429) {
      return new ProviderFailure(
          ProviderFailure.Kind.TRANSIENT, "RATE_LIMITED", ProviderFailure.Billing.NOT_BILLED);
    }
    if (status == 408) {
      return new ProviderFailure(
          ProviderFailure.Kind.TRANSIENT, "TIMEOUT", ProviderFailure.Billing.POSSIBLY_BILLED);
    }
    if (status >= 500) {
      return new ProviderFailure(
          ProviderFailure.Kind.TRANSIENT, "SERVER_ERROR", ProviderFailure.Billing.POSSIBLY_BILLED);
    }
    if (status == 401 || status == 403) {
      return new ProviderFailure(
          ProviderFailure.Kind.PERMANENT, "AUTH", ProviderFailure.Billing.NOT_BILLED);
    }
    if (status == 404) {
      return new ProviderFailure(
          ProviderFailure.Kind.PERMANENT, "MODEL_NOT_FOUND", ProviderFailure.Billing.NOT_BILLED);
    }
    return new ProviderFailure(
        ProviderFailure.Kind.PERMANENT, "BAD_REQUEST", ProviderFailure.Billing.NOT_BILLED);
  }
}
