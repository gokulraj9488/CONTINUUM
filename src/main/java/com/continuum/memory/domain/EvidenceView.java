package com.continuum.memory.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * Evidence. Two kinds (V038):
 *
 * <ul>
 *   <li>{@code storageStatus} REFERENCE_ONLY: metadata only. The artefact was not retained, fetched
 *       or verified; {@code hashVerified} is false and {@code declaredContentHash} is whatever the
 *       registering actor declared. {@code contentType} and {@code sizeBytes} are null.
 *   <li>{@code storageStatus} RETAINED: CONTINUUM received the bytes, computed their SHA-256 itself
 *       ({@code hashVerified} true; the digest is in {@code declaredContentHash} for compatibility)
 *       and keeps them sealed. They can be read back, re-verified, by roles allowed {@code
 *       memory.evidence.content.read}.
 * </ul>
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
    boolean erased,
    String contentType,
    Long sizeBytes) {}
