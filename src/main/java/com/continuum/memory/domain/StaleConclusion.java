package com.continuum.memory.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * A conclusion flagged because an input fact was superseded. The flag means "review", not "wrong".
 */
public record StaleConclusion(
    UUID conclusionFactId,
    UUID subjectEntityId,
    String predicate,
    Basis basis,
    UUID causeFactId,
    Instant flaggedAt) {}
