package com.continuum.memory.domain;

/**
 * ONE: a single value (or single related object) per subject and predicate at any instant, so the
 * supersession key excludes the object. MANY: several related objects may hold at once, so the key
 * includes the object.
 */
public enum Cardinality {
  ONE,
  MANY
}
