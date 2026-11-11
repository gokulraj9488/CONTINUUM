package com.continuum.platform.actor;

import java.io.Serializable;
import java.util.UUID;

/**
 * An authenticated principal within one tenant. The subject is the token subject, not personal
 * content.
 */
public record Actor(UUID id, ActorType type, String subject) implements Serializable {

  public Actor {
    if (id == null || type == null || subject == null || subject.isBlank()) {
      throw new IllegalArgumentException("actor id, type and subject are required");
    }
  }
}
