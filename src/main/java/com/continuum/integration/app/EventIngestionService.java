package com.continuum.integration.app;

import com.continuum.integration.config.IntegrationProperties;
import com.continuum.integration.domain.CanonicalEvent;
import com.continuum.integration.domain.EnvelopeParser;
import com.continuum.integration.persistence.IntegrationRepository;
import com.continuum.integration.persistence.IntegrationRepository.SourceRow;
import com.continuum.integration.security.PayloadCipher;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.outbox.OutboxPublisher;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/**
 * Accepts a canonical event: validates it, binds it to the authenticated tenant and source, stores
 * the raw payload encrypted, records the first processing state, and queues normalisation, all in
 * one transaction. The caller is told the event was accepted only after that transaction commits,
 * so an acknowledged event is durable. A refusal is audited and recorded as metadata without the
 * payload, so nothing is silently dropped.
 */
@Service
public class EventIngestionService {

  public enum Ingress {
    API,
    WEBHOOK
  }

  public record Receipt(UUID eventId, boolean duplicate, String status) {}

  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final IntegrationRepository repository;
  private final PayloadCipher cipher;
  private final OutboxPublisher outbox;
  private final IntegrationProperties properties;
  private final EnvelopeParser parser;
  private final Clock clock;

  public EventIngestionService(
      CommandRunner runner,
      TenantTransactions transactions,
      AuthorisationService authorisation,
      IntegrationRepository repository,
      PayloadCipher cipher,
      OutboxPublisher outbox,
      IntegrationProperties properties,
      JsonMapper json,
      Clock clock) {
    this.runner = runner;
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.repository = repository;
    this.cipher = cipher;
    this.outbox = outbox;
    this.properties = properties;
    this.parser = new EnvelopeParser(json, properties.maxPayloadBytes());
    this.clock = clock;
  }

  /**
   * @param sourceAllowed whether the authenticated caller may send for the named source key (token
   *     scopes for the API, the URL for a signed webhook)
   */
  public Receipt ingest(
      CommandContext ctx, byte[] body, Ingress ingress, Predicate<String> sourceAllowed) {
    try {
      return runner.execute(
          ctx,
          "integration.event.ingest",
          scope -> doIngest(ctx, body, ingress, sourceAllowed, scope));
    } catch (ValidationException | ConflictException | AuthorisationDeniedException e) {
      String code =
          e instanceof ValidationException v
              ? v.code()
              : e instanceof ConflictException c ? c.code() : "FORBIDDEN";
      recordRejection(ctx, body, ingress, code);
      throw e;
    }
  }

  private Receipt doIngest(
      CommandContext ctx,
      byte[] body,
      Ingress ingress,
      Predicate<String> sourceAllowed,
      com.continuum.platform.command.CommandScope scope) {
    authorisation.require(ctx, Action.INTEGRATION_EVENT_INGEST);
    CanonicalEvent event = parser.parse(body);
    scope.detail("sourceKey", event.sourceKey());
    scope.detail("canonicalType", event.type());
    if (!sourceAllowed.test(event.sourceKey())) {
      throw new AuthorisationDeniedException(
          Action.INTEGRATION_EVENT_INGEST.code(), "the caller is not authorised for this source");
    }
    if (event.assertedTenant() != null
        && !event.assertedTenant().equals(ctx.tenantId().toString())) {
      throw new ValidationException("TENANT_MISMATCH", "The event names a different tenant");
    }
    SourceRow source =
        repository
            .findSourceByKey(event.sourceKey())
            .orElseThrow(() -> new ValidationException("SOURCE_UNKNOWN", "Unknown source system"));
    if (!source.active()) {
      throw new ValidationException("SOURCE_SUSPENDED", "The source system is suspended");
    }
    if (!source.actorId().equals(ctx.actor().id())) {
      throw new AuthorisationDeniedException(
          Action.INTEGRATION_EVENT_INGEST.code(),
          "the caller is not the registered actor of this source");
    }
    Instant now = TimeSupport.now(clock);
    if (event.occurredAt().isAfter(now.plus(properties.timestampTolerance()))) {
      throw new ValidationException("EVENT_TIME_IN_FUTURE", "The event time is in the future");
    }
    byte[] hash = sha256(body);
    UUID eventId = UUID.randomUUID();
    PayloadCipher.Sealed sealed = cipher.seal(body, ctx.tenantId(), source.sourceId(), eventId);
    boolean inserted =
        repository.insertRawIfAbsent(
            eventId,
            source.sourceId(),
            source.sourceKey(),
            event.dedupKey(),
            event.type(),
            event.schemaVersion(),
            event.occurredAt(),
            now,
            hash,
            sealed.ciphertext(),
            sealed.nonce(),
            sealed.keyRef(),
            sealed.keyVersion(),
            ingress.name(),
            event.correlationId() != null ? event.correlationId() : ctx.correlationId(),
            ctx.actor().id(),
            scope.commandId());
    if (!inserted) {
      UUID existing =
          repository.findEventByDedup(source.sourceId(), event.dedupKey()).orElseThrow()[0];
      if (!Arrays.equals(repository.envelopeHashOf(existing), hash)) {
        throw new ConflictException(
            "EVENT_KEY_REUSED", "The dedup key was already used for different content");
      }
      scope.outcome(AuditOutcome.DUPLICATE);
      scope.detail("eventId", existing);
      return new Receipt(
          existing, true, repository.latestProcessing(existing).orElseThrow().status());
    }
    repository.insertProcessing(eventId, "RECEIVED", 0, null, null, null, now, scope.commandId());
    // The correlation id the sender put in the envelope follows the event through the outbox, so a
    // trace from the source system reaches the handlers; the request's own id is the fallback.
    outbox.publish(
        event.correlationId() != null ? event.correlationId() : ctx.correlationId(),
        "integration.event",
        eventId.toString(),
        "integration.event.received",
        partitionKey(event),
        Map.of("eventId", eventId.toString()),
        null);
    scope.detail("eventId", eventId);
    return new Receipt(eventId, false, "RECEIVED");
  }

  private void recordRejection(CommandContext ctx, byte[] body, Ingress ingress, String code) {
    try {
      transactions.executeVoid(
          ctx.tenantId(),
          () ->
              repository.insertRejection(
                  null,
                  ctx.actor().id(),
                  code.substring(0, Math.min(code.length(), 64)),
                  ingress.name(),
                  body == null ? null : sha256(body),
                  ctx.correlationId(),
                  TimeSupport.now(clock)));
    } catch (RuntimeException ignored) {
      // The refusal is already audited by the command runner; a failure here must not mask it.
    }
  }

  /** Events about the same record share a partition so they are processed in order. */
  private static String partitionKey(CanonicalEvent event) {
    String ref = null;
    for (String field : new String[] {"personRef", "accountRef"}) {
      if (event.data().has(field)) {
        ref = event.data().get(field).asString();
        break;
      }
    }
    String basis = event.sourceKey() + "|" + (ref == null ? event.dedupKey() : ref);
    return HexFormat.of()
        .formatHex(sha256(basis.getBytes(java.nio.charset.StandardCharsets.UTF_8)), 0, 16);
  }

  static byte[] sha256(byte[] data) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(data);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
