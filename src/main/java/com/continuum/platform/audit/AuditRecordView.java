package com.continuum.platform.audit;

import com.continuum.platform.actor.ActorType;
import java.time.Instant;
import java.util.UUID;

/**
 * A stored audit record. Hashes are lowercase hex. Details are canonical JSON and never personal
 * content.
 */
public record AuditRecordView(
    long sequence,
    UUID id,
    Instant occurredAt,
    UUID actorId,
    ActorType actorType,
    String commandType,
    AuditOutcome outcome,
    String correlationId,
    String details,
    String previousHash,
    String recordHash) {}
