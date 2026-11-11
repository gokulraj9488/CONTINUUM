package com.continuum.memory.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * Evidence METADATA. {@code hashVerified} is always false and {@code storageStatus} is always
 * REFERENCE_ONLY in Phase 2: a registered reference does not mean the artefact was retained,
 * fetched or verified.
 */
public record EvidenceView(
    UUID evidenceId,
    String evidenceType,
    String title,
    String description,
    String sourceSystemKey,
    String sourceReference,
    String declaredContentHash,
    boolean hashVerified,
    String storageStatus,
    Instant capturedAt,
    String retentionClass,
    String sensitivity,
    UUID subjectEntityId,
    Instant registeredAt,
    UUID registeredBy,
    boolean erased) {}
