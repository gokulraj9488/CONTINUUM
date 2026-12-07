package com.continuum.demo;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * An in-process, loopback-only stand-in for the slice of Microsoft Graph and the Entra token
 * endpoint that CONTINUUM's read-only connector uses. It exists so the connector can be developed,
 * tested and demonstrated without a real directory or any real credential. Everything it serves is
 * synthetic; it can be switched into the failure modes a real directory produces.
 */
public final class EntraStubServer implements AutoCloseable {

  /** How the stub currently behaves. */
  public enum Mode {
    NORMAL,
    THROTTLE_ONCE,
    THROTTLE_ALWAYS,
    SERVER_ERROR_ON_PAGE_2,
    EXPIRED_SECRET,
    BAD_SECRET,
    FORBIDDEN,
    MALFORMED_PAGE,
    UNTRUSTED_LINK,
    EMPTY,
    INVALID_USER,
    CONFLICTING_DUPLICATE,
    IDENTICAL_DUPLICATE
  }

  public record StubUser(String id, String upn, boolean enabled, String employeeId) {}

  public record StubRole(String id, String name, List<String> memberIds) {}

  private final HttpServer server;
  private final String expectedSecret;
  private final List<StubUser> users;
  private final List<StubRole> roles;
  private final int pageSize;
  private final AtomicReference<Mode> mode = new AtomicReference<>(Mode.NORMAL);
  private final AtomicInteger requests = new AtomicInteger();
  private final AtomicInteger tokenRequests = new AtomicInteger();
  private final AtomicInteger throttled = new AtomicInteger();
  private final String token = "stub-token-" + java.util.UUID.randomUUID();

  private EntraStubServer(
      HttpServer server,
      String expectedSecret,
      List<StubUser> users,
      List<StubRole> roles,
      int pageSize) {
    this.server = server;
    this.expectedSecret = expectedSecret;
    this.users = List.copyOf(users);
    this.roles = List.copyOf(roles);
    this.pageSize = pageSize;
  }

  /** Starts on a free loopback port. */
  public static EntraStubServer start(
      String expectedSecret, List<StubUser> users, List<StubRole> roles, int pageSize) {
    try {
      HttpServer s =
          HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
      EntraStubServer stub = new EntraStubServer(s, expectedSecret, users, roles, pageSize);
      s.createContext("/", stub::handle);
      s.start();
      return stub;
    } catch (IOException e) {
      throw new IllegalStateException("The Entra stub could not start", e);
    }
  }

  public String baseUrl() {
    return "http://127.0.0.1:" + server.getAddress().getPort();
  }

  public void mode(Mode m) {
    mode.set(m);
    throttled.set(0);
  }

  public int requestCount() {
    return requests.get();
  }

  public int tokenRequestCount() {
    return tokenRequests.get();
  }

  /** The bearer token the stub hands out (tests assert it never appears in output). */
  public String issuedToken() {
    return token;
  }

  @Override
  public void close() {
    server.stop(0);
  }

  // ------------------------------------------------------------------------------------ handler

  private void handle(HttpExchange x) throws IOException {
    requests.incrementAndGet();
    try {
      String path = x.getRequestURI().getPath();
      String query = x.getRequestURI().getRawQuery() == null ? "" : x.getRequestURI().getRawQuery();
      Mode m = mode.get();
      if (path.endsWith("/oauth2/v2.0/token")) {
        tokenRequests.incrementAndGet();
        String body = new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        if (m == Mode.EXPIRED_SECRET) {
          send(
              x,
              401,
              "{\"error\":\"invalid_client\",\"error_description\":\"AADSTS7000222: The provided client secret keys are expired.\"}");
          return;
        }
        if (m == Mode.BAD_SECRET
            || !body.contains(
                "client_secret="
                    + java.net.URLEncoder.encode(expectedSecret, StandardCharsets.UTF_8))) {
          send(
              x,
              401,
              "{\"error\":\"invalid_client\",\"error_description\":\"AADSTS7000215: Invalid client secret provided.\"}");
          return;
        }
        send(
            x,
            200,
            "{\"token_type\":\"Bearer\",\"expires_in\":3599,\"access_token\":\"" + token + "\"}");
        return;
      }
      String auth = x.getRequestHeaders().getFirst("Authorization");
      if (!("Bearer " + token).equals(auth)) {
        send(x, 401, "{\"error\":{\"code\":\"InvalidAuthenticationToken\"}}");
        return;
      }
      if (m == Mode.FORBIDDEN) {
        send(x, 403, "{\"error\":{\"code\":\"Authorization_RequestDenied\"}}");
        return;
      }
      if (m == Mode.THROTTLE_ALWAYS
          || (m == Mode.THROTTLE_ONCE && throttled.getAndIncrement() == 0)) {
        x.getResponseHeaders().add("Retry-After", "1");
        send(x, 429, "{\"error\":{\"code\":\"TooManyRequests\"}}");
        return;
      }
      if (path.equals("/v1.0/users")) {
        users(x, query, m);
      } else if (path.equals("/v1.0/directoryRoles")) {
        List<String> items = new ArrayList<>();
        for (StubRole r : roles) {
          items.add("{\"id\":\"" + r.id() + "\",\"displayName\":\"" + r.name() + "\"}");
        }
        send(x, 200, "{\"value\":[" + String.join(",", items) + "]}");
      } else if (path.startsWith("/v1.0/directoryRoles/") && path.endsWith("/members")) {
        String id =
            path.substring("/v1.0/directoryRoles/".length(), path.length() - "/members".length());
        List<String> items = new ArrayList<>();
        for (StubRole r : roles) {
          if (r.id().equals(id)) {
            r.memberIds().forEach(u -> items.add("{\"id\":\"" + u + "\"}"));
          }
        }
        send(x, 200, "{\"value\":[" + String.join(",", items) + "]}");
      } else {
        send(x, 404, "{\"error\":{\"code\":\"NotFound\"}}");
      }
    } finally {
      x.close();
    }
  }

  private void users(HttpExchange x, String query, Mode m) throws IOException {
    int page = 1;
    for (String kv : query.split("&")) {
      if (kv.startsWith("page=")) {
        page = Integer.parseInt(kv.substring(5));
      }
    }
    if (m == Mode.SERVER_ERROR_ON_PAGE_2 && page >= 2) {
      send(x, 500, "{\"error\":{\"code\":\"InternalServerError\"}}");
      return;
    }
    if (m == Mode.MALFORMED_PAGE) {
      send(x, 200, "{\"unexpected\":true}");
      return;
    }
    List<StubUser> all = new ArrayList<>(users);
    if (m == Mode.EMPTY) {
      all.clear();
    }
    int from = (page - 1) * pageSize;
    int to = Math.min(all.size(), from + pageSize);
    List<String> items = new ArrayList<>();
    for (int i = Math.min(from, all.size()); i < to; i++) {
      items.add(userJson(all.get(i)));
    }
    if (page == 1) {
      if (m == Mode.INVALID_USER) {
        items.add(
            "{\"id\":\""
                + java.util.UUID.randomUUID()
                + "\",\"userPrincipalName\":\"broken@example.test\"}");
      }
      if (m == Mode.IDENTICAL_DUPLICATE && !all.isEmpty()) {
        items.add(userJson(all.get(0)));
      }
      if (m == Mode.CONFLICTING_DUPLICATE && !all.isEmpty()) {
        StubUser u = all.get(0);
        items.add(userJson(new StubUser(u.id(), u.upn(), !u.enabled(), u.employeeId())));
      }
    }
    String next = "";
    if (to < all.size()) {
      String host = m == Mode.UNTRUSTED_LINK ? "http://127.0.0.1:1" : baseUrl();
      next = ",\"@odata.nextLink\":\"" + host + "/v1.0/users?page=" + (page + 1) + "\"";
    }
    send(x, 200, "{\"value\":[" + String.join(",", items) + "]" + next + "}");
  }

  private static String userJson(StubUser u) {
    StringBuilder sb = new StringBuilder("{");
    sb.append("\"id\":\"").append(u.id()).append("\",");
    sb.append("\"userPrincipalName\":\"").append(u.upn()).append("\",");
    sb.append("\"accountEnabled\":").append(u.enabled());
    if (u.employeeId() != null) {
      sb.append(",\"employeeId\":\"").append(u.employeeId()).append("\"");
    }
    return sb.append('}').toString();
  }

  private static void send(HttpExchange x, int status, String body) throws IOException {
    byte[] b = body.getBytes(StandardCharsets.UTF_8);
    x.getResponseHeaders().add("Content-Type", "application/json");
    x.sendResponseHeaders(status, b.length);
    try (OutputStream os = x.getResponseBody()) {
      os.write(b);
    }
  }
}
