package com.continuum.platform.ai.provider;

import com.continuum.platform.secret.SecretProvider;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Google Gemini through the Developer API {@code models.generateContent} (REST, no SDK).
 *
 * <p>Request: {@code systemInstruction} carries the template's fixed instructions; {@code contents}
 * carries the package model view; {@code generationConfig} sets JSON output, the output token limit
 * (which includes thinking tokens), the response schema and, when the catalogue entry says so, the
 * thinking level. {@code store: false} asks the provider not to keep the request in its optional
 * request logs.
 *
 * <p>Response: the text of the first candidate's non-thought parts. A prompt block or a safety
 * finish is a refusal. Output tokens include thinking tokens, because both are billed.
 *
 * <p>Provider facts were verified against the provider's documentation on 2026-11-15 and must be
 * re-verified before use (items V1 and V2 of the Phase 5 AI security model).
 */
final class GeminiModelProvider implements ModelProvider {

  private static final Pattern MODEL = Pattern.compile("^[a-z0-9][a-z0-9.-]{1,80}$");
  private static final Set<String> SAFETY_FINISH =
      Set.of("SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "RECITATION", "IMAGE_SAFETY");

  private final ModelHttpClient http;
  private final SecretProvider secrets;
  private final String keyRef;
  private final String apiVersion;
  private final boolean disableRequestLogging;
  private final JsonMapper json;

  GeminiModelProvider(
      ModelHttpClient http,
      SecretProvider secrets,
      String keyRef,
      String apiVersion,
      boolean disableRequestLogging,
      JsonMapper json) {
    if (!"v1beta".equals(apiVersion) && !"v1".equals(apiVersion)) {
      throw new IllegalStateException(
          "continuum.ai.providers.gemini.api-version must be v1 or v1beta");
    }
    this.http = http;
    this.secrets = secrets;
    this.keyRef = keyRef;
    this.apiVersion = apiVersion;
    this.disableRequestLogging = disableRequestLogging;
    this.json = json;
  }

  @Override
  public String id() {
    return "gemini";
  }

  @Override
  public boolean hosted() {
    return true;
  }

  @Override
  public ProviderResponse generate(ProviderRequest request) throws ProviderFailure {
    if (!MODEL.matcher(request.modelId()).matches()) {
      throw new ProviderFailure(
          ProviderFailure.Kind.PERMANENT, "MODEL_ID_INVALID", ProviderFailure.Billing.NOT_BILLED);
    }
    String key = ProviderKeys.key(secrets, keyRef, id());
    ObjectNode body = json.createObjectNode();
    body.putObject("systemInstruction")
        .putArray("parts")
        .addObject()
        .put("text", request.systemInstructions());
    ObjectNode content = body.putArray("contents").addObject();
    content.put("role", "user");
    content.putArray("parts").addObject().put("text", request.userContent());
    ObjectNode config = body.putObject("generationConfig");
    if (request.temperature() != null) {
      config.put("temperature", request.temperature());
    }
    config.put("maxOutputTokens", request.maxOutputTokens());
    config.put("responseMimeType", "application/json");
    if (request.nativeJsonSchema() && request.outputSchema() != null) {
      config.set("responseJsonSchema", ProviderSchemas.forGemini(request.outputSchema()));
    }
    if (request.reasoningEffort() != null) {
      config.putObject("thinkingConfig").put("thinkingLevel", request.reasoningEffort());
    }
    if (disableRequestLogging) {
      body.put("store", false);
    }
    ModelHttpClient.HttpResult r =
        http.postJson(
            "/" + apiVersion + "/models/" + request.modelId() + ":generateContent",
            Map.of("x-goog-api-key", key),
            json.writeValueAsString(body),
            request.timeout());
    if (r.status() == 402) {
      // prepaid credits used up: retrying does not help
      throw new ProviderFailure(
          ProviderFailure.Kind.PERMANENT, "CREDITS_EXHAUSTED", ProviderFailure.Billing.NOT_BILLED);
    }
    if (r.status() != 200) {
      throw ModelHttpClient.statusFailure(r.status());
    }
    return parse(r.body(), r.requestIdHeader(), r.latency());
  }

  ProviderResponse parse(String responseBody, String headerRequestId, Duration latency)
      throws ProviderFailure {
    JsonNode root;
    try {
      root = json.readTree(responseBody);
    } catch (JacksonException e) {
      throw new ProviderFailure(
          ProviderFailure.Kind.MALFORMED, "ENVELOPE", ProviderFailure.Billing.POSSIBLY_BILLED);
    }
    JsonNode usageNode = root.path("usageMetadata");
    ProviderResponse.Usage usage = null;
    if (usageNode.isObject()) {
      int in = usageNode.path("promptTokenCount").asInt(0);
      int out =
          usageNode.path("candidatesTokenCount").asInt(0)
              + usageNode.path("thoughtsTokenCount").asInt(0);
      usage = new ProviderResponse.Usage(in, out, true);
    }
    String blocked = root.path("promptFeedback").path("blockReason").asString("");
    if (!blocked.isEmpty()) {
      throw new ProviderFailure(
          ProviderFailure.Kind.REFUSED,
          "PROMPT_BLOCKED",
          ProviderFailure.Billing.POSSIBLY_BILLED,
          usage);
    }
    JsonNode candidate = root.path("candidates").path(0);
    if (!candidate.isObject()) {
      throw new ProviderFailure(
          ProviderFailure.Kind.MALFORMED,
          "NO_CANDIDATE",
          ProviderFailure.Billing.POSSIBLY_BILLED,
          usage);
    }
    String finish = candidate.path("finishReason").asString("");
    if (SAFETY_FINISH.contains(finish)) {
      throw new ProviderFailure(
          ProviderFailure.Kind.REFUSED, "SAFETY", ProviderFailure.Billing.POSSIBLY_BILLED, usage);
    }
    StringBuilder text = new StringBuilder();
    for (JsonNode part : candidate.path("content").path("parts")) {
      if (part.path("thought").asBoolean(false)) {
        continue;
      }
      if (part.has("text")) {
        text.append(part.path("text").asString(""));
      }
    }
    if (text.length() > 65_536) {
      throw new ProviderFailure(
          ProviderFailure.Kind.MALFORMED,
          "OUTPUT_TOO_LARGE",
          ProviderFailure.Billing.POSSIBLY_BILLED,
          usage);
    }
    if (usage == null) {
      usage =
          new ProviderResponse.Usage(
              0,
              (int) Math.ceil(text.toString().getBytes(StandardCharsets.UTF_8).length / 3.0),
              false);
    }
    String modelVersion = root.path("modelVersion").asString(null);
    String responseId = root.path("responseId").asString(headerRequestId);
    return new ProviderResponse(text.toString(), finish, usage, modelVersion, responseId, latency);
  }
}
