package com.continuum.assurance.source;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Microsoft Entra ID, read-only, identity population only (ADR-032): users with {@code
 * accountEnabled} and their directory role memberships through Microsoft Graph. Application
 * permissions needed, and no more: {@code User.Read.All} and {@code RoleManagement.Read.Directory}.
 *
 * <p>It fails closed. Any error, throttle that outlasts the retries, malformed page, untrusted
 * paging link, conflicting duplicate or invalid record yields a failure and no content: a partial
 * read is never offered as a population, and an empty directory is a failure, not a clean result.
 * The token and the secret are never logged or returned; failure messages are fixed sentences.
 */
public final class EntraIdSnapshotSource implements SnapshotSource {

  public static final String KEY = "entra-id";

  private static final Pattern GUID =
      Pattern.compile(
          "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
  private static final String HEADER =
      "provider,account_id,employee_ref,account_status,privileged,role,source_record_id\n";

  private final EntraProperties props;
  private final HttpClient http;
  private final Sleeper sleeper;
  private final JsonMapper json;

  public EntraIdSnapshotSource(
      EntraProperties props, HttpClient http, Sleeper sleeper, JsonMapper json) {
    this.props = props;
    this.http = http;
    this.sleeper = sleeper;
    this.json = json;
  }

  @Override
  public String key() {
    return KEY;
  }

  @Override
  public String kind() {
    return "IDENTITY";
  }

  /** Mutable counters for one fetch. */
  private static final class Counters {
    int pages;
    int users;
    int roles;
    int attempts;
    int invalid;
    int duplicates;

    Stats stats() {
      return new Stats(pages, users, roles, attempts, invalid, duplicates);
    }
  }

  private static final class Failure extends Exception {
    private static final long serialVersionUID = 1L;
    final transient FailureClass failureClass;

    Failure(FailureClass failureClass, String message) {
      super(message);
      this.failureClass = failureClass;
    }
  }

  private record User(String id, String upn, boolean enabled, String employeeId) {}

  @Override
  public FetchResult fetch(Credentials c) {
    Counters n = new Counters();
    try {
      if (!transportAllowed(props.graphBaseUrl()) || !transportAllowed(props.loginBaseUrl())) {
        throw new Failure(
            FailureClass.AUTH_FAILED, "The configured endpoint is not HTTPS; nothing was sent");
      }
      if (!GUID.matcher(String.valueOf(c.directoryId())).matches()
          || !GUID.matcher(String.valueOf(c.clientId())).matches()
          || c.clientSecret() == null
          || c.clientSecret().length == 0) {
        throw new Failure(FailureClass.AUTH_FAILED, "The connection is not configured correctly");
      }
      String token = token(c, n);
      Map<String, User> users = users(token, n);
      if (users.isEmpty()) {
        throw new Failure(
            FailureClass.INVALID_DATA,
            "The directory returned no users; an empty population is not accepted");
      }
      if (n.invalid > 0) {
        throw new Failure(
            FailureClass.INVALID_DATA,
            n.invalid
                + " user record(s) were invalid; no snapshot is produced from a damaged read");
      }
      Map<String, TreeSet<String>> rolesOf = roles(token, n);
      return FetchResult.ok(csv(users, rolesOf), n.stats());
    } catch (Failure f) {
      return FetchResult.failed(f.failureClass, f.getMessage(), n.stats());
    }
  }

  /** HTTPS only; plain HTTP is accepted solely on the loopback address (the in-process stub). */
  static boolean transportAllowed(String base) {
    try {
      URI u = URI.create(base);
      if ("https".equalsIgnoreCase(u.getScheme())) {
        return true;
      }
      return "http".equalsIgnoreCase(u.getScheme())
          && ("127.0.0.1".equals(u.getHost()) || "localhost".equalsIgnoreCase(u.getHost()));
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  // ------------------------------------------------------------------------------------- token

  private String token(Credentials c, Counters n) throws Failure {
    String form =
        "client_id="
            + enc(c.clientId())
            + "&client_secret="
            + enc(new String(c.clientSecret(), StandardCharsets.UTF_8))
            + "&scope="
            + enc("https://graph.microsoft.com/.default")
            + "&grant_type=client_credentials";
    HttpRequest req =
        HttpRequest.newBuilder(
                URI.create(
                    trim(props.loginBaseUrl()) + "/" + c.directoryId() + "/oauth2/v2.0/token"))
            .timeout(Duration.ofSeconds(props.requestTimeoutSeconds()))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(form))
            .build();
    HttpResponse<String> r = send(req, n, true);
    if (r.statusCode() >= 400) {
      String body = r.body() == null ? "" : r.body();
      if (body.contains("AADSTS7000222")
          || body.contains("AADSTS7000215") && body.contains("expired")) {
        throw new Failure(FailureClass.CREDENTIAL_EXPIRED, "The client credential has expired");
      }
      throw new Failure(FailureClass.AUTH_FAILED, "The directory refused the credential");
    }
    JsonNode t = parse(r.body());
    String token = t.path("access_token").asString("");
    if (token.isBlank()) {
      throw new Failure(FailureClass.AUTH_FAILED, "The directory returned no access token");
    }
    return token;
  }

  // -------------------------------------------------------------------------------------- users

  private Map<String, User> users(String token, Counters n) throws Failure {
    Map<String, User> byId = new LinkedHashMap<>();
    String url =
        trim(props.graphBaseUrl())
            + "/v1.0/users?$select=id,userPrincipalName,accountEnabled,employeeId&$top=999";
    while (url != null) {
      JsonNode page = page(url, token, n);
      for (JsonNode u : page.path("value")) {
        String id = text(u, "id");
        String upn = text(u, "userPrincipalName");
        JsonNode en = u.get("accountEnabled");
        String emp = u.hasNonNull("employeeId") ? u.get("employeeId").asString("").strip() : "";
        if (id == null
            || upn == null
            || en == null
            || !en.isBoolean()
            || unsafe(upn)
            || unsafe(emp)
            || !GUID.matcher(id).matches()) {
          n.invalid++;
          continue;
        }
        User user = new User(id, upn, en.asBoolean(), emp);
        User seen = byId.get(id);
        if (seen == null) {
          byId.put(id, user);
          n.users++;
          if (n.users > props.maxUsers()) {
            throw new Failure(
                FailureClass.PAGE_LIMIT, "The directory is larger than the configured limit");
          }
        } else if (seen.equals(user)) {
          n.duplicates++;
        } else {
          throw new Failure(
              FailureClass.CONFLICTING_DATA,
              "The directory returned two different records for one user");
        }
      }
      url = next(page);
    }
    return byId;
  }

  // -------------------------------------------------------------------------------------- roles

  private Map<String, TreeSet<String>> roles(String token, Counters n) throws Failure {
    Map<String, TreeSet<String>> rolesOf = new LinkedHashMap<>();
    List<String[]> roleList = new ArrayList<>();
    String url = trim(props.graphBaseUrl()) + "/v1.0/directoryRoles?$select=id,displayName";
    while (url != null) {
      JsonNode page = page(url, token, n);
      for (JsonNode r : page.path("value")) {
        String id = text(r, "id");
        String name = text(r, "displayName");
        if (id == null || name == null || !GUID.matcher(id).matches() || unsafe(name)) {
          throw new Failure(FailureClass.INVALID_DATA, "A directory role record was invalid");
        }
        roleList.add(new String[] {id, name});
      }
      url = next(page);
    }
    for (String[] role : roleList) {
      n.roles++;
      String members =
          trim(props.graphBaseUrl()) + "/v1.0/directoryRoles/" + role[0] + "/members?$select=id";
      while (members != null) {
        JsonNode page = page(members, token, n);
        for (JsonNode m : page.path("value")) {
          String id = text(m, "id");
          if (id != null) {
            rolesOf.computeIfAbsent(id, k -> new TreeSet<>()).add(role[1]);
          }
        }
        members = next(page);
      }
    }
    return rolesOf;
  }

  // ------------------------------------------------------------------------------------ output

  private byte[] csv(Map<String, User> users, Map<String, TreeSet<String>> rolesOf) {
    StringBuilder sb = new StringBuilder(HEADER);
    users.values().stream()
        .sorted(Comparator.comparing(User::upn).thenComparing(User::id))
        .forEach(
            u -> {
              TreeSet<String> roles = rolesOf.get(u.id());
              boolean privileged = roles != null && !roles.isEmpty();
              sb.append("entra,")
                  .append(field(u.upn()))
                  .append(',')
                  .append(field(u.employeeId()))
                  .append(',')
                  .append(u.enabled() ? "ENABLED" : "DISABLED")
                  .append(',')
                  .append(privileged)
                  .append(',')
                  .append(field(privileged ? String.join(";", roles) : "User"))
                  .append(',')
                  .append(field(u.id()))
                  .append('\n');
            });
    return sb.toString().getBytes(StandardCharsets.UTF_8);
  }

  private static String field(String v) {
    if (v.contains(",") || v.contains("\"") || v.contains("\n") || v.contains("\r")) {
      return "\"" + v.replace("\"", "\"\"") + "\"";
    }
    return v;
  }

  /** A value that would be read as a formula, or contains a control character, is not accepted. */
  private static boolean unsafe(String v) {
    if (v.isEmpty()) {
      return false;
    }
    char first = v.charAt(0);
    if (first == '=' || first == '+' || first == '-' || first == '@' || first == '\t') {
      return true;
    }
    return v.chars().anyMatch(ch -> ch < 0x20 && ch != ' ');
  }

  // --------------------------------------------------------------------------------- transport

  private JsonNode page(String url, String token, Counters n) throws Failure {
    if (n.pages >= props.maxPages()) {
      throw new Failure(
          FailureClass.PAGE_LIMIT, "The directory has more pages than the configured limit");
    }
    HttpRequest req =
        HttpRequest.newBuilder(URI.create(url))
            .timeout(Duration.ofSeconds(props.requestTimeoutSeconds()))
            .header("Authorization", "Bearer " + token)
            .header("Accept", "application/json")
            .GET()
            .build();
    HttpResponse<String> r = send(req, n, false);
    int s = r.statusCode();
    if (s == 401) {
      throw new Failure(FailureClass.AUTH_FAILED, "The directory refused the access token");
    }
    if (s == 403) {
      throw new Failure(
          FailureClass.FORBIDDEN,
          "The application lacks a permission it needs to read the directory");
    }
    if (s >= 400) {
      throw new Failure(
          FailureClass.UNEXPECTED_RESPONSE, "The directory returned an unexpected error");
    }
    n.pages++;
    JsonNode body = parse(r.body());
    if (!body.has("value") || !body.get("value").isArray()) {
      throw new Failure(
          FailureClass.INVALID_DATA, "A page of the directory response was malformed");
    }
    return body;
  }

  /**
   * The next page link, only if it stays on the configured Graph host (the token goes nowhere
   * else).
   */
  private String next(JsonNode page) throws Failure {
    String link = text(page, "@odata.nextLink");
    if (link == null) {
      return null;
    }
    if (!link.startsWith(trim(props.graphBaseUrl()) + "/")) {
      throw new Failure(
          FailureClass.UNTRUSTED_LINK, "The directory pointed at an untrusted paging link");
    }
    return link;
  }

  /** One logical request with retry and backoff for throttling, 5xx and network errors. */
  private HttpResponse<String> send(HttpRequest req, Counters n, boolean token) throws Failure {
    int max = Math.max(1, props.maxAttempts());
    for (int attempt = 1; ; attempt++) {
      n.attempts++;
      HttpResponse<String> r;
      try {
        r = http.send(req, HttpResponse.BodyHandlers.ofString());
      } catch (IOException e) {
        if (attempt >= max) {
          throw new Failure(FailureClass.NETWORK_ERROR, "The directory could not be reached");
        }
        pause(backoff(attempt));
        continue;
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new Failure(FailureClass.NETWORK_ERROR, "The fetch was interrupted");
      }
      int s = r.statusCode();
      if (s == 429 || s == 503 || s == 500 || s == 502 || s == 504) {
        if (attempt >= max) {
          throw new Failure(
              s == 429 ? FailureClass.RATE_LIMITED : FailureClass.UNAVAILABLE,
              s == 429
                  ? "The directory kept throttling the requests"
                  : "The directory was unavailable");
        }
        long wait =
            r.headers().firstValue("Retry-After").map(EntraIdSnapshotSource::seconds).orElse(-1L);
        pause(wait >= 0 ? Math.min(wait, props.maxRetryAfterSeconds()) * 1000 : backoff(attempt));
        continue;
      }
      return r;
    }
  }

  private long backoff(int attempt) {
    return props.baseBackoffMillis() * (1L << Math.min(attempt - 1, 6));
  }

  private void pause(long millis) throws Failure {
    try {
      sleeper.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new Failure(FailureClass.NETWORK_ERROR, "The fetch was interrupted");
    }
  }

  private static long seconds(String v) {
    try {
      return Math.max(0, Long.parseLong(v.strip()));
    } catch (NumberFormatException e) {
      return -1;
    }
  }

  private JsonNode parse(String body) throws Failure {
    try {
      return json.readTree(body == null ? "" : body);
    } catch (JacksonException e) {
      throw new Failure(
          FailureClass.INVALID_DATA, "The directory returned something that is not JSON");
    }
  }

  private static String text(JsonNode n, String field) {
    JsonNode v = n.get(field);
    if (v == null || v.isNull() || !v.isString()) {
      return null;
    }
    String s = v.asString("").strip();
    return s.isEmpty() ? null : s;
  }

  private static String enc(String v) {
    return URLEncoder.encode(v, StandardCharsets.UTF_8);
  }

  private static String trim(String base) {
    return base.endsWith("/") ? base.substring(0, base.length() - 1) : base;
  }
}
