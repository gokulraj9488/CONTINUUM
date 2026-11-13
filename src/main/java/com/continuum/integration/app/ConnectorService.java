package com.continuum.integration.app;

import com.continuum.integration.app.EventIngestionService.Ingress;
import com.continuum.integration.connector.Connector;
import com.continuum.integration.connector.Connector.HealthStatus;
import com.continuum.integration.connector.Connector.PollResult;
import com.continuum.integration.connector.Connector.ReadbackResult;
import com.continuum.integration.persistence.IntegrationRepository;
import com.continuum.integration.persistence.IntegrationRepository.SourceRow;
import com.continuum.memory.app.FactCommandService;
import com.continuum.memory.app.FactCommandService.RecordFactCommand;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.Confidence;
import com.continuum.memory.domain.TimePrecision;
import com.continuum.memory.resolution.EntityResolutionService;
import com.continuum.platform.actor.Actor;
import com.continuum.platform.actor.ActorDirectory;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.outbox.OutboxPublisher;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Service;

/**
 * Runs the connector cycle for a registered source: probe health, pull and ingest events, and read
 * back the current state of the records the connector says to refresh (FR-C-08, FR-C-09).
 *
 * <p>Read-back records an OBSERVED fact as the source's own actor. If the source's state differs
 * from memory (an event was missed), the new fact supersedes the old one and change detection runs
 * as for any other fact; if it is unchanged, the observation corroborates the existing fact and
 * refreshes its freshness. Cursors are held in memory, so a restart replays from the start;
 * ingestion is idempotent, so replayed events are recognised as duplicates.
 */
@Service
public class ConnectorService {

  public record Cycle(
      String health, int accepted, int duplicates, int rejected, int readbacks, int refreshed) {}

  private record Registration(UUID tenantId, Connector connector, StringBuilder cursor) {}

  private final ConcurrentHashMap<String, Registration> registry = new ConcurrentHashMap<>();
  private final TenantTransactions transactions;
  private final CommandRunner runner;
  private final AuthorisationService authorisation;
  private final EventIngestionService ingestion;
  private final IntegrationRepository repository;
  private final FactCommandService facts;
  private final EntityResolutionService resolution;
  private final ActorDirectory actors;
  private final OutboxPublisher outbox;
  private final Clock clock;

  public ConnectorService(
      TenantTransactions transactions,
      CommandRunner runner,
      AuthorisationService authorisation,
      EventIngestionService ingestion,
      IntegrationRepository repository,
      FactCommandService facts,
      EntityResolutionService resolution,
      ActorDirectory actors,
      OutboxPublisher outbox,
      Clock clock) {
    this.transactions = transactions;
    this.runner = runner;
    this.authorisation = authorisation;
    this.ingestion = ingestion;
    this.repository = repository;
    this.facts = facts;
    this.resolution = resolution;
    this.actors = actors;
    this.outbox = outbox;
    this.clock = clock;
  }

  /** Registers a connector instance for a tenant's source. Operator or test code calls this. */
  public void register(UUID tenantId, Connector connector) {
    registry.put(
        tenantId + "|" + connector.sourceKey(),
        new Registration(tenantId, connector, new StringBuilder()));
  }

  /** True when a connector with the read-back capability is registered for this tenant's source. */
  public boolean canReadBack(UUID tenantId, String sourceKey) {
    Registration reg = registry.get(tenantId + "|" + sourceKey);
    return reg != null && reg.connector().capabilities().contains(Connector.Capability.READBACK);
  }

  /**
   * What one on-demand read-back of an account found. {@code sourceStatus} is HEALTHY, DEGRADED,
   * DOWN, or one of NOT_REGISTERED, NO_READBACK, NO_DATA when no observation could be made; in
   * those cases {@code enabled}, {@code observedAt} and {@code factId} are null.
   */
  public record ReadbackOutcome(
      String sourceStatus, Boolean enabled, Instant observedAt, UUID factId, String sourceKey) {}

  /**
   * Reads one account back from its source now and records the observation as an OBSERVED fact
   * attributed to the source, inside the caller's command and transaction (the caller's runner
   * writes the audit record). Used by independent verification. Read-only toward the source: this
   * calls {@code readBack} and {@code probe}, nothing that can change the external system.
   */
  public ReadbackOutcome readBackWithinCommand(
      UUID tenantId,
      com.continuum.platform.command.CommandScope scope,
      String sourceKey,
      String ref) {
    Registration reg = registry.get(tenantId + "|" + sourceKey);
    if (reg == null) {
      return new ReadbackOutcome("NOT_REGISTERED", null, null, null, sourceKey);
    }
    Connector connector = reg.connector();
    if (!connector.capabilities().contains(Connector.Capability.READBACK)) {
      return new ReadbackOutcome("NO_READBACK", null, null, null, sourceKey);
    }
    HealthStatus health = connector.probe();
    if ("DOWN".equals(health.status())) {
      return new ReadbackOutcome("DOWN", null, null, null, sourceKey);
    }
    Optional<ReadbackResult> read = connector.readBack(connector.readbackEntityType(), ref);
    if (read.isEmpty() || !(read.get().attributes().get("enabled") instanceof Boolean enabled)) {
      return new ReadbackOutcome(health.status(), null, null, null, sourceKey);
    }
    SourceRow source =
        repository
            .findSourceByKey(sourceKey)
            .orElseThrow(() -> new ValidationException("SOURCE_UNKNOWN", "Unknown source system"));
    Optional<UUID> account =
        resolution.findBySourceRef(source.sourceKey(), ref, connector.readbackEntityType());
    if (account.isEmpty()) {
      return new ReadbackOutcome("NO_DATA", null, null, null, sourceKey);
    }
    CommandContext sourceCtx =
        new CommandContext(
            tenantId,
            new Actor(source.actorId(), ActorType.SYSTEM, "source:" + sourceKey),
            "verification-readback");
    Instant observedAt = read.get().observedAt();
    var recorded =
        facts.recordWithinCommand(
            sourceCtx,
            new RecordFactCommand(
                account.get(),
                "enabled",
                null,
                enabled,
                observedAt,
                null,
                Basis.OBSERVED,
                Confidence.CERTAIN,
                TimePrecision.INSTANT,
                source.sourceKey(),
                "readback:" + ref,
                "readback:" + ref + ":" + observedAt,
                List.of(),
                List.of()),
            scope);
    return new ReadbackOutcome(health.status(), enabled, observedAt, recorded.factId(), sourceKey);
  }

  public List<UUID> registeredTenants() {
    return registry.values().stream().map(Registration::tenantId).distinct().toList();
  }

  public List<String> registeredSources(UUID tenantId) {
    return registry.values().stream()
        .filter(r -> r.tenantId().equals(tenantId))
        .map(r -> r.connector().sourceKey())
        .toList();
  }

  /** One full cycle for one source. */
  public Cycle pollNow(UUID tenantId, String sourceKey) {
    Registration reg = registry.get(tenantId + "|" + sourceKey);
    if (reg == null) {
      throw new ValidationException(
          "CONNECTOR_NOT_REGISTERED", "No connector is registered for this source");
    }
    Connector connector = reg.connector();
    SourceRow source =
        transactions.executeReadOnly(
            tenantId,
            () ->
                repository
                    .findSourceByKey(sourceKey)
                    .orElseThrow(
                        () -> new ValidationException("SOURCE_UNKNOWN", "Unknown source system")));
    CommandContext sourceCtx =
        new CommandContext(
            tenantId,
            new Actor(source.actorId(), ActorType.SYSTEM, "source:" + sourceKey),
            "connector-" + sourceKey);
    CommandContext systemCtx = systemContext(tenantId);

    HealthStatus health = probe(systemCtx, source, connector);
    int accepted = 0;
    int duplicates = 0;
    int rejected = 0;
    if (!"DOWN".equals(health.status())) {
      String cursor;
      synchronized (reg) {
        cursor = reg.cursor().length() == 0 ? null : reg.cursor().toString();
      }
      PollResult result = connector.poll(cursor, 500);
      for (String envelope : result.envelopes()) {
        try {
          var receipt =
              ingestion.ingest(
                  sourceCtx,
                  envelope.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                  Ingress.API,
                  key -> key.equals(sourceKey));
          if (receipt.duplicate()) {
            duplicates++;
          } else {
            accepted++;
          }
        } catch (RuntimeException e) {
          rejected++;
        }
      }
      synchronized (reg) {
        reg.cursor().setLength(0);
        reg.cursor().append(result.nextCursor());
      }
    }
    int readbacks = 0;
    int refreshed = 0;
    if (!"DOWN".equals(health.status())
        && connector.capabilities().contains(Connector.Capability.READBACK)) {
      for (String ref : connector.readbackRefs()) {
        Optional<ReadbackResult> r = connector.readBack(connector.readbackEntityType(), ref);
        if (r.isPresent()) {
          readbacks++;
          if (recordReadback(sourceCtx, source, ref, r.get())) {
            refreshed++;
          }
        }
      }
    }
    return new Cycle(health.status(), accepted, duplicates, rejected, readbacks, refreshed);
  }

  private CommandContext systemContext(UUID tenantId) {
    Actor system =
        actors
            .findBySubject(tenantId, "system:continuum")
            .orElseThrow(() -> new IllegalStateException("The internal system actor is missing"));
    return new CommandContext(tenantId, system, "connector-health");
  }

  /** Records a probe and announces a change in status. */
  private HealthStatus probe(CommandContext systemCtx, SourceRow source, Connector connector) {
    HealthStatus status = connector.probe();
    runner.execute(
        systemCtx,
        "integration.connector.probe",
        scope -> {
          authorisation.require(systemCtx, Action.INTEGRATION_READBACK);
          Instant now = TimeSupport.now(clock);
          Optional<String> previous =
              repository.latestHealth(source.sourceId()).map(h -> h.status());
          repository.insertHealth(
              source.sourceId(),
              now,
              status.status(),
              status.lastSuccess(),
              status.lagSeconds(),
              status.detail());
          if (previous.isEmpty()
              ? !status.status().equals("HEALTHY")
              : !previous.get().equals(status.status())) {
            outbox.publish(
                systemCtx,
                "integration.source",
                source.sourceId().toString(),
                "integration.health.changed",
                source.sourceId().toString(),
                Map.of(
                    "sourceKey", source.sourceKey(),
                    "status", status.status(),
                    "probedAt", now.toString()));
          }
          scope.detail("sourceKey", source.sourceKey());
          scope.detail("status", status.status());
          return null;
        });
    return status;
  }

  /** Records the read-back as an observed fact. True when the observation was stored. */
  private boolean recordReadback(
      CommandContext sourceCtx, SourceRow source, String ref, ReadbackResult result) {
    Object enabled = result.attributes().get("enabled");
    if (!(enabled instanceof Boolean)) {
      return false;
    }
    return runner.execute(
        sourceCtx,
        "integration.connector.readback",
        scope -> {
          Optional<UUID> account =
              resolution.findBySourceRef(source.sourceKey(), ref, "IDENTITY_ACCOUNT");
          if (account.isEmpty()) {
            return false;
          }
          facts.recordWithinCommand(
              sourceCtx,
              new RecordFactCommand(
                  account.get(),
                  "enabled",
                  null,
                  enabled,
                  result.observedAt(),
                  null,
                  Basis.OBSERVED,
                  Confidence.CERTAIN,
                  TimePrecision.INSTANT,
                  source.sourceKey(),
                  "readback:" + ref,
                  "readback:" + ref + ":" + result.observedAt(),
                  List.of(),
                  List.of()),
              scope);
          scope.detail("sourceKey", source.sourceKey());
          return true;
        });
  }
}
