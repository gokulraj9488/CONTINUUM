package com.continuum.trust.app;

import java.util.List;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.model.GetPublicKeyRequest;
import software.amazon.awssdk.services.kms.model.GetPublicKeyResponse;
import software.amazon.awssdk.services.kms.model.MessageType;
import software.amazon.awssdk.services.kms.model.SignRequest;
import software.amazon.awssdk.services.kms.model.SigningAlgorithmSpec;

/**
 * Signs with an AWS KMS asymmetric key (ECC_NIST_P256, SIGN_VERIFY). The private key never leaves
 * KMS; the application sends the 32-byte digest (MessageType DIGEST, ECDSA_SHA_256) and receives a
 * DER signature. Credentials come from the default AWS provider chain (the instance role); nothing
 * is configured in the application. Rotation: create a new KMS key and point kms-key-id at it; the
 * old key's public half stays registered, so its signatures still verify.
 */
public final class KmsRecordSigner implements RecordSigner {

  private final KmsClient kms;
  private final String keyId;

  public KmsRecordSigner(KmsClient kms, String keyId) {
    if (keyId == null || keyId.isBlank()) {
      throw new IllegalStateException(
          "continuum.trust.kms-key-id is required for the AWS_KMS backend");
    }
    this.kms = kms;
    this.keyId = keyId;
  }

  @Override
  public String backend() {
    return "AWS_KMS";
  }

  @Override
  public List<KeyMaterial> keys() {
    GetPublicKeyResponse r = kms.getPublicKey(GetPublicKeyRequest.builder().keyId(keyId).build());
    if (!r.signingAlgorithms().contains(SigningAlgorithmSpec.ECDSA_SHA_256)) {
      throw new IllegalStateException("The KMS key must be ECC_NIST_P256 for SIGN_VERIFY");
    }
    String arn = r.keyId() == null ? keyId : r.keyId();
    return List.of(new KeyMaterial(backend(), arn, r.publicKey().asByteArray(), 1));
  }

  @Override
  public byte[] signDigest(String keyReference, byte[] digest) {
    return kms.sign(
            SignRequest.builder()
                .keyId(keyReference)
                .message(SdkBytes.fromByteArray(digest))
                .messageType(MessageType.DIGEST)
                .signingAlgorithm(SigningAlgorithmSpec.ECDSA_SHA_256)
                .build())
        .signature()
        .asByteArray();
  }
}
