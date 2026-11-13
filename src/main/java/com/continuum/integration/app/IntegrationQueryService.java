package com.continuum.integration.app;

import com.continuum.integration.persistence.IntegrationRepository;
import com.continuum.integration.persistence.IntegrationRepository.ProcessingRow;
import com.continuum.integration.persistence.IntegrationRepository.RawRow;
import com.continuum.integration.security.PayloadCipher;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.tenancy.TenantTransactions;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Reads event processing state. The raw payload is reachable only through {@link #readRaw}, which
 * needs the raw-event permission (integration_admin and auditor_readonly by default) and writes an
 * audit record for every access.
 */
@Service
public class IntegrationQueryService {

  public record EventStatus(
      UUID eventId,
      String sourceKey,
      String canonicalType,
      Instant occurredAt,
      Instant receivedAt,
      String status,
      String failureClass,
      int attempts,
      String outboxStatus,
      List<UUID> factIds,
      List<ProcessingRow> history) {}

  private final TenantTransactions transactions;
  private final CommandRunner runner;
  private final AuthorisationService authorisation;
  private final IntegrationRepository repository;
  private final PayloadCipher cipher;

  public IntegrationQueryService(
      TenantTransactions transactions,
      CommandRunner runner,
      AuthorisationService authorisation,
      IntegrationRepository repository,
      PayloadCipher cipher) {
    this.transactions = transactions;
    this.runner = runner;
    this.authorisation = authorisation;
    this.repository = repository;
    this.cipher = cipher;
  }

  public List<UUID> recent(CommandContext ctx, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.INTEGRATION_EVENT_READ);
          return repository.recentEvents(Math.max(1, Math.min(limit, 500)));
        });
  }

  public List<String> recentRejections(CommandContext ctx, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.INTEGRATION_EVENT_READ);
          return repository.recentRejections(Math.max(1, Math.min(limit, 500)));
        });
  }

  public EventStatus status(CommandContext ctx, UUID eventId) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.INTEGRATION_EVENT_READ);
          return statusInTransaction(eventId);
        });
  }

  /** For callers already inside a tenant transaction. */
  public EventStatus statusInTransaction(UUID eventId) {
    RawRow raw =
        repository.findRawMeta(eventId).orElseThrow(() -> new NotFoundException("Event not found"));
    var history = repository.processingHistory(eventId);
    ProcessingRow latest = history.get(history.size() - 1);
    String[] outbox = repository.outboxState(eventId).orElse(null);
    String status = latest.status();
    if (outbox != null && "DEAD".equals(outbox[0]) && !"FAILED_PERMANENT".equals(status)) {
      status = "DEAD";
    } else if (outbox != null
        && "PENDING".equals(outbox[0])
        && Integer.parseInt(outbox[1]) > 0
        && "RECEIVED".equals(status)) {
      status = "RETRYING";
    }
    return new EventStatus(
        eventId,
        raw.sourceKey(),
        raw.canonicalType(),
        raw.occurredAt(),
        raw.receivedAt(),
        status,
        latest.failureClass(),
        outbox == null ? 0 : Integer.parseInt(outbox[1]),
        outbox == null ? null : outbox[0],
        repository.factsOfEvent(eventId),
        history);
  }

  /** Decrypts and returns the original envelope. Audited; never used by rule evaluation. */
  public String readRaw(CommandContext ctx, UUID eventId) {
    return runner.execute(
        ctx,
        "integration.rawevent.read",
        scope -> {
          authorisation.require(ctx, Action.INTEGRATION_RAWEVENT_READ);
          RawRow raw =
              repository
                  .findRaw(eventId)
                  .orElseThrow(() -> new NotFoundException("Event not found"));
          scope.detail("eventId", eventId);
          return new String(
              cipher.open(
                  raw.ciphertext(),
                  raw.nonce(),
                  raw.keyRef(),
                  raw.keyVersion(),
                  TenantContext.require(),
                  raw.sourceId(),
                  eventId),
              StandardCharsets.UTF_8);
        });
  }
}
