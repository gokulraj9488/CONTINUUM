package com.continuum.memory.domain;

/** One entry of the predicate catalogue: which predicate is legal for which entity types. */
public record PredicateDef(
    String predicate,
    String subjectType,
    String objectType,
    FactKind kind,
    ValueType valueType,
    Cardinality cardinality,
    boolean personalData) {}
