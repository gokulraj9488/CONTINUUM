package com.continuum.memory.domain;

/**
 * A personal string value held in the tenant's memory, with the {@code "SUBJECT_TYPE|predicate"}
 * key it was recorded under. Used only to redact such values from text (never to send them).
 */
public record PersonalValue(String key, String value) {}
