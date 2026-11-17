package com.continuum.trust;

import static org.assertj.core.api.Assertions.assertThat;

import com.continuum.platform.secret.EcKeys;
import com.continuum.testsupport.TestSecretProvider;
import com.continuum.trust.app.KmsRecordSigner;
import com.continuum.trust.app.LocalRecordSigner;
import com.continuum.trust.domain.CanonicalJson;
import java.security.KeyPair;
import java.security.Signature;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.SdkBytes;
import software.amazon.awssdk.services.kms.KmsClient;
import software.amazon.awssdk.services.kms.model.GetPublicKeyRequest;
import software.amazon.awssdk.services.kms.model.GetPublicKeyResponse;
import software.amazon.awssdk.services.kms.model.MessageType;
import software.amazon.awssdk.services.kms.model.SignRequest;
import software.amazon.awssdk.services.kms.model.SignResponse;
import software.amazon.awssdk.services.kms.model.SigningAlgorithmSpec;
import tools.jackson.databind.json.JsonMapper;

/** Canonical form, signing and verification without a database. */
class TrustCryptoTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Test
  void canonicalFormIsIndependentOfKeyOrderAndWhitespace() {
    byte[] a =
        CanonicalJson.bytes(JSON.readTree("{\"b\": 1, \"a\": {\"y\": [1, 2], \"x\": \"é\\n\"}}"));
    byte[] b = CanonicalJson.bytes(JSON.readTree("{\"a\":{\"x\":\"é\\n\",\"y\":[1,2]},\"b\":1}"));
    assertThat(a).isEqualTo(b);
    assertThat(new String(a, java.nio.charset.StandardCharsets.UTF_8))
        .isEqualTo("{\"a\":{\"x\":\"é\\n\",\"y\":[1,2]},\"b\":1}");
    // Any change of content changes the digest.
    byte[] c = CanonicalJson.bytes(JSON.readTree("{\"a\":{\"x\":\"é\\n\",\"y\":[1,3]},\"b\":1}"));
    assertThat(CanonicalJson.sha256(a)).isNotEqualTo(CanonicalJson.sha256(c));
  }

  @Test
  void aLocalSignatureVerifiesWithItsKeyOnlyAndDetectsTampering() throws Exception {
    TestSecretProvider secrets = new TestSecretProvider();
    LocalRecordSigner signer = new LocalRecordSigner(secrets, "trustsigning");
    var key = signer.keys().get(0);
    byte[] digest =
        CanonicalJson.sha256("record".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    byte[] sig = signer.signDigest(key.keyReference(), digest);
    assertThat(verify(key.publicKey(), digest, sig)).isTrue();
    // Another key does not verify it.
    KeyPair other = EcKeys.generate();
    assertThat(verify(other.getPublic().getEncoded(), digest, sig)).isFalse();
    // Altered content (another digest) does not verify.
    byte[] altered =
        CanonicalJson.sha256("record!".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    assertThat(verify(key.publicKey(), altered, sig)).isFalse();
    // The signature equals SHA256withECDSA over the message: verifiers need no CONTINUUM code.
    Signature std = Signature.getInstance("SHA256withECDSA");
    std.initVerify(EcKeys.publicKey(key.publicKey()));
    std.update("record".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    assertThat(std.verify(sig)).isTrue();
  }

  @Test
  void rotationAddsAKeyAndKeepsTheOldOne() {
    TestSecretProvider secrets = new TestSecretProvider();
    secrets.put("trustsigning", 2, EcKeys.generate().getPrivate().getEncoded());
    LocalRecordSigner signer = new LocalRecordSigner(secrets, "trustsigning");
    assertThat(signer.keys()).hasSize(2);
    assertThat(signer.keys().get(1).keyReference()).isEqualTo("secret:trustsigning#2");
  }

  @Test
  void theKmsSignerSendsOnlyTheDigestAndUsesEcdsaSha256() throws Exception {
    KeyPair pair = EcKeys.generate();
    KmsClient fake =
        new KmsClient() {
          @Override
          public String serviceName() {
            return "kms";
          }

          @Override
          public void close() {}

          @Override
          public GetPublicKeyResponse getPublicKey(GetPublicKeyRequest r) {
            return GetPublicKeyResponse.builder()
                .keyId("arn:aws:kms:ap-south-2:000000000000:key/test-key")
                .publicKey(SdkBytes.fromByteArray(pair.getPublic().getEncoded()))
                .signingAlgorithms(SigningAlgorithmSpec.ECDSA_SHA_256)
                .build();
          }

          @Override
          public SignResponse sign(SignRequest r) {
            assertThat(r.messageType()).isEqualTo(MessageType.DIGEST);
            assertThat(r.signingAlgorithm()).isEqualTo(SigningAlgorithmSpec.ECDSA_SHA_256);
            assertThat(r.message().asByteArray()).hasSize(32);
            try {
              Signature s = Signature.getInstance("NONEwithECDSA");
              s.initSign(pair.getPrivate());
              s.update(r.message().asByteArray());
              return SignResponse.builder().signature(SdkBytes.fromByteArray(s.sign())).build();
            } catch (Exception e) {
              throw new IllegalStateException(e);
            }
          }
        };
    KmsRecordSigner signer = new KmsRecordSigner(fake, "alias/continuum-signing");
    var key = signer.keys().get(0);
    assertThat(key.backend()).isEqualTo("AWS_KMS");
    byte[] digest = CanonicalJson.sha256(HexFormat.of().parseHex("00ff"));
    byte[] sig = signer.signDigest(key.keyReference(), digest);
    assertThat(verify(key.publicKey(), digest, sig)).isTrue();
  }

  private static boolean verify(byte[] spki, byte[] digest, byte[] sig) throws Exception {
    Signature s = Signature.getInstance("NONEwithECDSA");
    s.initVerify(EcKeys.publicKey(spki));
    s.update(digest);
    try {
      return s.verify(sig);
    } catch (java.security.SignatureException e) {
      return false;
    }
  }
}
