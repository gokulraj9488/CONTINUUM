package com.continuum.intelligence.app;

import com.continuum.platform.error.ValidationException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Server-side request forgery protection for outbound webhooks. A destination is accepted only if:
 *
 * <ul>
 *   <li>its scheme is HTTPS (plain HTTP only for a host explicitly listed as insecure);
 *   <li>it carries no credentials or fragment;
 *   <li>its host is named exactly in the configured allowlist (no wildcards, no IP literals unless
 *       listed);
 *   <li>and, at delivery time, every address the host resolves to is public: not loopback,
 *       wildcard, link-local (which includes cloud metadata addresses), private, unique-local or
 *       multicast.
 * </ul>
 *
 * Redirects are never followed by the delivery client. Residual risk: a host that resolves to a
 * public address when checked and a private one when connected (DNS rebinding) is not stopped here;
 * the deployment must also restrict egress at the network layer.
 */
@Component
public class WebhookDestinationPolicy {

  private static final Set<Integer> HTTPS_PORTS = Set.of(443, 8443);

  private final Set<String> allowed;
  private final Set<String> insecure;

  public WebhookDestinationPolicy(WebhookProperties properties) {
    this.allowed = lower(properties.allowedHosts());
    this.insecure = lower(properties.insecureHosts());
  }

  private static Set<String> lower(java.util.List<String> hosts) {
    return hosts.stream()
        .map(h -> h.toLowerCase(Locale.ROOT))
        .collect(java.util.stream.Collectors.toUnmodifiableSet());
  }

  /** Static checks done when a subscription is created and again before every delivery. */
  public URI validate(String url) {
    if (url == null) {
      throw reject("the destination is not a valid URL");
    }
    URI uri;
    try {
      uri = new URI(url);
    } catch (URISyntaxException e) {
      throw reject("the destination is not a valid URL");
    }
    String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
    boolean isInsecureHost = insecure.contains(host);
    if (host.isEmpty() || (!allowed.contains(host) && !isInsecureHost)) {
      throw reject("the destination host is not on the allowlist");
    }
    String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
    if (!scheme.equals("https") && !(scheme.equals("http") && isInsecureHost)) {
      throw reject("the destination must use HTTPS");
    }
    if (uri.getUserInfo() != null || uri.getFragment() != null) {
      throw reject("the destination must not carry credentials or a fragment");
    }
    int port = uri.getPort();
    if (!isInsecureHost && port != -1 && !HTTPS_PORTS.contains(port)) {
      throw reject("the destination port is not permitted");
    }
    return uri;
  }

  /** Dynamic check done just before connecting: every resolved address must be public. */
  public void checkResolved(URI uri) {
    String host = uri.getHost().toLowerCase(Locale.ROOT);
    if (insecure.contains(host)) {
      return;
    }
    try {
      for (InetAddress a : InetAddress.getAllByName(host)) {
        if (a.isAnyLocalAddress()
            || a.isLoopbackAddress()
            || a.isLinkLocalAddress()
            || a.isSiteLocalAddress()
            || a.isMulticastAddress()
            || isUniqueLocalV6(a)
            || isReservedV4(a)) {
          throw reject("the destination resolves to a non-public address");
        }
      }
    } catch (UnknownHostException e) {
      throw reject("the destination host cannot be resolved");
    }
  }

  /** 0.0.0.0/8 and the carrier-grade NAT range 100.64.0.0/10. */
  private static boolean isReservedV4(InetAddress a) {
    byte[] b = a.getAddress();
    return b.length == 4 && (b[0] == 0 || ((b[0] & 0xFF) == 100 && (b[1] & 0xC0) == 64));
  }

  private static boolean isUniqueLocalV6(InetAddress a) {
    byte[] b = a.getAddress();
    return b.length == 16 && (b[0] & 0xFE) == 0xFC;
  }

  private static ValidationException reject(String reason) {
    return new ValidationException(
        "WEBHOOK_DESTINATION_REJECTED", "Webhook destination rejected: " + reason);
  }
}
