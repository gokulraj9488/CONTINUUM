package com.continuum.memory.app;

import com.continuum.memory.domain.EvidenceView;
import com.continuum.memory.persistence.EntityRepository;
import com.continuum.memory.persistence.EvidenceRepository;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.platform.time.TimeSupport;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Registers and reads evidence METADATA (decision B7). Registering evidence does not store the
 * artefact and does not verify it. A declared content hash is recorded as declared and is never
 * marked verified in Phase 2.
 */
@Service
public class EvidenceService {

  private static final Set<String> TYPES =
      Set.of("DOCUMENT", "SCREENSHOT", "CONNECTOR_SNAPSHOT", "LOG_EXTRACT", "ATTESTATION", "OTHER");
  private static final Set<String> RETENTION = Set.of("STANDARD", "EXTENDED", "LEGAL_HOLD");
  private static final Set<String> SENSITIVITY = Set.of("LOW", "MEDIUM", "HIGH", "RESTRICTED");
  private static final Pattern SOURCE_KEY = Pattern.compile("^[a-z0-9][a-z0-9._:-]{0,127}$");
  private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-fA-F]{64}$");

  public record RegisterEvidence(
      String evidenceType,
      String title,
      String description,
      String sourceSystemKey,
      String sourceReference,
      String declaredSha256,
      Instant capturedAt,
      String retentionClass,
      String sensitivity,
      UUID subjectEntityId) {}

  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final EntityRepository entities;
  private final EvidenceRepository evidence;
  private final Clock clock;

  public EvidenceService(
      CommandRunner runner,
      TenantTransactions transactions,
      AuthorisationService authorisation,
      EntityRepository entities,
      EvidenceRepository evidence,
      Clock clock) {
    this.runner = runner;
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.entities = entities;
    this.evidence = evidence;
    this.clock = clock;
  }

  public EvidenceView register(CommandContext ctx, RegisterEvidence cmd) {
    return runner.execute(
        ctx,
        "memory.evidence.register",
        scope -> {
          authorisation.require(ctx, Action.EVIDENCE_REGISTER);
          if (cmd.evidenceType() == null || !TYPES.contains(cmd.evidenceType())) {
            throw new ValidationException("EVIDENCE_TYPE_INVALID", "Unknown evidence type");
          }
          if (cmd.retentionClass() == null || !RETENTION.contains(cmd.retentionClass())) {
            throw new ValidationException("RETENTION_CLASS_INVALID", "Unknown retention class");
          }
          if (cmd.sensitivity() == null || !SENSITIVITY.contains(cmd.sensitivity())) {
            throw new ValidationException("SENSITIVITY_INVALID", "Unknown sensitivity");
          }
          if (cmd.sourceSystemKey() == null
              || !SOURCE_KEY.matcher(cmd.sourceSystemKey()).matches()) {
            throw new ValidationException(
                "SOURCE_KEY_REQUIRED", "A valid sourceSystemKey is required");
          }
          byte[] hash = null;
          if (cmd.declaredSha256() != null) {
            if (!SHA256_HEX.matcher(cmd.declaredSha256()).matches()) {
              throw new ValidationException(
                  "HASH_INVALID", "declaredSha256 must be 64 hexadecimal characters");
            }
            hash = HexFormat.of().parseHex(cmd.declaredSha256());
          }
          if (cmd.subjectEntityId() != null) {
            var subject =
                entities
                    .find(cmd.subjectEntityId())
                    .orElseThrow(() -> new NotFoundException("Subject entity not found"));
            if (!"PERSON".equals(subject.type())) {
              throw new ValidationException(
                  "SUBJECT_NOT_PERSON",
                  "Only a PERSON can be the data subject of evidence metadata");
            }
          }
          UUID id = UUID.randomUUID();
          Instant now = TimeSupport.now(clock);
          entities.insertIfAbsent(id, "EVIDENCE", now, ctx.actor().id(), scope.commandId());
          evidence.insert(
              new EvidenceRepository.NewEvidence(
                  id,
                  cmd.evidenceType(),
                  cmd.title(),
                  cmd.description(),
                  cmd.sourceSystemKey(),
                  cmd.sourceReference(),
                  hash,
                  cmd.capturedAt(),
                  cmd.retentionClass(),
                  cmd.sensitivity(),
                  cmd.subjectEntityId(),
                  now,
                  ctx.actor().id(),
                  ctx.actor().type(),
                  scope.commandId()));
          scope.detail("evidenceId", id);
          scope.detail("evidenceType", cmd.evidenceType());
          scope.detail("hasDeclaredHash", hash != null);
          return evidence.find(id).orElseThrow();
        });
  }

  /** The organisation's evidence, newest first (at most 500). */
  public java.util.List<EvidenceView> list(CommandContext ctx, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.EVIDENCE_READ);
          return evidence.list(Math.min(Math.max(limit, 1), 500));
        });
  }

  public EvidenceView get(CommandContext ctx, UUID id) {
    return transactions.executeReadOnly(ctx.tenantId(), () -> getWithinCommand(ctx, id));
  }

  /** As {@link #get} for a caller that already runs inside a tenant transaction. */
  public EvidenceView getWithinCommand(CommandContext ctx, UUID id) {
    authorisation.require(ctx, Action.EVIDENCE_READ);
    return evidence.find(id).orElseThrow(() -> new NotFoundException("Evidence not found"));
  }
}
