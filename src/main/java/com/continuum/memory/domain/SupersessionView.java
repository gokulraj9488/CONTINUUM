package com.continuum.memory.domain;

import java.time.Instant;
import java.util.UUID;

/** One supersession: the overlap of valid time over which one fact displaced another, and why. */
public record SupersessionView(
    UUID supersessionId,
    UUID supersededFactId,
    UUID supersedingFactId,
    Instant overlapFrom,
    Instant overlapTo,
    String reason,
    Instant recordedAt,
    String authorisationRef) {}
