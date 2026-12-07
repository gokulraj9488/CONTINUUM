package com.continuum.enrichment.domain;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Aliases of one context package: {@code N1}, {@code X3}, {@code F12}. Ordinals are assigned per
 * kind in the order items are added, which the packager makes deterministic. An alias exists only
 * inside its own package: a citation of an alias that is not in this map is a foreign citation.
 */
public final class AliasMap {

  public static final Pattern ALIAS = Pattern.compile("^[NIARVOFEXT][1-9][0-9]{0,3}$");

  /**
   * What an alias resolves to. For a fact, {@code entityId} and {@code predicate} identify its
   * (entity, predicate) slot, which is what staleness checks.
   */
  public record Entry(
      String alias, AliasKind kind, UUID id, Integer version, UUID entityId, String predicate) {}

  private final Map<AliasKind, Integer> next = new EnumMap<>(AliasKind.class);
  private final Map<String, Entry> byAlias = new LinkedHashMap<>();
  private final Map<String, String> byKindAndId = new LinkedHashMap<>();

  /** The alias of an item, assigning the next ordinal of its kind if it has none yet. */
  public String alias(AliasKind kind, UUID id) {
    return alias(kind, id, null, null, null);
  }

  public String alias(AliasKind kind, UUID id, Integer version, UUID entityId, String predicate) {
    String key = kind + "|" + id;
    String existing = byKindAndId.get(key);
    if (existing != null) {
      return existing;
    }
    int ordinal = next.merge(kind, 1, Integer::sum);
    if (ordinal > 9999) {
      throw new IllegalStateException("too many items of one kind in a context package");
    }
    String alias = kind.name() + ordinal;
    byAlias.put(alias, new Entry(alias, kind, id, version, entityId, predicate));
    byKindAndId.put(key, alias);
    return alias;
  }

  public Optional<String> existing(AliasKind kind, UUID id) {
    return Optional.ofNullable(byKindAndId.get(kind + "|" + id));
  }

  public boolean contains(String alias) {
    return byAlias.containsKey(alias);
  }

  public Optional<Entry> get(String alias) {
    return Optional.ofNullable(byAlias.get(alias));
  }

  public Map<String, Entry> entries() {
    return java.util.Collections.unmodifiableMap(byAlias);
  }

  public int size() {
    return byAlias.size();
  }

  public ObjectNode toJson(JsonMapper json) {
    ObjectNode o = json.createObjectNode();
    for (Entry e : byAlias.values()) {
      ObjectNode n = o.putObject(e.alias());
      n.put("type", e.kind().itemType());
      n.put("id", e.id().toString());
      if (e.version() != null) {
        n.put("version", e.version());
      }
      if (e.entityId() != null) {
        n.put("entityId", e.entityId().toString());
      }
      if (e.predicate() != null) {
        n.put("predicate", e.predicate());
      }
    }
    return o;
  }

  public static AliasMap fromJson(JsonNode o) {
    AliasMap m = new AliasMap();
    for (String alias : o.propertyNames()) {
      JsonNode n = o.get(alias);
      AliasKind kind = AliasKind.ofAlias(alias);
      Entry e =
          new Entry(
              alias,
              kind,
              UUID.fromString(n.path("id").asString()),
              n.has("version") ? n.path("version").asInt() : null,
              n.has("entityId") ? UUID.fromString(n.path("entityId").asString()) : null,
              n.has("predicate") ? n.path("predicate").asString() : null);
      m.byAlias.put(alias, e);
      m.byKindAndId.put(kind + "|" + e.id(), alias);
      int ordinal = Integer.parseInt(alias.substring(1));
      m.next.merge(kind, ordinal, Math::max);
    }
    return m;
  }
}
