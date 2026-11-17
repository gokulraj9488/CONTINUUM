package com.continuum.platform.ai.provider;

import com.continuum.platform.secret.SecretProvider;
import java.time.Duration;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * OpenAI Chat Completions with structured output (response_format json_schema, strict). Plain HTTP,
 * no SDK; the key comes from the tenant's sealed credential or the platform secret store, never
 * from code or logs. Only the redacted, pseudonymised context package is ever sent.
 */
final class OpenAiModelProvider implements ModelProvider {

  private final ModelHttpClient http;
  private final SecretProvider secrets;
  private final String keyRef;
  private final JsonMapper json;

  OpenAiModelProvider(
      ModelHttpClient http, SecretProvider secrets, String keyRef, JsonMapper json) {
    this.http = http;
    this.secrets = secrets;
    this.keyRef = keyRef;
    this.json = json;
  }

  @Override
  public String id() {
    return "openai";
  }

  @Override
  public boolean hosted() {
    return true;
  }

  @Override
  public ProviderResponse generate(ProviderRequest request) throws ProviderFailure {
    String key = ProviderKeys.key(secrets, keyRef, id());
    ObjectNode body = json.createObjectNode();
    body.put("model", request.modelId());
    ArrayNode messages = body.putArray("messages");
    messages.addObject().put("role", "system").put("content", request.systemInstructions());
    messages.addObject().put("role", "user").put("content", request.userContent());
    body.put("max_completion_tokens", request.maxOutputTokens());
    if (request.temperature() != null) {
      body.put("temperature", request.temperature());
    }
    if (request.reasoningEffort() != null) {
      body.put("reasoning_effort", request.reasoningEffort());
    }
    body.put("store", false);
    ObjectNode format = body.putObject("response_format");
    if (request.nativeJsonSchema() && request.outputSchema() != null) {
      format.put("type", "json_schema");
      ObjectNode schema = format.putObject("json_schema");
      schema.put("name", "enrichment_output");
      schema.put("strict", true);
      schema.set("schema", ProviderSchemas.forGroqStrict(request.outputSchema()));
    } else {
      format.put("type", "json_object");
    }
    ModelHttpClient.HttpResult r =
        http.postJson(
            "/v1/chat/completions",
            Map.of("Authorization", "Bearer " + key),
            json.writeValueAsString(body),
            request.timeout());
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
    JsonNode u = root.path("usage");
    ProviderResponse.Usage usage =
        u.isObject()
            ? new ProviderResponse.Usage(
                u.path("prompt_tokens").asInt(0), u.path("completion_tokens").asInt(0), true)
            : null;
    JsonNode choice = root.path("choices").path(0);
    if (!choice.isObject()) {
      throw new ProviderFailure(
          ProviderFailure.Kind.MALFORMED,
          "NO_CHOICE",
          ProviderFailure.Billing.POSSIBLY_BILLED,
          usage);
    }
    if (!choice.path("message").path("refusal").isMissingNode()
        && !choice.path("message").path("refusal").isNull()) {
      throw new ProviderFailure(
          ProviderFailure.Kind.MALFORMED,
          "REFUSED",
          ProviderFailure.Billing.POSSIBLY_BILLED,
          usage);
    }
    String text = choice.path("message").path("content").asString("");
    if (text.length() > 65_536) {
      throw new ProviderFailure(
          ProviderFailure.Kind.MALFORMED,
          "OUTPUT_TOO_LARGE",
          ProviderFailure.Billing.POSSIBLY_BILLED,
          usage);
    }
    if (usage == null) {
      usage = new ProviderResponse.Usage(0, (int) Math.ceil(text.length() / 3.0), false);
    }
    return new ProviderResponse(
        text,
        choice.path("finish_reason").asString(""),
        usage,
        root.path("model").asString(null),
        root.path("id").asString(headerRequestId),
        latency);
  }
}
