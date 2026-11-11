package com.continuum.platform.audit;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.audit.internal.AuditHasher;
import com.continuum.platform.audit.internal.AuditRepository;
import com.continuum.platform.audit.internal.CanonicalJson;
import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.time.TimeSupport;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Append-only, tenant-scoped, hash-chained audit log: one record per command.
 *
 * <p>All methods must run inside a tenant transaction (see {@code TenantTransactions}). Appends
 * take a per-tenant advisory lock for the rest of the transaction, so sequence numbers are gap-free
 * and the chain is linear even under concurrency; the record commits atomically with the command it
 * describes.
 *
 * <p>Details must never contain personal content: record identifiers, counts, hashes and codes
 * only.
 */
@Service
public class AuditService {

  private static final int VERIFY_PAGE = 5_000;

  private final AuditRepository repository;
  private final Clock clock;

  public AuditService(AuditRepository repository, Clock clock) {
    this.repository = repository;
    this.clock = clock;
  }

  /** Appends one audit record for a command and returns its sequence number. */
  public long append(
      CommandContext ctx,
      String commandType,
      AuditOutcome outcome,
      UUID commandId,
      Map<String, Object> details) {
    UUID tenant = TenantContext.require();
    if (!tenant.equals(ctx.tenantId())) {
      throw new IllegalStateException(
          "command context tenant does not match the transaction tenant");
    }
    repository.lockChain();
    var head = repository.head();
    long sequence = head.map(h -> h.sequence() + 1).orElse(1L);
    byte[] previous = head.map(AuditRepository.Head::hash).orElse(null);

    Map<String, Object> body = new LinkedHashMap<>(details);
    body.put("commandId", commandId);
    String canonical = CanonicalJson.write(body);

    UUID id = UUID.randomUUID();
    Instant occurredAt = TimeSupport.now(clock);
    byte[] hash =
        AuditHasher.hash(
            tenant,
            sequence,
            id,
            occurredAt,
            ctx.actor().id(),
            ctx.actor().type(),
            commandType,
            outcome,
            ctx.correlationId(),
            canonical,
            previous);
    repository.insert(
        sequence,
        id,
        occurredAt,
        ctx.actor().id(),
        ctx.actor().type(),
        commandType,
        outcome,
        ctx.correlationId(),
        canonical,
        previous,
        hash);
    return sequence;
  }

  public List<AuditRecordView> list(long afterSequence, int limit) {
    return repository.page(afterSequence, Math.min(Math.max(limit, 1), 1_000));
  }

  /** Recomputes the whole chain for the current tenant. Read-only. */
  public AuditVerificationResult verify() {
    long expectedSequence = 1;
    String expectedPrevious = null;
    long checked = 0;
    String lastHash = null;
    Long lastSequence = null;
    long cursor = 0;

    while (true) {
      List<AuditRecordView> page = repository.page(cursor, VERIFY_PAGE);
      if (page.isEmpty()) {
        break;
      }
      for (AuditRecordView r : page) {
        if (r.sequence() != expectedSequence) {
          return failure(
              checked,
              lastSequence,
              lastHash,
              expectedSequence,
              r.sequence() > expectedSequence
                  ? "MISSING_RECORD: expected sequence "
                      + expectedSequence
                      + " but found "
                      + r.sequence()
                  : "UNEXPECTED_SEQUENCE: expected "
                      + expectedSequence
                      + " but found "
                      + r.sequence());
        }
        if (!java.util.Objects.equals(r.previousHash(), expectedPrevious)) {
          return failure(checked, lastSequence, lastHash, r.sequence(), "PREVIOUS_HASH_MISMATCH");
        }
        byte[] previous =
            expectedPrevious == null ? null : HexFormat.of().parseHex(expectedPrevious);
        byte[] recomputed =
            AuditHasher.hash(
                TenantContext.require(),
                r.sequence(),
                r.id(),
                r.occurredAt(),
                r.actorId(),
                r.actorType(),
                r.commandType(),
                r.outcome(),
                r.correlationId(),
                r.details(),
                previous);
        if (!HexFormat.of().formatHex(recomputed).equals(r.recordHash())) {
          return failure(checked, lastSequence, lastHash, r.sequence(), "RECORD_HASH_MISMATCH");
        }
        expectedPrevious = r.recordHash();
        expectedSequence++;
        checked++;
        lastHash = r.recordHash();
        lastSequence = r.sequence();
      }
      cursor = page.get(page.size() - 1).sequence();
    }
    return new AuditVerificationResult(
        true, checked, lastSequence, lastHash, null, AuditVerificationResult.LIMITATIONS);
  }

  private static AuditVerificationResult failure(
      long checked, Long headSequence, String headHash, long atSequence, String reason) {
    return new AuditVerificationResult(
        false,
        checked,
        headSequence,
        headHash,
        new AuditVerificationResult.Failure(atSequence, reason),
        AuditVerificationResult.LIMITATIONS);
  }
}
