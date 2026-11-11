package com.continuum.memory.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * A recorded conflict: two facts that were both preserved because neither may supersede the other.
 */
public record ConflictView(
    UUID conflictId,
    UUID existingFactId,
    UUID newFactId,
    Instant overlapFrom,
    Instant overlapTo,
    String kind,
    Instant recordedAt) {}
