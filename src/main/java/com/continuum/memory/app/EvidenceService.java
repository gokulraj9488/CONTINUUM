package com.continuum.memory.app;

import com.continuum.memory.MemoryEvidenceProperties;
import com.continuum.memory.domain.EvidenceView;
import com.continuum.memory.persistence.EntityRepository;
import com.continuum.memory.persistence.EvidenceContentStore;
import com.continuum.memory.persistence.EvidenceRepository;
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
import com.continuum.platform.time.TimeSupport;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;

/**
 * Registers and reads evidence (FR-M-11).
 *
 * <p>Two ways to register. {@link #register} records METADATA only (decision B7): the artefact is
 * not stored or verified, and a declared hash is recorded as declared. {@link #registerWithContent}
 * receives the bytes (V038, ADR-026): CONTINUUM computes their SHA-256 itself, checks them against
 * the declared media type, seals them with the platform's authenticated encryption (SecretBox,
 * AES-256-GCM, versioned key, bound to tenant, evidence id and digest) and stores them; the row is
 * RETAINED and its hash verified. {@link #content} returns the bytes only after re-verifying them,
 * to roles allowed {@code memory.evidence.content.read} (never the AI actor), and audits every
 * read. Nothing here logs or audits content: audit details are identifiers, digests, sizes and
 * codes.
 */
@Service
public class EvidenceService {

  private static final Set<String> TYPES =
      Set.of("DOCUMENT", "SCREENSHOT", "CONNECTOR_SNAPSHOT", "LOG_EXTRACT", "ATTESTATION", "OTHER");
  private static final Set<String> RETENTION = Set.of("STANDARD", "EXTENDED", "LEGAL_HOLD");
  private static final Set<String> SENSITIVITY = Set.of("LOW", "MEDIUM", "HIGH", "RESTRICTED");
  private static final Pattern SOURCE_KEY = Pattern.compile("^[a-z0-9][a-z0-9._:-]{0,127}$");
  private static final Pattern SHA256_HEX = Pattern.compile("^[0-9a-fA-F]{64}$");

  /** Media types accepted for retained evidence; each is checked against the bytes. */
  public static final Set<String> CONTENT_TYPES =
      Set.of(
          "application/pdf",
          "image/png",
          "image/jpeg",
          "text/plain",
          "text/csv",
          "application/json");

  private static final byte[] PDF = "%PDF-".getBytes(StandardCharsets.US_ASCII);
  private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'};
  private static final byte[] JPEG = {(byte) 0xff, (byte) 0xd8, (byte) 0xff};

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

  /** Evidence whose bytes CONTINUUM receives and keeps. */
  public record RetainEvidence(RegisterEvidence metadata, String contentType, byte[] content) {}

  /** Re-verified bytes of retained evidence. */
  public record EvidenceContent(EvidenceView evidence, byte[] bytes) {}

  private final CommandRunner runner;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final EntityRepository entities;
  private final EvidenceRepository evidence;
  private final EvidenceContentStore store;
  private final SecretBox box;
  private final MemoryEvidenceProperties properties;
  private final Clock clock;

  public EvidenceService(
      CommandRunner runner,
      TenantTransactions transactions,
      AuthorisationService authorisation,
      EntityRepository entities,
      EvidenceRepository evidence,
      EvidenceContentStore store,
      SecretBox box,
      MemoryEvidenceProperties properties,
      Clock clock) {
    this.runner = runner;
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.entities = entities;
    this.evidence = evidence;
    this.store = store;
    this.box = box;
    this.properties = properties;
    this.clock = clock;
  }

  public EvidenceView register(CommandContext ctx, RegisterEvidence cmd) {
    return runner.execute(
        ctx, "memory.evidence.register", scope -> registerWithinCommand(ctx, cmd, scope));
  }

  /** Registers evidence inside a command that is already running (a file import). */
  public EvidenceView registerWithinCommand(
      CommandContext ctx, RegisterEvidence cmd, CommandScope scope) {
    authorisation.require(ctx, Action.EVIDENCE_REGISTER);
    byte[] hash = validateMetadata(cmd);
    UUID id = insert(ctx, scope, cmd, hash, null);
    scope.detail("hasDeclaredHash", hash != null);
    return evidence.find(id).orElseThrow();
  }

  /** Registers evidence and retains its bytes, as one audited command. */
  public EvidenceView registerWithContent(CommandContext ctx, RetainEvidence cmd) {
    return runner.execute(
        ctx,
        "memory.evidence.register",
        scope -> registerWithContentWithinCommand(ctx, cmd, scope));
  }

  /**
   * As {@link #registerWithContent} inside a command that is already running (a file import). The
   * digest is computed here; a declared digest must match it.
   */
  public EvidenceView registerWithContentWithinCommand(
      CommandContext ctx, RetainEvidence cmd, CommandScope scope) {
    authorisation.require(ctx, Action.EVIDENCE_REGISTER);
    if (cmd == null || cmd.metadata() == null) {
      throw new ValidationException("EVIDENCE_FIELDS_REQUIRED", "The evidence fields are required");
    }
    byte[] declared = validateMetadata(cmd.metadata());
    byte[] bytes = cmd.content();
    validateContent(cmd.contentType(), bytes);
    byte[] sha = sha256(bytes);
    if (declared != null && !Arrays.equals(declared, sha)) {
      throw new ValidationException(
          "EVIDENCE_HASH_MISMATCH",
          "The content does not match the SHA-256 digest declared by the sender");
    }
    if (!box.available(properties.keyRef())) {
      // Fail closed: nothing is ever stored unencrypted.
      throw new IllegalStateException("The evidence encryption key is not configured");
    }
    UUID id =
        insert(
            ctx,
            scope,
            cmd.metadata(),
            null,
            new EvidenceRepository.Retained(sha, cmd.contentType(), bytes.length));
    byte[] sealed =
        box.seal(properties.keyRef(), ctx.tenantId(), bytes, aad(ctx.tenantId(), id, sha));
    store.put(id, new EvidenceContentStore.Sealed(sealed, properties.keyRef()));
    scope.detail("retained", true);
    scope.detail("contentType", cmd.contentType());
    scope.detail("sizeBytes", bytes.length);
    scope.detail("sha256", HexFormat.of().formatHex(sha));
    return evidence.find(id).orElseThrow();
  }

  /** Checks the metadata; returns the declared digest, or null. */
  private byte[] validateMetadata(RegisterEvidence cmd) {
    if (cmd.evidenceType() == null || !TYPES.contains(cmd.evidenceType())) {
      throw new ValidationException("EVIDENCE_TYPE_INVALID", "Unknown evidence type");
    }
    if (cmd.retentionClass() == null || !RETENTION.contains(cmd.retentionClass())) {
      throw new ValidationException("RETENTION_CLASS_INVALID", "Unknown retention class");
    }
    if (cmd.sensitivity() == null || !SENSITIVITY.contains(cmd.sensitivity())) {
      throw new ValidationException("SENSITIVITY_INVALID", "Unknown sensitivity");
    }
    if (cmd.sourceSystemKey() == null || !SOURCE_KEY.matcher(cmd.sourceSystemKey()).matches()) {
      throw new ValidationException("SOURCE_KEY_REQUIRED", "A valid sourceSystemKey is required");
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
            "SUBJECT_NOT_PERSON", "Only a PERSON can be the data subject of evidence metadata");
      }
    }
    return hash;
  }

  private UUID insert(
      CommandContext ctx,
      CommandScope scope,
      RegisterEvidence cmd,
      byte[] hash,
      EvidenceRepository.Retained retained) {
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
            scope.commandId()),
        retained);
    scope.detail("evidenceId", id);
    scope.detail("evidenceType", cmd.evidenceType());
    return id;
  }

  private void validateContent(String contentType, byte[] bytes) {
    if (contentType == null || !CONTENT_TYPES.contains(contentType)) {
      throw new ValidationException(
          "EVIDENCE_FORMAT_UNSUPPORTED", "contentType must be one of " + CONTENT_TYPES);
    }
    if (bytes == null || bytes.length == 0) {
      throw new ValidationException("EVIDENCE_EMPTY", "The evidence is empty");
    }
    if (bytes.length > properties.maxBytes()) {
      throw new ValidationException(
          "EVIDENCE_TOO_LARGE", "Evidence may be at most " + properties.maxBytes() + " bytes");
    }
    boolean matches =
        switch (contentType) {
          case "application/pdf" -> startsWith(bytes, PDF);
          case "image/png" -> startsWith(bytes, PNG);
          case "image/jpeg" -> startsWith(bytes, JPEG);
          default -> isText(bytes);
        };
    if (!matches) {
      throw new ValidationException(
          "EVIDENCE_FORMAT_MISMATCH", "The content is not a valid " + contentType + " file");
    }
  }

  private static boolean startsWith(byte[] bytes, byte[] prefix) {
    return bytes.length >= prefix.length
        && Arrays.equals(Arrays.copyOf(bytes, prefix.length), prefix);
  }

  /** Well-formed UTF-8 without NUL: text, not binary disguised as text. */
  private static boolean isText(byte[] bytes) {
    for (byte b : bytes) {
      if (b == 0) {
        return false;
      }
    }
    try {
      StandardCharsets.UTF_8
          .newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes));
      return true;
    } catch (CharacterCodingException e) {
      return false;
    }
  }

  // ------------------------------------------------------------------------- content read

  /**
   * The retained bytes, re-verified. Every read is audited with its outcome; a read that cannot be
   * served (not retained, erased, altered or unreadable) is recorded and refused, so corrupt
   * evidence is never handed out as if it were sound.
   */
  public EvidenceContent content(CommandContext ctx, UUID id) {
    String[] status = new String[1];
    Object[] result = new Object[2];
    runner.execute(
        ctx,
        "memory.evidence.content.read",
        scope -> {
          authorisation.require(ctx, Action.EVIDENCE_CONTENT_READ);
          EvidenceView v =
              evidence.find(id).orElseThrow(() -> new NotFoundException("Evidence not found"));
          scope.detail("evidenceId", id);
          if (v.erased()) {
            status[0] = "ERASED";
          } else if (!"RETAINED".equals(v.storageStatus())) {
            status[0] = "NOT_RETAINED";
          } else {
            byte[] sha = HexFormat.of().parseHex(v.declaredContentHash());
            status[0] = "UNREADABLE";
            var sealed = store.get(id);
            if (sealed.isPresent()) {
              try {
                byte[] plain =
                    box.open(
                        sealed.get().keyRef(),
                        ctx.tenantId(),
                        sealed.get().bytes(),
                        aad(ctx.tenantId(), id, sha));
                if (Arrays.equals(sha256(plain), sha)) {
                  status[0] = "VERIFIED";
                  result[1] = plain;
                } else {
                  status[0] = "TAMPERED";
                }
              } catch (IllegalStateException e) {
                // An authentication failure means the stored bytes (or their binding) were altered.
                status[0] =
                    e.getCause() instanceof GeneralSecurityException ? "TAMPERED" : "UNREADABLE";
              }
            }
          }
          result[0] = v;
          scope.detail("status", status[0]);
          return null;
        });
    switch (status[0]) {
      case "VERIFIED" -> {
        return new EvidenceContent((EvidenceView) result[0], (byte[]) result[1]);
      }
      case "ERASED" ->
          throw new ConflictException("EVIDENCE_ERASED", "The evidence content has been erased");
      case "NOT_RETAINED" ->
          throw new ConflictException(
              "EVIDENCE_NOT_RETAINED",
              "This evidence is a reference only; CONTINUUM does not hold its content");
      case "TAMPERED" ->
          throw new ConflictException(
              "EVIDENCE_TAMPERED", "The stored evidence does not match its recorded digest");
      default ->
          throw new ConflictException("EVIDENCE_UNREADABLE", "The stored evidence cannot be read");
    }
  }

  private static String aad(UUID tenant, UUID evidence, byte[] sha) {
    return "memory.evidence:" + tenant + ":" + evidence + ":" + HexFormat.of().formatHex(sha);
  }

  static byte[] sha256(byte[] bytes) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(bytes);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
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
