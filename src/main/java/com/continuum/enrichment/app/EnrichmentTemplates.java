package com.continuum.enrichment.app;

import com.continuum.enrichment.domain.Canonical;
import com.continuum.platform.ai.AiCapability;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Versioned prompt templates (section 12). They live in the repository under {@code
 * enrichment/templates/<capability>/v<N>/}; tenants cannot author them. {@code templates.lock}
 * records the SHA-256 of every released version, and the application refuses to start when a
 * released version changed or disappeared, or when a version is not released: a change is a new
 * version directory, reviewed by a person other than its author.
 */
@Component
public final class EnrichmentTemplates {

  public record Template(
      AiCapability capability,
      String id,
      int version,
      String sha256,
      String systemInstructions,
      int maxOutputTokens,
      double temperature,
      JsonNode outputSchema,
      List<String> packageSections) {}

  private static final String ROOT = "enrichment/templates/";
  private static final Pattern LOCATION =
      Pattern.compile(".*enrichment/templates/([a-z_]+)/v([1-9][0-9]{0,2})/template\\.json$");

  private final Map<AiCapability, TreeMap<Integer, Template>> templates =
      new EnumMap<>(AiCapability.class);

  public EnrichmentTemplates(JsonMapper json) throws IOException {
    PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
    Map<String, String> lock =
        readLock(resolver.getResource("classpath:" + ROOT + "templates.lock"));
    Map<String, String> found = new TreeMap<>();
    for (Resource r : resolver.getResources("classpath*:" + ROOT + "*/v*/template.json")) {
      Matcher m = LOCATION.matcher(r.getURL().toString().replace('\\', '/'));
      if (!m.matches()) {
        continue;
      }
      String dir = m.group(1);
      int version = Integer.parseInt(m.group(2));
      AiCapability capability = AiCapability.valueOf(dir.toUpperCase(Locale.ROOT));
      String templateText = text(r);
      String schemaText =
          text(
              resolver.getResource(
                  "classpath:" + ROOT + dir + "/v" + version + "/output.schema.json"));
      String sha = Canonical.sha256(templateText + "\n" + schemaText);
      String key = dir + "/v" + version;
      found.put(key, sha);
      JsonNode t = json.readTree(templateText);
      if (!capability.name().equals(t.path("capability").asString(""))
          || t.path("version").asInt(-1) != version) {
        throw new IllegalStateException("template " + key + " does not match its directory");
      }
      List<String> sections = new ArrayList<>();
      t.path("packageSections").forEach(s -> sections.add(s.asString("")));
      Template template =
          new Template(
              capability,
              t.path("id").asString(""),
              version,
              sha,
              t.path("systemInstructions").asString(""),
              t.path("maxOutputTokens").asInt(1024),
              t.path("temperature").asDouble(0.2),
              json.readTree(schemaText),
              List.copyOf(sections));
      if (template.systemInstructions().isBlank() || template.id().isBlank()) {
        throw new IllegalStateException("template " + key + " is incomplete");
      }
      templates.computeIfAbsent(capability, c -> new TreeMap<>()).put(version, template);
    }
    for (Map.Entry<String, String> e : lock.entrySet()) {
      String actual = found.get(e.getKey());
      if (actual == null) {
        throw new IllegalStateException("released template " + e.getKey() + " is missing");
      }
      if (!actual.equals(e.getValue())) {
        throw new IllegalStateException(
            "released template " + e.getKey() + " changed; create a new version instead");
      }
    }
    for (String key : found.keySet()) {
      if (!lock.containsKey(key)) {
        throw new IllegalStateException("template " + key + " is not released in templates.lock");
      }
    }
    for (AiCapability c : AiCapability.values()) {
      if (!templates.containsKey(c)) {
        throw new IllegalStateException("no template for capability " + c);
      }
    }
  }

  /** The pinned version when the policy pins one, otherwise the highest released version. */
  public Template resolve(AiCapability capability, Integer pinned) {
    TreeMap<Integer, Template> versions = templates.get(capability);
    if (pinned != null) {
      return Optional.ofNullable(versions.get(pinned))
          .orElseThrow(() -> new IllegalStateException("TEMPLATE_VERSION_NOT_FOUND"));
    }
    return versions.lastEntry().getValue();
  }

  public List<Template> all() {
    List<Template> out = new ArrayList<>();
    templates.values().forEach(v -> out.addAll(v.values()));
    out.sort(
        Comparator.comparing((Template t) -> t.capability()).thenComparingInt(Template::version));
    return out;
  }

  /** Line endings normalised to LF, so the hash is the same on every platform. */
  static String text(Resource r) throws IOException {
    try (InputStream in = r.getInputStream()) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8).replace("\r\n", "\n");
    }
  }

  static Map<String, String> readLock(Resource lock) throws IOException {
    Map<String, String> out = new TreeMap<>();
    for (String line : text(lock).split("\n")) {
      String l = line.trim();
      if (l.isEmpty() || l.startsWith("#")) {
        continue;
      }
      String[] parts = l.split("\\s+");
      if (parts.length != 2 || !parts[1].matches("^[0-9a-f]{64}$")) {
        throw new IllegalStateException("invalid line in templates.lock");
      }
      out.put(parts[0], parts[1]);
    }
    return out;
  }
}
