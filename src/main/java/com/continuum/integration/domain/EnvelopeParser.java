package com.continuum.integration.domain;

import com.continuum.integration.domain.CanonicalEvent.SubjectRef;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Strict parser and validator for the canonical envelope. It is a pure function of the bytes: no
 * tenant is chosen here, no clock is read, nothing is written. Every refusal is an {@link
 * EnvelopeException} with a stable code.
 */
public final class EnvelopeParser {

  private static final Set<String> ALLOWED =
      Set.of(
          "specversion",
          "id",
          "source",
          "type",
          "time",
          "datacontenttype",
          "data",
          "sourcesystem",
          "connectorversion",
          "dedupkey",
          "schemaversion",
          "correlationid",
          "subjectrefs",
          "tenantid");
  private static final Pattern SOURCE_KEY = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,62}$");
  private static final Pattern VERSION = Pattern.compile("^(\\d{1,3})\\.(\\d{1,3})$");
  private static final int MAX_TEXT = 256;

  private final JsonMapper json;
  private final int maxBytes;

  public EnvelopeParser(JsonMapper json, int maxBytes) {
    this.json = json;
    this.maxBytes = maxBytes;
  }

  public CanonicalEvent parse(byte[] body) {
    if (body == null || body.length == 0) {
      throw new EnvelopeException("ENVELOPE_EMPTY", "The request body is empty");
    }
    if (body.length > maxBytes) {
      throw new EnvelopeException("ENVELOPE_TOO_LARGE", "The event is too large");
    }
    JsonNode root;
    try {
      root = json.readTree(new String(body, StandardCharsets.UTF_8));
    } catch (JacksonException | IllegalArgumentException e) {
      throw new EnvelopeException("ENVELOPE_INVALID_JSON", "The event is not valid JSON");
    }
    if (root == null || !root.isObject()) {
      throw new EnvelopeException("ENVELOPE_NOT_OBJECT", "The event must be a JSON object");
    }
    for (String name : root.propertyNames()) {
      if (!ALLOWED.contains(name)) {
        throw new EnvelopeException("UNKNOWN_ATTRIBUTE", "Unknown envelope attribute");
      }
    }
    if (!"1.0".equals(text(root, "specversion", true))) {
      throw new EnvelopeException("UNSUPPORTED_SPECVERSION", "Only CloudEvents 1.0 is supported");
    }
    String id = text(root, "id", true);
    String source = text(root, "source", true);
    String type = text(root, "type", true);
    String sourceKey = text(root, "sourcesystem", true);
    if (!SOURCE_KEY.matcher(sourceKey).matches()) {
      throw new EnvelopeException("SOURCE_KEY_INVALID", "The source system key is invalid");
    }
    String connectorVersion = text(root, "connectorversion", true);
    String dedupKey = text(root, "dedupkey", false);
    if (dedupKey == null) {
      dedupKey = id;
    }
    String schemaVersion = text(root, "schemaversion", false);
    if (schemaVersion == null) {
      schemaVersion = "1.0";
    }
    var catalogType =
        EventCatalog.find(type)
            .orElseThrow(
                () -> new EnvelopeException("UNKNOWN_EVENT_TYPE", "Unknown canonical event type"));
    var m = VERSION.matcher(schemaVersion);
    if (!m.matches()) {
      throw new EnvelopeException("SCHEMA_VERSION_INVALID", "The schema version is invalid");
    }
    if (!catalogType.supportedMajors().contains(Integer.parseInt(m.group(1)))) {
      throw new EnvelopeException(
          "UNSUPPORTED_SCHEMA_VERSION", "The schema version is not supported for this type");
    }
    Instant time = instant(text(root, "time", true), "time");
    String correlation = text(root, "correlationid", false);
    String tenant = text(root, "tenantid", false);
    String dct = text(root, "datacontenttype", false);
    if (dct != null && !dct.startsWith("application/json")) {
      throw new EnvelopeException("CONTENT_TYPE_UNSUPPORTED", "The data must be JSON");
    }
    JsonNode data = root.get("data");
    if (data == null || !data.isObject()) {
      throw new EnvelopeException("DATA_REQUIRED", "The event data must be a JSON object");
    }
    validateData(catalogType, data);
    return new CanonicalEvent(
        id,
        source,
        type,
        time,
        sourceKey,
        connectorVersion,
        dedupKey,
        schemaVersion,
        correlation,
        tenant,
        subjectRefs(root.get("subjectrefs")),
        data);
  }

  private static void validateData(EventCatalog.EventType type, JsonNode data) {
    Set<String> known = new HashSet<>();
    for (EventCatalog.Field f : type.fields()) {
      known.add(f.name());
      JsonNode v = data.get(f.name());
      if (v == null || v.isNull()) {
        if (f.required()) {
          throw new EnvelopeException(
              "PAYLOAD_FIELD_REQUIRED", "A required payload field is missing");
        }
        continue;
      }
      switch (f.kind()) {
        case STRING -> {
          if (!v.isString() || v.asString().isBlank() || v.asString().length() > MAX_TEXT) {
            throw new EnvelopeException("PAYLOAD_FIELD_INVALID", "A payload field is invalid");
          }
        }
        case BOOLEAN -> {
          if (!v.isBoolean()) {
            throw new EnvelopeException("PAYLOAD_FIELD_INVALID", "A payload field is invalid");
          }
        }
        case TIMESTAMP -> {
          if (!v.isString()) {
            throw new EnvelopeException("PAYLOAD_FIELD_INVALID", "A payload field is invalid");
          }
          instant(v.asString(), f.name());
        }
      }
    }
    for (String name : data.propertyNames()) {
      if (!known.contains(name)) {
        throw new EnvelopeException("PAYLOAD_FIELD_UNKNOWN", "The payload has an unknown field");
      }
    }
  }

  private static List<SubjectRef> subjectRefs(JsonNode node) {
    if (node == null || node.isNull()) {
      return List.of();
    }
    if (!node.isArray() || node.size() > 10) {
      throw new EnvelopeException("SUBJECTREFS_INVALID", "subjectrefs must be a short array");
    }
    List<SubjectRef> out = new ArrayList<>();
    for (JsonNode n : node) {
      if (!n.isObject()
          || !n.has("system")
          || !n.has("ref")
          || !n.get("system").isString()
          || !n.get("ref").isString()
          || n.get("ref").asString().length() > MAX_TEXT) {
        throw new EnvelopeException("SUBJECTREFS_INVALID", "A subject reference is invalid");
      }
      out.add(
          new SubjectRef(
              n.get("system").asString(),
              n.get("ref").asString(),
              n.has("type") && n.get("type").isString() ? n.get("type").asString() : null));
    }
    return out;
  }

  private static String text(JsonNode root, String name, boolean required) {
    JsonNode v = root.get(name);
    if (v == null || v.isNull()) {
      if (required) {
        throw new EnvelopeException(
            "ATTRIBUTE_REQUIRED", "A required envelope attribute is missing");
      }
      return null;
    }
    if (!v.isString() || v.asString().isBlank() || v.asString().length() > MAX_TEXT) {
      throw new EnvelopeException("ATTRIBUTE_INVALID", "An envelope attribute is invalid");
    }
    return v.asString();
  }

  private static Instant instant(String value, String what) {
    try {
      return Instant.parse(value);
    } catch (DateTimeParseException e) {
      throw new EnvelopeException("TIMESTAMP_INVALID", "A timestamp is invalid: " + what);
    }
  }
}
