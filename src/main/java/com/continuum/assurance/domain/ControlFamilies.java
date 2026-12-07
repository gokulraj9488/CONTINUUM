package com.continuum.assurance.domain;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The closed set of control families compiled into this build, and the single {@link TestRegistry}
 * built from their tests. Construction fails (so the application does not start) if a test declares
 * a different family from the one that owns it, or if two families share a key or a test id, so a
 * mis-wired family can never run silently.
 */
public final class ControlFamilies {

  private final Map<String, ControlFamily> byKey = new LinkedHashMap<>();
  private final TestRegistry registry;

  public ControlFamilies(List<ControlFamily> families) {
    List<ControlTest> all = new java.util.ArrayList<>();
    for (ControlFamily f : families) {
      if (byKey.put(f.key(), f) != null) {
        throw new IllegalStateException("Duplicate control family " + f.key());
      }
      if (!PopulationParser.KINDS.containsAll(f.requiredSnapshotKinds())) {
        throw new IllegalStateException(
            "Family " + f.key() + " requires a snapshot kind that no parser supports");
      }
      for (ControlTest t : f.tests()) {
        if (!f.key().equals(t.family())) {
          throw new IllegalStateException(
              "Test " + t.id() + " declares family " + t.family() + " but belongs to " + f.key());
        }
        all.add(t);
      }
    }
    this.registry = new TestRegistry(all); // rejects duplicate id@version
  }

  /** The families shipped with this build. */
  public static ControlFamilies standard() {
    return new ControlFamilies(
        List.of(new PrivilegedAccessReview(), new UserAccessRecertification()));
  }

  public Optional<ControlFamily> find(String key) {
    return Optional.ofNullable(byKey.get(key));
  }

  public ControlFamily require(String key) {
    return find(key)
        .orElseThrow(() -> new IllegalArgumentException("Unknown control family " + key));
  }

  public List<ControlFamily> all() {
    return List.copyOf(byKey.values());
  }

  public Set<String> keys() {
    return new LinkedHashSet<>(byKey.keySet());
  }

  /** Every snapshot kind any family consumes. */
  public Set<String> snapshotKinds() {
    Set<String> kinds = new LinkedHashSet<>();
    byKey.values().forEach(f -> kinds.addAll(f.requiredSnapshotKinds()));
    return kinds;
  }

  public TestRegistry registry() {
    return registry;
  }
}
