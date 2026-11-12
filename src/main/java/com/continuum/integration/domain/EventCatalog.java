package com.continuum.integration.domain;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The canonical event types and their versioned payload schemas (SYSTEM_ARCHITECTURE section 6.2).
 * Schemas are closed: unknown payload fields are rejected. Compatibility rule: a consumer accepts
 * any minor version of a supported major version; an unknown major version is rejected.
 */
public final class EventCatalog {

  public enum Kind {
    STRING,
    BOOLEAN,
    TIMESTAMP
  }

  public record Field(String name, Kind kind, boolean required) {}

  public record EventType(String type, Set<Integer> supportedMajors, List<Field> fields) {}

  private static Field req(String n, Kind k) {
    return new Field(n, k, true);
  }

  private static Field opt(String n, Kind k) {
    return new Field(n, k, false);
  }

  private static final Map<String, EventType> TYPES =
      Map.of(
          "person.employment.started",
          new EventType(
              "person.employment.started",
              Set.of(1),
              List.of(
                  req("personRef", Kind.STRING),
                  req("effectiveAt", Kind.TIMESTAMP),
                  opt("displayName", Kind.STRING),
                  opt("email", Kind.STRING),
                  opt("employmentType", Kind.STRING))),
          "person.employment.changed",
          new EventType(
              "person.employment.changed",
              Set.of(1),
              List.of(
                  req("personRef", Kind.STRING),
                  req("effectiveAt", Kind.TIMESTAMP),
                  opt("employmentType", Kind.STRING))),
          "person.employment.terminated",
          new EventType(
              "person.employment.terminated",
              Set.of(1),
              List.of(
                  req("personRef", Kind.STRING),
                  req("effectiveAt", Kind.TIMESTAMP),
                  opt("reason", Kind.STRING))),
          "identity.account.created",
          new EventType(
              "identity.account.created",
              Set.of(1),
              List.of(
                  req("accountRef", Kind.STRING),
                  req("accountIdentifier", Kind.STRING),
                  req("effectiveAt", Kind.TIMESTAMP),
                  req("enabled", Kind.BOOLEAN),
                  opt("privileged", Kind.BOOLEAN),
                  opt("employeeId", Kind.STRING),
                  opt("email", Kind.STRING),
                  opt("displayName", Kind.STRING))),
          "identity.account.state_changed",
          new EventType(
              "identity.account.state_changed",
              Set.of(1),
              List.of(
                  req("accountRef", Kind.STRING),
                  req("enabled", Kind.BOOLEAN),
                  req("effectiveAt", Kind.TIMESTAMP))),
          "identity.account.entitlement_changed",
          new EventType(
              "identity.account.entitlement_changed",
              Set.of(1),
              List.of(
                  req("accountRef", Kind.STRING),
                  req("assetRef", Kind.STRING),
                  req("granted", Kind.BOOLEAN),
                  req("effectiveAt", Kind.TIMESTAMP))),
          "identity.account.deleted",
          new EventType(
              "identity.account.deleted",
              Set.of(1),
              List.of(req("accountRef", Kind.STRING), req("effectiveAt", Kind.TIMESTAMP))));

  private EventCatalog() {}

  public static Optional<EventType> find(String type) {
    return Optional.ofNullable(TYPES.get(type));
  }

  public static Set<String> types() {
    return TYPES.keySet();
  }
}
