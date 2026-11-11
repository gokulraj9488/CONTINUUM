package com.continuum.platform.audit.internal;

import com.continuum.platform.actor.ActorType;
import com.continuum.platform.audit.AuditOutcome;
import com.continuum.platform.time.TimeSupport;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.UUID;

/**
 * Computes the hash of one audit record (hash version 1).
 *
 * <p>Input is a domain tag followed by length-prefixed fields in a fixed order, so that no
 * combination of field values can be re-parsed as a different combination. A null field is encoded
 * with length -1. The previous record's hash is part of the input, which chains the records.
 *
 * <p>What this proves, and what it does not, is documented in PHASE2_SECURITY_REVIEW.md: it makes
 * modification, deletion or reordering of records inside the chain detectable, but it cannot by
 * itself reveal truncation of the tail or a complete rewrite of the chain by someone able to write
 * to the database.
 */
public final class AuditHasher {

  public static final int VERSION = 1;
  private static final byte[] TAG = "CONTINUUM-AUDIT-V1".getBytes(StandardCharsets.US_ASCII);

  private AuditHasher() {}

  public static byte[] hash(
      UUID tenantId,
      long sequence,
      UUID id,
      Instant occurredAt,
      UUID actorId,
      ActorType actorType,
      String commandType,
      AuditOutcome outcome,
      String correlationId,
      String detailsCanonicalJson,
      byte[] previousHash) {
    MessageDigest digest = sha256();
    digest.update(TAG);
    frame(digest, text(tenantId.toString()));
    frame(digest, text(Long.toString(sequence)));
    frame(digest, text(id.toString()));
    frame(digest, text(Long.toString(TimeSupport.epochMicros(occurredAt))));
    frame(digest, text(actorId.toString()));
    frame(digest, text(actorType.name()));
    frame(digest, text(commandType));
    frame(digest, text(outcome.name()));
    frame(digest, correlationId == null ? null : text(correlationId));
    frame(digest, text(detailsCanonicalJson));
    frame(digest, previousHash);
    return digest.digest();
  }

  private static byte[] text(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  private static void frame(MessageDigest digest, byte[] bytes) {
    if (bytes == null) {
      digest.update(ByteBuffer.allocate(4).putInt(-1).array());
      return;
    }
    digest.update(ByteBuffer.allocate(4).putInt(bytes.length).array());
    digest.update(bytes);
  }

  private static MessageDigest sha256() {
    try {
      return MessageDigest.getInstance("SHA-256");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is required by the JVM specification", e);
    }
  }
}
