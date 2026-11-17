package com.continuum.platform.ai.provider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.continuum.platform.secret.SecretProvider;
import com.continuum.platform.secret.SecretVersion;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Adapter contract tests (WP4) against recorded provider responses served by a local HTTP server:
 * request format, key header, response parsing, usage, refusals and status mapping. No live call
 * and no key is involved; live behaviour is verified by the recorded live evaluation run.
 */
class ProviderAdaptersTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private HttpServer server;
  private final AtomicReference<String> lastBody = new AtomicReference<>();
  private final AtomicReference<String> lastPath = new AtomicReference<>();
  private final AtomicReference<String> lastKeyHeader = new AtomicReference<>();
  private final AtomicReference<String> lastAuth = new AtomicReference<>();

  private final SecretProvider secrets =
      ref -> List.of(new SecretVersion(1, "test-key-not-real".getBytes(StandardCharsets.UTF_8)));

  @AfterEach
  void stop() {
    if (server != null) {
      server.stop(0);
    }
  }

  private ModelHttpClient serve(int status, String body) throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        ex -> {
          lastPath.set(ex.getRequestURI().getPath());
          lastKeyHeader.set(ex.getRequestHeaders().getFirst("x-goog-api-key"));
          lastAuth.set(ex.getRequestHeaders().getFirst("Authorization"));
          lastBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          byte[] b = body.getBytes(StandardCharsets.UTF_8);
          ex.sendResponseHeaders(status, b.length);
          ex.getResponseBody().write(b);
          ex.close();
        });
    server.start();
    return ModelHttpClient.local("http://127.0.0.1:" + server.getAddress().getPort());
  }

  private static ProviderRequest request(String model) {
    return new ProviderRequest(
        "inv-1",
        model,
        "SYSTEM INSTRUCTIONS",
        "<<<CONTEXT_PACKAGE\n{\"capability\":\"CONSEQUENCE_ANALYSIS\"}\nCONTEXT_PACKAGE>>>",
        JSON.readTree(
            "{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"a\"],\"properties\":{\"a\":{\"type\":\"string\",\"pattern\":\"^x$\",\"maxLength\":3}}}"),
        true,
        512,
        0.2,
        "LOW",
        Duration.ofSeconds(5));
  }

  @Test
  void geminiSendsInstructionsSeparatelyWithSchemaKeyAndNoStorageAndParsesUsage() throws Exception {
    ModelHttpClient http =
        serve(
            200,
            """
            {"candidates":[{"content":{"parts":[{"text":"thinking","thought":true},{"text":"{\\"ok\\":true}"}]},
              "finishReason":"STOP"}],
             "usageMetadata":{"promptTokenCount":120,"candidatesTokenCount":30,"thoughtsTokenCount":12},
             "modelVersion":"gemini-3.5-flash-lite-001","responseId":"resp-1"}
            """);
    var gemini = new GeminiModelProvider(http, secrets, "gemini", "v1beta", true, JSON);
    ProviderResponse r = gemini.generate(request("gemini-3.5-flash-lite"));
    assertThat(lastPath.get()).isEqualTo("/v1beta/models/gemini-3.5-flash-lite:generateContent");
    assertThat(lastKeyHeader.get()).isEqualTo("test-key-not-real");
    JsonNode sent = JSON.readTree(lastBody.get());
    assertThat(sent.path("systemInstruction").path("parts").get(0).path("text").asString())
        .isEqualTo("SYSTEM INSTRUCTIONS");
    assertThat(sent.path("contents").get(0).path("parts").get(0).path("text").asString())
        .contains("CONTEXT_PACKAGE");
    assertThat(sent.path("generationConfig").path("responseMimeType").asString())
        .isEqualTo("application/json");
    assertThat(
            sent.path("generationConfig")
                .path("responseJsonSchema")
                .path("properties")
                .path("a")
                .has("pattern"))
        .isFalse();
    assertThat(
            sent.path("generationConfig").path("thinkingConfig").path("thinkingLevel").asString())
        .isEqualTo("LOW");
    assertThat(sent.path("store").asBoolean(true)).isFalse();
    assertThat(r.rawText()).isEqualTo("{\"ok\":true}");
    assertThat(r.usage().inputTokens()).isEqualTo(120);
    assertThat(r.usage().outputTokens()).isEqualTo(42);
    assertThat(r.reportedModelVersion()).isEqualTo("gemini-3.5-flash-lite-001");
  }

  @Test
  void geminiPromptBlocksAndSafetyStopsAreRefusals() throws Exception {
    var blocked =
        new GeminiModelProvider(
            serve(
                200,
                "{\"promptFeedback\":{\"blockReason\":\"SAFETY\"},\"usageMetadata\":{\"promptTokenCount\":9}}"),
            secrets,
            "gemini",
            "v1beta",
            true,
            JSON);
    assertThatThrownBy(() -> blocked.generate(request("gemini-3.5-flash-lite")))
        .isInstanceOfSatisfying(
            ProviderFailure.class,
            f -> {
              assertThat(f.kind()).isEqualTo(ProviderFailure.Kind.REFUSED);
              assertThat(f.reportedUsage().inputTokens()).isEqualTo(9);
            });
  }

  @Test
  void groqUsesStrictJsonSchemaMaxCompletionTokensAndBearerKey() throws Exception {
    ModelHttpClient http =
        serve(
            200,
            """
            {"id":"chatcmpl-1","model":"openai/gpt-oss-120b","x_groq":{"id":"req_1"},
             "choices":[{"message":{"role":"assistant","content":"{\\"ok\\":true}"},"finish_reason":"stop"}],
             "usage":{"prompt_tokens":200,"completion_tokens":50}}
            """);
    var groq = new GroqModelProvider(http, secrets, "groq", JSON);
    ProviderResponse r = groq.generate(request("openai/gpt-oss-120b"));
    assertThat(lastPath.get()).isEqualTo("/openai/v1/chat/completions");
    assertThat(lastAuth.get()).isEqualTo("Bearer test-key-not-real");
    JsonNode sent = JSON.readTree(lastBody.get());
    assertThat(sent.path("messages").get(0).path("role").asString()).isEqualTo("system");
    assertThat(sent.path("max_completion_tokens").asInt()).isEqualTo(512);
    assertThat(sent.path("response_format").path("type").asString()).isEqualTo("json_schema");
    assertThat(sent.path("response_format").path("json_schema").path("strict").asBoolean())
        .isTrue();
    assertThat(sent.path("include_reasoning").asBoolean(true)).isFalse();
    assertThat(r.usage().inputTokens()).isEqualTo(200);
    assertThat(r.providerRequestId()).isEqualTo("req_1");
    assertThat(r.finishReason()).isEqualTo("stop");
  }

  @Test
  void statusesMapToFailureKindsWithConservativeBilling() throws Exception {
    var rateLimited =
        new GroqModelProvider(
            serve(429, "{\"error\":{\"message\":\"slow down\"}}"), secrets, "groq", JSON);
    assertThatThrownBy(() -> rateLimited.generate(request("m")))
        .isInstanceOfSatisfying(
            ProviderFailure.class,
            f -> {
              assertThat(f.kind()).isEqualTo(ProviderFailure.Kind.TRANSIENT);
              assertThat(f.billing()).isEqualTo(ProviderFailure.Billing.NOT_BILLED);
            });
    stop();
    var serverError = new GroqModelProvider(serve(503, "unavailable"), secrets, "groq", JSON);
    assertThatThrownBy(() -> serverError.generate(request("m")))
        .isInstanceOfSatisfying(
            ProviderFailure.class,
            f -> assertThat(f.billing()).isEqualTo(ProviderFailure.Billing.POSSIBLY_BILLED));
    stop();
    var auth = new GroqModelProvider(serve(401, "{}"), secrets, "groq", JSON);
    assertThatThrownBy(() -> auth.generate(request("m")))
        .isInstanceOfSatisfying(
            ProviderFailure.class,
            f -> assertThat(f.kind()).isEqualTo(ProviderFailure.Kind.PERMANENT));
    stop();
    var schemaMiss =
        new GroqModelProvider(
            serve(400, "{\"error\":{\"code\":\"json_validate_failed\"}}"), secrets, "groq", JSON);
    assertThatThrownBy(() -> schemaMiss.generate(request("m")))
        .isInstanceOfSatisfying(
            ProviderFailure.class,
            f -> assertThat(f.kind()).isEqualTo(ProviderFailure.Kind.MALFORMED));
  }

  @Test
  void ollamaIsLocalOnlyUsesFormatSchemaAndIsNeverBilled() throws Exception {
    ModelHttpClient http =
        serve(
            200,
            "{\"model\":\"llama\",\"message\":{\"content\":\"{}\"},\"done_reason\":\"stop\",\"prompt_eval_count\":10,\"eval_count\":3}");
    var ollama = new OllamaModelProvider(http, JSON);
    ProviderResponse r = ollama.generate(request("llama3.1:8b"));
    assertThat(lastPath.get()).isEqualTo("/api/chat");
    JsonNode sent = JSON.readTree(lastBody.get());
    assertThat(sent.path("stream").asBoolean(true)).isFalse();
    assertThat(sent.path("format").path("type").asString()).isEqualTo("object");
    assertThat(sent.path("options").path("num_predict").asInt()).isEqualTo(512);
    assertThat(r.usage().outputTokens()).isEqualTo(3);
    assertThatThrownBy(() -> ModelHttpClient.local("http://8.8.8.8:11434"))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void hostedProvidersRequireHttpsAndNoMissingKeyIsEverSent() {
    assertThatThrownBy(() -> ModelHttpClient.hosted("http://api.groq.com"))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> ModelHttpClient.hosted("https://user:pw@api.groq.com"))
        .isInstanceOf(IllegalStateException.class);
    var noKey =
        new GroqModelProvider(
            ModelHttpClient.hosted("https://api.groq.com"), ref -> List.of(), "groq", JSON);
    assertThatThrownBy(() -> noKey.generate(request("m")))
        .isInstanceOfSatisfying(
            ProviderFailure.class, f -> assertThat(f.code()).isEqualTo("KEY_MISSING"));
  }

  /**
   * Reviewer finding D6: the request timeout of Java's HTTP client ends when the response headers
   * arrive, so a provider that sends headers and then stalls the body held the worker thread with
   * no deadline. The whole exchange, body included, must end within the request timeout.
   */
  @Test
  void aProviderThatStallsTheResponseBodyTimesOutWithinTheRequestTimeout() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        ex -> {
          ex.getRequestBody().readAllBytes();
          ex.sendResponseHeaders(200, 1000);
          ex.getResponseBody().write("{\"mod".getBytes(StandardCharsets.UTF_8));
          ex.getResponseBody().flush();
          try {
            Thread.sleep(4_000);
          } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
          }
          ex.close();
        });
    server.start();
    ModelHttpClient http =
        ModelHttpClient.local("http://127.0.0.1:" + server.getAddress().getPort());
    long t0 = System.nanoTime();
    assertThatThrownBy(
            () -> http.postJson("/api/chat", java.util.Map.of(), "{}", Duration.ofSeconds(1)))
        .isInstanceOf(ProviderFailure.class)
        .satisfies(
            e -> {
              assertThat(((ProviderFailure) e).code()).isEqualTo("TIMEOUT");
              assertThat(((ProviderFailure) e).billing())
                  .isEqualTo(ProviderFailure.Billing.POSSIBLY_BILLED);
            });
    assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofMillis(2_500));
  }
}
