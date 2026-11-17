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
 * Groq through its OpenAI-compatible Chat Completions API (REST, no SDK).
 *
 * <p>Request: a system message with the template's fixed instructions and a user message with the
 * package model view; {@code max_completion_tokens}; {@code response_format} as a strict JSON
 * schema where the catalogue entry supports it (constrained decoding), otherwise JSON-object mode.
 * For reasoning models the reasoning effort is set and the reasoning text is not returned.
 *
 * <p>Response: {@code choices[0].message.content}; {@code usage.prompt_tokens} and {@code
 * usage.completion_tokens} (reasoning tokens are part of the completion and are billed).
 *
 * <p>Provider facts were verified against the provider's documentation on 2026-11-15 and must be
 * re-verified before use (items V3 and V4 of the Phase 5 AI security model).
 */
final class GroqModelProvider implements ModelProvider {

  private final ModelHttpClient http;
  private final SecretProvider secrets;
  private final String keyRef;
  private final JsonMapper json;

  GroqModelProvider(ModelHttpClient http, SecretProvider secrets, String keyRef, JsonMapper json) {
    this.http = http;
    this.secrets = secrets;
    this.keyRef = keyRef;
    this.json = json;
  }

  @Override
  public String id() {
    return "groq";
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
    if (request.reasoningEffort() != null) {
      body.put("reasoning_effort", request.reasoningEffort());
      body.put("include_reasoning", false);
    }
    ModelHttpClient.HttpResult r =
        http.postJson(
            "/openai/v1/chat/completions",
            Map.of("Authorization", "Bearer " + key),
            json.writeValueAsString(body),
            request.timeout());
    if (r.status() == 498) {
      throw new ProviderFailure(
          ProviderFailure.Kind.TRANSIENT, "CAPACITY", ProviderFailure.Billing.NOT_BILLED);
    }
    if (r.status() == 400 && outputFailedSchema(r.body())) {
      throw new ProviderFailure(
          ProviderFailure.Kind.MALFORMED,
          "OUTPUT_SCHEMA_MISMATCH",
          ProviderFailure.Billing.POSSIBLY_BILLED);
    }
    if (r.status() != 200) {
      throw ModelHttpClient.statusFailure(r.status());
    }
    return parse(r.body(), r.requestIdHeader(), r.latency());
  }

  /** The provider rejected its own generated output against the schema (best-effort mode). */
  private boolean outputFailedSchema(String responseBody) {
    try {
      JsonNode error = json.readTree(responseBody).path("error");
      String code = error.path("code").asString("");
      return "json_validate_failed".equals(code);
    } catch (JacksonException e) {
      return false;
    }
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
    String requestId =
        root.path("x_groq").path("id").asString(root.path("id").asString(headerRequestId));
    return new ProviderResponse(
        text,
        choice.path("finish_reason").asString(""),
        usage,
        root.path("model").asString(null),
        requestId,
        latency);
  }
}
