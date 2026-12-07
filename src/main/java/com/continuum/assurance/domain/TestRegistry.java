package com.continuum.assurance.domain;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** The closed set of control tests compiled into this build, addressable by id and version. */
public final class TestRegistry {

  private final Map<String, ControlTest> byKey = new LinkedHashMap<>();

  public TestRegistry(List<ControlTest> tests) {
    for (ControlTest t : tests) {
      if (byKey.put(key(t.id(), t.version()), t) != null) {
        throw new IllegalStateException("Duplicate control test " + key(t.id(), t.version()));
      }
    }
  }

  /**
   * The registry of the original (privileged access review) family only, kept for callers that test
   * that family in isolation. The application uses {@link ControlFamilies#registry()}, which holds
   * the tests of every family.
   */
  public static TestRegistry standard() {
    return new TestRegistry(PrivilegedAccessTests.all());
  }

  public static String key(String id, int version) {
    return id + "@" + version;
  }

  public Optional<ControlTest> find(String id, int version) {
    return Optional.ofNullable(byKey.get(key(id, version)));
  }

  public List<ControlTest> all() {
    return List.copyOf(byKey.values());
  }

  /** The newest version of every test id of one family, in execution order. New runs only. */
  public List<ControlTest> latest(String family) {
    return latest(byKey.values().stream().filter(t -> family.equals(t.family())).toList());
  }

  /** The newest version of every test id, in execution order (by id). Used for new runs only. */
  public List<ControlTest> latest() {
    return latest(List.copyOf(byKey.values()));
  }

  private static List<ControlTest> latest(List<ControlTest> source) {
    Map<String, ControlTest> latest = new LinkedHashMap<>();
    for (ControlTest t : source) {
      latest.merge(t.id(), t, (a, b) -> a.version() >= b.version() ? a : b);
    }
    List<ControlTest> out = new ArrayList<>(latest.values());
    out.sort(Comparator.comparing(ControlTest::id));
    return out;
  }
}
