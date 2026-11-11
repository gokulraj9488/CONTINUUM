package com.continuum.platform.actor;

import java.util.UUID;

/** An authenticated principal within one tenant. The subject is the token subject, not personal content. */
public record Actor(UUID id, ActorType type, String subject) {

  public Actor {
    if (id == null || type == null || subject == null || subject.isBlank()) {
      throw new IllegalArgumentException("actor id, type and subject are required");
    }
  }
}
