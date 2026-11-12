package com.continuum.integration.app;

import com.continuum.integration.config.IntegrationProperties;
import com.continuum.integration.domain.CanonicalEvent;
import com.continuum.integration.domain.EnvelopeParser;
import com.continuum.integration.domain.MappingCatalog;
import com.continuum.integration.domain.MappingCatalog.FactMapping;
import com.continuum.integration.domain.MappingCatalog.Mapping;
import com.continuum.integration.persistence.IntegrationRepository;
import com.continuum.integration.persistence.IntegrationRepository.RawRow;
import com.continuum.integration.persistence.IntegrationRepository.SourceRow;
import com.continuum.integration.security.PayloadCipher;
import com.continuum.memory.app.EntityService;
import com.continuum.memory.app.FactCommandService;
import com.continuum.memory.app.FactCommandService.RecordFactCommand;
import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.Confidence;
import com.continuum.memory.domain.TimePrecision;
import com.continuum.memory.resolution.EntityResolutionService;
import com.continuum.memory.resolution.EntityResolutionService.HolderResolution;
import com.continuum.memory.resolution.MatchClassifier.Classification;
import com.continuum.platform.actor.Actor;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.outbox.OutboxEvent;
import com.continuum.platform.outbox.OutboxHandler;
import com.continuum.platform.outbox.OutboxPublisher;
import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.time.TimeSupport;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns an accepted raw event into facts. The facts are recorded as the source system's own actor,
 * so provenance and the observed-fact authorisation of Phase 2 apply unchanged. Retries are safe:
 * every fact carries an idempotency key derived from the event, and a finished event is skipped.
 *
 * <p>Failure classes: an unsupported meaning (for example an entitlement revocation, which the
 * Phase 2 memory model cannot express) is a permanent MAPPING failure recorded without retry; an
 * unresolved identity is a normal outcome recorded as REVIEW_REQUIRED; anything unexpected throws
 * and is retried with backoff by the outbox, ending DEAD after the configured attempts.
 */
@Component
public class NormalisationHandler implements OutboxHandler {

  private static final Set<String> TERMINAL =
      Set.of("NORMALISED", "NO_FACTS", "REVIEW_REQUIRED", "FAILED_PERMANENT");

  private final IntegrationRepository repository;
  private final PayloadCipher cipher;
  private final MappingCatalog mappings;
  private final EntityService entities;
  private final com.continuum.memory.app.MemoryQueryService queries;
  private final FactCommandService facts;
  private final EntityResolutionService resolution;
  private final OutboxPublisher outbox;
  private final EnvelopeParser parser;
  private final JsonMapper json;
  private final Clock clock;

  public NormalisationHandler(
      IntegrationRepository repository,
      PayloadCipher cipher,
      MappingCatalog mappings,
      EntityService entities,
      com.continuum.memory.app.MemoryQueryService queries,
      FactCommandService facts,
      EntityResolutionService resolution,
      OutboxPublisher outbox,
      IntegrationProperties properties,
      JsonMapper json,
      Clock clock) {
    this.repository = repository;
    this.cipher = cipher;
    this.mappings = mappings;
    this.entities = entities;
    this.queries = queries;
    this.facts = facts;
    this.resolution = resolution;
    this.outbox = outbox;
    this.parser = new EnvelopeParser(json, properties.maxPayloadBytes());
    this.json = json;
    this.clock = clock;
  }

  @Override
  public String consumer() {
    return "integration.normalise";
  }

  @Override
  public String eventType() {
    return "integration.event.received";
  }

  @Override
  public String commandType() {
    return "integration.event.normalise";
  }

  @Override
  public Action requiredAction() {
    return Action.INTEGRATION_EVENT_PROCESS;
  }

  @Override
  public void handle(OutboxEvent event, CommandScope scope) {
    UUID tenant = TenantContext.require();
    UUID eventId = UUID.fromString(json.readTree(event.payloadJson()).get("eventId").asString());
    scope.detail("eventId", eventId);
    var latest = repository.latestProcessing(eventId).orElseThrow();
    if (TERMINAL.contains(latest.status())) {
      return;
    }
    RawRow raw = repository.findRaw(eventId).orElseThrow();
    SourceRow source = repository.findSourceById(raw.sourceId()).orElseThrow();
    byte[] plaintext =
        cipher.open(
            raw.ciphertext(),
            raw.nonce(),
            raw.keyRef(),
            raw.keyVersion(),
            tenant,
            raw.sourceId(),
            eventId);
    CanonicalEvent ev = parser.parse(plaintext);
    Mapping mapping =
        mappings
            .find(ev.type())
            .orElseThrow(() -> new IllegalStateException("No mapping for " + ev.type()));
    Instant now = TimeSupport.now(clock);

    if ("identity.account.entitlement_changed".equals(ev.type())
        && !ev.data().get("granted").asBoolean()) {
      // The Phase 2 memory model records grants; it has no way to end a relationship's validity.
      repository.insertProcessing(
          eventId,
          "FAILED_PERMANENT",
          event.attempts(),
          "MAPPING",
          "entitlement revocation is not supported by the memory model",
          mapping.mappingVersion(),
          now,
          scope.commandId());
      return;
    }

    Actor sourceActor =
        new Actor(source.actorId(), ActorType.SYSTEM, "source:" + source.sourceKey());
    CommandContext factCtx = new CommandContext(tenant, sourceActor, event.correlationId());
    Writer w = new Writer(factCtx, source, raw, ev, mapping, eventId, scope, now);
    boolean review = w.apply();
    String status = w.ordinal == 0 ? "NO_FACTS" : review ? "REVIEW_REQUIRED" : "NORMALISED";
    if (w.ordinal > 0 && review) {
      status = "REVIEW_REQUIRED";
    }
    repository.insertProcessing(
        eventId,
        status,
        event.attempts(),
        null,
        null,
        mapping.mappingVersion(),
        now,
        scope.commandId());
    Map<String, Object> payload =
        Map.of(
            "eventId", eventId.toString(),
            "canonicalType", ev.type(),
            "occurredAt", ev.occurredAt().toString());
    outbox.publish(
        factCtx,
        "integration.event",
        eventId.toString(),
        "integration.event.normalised",
        event.partitionKey(),
        payload);
    scope.detail("status", status);
    scope.detail("factCount", w.ordinal);
  }

  /** The per-event write plan. Holds the running ordinal for idempotency keys and links. */
  private final class Writer {
    private final CommandContext ctx;
    private final SourceRow source;
    private final CanonicalEvent ev;
    private final Mapping mapping;
    private final UUID eventId;
    private final CommandScope scope;
    private final Instant now;
    int ordinal = 0;

    Writer(
        CommandContext ctx,
        SourceRow source,
        RawRow raw,
        CanonicalEvent ev,
        Mapping mapping,
        UUID eventId,
        CommandScope scope,
        Instant now) {
      this.ctx = ctx;
      this.source = source;
      this.ev = ev;
      this.mapping = mapping;
      this.eventId = eventId;
      this.scope = scope;
      this.now = now;
    }

    /** Returns true when an identity needs review. */
    boolean apply() {
      boolean review = false;
      JsonNode d = ev.data();
      Instant effective = Instant.parse(d.get("effectiveAt").asString());
      if (ev.type().startsWith("person.")) {
        String ref = d.get("personRef").asString();
        UUID person = ensureEntity("PERSON", ref);
        if (ev.type().equals("person.employment.started")) {
          resolution.registerPersonKeys(
              person,
              source.sourceKey(),
              ref,
              text(d, "email"),
              text(d, "displayName"),
              now,
              scope.commandId());
        } else {
          resolution.registerPersonKeys(
              person, source.sourceKey(), ref, null, null, now, scope.commandId());
        }
        attributes(person, effective);
      } else {
        String ref = d.get("accountRef").asString();
        UUID account = ensureEntity("IDENTITY_ACCOUNT", ref);
        attributes(account, effective);
        if (ev.type().equals("identity.account.created")) {
          var holder =
              resolution.resolveHolder(
                  account,
                  source.sourceKey(),
                  eventId,
                  text(d, "employeeId"),
                  text(d, "email"),
                  text(d, "displayName"),
                  now,
                  scope.commandId());
          if (holder.isPresent()) {
            HolderResolution h = holder.get();
            if (h.holderEntityId() != null) {
              record(h.holderEntityId(), "holds", account, null, effective);
            } else if (h.classification() != Classification.NONE) {
              review = true;
            }
          }
        } else if (ev.type().equals("identity.account.entitlement_changed")) {
          UUID asset = ensureEntity("ASSET", d.get("assetRef").asString());
          record(account, "grants_access_to", asset, null, effective);
        }
      }
      return review;
    }

    private void attributes(UUID entity, Instant effective) {
      JsonNode d = ev.data();
      for (FactMapping m : mapping.facts()) {
        Object value;
        if (m.field() != null) {
          JsonNode node = d.get(m.field());
          if (node == null || node.isNull()) {
            if (m.optional()) {
              continue;
            }
            throw new IllegalStateException("Mapping field missing: " + m.field());
          }
          value = convert(node, m.as());
        } else {
          value = m.literal();
        }
        record(entity, m.predicate(), null, value, effective);
      }
    }

    private Object convert(JsonNode node, String as) {
      if ("DATE".equals(as)) {
        return node.asString().substring(0, 10);
      }
      if (node.isBoolean()) {
        return node.asBoolean();
      }
      return node.asString();
    }

    private UUID ensureEntity(String type, String ref) {
      var existing = resolution.findBySourceRef(source.sourceKey(), ref, type);
      if (existing.isPresent()) {
        return existing.get();
      }
      UUID id = entities.createWithinCommand(ctx, type, null, scope).id();
      resolution.bindSourceRef(source.sourceKey(), ref, id, type, now, scope.commandId());
      if ("ASSET".equals(type)) {
        record(id, "name", null, ref, ev.occurredAt());
      }
      return id;
    }

    private void record(UUID entity, String predicate, UUID object, Object value, Instant from) {
      int ord = ordinal++;
      List<UUID> none = new ArrayList<>();
      // A late event must not clobber a newer state: bound it at the next known change.
      Instant to = null;
      if (object == null) {
        to = queries.nextValidFromAfter(ctx, entity, predicate, from).orElse(null);
      }
      var result =
          facts.recordWithinCommand(
              ctx,
              new RecordFactCommand(
                  entity,
                  predicate,
                  object,
                  value,
                  from,
                  to,
                  Basis.OBSERVED,
                  Confidence.CERTAIN,
                  TimePrecision.INSTANT,
                  source.sourceKey(),
                  ev.id(),
                  eventId + ":" + ord,
                  none,
                  none),
              scope);
      repository.insertFactLink(
          eventId, ord, result.factId(), mapping.mappingVersion(), result.duplicate());
    }

    private String text(JsonNode d, String field) {
      JsonNode n = d.get(field);
      return n == null || n.isNull() ? null : n.asString();
    }
  }
}
