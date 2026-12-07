package com.continuum.assurance.app;

import com.continuum.assurance.domain.ControlFamilies;
import com.continuum.assurance.domain.ControlFamily;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Pairs every control family with exactly one assessment codec. Start-up fails if a family has no
 * codec or a codec has no family, so a family can never be accepted without being parseable.
 */
@Component
public final class AssessmentCodecs {

  private final ControlFamilies families;
  private final Map<String, AssessmentCodec> byFamily;

  AssessmentCodecs(ControlFamilies families, List<AssessmentCodec> codecs) {
    this.families = families;
    this.byFamily = index(families, codecs);
  }

  private static Map<String, AssessmentCodec> index(
      ControlFamilies families, List<AssessmentCodec> codecs) {
    Map<String, AssessmentCodec> map = new LinkedHashMap<>();
    for (AssessmentCodec c : codecs) {
      if (map.put(c.family(), c) != null) {
        throw new IllegalStateException("Two assessment codecs for " + c.family());
      }
      families.require(c.family());
    }
    for (ControlFamily f : families.all()) {
      if (!map.containsKey(f.key())) {
        throw new IllegalStateException("No assessment codec for control family " + f.key());
      }
    }
    return map;
  }

  Optional<AssessmentCodec> find(String family) {
    return Optional.ofNullable(byFamily.get(family));
  }

  AssessmentCodec require(String family) {
    return find(family)
        .orElseThrow(() -> new IllegalStateException("No assessment codec for " + family));
  }

  ControlFamily family(String key) {
    return families.require(key);
  }

  Set<String> familyKeys() {
    return families.keys();
  }

  /** Union of every family's extra fields, used only to report unknown fields of a bad family. */
  Set<String> allFields() {
    Set<String> all = new LinkedHashSet<>();
    byFamily.values().forEach(c -> all.addAll(c.fields()));
    return all;
  }
}
