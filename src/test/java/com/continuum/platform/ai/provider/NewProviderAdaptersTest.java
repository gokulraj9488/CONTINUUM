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
import tools.jackson.databind.json.JsonMapper;

/**
 * Contract tests for the OpenAI and Anthropic adapters against recorded response shapes served by a
 * local HTTP server: request format, key header, tenant credential precedence, structured output,
 * usage, malformed output, refusals and status mapping (invalid key, rate limit, overload,
 * timeout). No live call and no real key is involved; live calls need an operator's key and are
 * recorded separately.
 */
class NewProviderAdaptersTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private HttpServer server;
  private final AtomicReference<String> lastBody = new AtomicReference<>();
  private final AtomicReference<String> lastPath = new AtomicReference<>();
  private final AtomicReference<String> lastAuth = new AtomicReference<>();
  private final AtomicReference<String> lastApiKey = new AtomicReference<>();
  private final AtomicReference<String> lastVersion = new AtomicReference<>();

  private final SecretProvider secrets =
      ref ->
          List.of(new SecretVersion(1, "platform-key-not-real".getBytes(StandardCharsets.UTF_8)));

  @AfterEach
  void stop() {
    if (server != null) {
      server.stop(0);
    }
  }

  private ModelHttpClient serve(int status, String body, long delayMs) throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        ex -> {
          lastPath.set(ex.getRequestURI().getPath());
          lastAuth.set(ex.getRequestHeaders().getFirst("Authorization"));
          lastApiKey.set(ex.getRequestHeaders().getFirst("x-api-key"));
          lastVersion.set(ex.getRequestHeaders().getFirst("anthropic-version"));
          lastBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
          if (delayMs > 0) {
            try {
              Thread.sleep(delayMs);
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          }
          byte[] b = body.getBytes(StandardCharsets.UTF_8);
          ex.sendResponseHeaders(status, b.length);
          ex.getResponseBody().write(b);
          ex.close();
        });
    server.start();
    return ModelHttpClient.local("http://127.0.0.1:" + server.getAddress().getPort());
  }

  private static ProviderRequest request(String model, Duration timeout) {
    return new ProviderRequest(
        "inv-1",
        model,
        "SYSTEM INSTRUCTIONS",
        "<<<CONTEXT_PACKAGE\n{\"capability\":\"CONSEQUENCE_ANALYSIS\"}\nCONTEXT_PACKAGE>>>",
        JSON.readTree(
            "{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"a\"],\"properties\":{\"a\":{\"type\":\"string\"}}}"),
        true,
        512,
        0.2,
        null,
        timeout);
  }

  @Test
  void openAiSendsAStrictSchemaWithoutStorageAndParsesUsage() throws Exception {
    ModelHttpClient http =
        serve(
            200,
            "{\"id\":\"chatcmpl-1\",\"model\":\"gpt-test\",\"choices\":[{\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":\"{\\\"a\\\":\\\"x\\\"}\"}}],\"usage\":{\"prompt_tokens\":120,\"completion_tokens\":7}}",
            0);
    var p = new OpenAiModelProvider(http, secrets, "openai", JSON);
    var r = p.generate(request("gpt-test", Duration.ofSeconds(5)));
    assertThat(lastPath.get()).isEqualTo("/v1/chat/completions");
    assertThat(lastAuth.get()).isEqualTo("Bearer platform-key-not-real");
    var body = JSON.readTree(lastBody.get());
    assertThat(body.path("store").asBoolean(true)).isFalse();
    assertThat(body.path("response_format").path("type").asString()).isEqualTo("json_schema");
    assertThat(body.path("response_format").path("json_schema").path("strict").asBoolean())
        .isTrue();
    assertThat(body.path("messages").get(0).path("role").asString()).isEqualTo("system");
    assertThat(r.rawText()).isEqualTo("{\"a\":\"x\"}");
    assertThat(r.usage().inputTokens()).isEqualTo(120);
    assertThat(r.usage().reportedByProvider()).isTrue();
  }

  @Test
  void aTenantsOwnKeyIsUsedForItsCallOnly() throws Exception {
    ModelHttpClient http =
        serve(
            200, "{\"id\":\"x\",\"choices\":[{\"message\":{\"content\":\"{}\"}}],\"usage\":{}}", 0);
    var p = new OpenAiModelProvider(http, secrets, "openai", JSON);
    ProviderCallContext.with(
        new ProviderCallContext.Credential("openai", "tenant-key-not-real"),
        () -> {
          try {
            return p.generate(request("gpt-test", Duration.ofSeconds(5)));
          } catch (ProviderFailure e) {
            throw new IllegalStateException(e);
          }
        });
    assertThat(lastAuth.get()).isEqualTo("Bearer tenant-key-not-real");
    // A credential of another provider is not used.
    ProviderCallContext.with(
        new ProviderCallContext.Credential("anthropic", "other-provider-key"),
        () -> {
          try {
            return p.generate(request("gpt-test", Duration.ofSeconds(5)));
          } catch (ProviderFailure e) {
            throw new IllegalStateException(e);
          }
        });
    assertThat(lastAuth.get()).isEqualTo("Bearer platform-key-not-real");
    assertThat(new ProviderCallContext.Credential("openai", "secret").toString())
        .doesNotContain("secret");
  }

  @Test
  void openAiRefusalsAndStatusesAreTypedFailures() throws Exception {
    var refused =
        new OpenAiModelProvider(
            serve(
                200,
                "{\"choices\":[{\"message\":{\"content\":null,\"refusal\":\"I cannot\"}}]}",
                0),
            secrets,
            "openai",
            JSON);
    assertThatThrownBy(() -> refused.generate(request("m", Duration.ofSeconds(5))))
        .isInstanceOf(ProviderFailure.class)
        .hasFieldOrPropertyWithValue("kind", ProviderFailure.Kind.MALFORMED);
    stop();
    var invalidKey =
        new OpenAiModelProvider(serve(401, "{\"error\":{}}", 0), secrets, "openai", JSON);
    assertThatThrownBy(() -> invalidKey.generate(request("m", Duration.ofSeconds(5))))
        .isInstanceOf(ProviderFailure.class)
        .hasFieldOrPropertyWithValue("kind", ProviderFailure.Kind.PERMANENT);
    stop();
    var limited = new OpenAiModelProvider(serve(429, "{}", 0), secrets, "openai", JSON);
    assertThatThrownBy(() -> limited.generate(request("m", Duration.ofSeconds(5))))
        .isInstanceOf(ProviderFailure.class)
        .hasFieldOrPropertyWithValue("kind", ProviderFailure.Kind.TRANSIENT);
    stop();
    var malformed = new OpenAiModelProvider(serve(200, "not json", 0), secrets, "openai", JSON);
    assertThatThrownBy(() -> malformed.generate(request("m", Duration.ofSeconds(5))))
        .isInstanceOf(ProviderFailure.class)
        .hasFieldOrPropertyWithValue("kind", ProviderFailure.Kind.MALFORMED);
  }

  @Test
  void anthropicForcesTheSchemaToolAndReadsItsInput() throws Exception {
    ModelHttpClient http =
        serve(
            200,
            "{\"id\":\"msg_1\",\"model\":\"claude-test\",\"stop_reason\":\"tool_use\",\"content\":[{\"type\":\"tool_use\",\"name\":\"record_enrichment\",\"input\":{\"a\":\"x\"}}],\"usage\":{\"input_tokens\":200,\"output_tokens\":9}}",
            0);
    var p = new AnthropicModelProvider(http, secrets, "anthropic", JSON);
    var r = p.generate(request("claude-test", Duration.ofSeconds(5)));
    assertThat(lastPath.get()).isEqualTo("/v1/messages");
    assertThat(lastApiKey.get()).isEqualTo("platform-key-not-real");
    assertThat(lastVersion.get()).isEqualTo(AnthropicModelProvider.VERSION);
    var body = JSON.readTree(lastBody.get());
    assertThat(body.path("tool_choice").path("type").asString()).isEqualTo("tool");
    assertThat(body.path("tools").get(0).path("input_schema").path("type").asString())
        .isEqualTo("object");
    assertThat(body.path("system").asString()).isEqualTo("SYSTEM INSTRUCTIONS");
    assertThat(JSON.readTree(r.rawText()).path("a").asString()).isEqualTo("x");
    assertThat(r.usage().outputTokens()).isEqualTo(9);
  }

  @Test
  void anthropicOverloadIsTransientAndEmptyContentIsMalformedAndSlowCallsTimeOut()
      throws Exception {
    var overloaded = new AnthropicModelProvider(serve(529, "{}", 0), secrets, "anthropic", JSON);
    assertThatThrownBy(() -> overloaded.generate(request("m", Duration.ofSeconds(5))))
        .isInstanceOf(ProviderFailure.class)
        .hasFieldOrPropertyWithValue("kind", ProviderFailure.Kind.TRANSIENT);
    stop();
    var empty =
        new AnthropicModelProvider(serve(200, "{\"content\":[]}", 0), secrets, "anthropic", JSON);
    assertThatThrownBy(() -> empty.generate(request("m", Duration.ofSeconds(5))))
        .isInstanceOf(ProviderFailure.class)
        .hasFieldOrPropertyWithValue("kind", ProviderFailure.Kind.MALFORMED);
    stop();
    var slow =
        new AnthropicModelProvider(
            serve(200, "{\"content\":[]}", 2_500), secrets, "anthropic", JSON);
    assertThatThrownBy(() -> slow.generate(request("m", Duration.ofSeconds(1))))
        .isInstanceOf(ProviderFailure.class)
        .hasFieldOrPropertyWithValue("kind", ProviderFailure.Kind.TRANSIENT);
  }
}
