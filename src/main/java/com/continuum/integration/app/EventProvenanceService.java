package com.continuum.integration.app;

import com.continuum.integration.persistence.IntegrationRepository;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * The only integration service the intelligence package may use. It answers which accepted event a
 * fact came from, with no payload, so a finding can name its triggering event without any code path
 * from rule evaluation to a raw payload (SEC-24, P3-AC-08). Callers are already inside a tenant
 * transaction.
 */
@Service
public class EventProvenanceService {

  public record EventRef(
      UUID eventId,
      String canonicalType,
      Instant occurredAt,
      Instant receivedAt,
      String sourceKey) {}

  private final IntegrationRepository repository;

  public EventProvenanceService(IntegrationRepository repository) {
    this.repository = repository;
  }

  /** HEALTHY, DEGRADED, DOWN, or UNKNOWN when the source was never probed by the given time. */
  public String sourceHealth(String sourceKey, Instant asOf) {
    return repository.healthStatusAt(sourceKey, asOf).orElse("UNKNOWN");
  }

  public Optional<EventRef> eventOfFact(UUID factId) {
    return repository
        .eventOfFact(factId)
        .map(
            e ->
                new EventRef(
                    e.eventId(), e.canonicalType(), e.occurredAt(), e.receivedAt(), e.sourceKey()));
  }
}
