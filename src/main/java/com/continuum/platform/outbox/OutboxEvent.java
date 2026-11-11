package com.continuum.platform.outbox;

import java.util.UUID;

/**
 * An outbox event as delivered to a handler. {@code payloadJson} is the JSON stored with the event.
 */
public record OutboxEvent(
    UUID tenantId,
    UUID id,
    long seq,
    String aggregateType,
    String aggregateId,
    String eventType,
    String partitionKey,
    String payloadJson,
    String correlationId,
    int attempts) {}
