package com.continuum.integration.domain;

import java.time.Instant;
import java.util.List;
import tools.jackson.databind.JsonNode;

/**
 * A validated, CloudEvents-compatible canonical event (ADR-009). Mapping of the architecture's
 * extension attribute names to the CloudEvents form (lowercase alphanumeric): source_system_id to
 * {@code sourcesystem}, connector_version to {@code connectorversion}, dedup_key to {@code
 * dedupkey}, occurred_at to the standard {@code time}, canonical_type to the standard {@code type},
 * subject_refs to {@code subjectrefs}. {@code received_at} is never accepted from a client.
 *
 * <p>{@code assertedTenant} is an untrusted assertion only. It is compared with the authenticated
 * tenant and rejected on mismatch; it is never used to choose a tenant.
 */
public record CanonicalEvent(
    String id,
    String source,
    String type,
    Instant occurredAt,
    String sourceKey,
    String connectorVersion,
    String dedupKey,
    String schemaVersion,
    String correlationId,
    String assertedTenant,
    List<SubjectRef> subjectRefs,
    JsonNode data) {

  /** A reference to a record in the source system. */
  public record SubjectRef(String system, String ref, String type) {}
}
