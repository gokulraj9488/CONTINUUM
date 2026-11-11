package com.continuum.memory.domain;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;

/**
 * A SHA-256 digest of a fact's material content, using length-prefixed fields so that distinct
 * contents can never produce the same byte stream. It lets a repeated source event be recognised as
 * identical (idempotency), and detects an idempotency key reused for different content. It is
 * cleared on erasure.
 */
public final class FactContentHash {

  private static final byte[] TAG = "CONTINUUM-FACT-V1".getBytes(StandardCharsets.US_ASCII);

  private FactContentHash() {}

  public static byte[] compute(
      UUID tenantId,
      UUID subjectEntityId,
      String predicate,
      UUID objectEntityId,
      String valueJson,
      ValidPeriod period,
      Basis basis,
      String sourceSystemKey,
      String sourceRecordRef,
      Confidence confidence,
      TimePrecision timePrecision) {
    MessageDigest digest = sha256();
    digest.update(TAG);
    frame(digest, tenantId.toString());
    frame(digest, subjectEntityId.toString());
    frame(digest, predicate);
    frame(digest, objectEntityId == null ? null : objectEntityId.toString());
    frame(digest, valueJson);
    frame(digest, period.from().toString());
    frame(digest, period.to() == null ? null : period.to().toString());
    frame(digest, basis.name());
    frame(digest, sourceSystemKey);
    frame(digest, sourceRecordRef);
    frame(digest, confidence.name());
    frame(digest, timePrecision.name());
    return digest.digest();
  }

  private static void frame(MessageDigest digest, String value) {
    if (value == null) {
      digest.update(ByteBuffer.allocate(4).putInt(-1).array());
      return;
    }
    byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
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
