package com.continuum.platform.ai.provider;

import com.continuum.platform.secret.SecretProvider;
import java.time.Duration;
import java.util.Map;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Anthropic Messages API. Structured output is obtained by forcing a single tool whose input schema
 * is the capability's output schema ({@code tool_choice} of type tool); the tool input is the
 * answer. Plain HTTP, no SDK; header {@code anthropic-version: 2023-06-01}.
 */
final class AnthropicModelProvider implements ModelProvider {

  static final String VERSION = "2023-06-01";
  private static final String TOOL = "record_enrichment";

  private final ModelHttpClient http;
  private final SecretProvider secrets;
  private final String keyRef;
  private final JsonMapper json;

  AnthropicModelProvider(
      ModelHttpClient http, SecretProvider secrets, String keyRef, JsonMapper json) {
    this.http = http;
    this.secrets = secrets;
    this.keyRef = keyRef;
    this.json = json;
  }

  @Override
  public String id() {
    return "anthropic";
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
    body.put("max_tokens", request.maxOutputTokens());
    body.put("system", request.systemInstructions());
    if (request.temperature() != null) {
      body.put("temperature", request.temperature());
    }
    body.putArray("messages").addObject().put("role", "user").put("content", request.userContent());
    if (request.outputSchema() != null) {
      ObjectNode tool = body.putArray("tools").addObject();
      tool.put("name", TOOL);
      tool.put("description", "Record the enrichment exactly in this structure.");
      tool.set("input_schema", request.outputSchema());
      ObjectNode choice = body.putObject("tool_choice");
      choice.put("type", "tool");
      choice.put("name", TOOL);
    }
    ModelHttpClient.HttpResult r =
        http.postJson(
            "/v1/messages",
            Map.of("x-api-key", key, "anthropic-version", VERSION),
            json.writeValueAsString(body),
            request.timeout());
    if (r.status() == 529) {
      throw new ProviderFailure(
          ProviderFailure.Kind.TRANSIENT, "OVERLOADED", ProviderFailure.Billing.NOT_BILLED);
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
    JsonNode u = root.path("usage");
    ProviderResponse.Usage usage =
        u.isObject()
            ? new ProviderResponse.Usage(
                u.path("input_tokens").asInt(0), u.path("output_tokens").asInt(0), true)
            : null;
    String text = null;
    for (JsonNode block : root.path("content")) {
      if ("tool_use".equals(block.path("type").asString(""))
          && TOOL.equals(block.path("name").asString(""))) {
        text = json.writeValueAsString(block.path("input"));
        break;
      }
      if (text == null && "text".equals(block.path("type").asString(""))) {
        text = block.path("text").asString("");
      }
    }
    if (text == null) {
      throw new ProviderFailure(
          ProviderFailure.Kind.MALFORMED,
          "NO_CONTENT",
          ProviderFailure.Billing.POSSIBLY_BILLED,
          usage);
    }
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
        root.path("stop_reason").asString(""),
        usage,
        root.path("model").asString(null),
        root.path("id").asString(headerRequestId),
        latency);
  }
}
