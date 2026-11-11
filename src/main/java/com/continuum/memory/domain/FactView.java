package com.continuum.memory.domain;

import com.continuum.platform.actor.ActorType;
import java.time.Instant;
import java.util.UUID;

/**
 * A stored fact as read, with provenance. {@code valueJson} is null for relationship facts and for
 * facts whose personal content has been erased. {@code supersededAtKnown} is when the fact was
 * superseded at the point of the query's known time (null if not); {@code supersededLaterAt} is
 * when it was superseded AFTER that time (null if never): the difference between "what we believed
 * then" and "what we learned since".
 */
public record FactView(
    UUID factId,
    FactKind kind,
    UUID subjectEntityId,
    String subjectType,
    String predicate,
    UUID objectEntityId,
    String objectType,
    String valueJson,
    Instant validFrom,
    Instant validTo,
    Instant recordedAt,
    Basis basis,
    Confidence confidence,
    TimePrecision timePrecision,
    String sourceSystemKey,
    String sourceRecordRef,
    UUID actorId,
    ActorType actorType,
    String authorisationRef,
    UUID commandId,
    boolean erased,
    Cardinality cardinality,
    Instant supersededAtKnown,
    Instant supersededLaterAt) {

  /**
   * What two facts must agree on to not be in conflict. Erased values never compare equal to
   * anything real.
   */
  public String signature() {
    if (kind == FactKind.RELATIONSHIP) {
      return "rel:" + objectEntityId;
    }
    return valueJson == null ? "erased" : "val:" + valueJson;
  }
}
