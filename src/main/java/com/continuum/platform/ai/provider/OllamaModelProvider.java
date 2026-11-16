package com.continuum.platform.ai.provider;

import java.time.Duration;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The optional local provider: Ollama {@code /api/chat} on a loopback or private address (nothing
 * leaves the host). A JSON schema in {@code format} needs Ollama 0.5.0 or later. It is not one of
 * the two commercial providers ADR-007 requires and is not on the acceptance path unless it passes
 * the same evaluation gates.
 */
final class OllamaModelProvider implements ModelProvider {

  private final ModelHttpClient http;
  private final JsonMapper json;

  OllamaModelProvider(ModelHttpClient http, JsonMapper json) {
    this.http = http;
    this.json = json;
  }

  @Override
  public String id() {
    return "ollama";
  }

  @Override
  public boolean hosted() {
    return false;
  }

  @Override
  public ProviderResponse generate(ProviderRequest request) throws ProviderFailure {
    ObjectNode body = json.createObjectNode();
    body.put("model", request.modelId());
    body.put("stream", false);
    ArrayNode messages = body.putArray("messages");
    messages.addObject().put("role", "system").put("content", request.systemInstructions());
    messages.addObject().put("role", "user").put("content", request.userContent());
    if (request.nativeJsonSchema() && request.outputSchema() != null) {
      body.set("format", ProviderSchemas.forOllama(request.outputSchema()));
    } else {
      body.put("format", "json");
    }
    ObjectNode options = body.putObject("options");
    if (request.temperature() != null) {
      options.put("temperature", request.temperature());
    }
    options.put("num_predict", request.maxOutputTokens());
    ModelHttpClient.HttpResult r =
        http.postJson("/api/chat", Map.of(), json.writeValueAsString(body), request.timeout());
    if (r.status() != 200) {
      ProviderFailure f = ModelHttpClient.statusFailure(r.status());
      // Local calls are never billed.
      throw new ProviderFailure(f.kind(), f.code(), ProviderFailure.Billing.NOT_BILLED);
    }
    return parse(r.body(), r.latency());
  }

  ProviderResponse parse(String responseBody, Duration latency) throws ProviderFailure {
    JsonNode root;
    try {
      root = json.readTree(responseBody);
    } catch (JacksonException e) {
      throw new ProviderFailure(
          ProviderFailure.Kind.MALFORMED, "ENVELOPE", ProviderFailure.Billing.NOT_BILLED);
    }
    String text = root.path("message").path("content").asString("");
    if (text.length() > 65_536) {
      throw new ProviderFailure(
          ProviderFailure.Kind.MALFORMED, "OUTPUT_TOO_LARGE", ProviderFailure.Billing.NOT_BILLED);
    }
    boolean reported = root.has("prompt_eval_count") || root.has("eval_count");
    ProviderResponse.Usage usage =
        new ProviderResponse.Usage(
            root.path("prompt_eval_count").asInt(0),
            reported ? root.path("eval_count").asInt(0) : (int) Math.ceil(text.length() / 3.0),
            reported);
    return new ProviderResponse(
        text,
        root.path("done_reason").asString(""),
        usage,
        root.path("model").asString(null),
        null,
        latency);
  }
}
