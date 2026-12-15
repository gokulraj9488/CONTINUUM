package com.continuum.assurance.app;

import com.continuum.assurance.AssuranceProperties;
import com.continuum.assurance.persistence.AssuranceRepository;
import com.continuum.assurance.persistence.AssuranceRepository.EvidenceRow;
import com.continuum.assurance.persistence.EvidenceStore;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.error.ConflictException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.secret.SecretBox;
import com.continuum.platform.tenancy.TenantTransactions;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Evidence: original bytes, hashed before storage, sealed with the platform's approved
 * authenticated encryption (SecretBox, AES-256-GCM, versioned key, bound to tenant and evidence
 * id), verified on every read, retained for a configured period, optionally held, and removable
 * only by the controlled purge. Nothing here logs or audits content; audit details are identifiers,
 * hashes, sizes and codes.
 */
@Service
public class AssuranceEvidenceService {

  public static final Set<String> PURPOSES =
      Set.of("ASSESSMENT_EVIDENCE", "HR_SNAPSHOT", "IDENTITY_SNAPSHOT", "REVIEW_DECISION_SNAPSHOT");
  public static final Set<String> CONTENT_TYPES =
      Set.of("text/csv", "application/json", "text/plain");
  public static final Set<String> SENSITIVITIES = Set.of("LOW", "MEDIUM", "HIGH", "RESTRICTED");
  private static final Pattern LOGICAL_REF =
      Pattern.compile("^[A-Za-z0-9][A-Za-z0-9._:/ -]{0,199}$");
  private static final Pattern SOURCE = Pattern.compile("^[a-z0-9][a-z0-9._:-]{0,127}$");
  private static final Pattern SHA256 = Pattern.compile("^[0-9a-fA-F]{64}$");

  public record IngestCommand(
      String logicalRef,
      String purpose,
      String sourceSystem,
      String contentType,
      String sensitivity,
      String declaredSha256,
      byte[] content) {}

  @io.swagger.v3.oas.annotations.media.Schema(name = "AssuranceEvidenceView")
  public record EvidenceView(
      UUID evidenceId,
      String logicalRef,
      int version,
      String purpose,
      String sourceSystem,
      String contentType,
      long sizeBytes,
      String sha256,
      String sensitivity,
      Instant retainUntil,
      Instant ingestedAt,
      boolean legalHold,
      String state,
      String lastIntegrity) {}

  @io.swagger.v3.oas.annotations.media.Schema(name = "AssuranceVerification")
  public record Verification(
      UUID evidenceId, String status, String expectedSha256, String actualSha256) {}

  /** Opened bytes. Only ever produced after the hash has been re-verified. */
  public record Content(EvidenceView evidence, byte[] bytes) {}

  private final AssuranceRepository repository;
  private final EvidenceStore store;
  private final SecretBox box;
  private final AssuranceProperties properties;
  private final AuthorisationService authorisation;
  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final Clock clock;
  private final SubjectVault vault;

  public AssuranceEvidenceService(
      AssuranceRepository repository,
      EvidenceStore store,
      SecretBox box,
      AssuranceProperties properties,
      AuthorisationService authorisation,
      CommandRunner runner,
      TenantTransactions transactions,
      Clock clock,
      SubjectVault vault) {
    this.vault = vault;
    this.repository = repository;
    this.store = store;
    this.box = box;
    this.properties = properties;
    this.authorisation = authorisation;
    this.runner = runner;
    this.transactions = transactions;
    this.clock = clock;
  }

  // ---------------------------------------------------------------------------------- ingest

  public EvidenceView ingest(CommandContext ctx, IngestCommand cmd) {
    return runner.execute(
        ctx,
        "assurance.evidence.ingest",
        scope -> {
          authorisation.require(ctx, Action.ASSURANCE_EVIDENCE_WRITE);
          return ingestInTransaction(ctx, scope, cmd);
        });
  }

  /** Must run inside a tenant transaction whose caller has been authorised for evidence writing. */
  EvidenceView ingestInTransaction(CommandContext ctx, CommandScope scope, IngestCommand cmd) {
    validate(cmd);
    Instant now = clock.instant();
    byte[] sha = sha256(cmd.content());
    if (cmd.declaredSha256() != null
        && !HexFormat.of().formatHex(sha).equalsIgnoreCase(cmd.declaredSha256())) {
      throw new ValidationException(
          "EVIDENCE_HASH_MISMATCH",
          "The content does not match the SHA-256 digest declared by the sender");
    }
    if (!box.available(properties.evidenceKeyRef())) {
      // Fail closed: nothing is ever stored unencrypted.
      throw new IllegalStateException("The evidence encryption key is not configured");
    }
    UUID id = UUID.randomUUID();
    int days =
        repository.retentionDays(cmd.sensitivity()).orElse(properties.defaultRetentionDays());
    String sealedFor = aad(ctx.tenantId(), id, sha);
    byte[] sealed = box.seal(properties.evidenceKeyRef(), ctx.tenantId(), cmd.content(), sealedFor);
    EvidenceRow row =
        new EvidenceRow(
            id,
            cmd.logicalRef(),
            repository.nextEvidenceVersion(cmd.logicalRef()),
            cmd.purpose(),
            cmd.sourceSystem(),
            cmd.contentType(),
            cmd.content().length,
            sha,
            cmd.declaredSha256() == null ? null : HexFormat.of().parseHex(cmd.declaredSha256()),
            cmd.sensitivity(),
            now.plus(Duration.ofDays(days)),
            now,
            ctx.actor().id(),
            false,
            false,
            null);
    repository.insertEvidence(row);
    store.put(id, new EvidenceStore.Sealed(sealed, properties.evidenceKeyRef()));
    scope
        .detail("evidenceId", id.toString())
        .detail("purpose", cmd.purpose())
        .detail("sizeBytes", cmd.content().length)
        .detail("sha256", row.sha256Hex());
    return view(row);
  }

  private void validate(IngestCommand c) {
    if (c.logicalRef() == null || !LOGICAL_REF.matcher(c.logicalRef()).matches()) {
      throw new ValidationException("EVIDENCE_REF_INVALID", "logicalRef is missing or malformed");
    }
    if (!PURPOSES.contains(c.purpose())) {
      throw new ValidationException("EVIDENCE_PURPOSE_INVALID", "Unknown evidence purpose");
    }
    if (c.sourceSystem() == null || !SOURCE.matcher(c.sourceSystem()).matches()) {
      throw new ValidationException(
          "SOURCE_SYSTEM_INVALID", "sourceSystem is missing or malformed");
    }
    if (!CONTENT_TYPES.contains(c.contentType())) {
      throw new ValidationException(
          "EVIDENCE_FORMAT_UNSUPPORTED", "contentType must be one of " + CONTENT_TYPES);
    }
    if (!SENSITIVITIES.contains(c.sensitivity())) {
      throw new ValidationException("EVIDENCE_SENSITIVITY_INVALID", "Unknown sensitivity");
    }
    if (c.declaredSha256() != null && !SHA256.matcher(c.declaredSha256()).matches()) {
      throw new ValidationException(
          "EVIDENCE_HASH_INVALID", "declaredSha256 must be 64 hex digits");
    }
    byte[] bytes = c.content();
    if (bytes == null || bytes.length == 0) {
      throw new ValidationException("EVIDENCE_EMPTY", "The evidence is empty");
    }
    if (bytes.length > properties.maxEvidenceBytes()) {
      throw new ValidationException(
          "EVIDENCE_TOO_LARGE",
          "Evidence may be at most " + properties.maxEvidenceBytes() + " bytes");
    }
    // Every accepted format is text: require well-formed UTF-8 without NUL (binary disguised as
    // text).
    try {
      StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes));
    } catch (CharacterCodingException e) {
      throw new ValidationException(
          "EVIDENCE_NOT_TEXT", "The content is not well-formed UTF-8 text");
    }
    for (byte b : bytes) {
      if (b == 0) {
        throw new ValidationException("EVIDENCE_NOT_TEXT", "The content contains a NUL byte");
      }
    }
  }

  // ------------------------------------------------------------------------------------ read

  public List<EvidenceView> list(CommandContext ctx, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ASSURANCE_EVIDENCE_READ);
          return repository.evidenceList(Math.min(Math.max(limit, 1), 500)).stream()
              .map(AssuranceEvidenceService::view)
              .toList();
        });
  }

  public EvidenceView get(CommandContext ctx, UUID id) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ASSURANCE_EVIDENCE_READ);
          return view(row(id));
        });
  }

  /** The existence record of a deleted item: no content, no personal data. */
  public record DeletionView(
      UUID evidenceId,
      String logicalRef,
      int version,
      String purpose,
      String contentType,
      long sizeBytes,
      String sha256Hex,
      java.time.Instant deletedAt,
      UUID deletedBy,
      String reason,
      boolean early) {}

  public List<DeletionView> deletions(CommandContext ctx, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ASSURANCE_EVIDENCE_READ);
          return repository.deletions(Math.min(Math.max(limit, 1), 500)).stream()
              .map(
                  d ->
                      new DeletionView(
                          d.evidenceId(),
                          d.logicalRef(),
                          d.version(),
                          d.purpose(),
                          d.contentType(),
                          d.sizeBytes(),
                          d.sha256Hex(),
                          d.deletedAt(),
                          d.deletedBy(),
                          d.reason(),
                          d.early()))
              .toList();
        });
  }

  /** Re-verifies an item and records the result; the bytes are not returned. */
  public Verification verify(CommandContext ctx, UUID id) {
    return runner.execute(
        ctx,
        "assurance.evidence.verify",
        scope -> {
          authorisation.require(ctx, Action.ASSURANCE_EVIDENCE_READ);
          EvidenceRow row = row(id);
          Opened o = open(ctx.tenantId(), row);
          if (!row.purged()) {
            repository.insertIntegrityEvent(id, o.status(), ctx.actor().id(), clock.instant());
          }
          scope.detail("evidenceId", id.toString()).detail("status", o.status());
          return new Verification(id, o.status(), row.sha256Hex(), o.actualHash());
        });
  }

  /**
   * The verified bytes. A failed verification is recorded and refused: corrupt evidence is never
   * handed to a caller as if it were sound.
   */
  public Content content(CommandContext ctx, UUID id) {
    Opened[] holder = new Opened[1];
    EvidenceRow[] rowHolder = new EvidenceRow[1];
    runner.execute(
        ctx,
        "assurance.evidence.content.read",
        scope -> {
          authorisation.require(ctx, Action.ASSURANCE_EVIDENCE_CONTENT_READ);
          EvidenceRow row = row(id);
          Opened o = open(ctx.tenantId(), row);
          if (!row.purged() && !"VERIFIED".equals(o.status())) {
            repository.insertIntegrityEvent(id, o.status(), ctx.actor().id(), clock.instant());
          }
          scope.detail("evidenceId", id.toString()).detail("status", o.status());
          holder[0] = o;
          rowHolder[0] = row;
          return null;
        });
    Opened o = holder[0];
    switch (o.status()) {
      case "VERIFIED" -> {
        return new Content(view(rowHolder[0]), o.bytes());
      }
      case "PURGED" ->
          throw new ConflictException("EVIDENCE_PURGED", "The evidence content has been deleted");
      case "TAMPERED" ->
          throw new ConflictException(
              "EVIDENCE_TAMPERED", "The stored evidence does not match its recorded digest");
      default ->
          throw new ConflictException("EVIDENCE_UNREADABLE", "The stored evidence cannot be read");
    }
  }

  /**
   * Integrity state for a run, without authorisation (the caller has authorised the run). Must run
   * inside a tenant transaction.
   */
  public String integrityStatus(UUID tenantId, UUID evidenceId) {
    EvidenceRow row =
        repository
            .evidence(evidenceId)
            .orElseThrow(() -> new NotFoundException("Evidence not found"));
    return open(tenantId, row).status();
  }

  /** The verified bytes for internal use (snapshot re-import); inside a tenant transaction. */
  Optional<byte[]> verifiedBytes(UUID tenantId, UUID evidenceId) {
    EvidenceRow row =
        repository
            .evidence(evidenceId)
            .orElseThrow(() -> new NotFoundException("Evidence not found"));
    Opened o = open(tenantId, row);
    return "VERIFIED".equals(o.status()) ? Optional.of(o.bytes()) : Optional.empty();
  }

  private record Opened(String status, byte[] bytes, String actualHash) {}

  private Opened open(UUID tenantId, EvidenceRow row) {
    if (row.purged()) {
      return new Opened("PURGED", null, null);
    }
    Optional<EvidenceStore.Sealed> sealed = store.get(row.evidenceId());
    if (sealed.isEmpty()) {
      return new Opened("UNREADABLE", null, null);
    }
    byte[] plain;
    try {
      plain =
          box.open(
              sealed.get().keyRef(),
              tenantId,
              sealed.get().bytes(),
              aad(tenantId, row.evidenceId(), row.sha256()));
    } catch (IllegalStateException e) {
      // An authentication failure means the stored bytes (or their binding) were altered; any other
      // failure (unknown key version, malformed blob) means they cannot be read.
      return new Opened(
          e.getCause() instanceof GeneralSecurityException ? "TAMPERED" : "UNREADABLE", null, null);
    }
    String actual = HexFormat.of().formatHex(sha256(plain));
    if (!actual.equalsIgnoreCase(row.sha256Hex())) {
      return new Opened("TAMPERED", null, actual);
    }
    return new Opened("VERIFIED", plain, actual);
  }

  // ---------------------------------------------------------------- retention, hold, deletion

  public EvidenceView placeHold(CommandContext ctx, UUID id, String reason) {
    return hold(ctx, id, "PLACE", reason);
  }

  public EvidenceView releaseHold(CommandContext ctx, UUID id, String reason) {
    return hold(ctx, id, "RELEASE", reason);
  }

  private EvidenceView hold(CommandContext ctx, UUID id, String action, String reason) {
    requireReason(reason);
    return runner.execute(
        ctx,
        "assurance.evidence.hold." + action.toLowerCase(java.util.Locale.ROOT),
        scope -> {
          authorisation.require(ctx, Action.ASSURANCE_EVIDENCE_HOLD);
          EvidenceRow row = row(id);
          if (row.purged()) {
            throw new ConflictException("EVIDENCE_PURGED", "The evidence has been deleted");
          }
          if ("PLACE".equals(action) == row.legalHold()) {
            throw new ConflictException(
                "PLACE".equals(action) ? "ALREADY_ON_HOLD" : "NOT_ON_HOLD",
                "PLACE".equals(action) ? "Already under legal hold" : "Not under legal hold");
          }
          repository.insertHold(id, action, reason.trim(), ctx.actor().id(), clock.instant());
          scope.detail("evidenceId", id.toString()).detail("action", action);
          return view(row(id));
        });
  }

  /**
   * Deletes the payload and the personal data derived from it. {@code early} must be true to delete
   * before the retention period ends; a legal hold always blocks. What remains is a non-sensitive
   * record that the item existed (identifiers, type, size, digest, who, when, why).
   */
  public EvidenceView purge(CommandContext ctx, UUID id, String reason, boolean early) {
    requireReason(reason);
    return runner.execute(
        ctx,
        "assurance.evidence.purge",
        scope -> {
          authorisation.require(ctx, Action.ASSURANCE_EVIDENCE_PURGE);
          EvidenceRow row = row(id);
          Instant now = clock.instant();
          if (row.purged()) {
            throw new ConflictException("ALREADY_PURGED", "The evidence has already been deleted");
          }
          if (row.legalHold()) {
            throw new ConflictException("LEGAL_HOLD", "The evidence is under legal hold");
          }
          if (!early && row.retainUntil().isAfter(now)) {
            throw new ConflictException(
                "RETENTION_NOT_ENDED",
                "The retention period ends "
                    + row.retainUntil()
                    + "; request an early deletion explicitly");
          }
          int removed = purgeAndErase(ctx, id, reason.trim(), early, now);
          scope
              .detail("evidenceId", id.toString())
              .detail("early", early)
              .detail("rowsRemoved", removed);
          return view(row(id));
        });
  }

  /**
   * Deletes one item's content and parsed copies, then erases every subject that no longer has a
   * retained copy in any other evidence: its vault entry goes, so each token in derived and signed
   * records stops resolving. Caller has authorised and checked retention and legal hold.
   */
  int purgeAndErase(CommandContext ctx, UUID id, String reason, boolean early, Instant now) {
    // Identifiers this item brought in; read before its parsed copies are removed.
    Set<String> held = repository.identifiersOfEvidence(id);
    int removed = repository.purge(id, ctx.actor().id(), reason, early, now);
    held.removeAll(repository.identifiersStillPresent(held));
    if (!held.isEmpty()) {
      repository.eraseSubjects(
          vault.lookupsOf(ctx.tenantId(), held),
          List.of(),
          false,
          "EVIDENCE_PURGE",
          id,
          ctx.actor().id(),
          "evidence " + id + " deleted: " + reason,
          now);
    }
    return removed;
  }

  public java.util.Map<String, Integer> setRetention(
      CommandContext ctx, String sensitivity, int days) {
    if (!SENSITIVITIES.contains(sensitivity)) {
      throw new ValidationException("EVIDENCE_SENSITIVITY_INVALID", "Unknown sensitivity");
    }
    if (days < 1 || days > 36500) {
      throw new ValidationException("RETENTION_INVALID", "Retention must be 1 to 36500 days");
    }
    return runner.execute(
        ctx,
        "assurance.retention.set",
        scope -> {
          authorisation.require(ctx, Action.ASSURANCE_RETENTION_MANAGE);
          repository.setRetention(sensitivity, days, ctx.actor().id(), clock.instant());
          scope.detail("sensitivity", sensitivity).detail("days", days);
          return retentionMap();
        });
  }

  public java.util.Map<String, Integer> retention(CommandContext ctx) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.ASSURANCE_EVIDENCE_READ);
          return retentionMap();
        });
  }

  private java.util.Map<String, Integer> retentionMap() {
    java.util.Map<String, Integer> out = new java.util.TreeMap<>();
    for (String s : SENSITIVITIES) {
      out.put(s, properties.defaultRetentionDays());
    }
    for (String[] p : repository.retentionPolicies()) {
      out.put(p[0], Integer.parseInt(p[1]));
    }
    return out;
  }

  // -------------------------------------------------------------------------------- helpers

  private static void requireReason(String reason) {
    if (reason == null || reason.isBlank() || reason.length() > 500) {
      throw new ValidationException(
          "REASON_REQUIRED", "A reason of 1 to 500 characters is required");
    }
  }

  private EvidenceRow row(UUID id) {
    return repository.evidence(id).orElseThrow(() -> new NotFoundException("Evidence not found"));
  }

  static EvidenceView view(EvidenceRow r) {
    return new EvidenceView(
        r.evidenceId(),
        r.logicalRef(),
        r.version(),
        r.purpose(),
        r.sourceSystemKey(),
        r.contentType(),
        r.sizeBytes(),
        r.sha256Hex(),
        r.sensitivity(),
        r.retainUntil(),
        r.ingestedAt(),
        r.legalHold(),
        r.purged() ? "DELETED" : "ACTIVE",
        r.lastIntegrity());
  }

  private static String aad(UUID tenant, UUID evidence, byte[] sha) {
    return "assurance.evidence:" + tenant + ":" + evidence + ":" + HexFormat.of().formatHex(sha);
  }

  static byte[] sha256(byte[] bytes) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(bytes);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
