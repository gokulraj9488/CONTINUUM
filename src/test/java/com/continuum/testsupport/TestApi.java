package com.continuum.testsupport;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/**
 * A minimal real HTTP client against the running application (no mock MVC): what a customer's tool
 * would do.
 */
public final class TestApi {

  public record Response(int status, String body, Map<String, List<String>> headers) {

    @SuppressWarnings("unchecked")
    public Map<String, Object> map() {
      return JSON.readValue(body, Map.class);
    }

    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> list() {
      return JSON.readValue(body, List.class);
    }

    public String header(String name) {
      return headers.entrySet().stream()
          .filter(e -> e.getKey().equalsIgnoreCase(name))
          .map(e -> e.getValue().get(0))
          .findFirst()
          .orElse(null);
    }
  }

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final HttpClient client = HttpClient.newHttpClient();
  private final String base;

  public TestApi(int port) {
    this.base = "http://localhost:" + port;
  }

  public Response get(String token, String path) {
    return send(request(token, path).GET().build());
  }

  public Response post(String token, String path, Object body) {
    String json = body == null ? "" : body instanceof String s ? s : JSON.writeValueAsString(body);
    return send(
        request(token, path)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json))
            .build());
  }

  public Response postWithHeaders(String token, String path, Object body, String... headers) {
    String json = body instanceof String s ? s : JSON.writeValueAsString(body);
    HttpRequest.Builder b = request(token, path).header("Content-Type", "application/json");
    for (int i = 0; i < headers.length; i += 2) {
      b.header(headers[i], headers[i + 1]);
    }
    return send(b.POST(HttpRequest.BodyPublishers.ofString(json)).build());
  }

  public Response getWithHeaders(String token, String path, String... headers) {
    HttpRequest.Builder b = request(token, path);
    for (int i = 0; i < headers.length; i += 2) {
      b.header(headers[i], headers[i + 1]);
    }
    return send(b.GET().build());
  }

  public Response put(String token, String path, Object body) {
    String json = body instanceof String s ? s : JSON.writeValueAsString(body);
    return send(
        request(token, path)
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(json))
            .build());
  }

  public Response put(String token, String path) {
    return send(request(token, path).PUT(HttpRequest.BodyPublishers.noBody()).build());
  }

  private HttpRequest.Builder request(String token, String path) {
    HttpRequest.Builder b =
        HttpRequest.newBuilder(URI.create(base + path))
            .header("Accept", "application/json, application/problem+json");
    if (token != null) {
      b.header("Authorization", "Bearer " + token);
    }
    return b;
  }

  private Response send(HttpRequest request) {
    try {
      HttpResponse<String> r = client.send(request, HttpResponse.BodyHandlers.ofString());
      return new Response(r.statusCode(), r.body(), r.headers().map());
    } catch (IOException | InterruptedException e) {
      throw new IllegalStateException(e);
    }
  }
}
