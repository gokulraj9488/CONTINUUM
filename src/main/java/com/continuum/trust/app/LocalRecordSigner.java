package com.continuum.trust.app;

import com.continuum.platform.secret.EcKeys;
import com.continuum.platform.secret.SecretProvider;
import com.continuum.platform.secret.SecretVersion;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Signs with P-256 keys held as versioned secrets (PKCS#8). Rotation: add a new version under the
 * same reference and restart; the new key is registered and signs, the previous one is retired and
 * still verifies everything it signed.
 */
public final class LocalRecordSigner implements RecordSigner {

  private final SecretProvider secrets;
  private final String ref;

  public LocalRecordSigner(SecretProvider secrets, String ref) {
    this.secrets = secrets;
    this.ref = ref;
  }

  @Override
  public String backend() {
    return "LOCAL";
  }

  @Override
  public List<KeyMaterial> keys() {
    List<KeyMaterial> out = new ArrayList<>();
    List<SecretVersion> versions = new ArrayList<>(secrets.versions(ref));
    versions.sort(Comparator.comparingInt(SecretVersion::version));
    for (SecretVersion v : versions) {
      out.add(
          new KeyMaterial(
              backend(),
              "secret:" + ref + "#" + v.version(),
              EcKeys.publicOf(EcKeys.privateKey(v.value())).getEncoded(),
              v.version()));
    }
    return out;
  }

  @Override
  public byte[] signDigest(String keyReference, byte[] digest) {
    String prefix = "secret:" + ref + "#";
    if (!keyReference.startsWith(prefix)) {
      throw new IllegalStateException("Not a key of this signer");
    }
    int version = Integer.parseInt(keyReference.substring(prefix.length()));
    SecretVersion v =
        secrets
            .version(ref, version)
            .orElseThrow(() -> new IllegalStateException("The signing key version is unavailable"));
    try {
      Signature s = Signature.getInstance("NONEwithECDSA");
      s.initSign(EcKeys.privateKey(v.value()));
      s.update(digest);
      return s.sign();
    } catch (java.security.GeneralSecurityException e) {
      throw new IllegalStateException("Signing failed", e);
    }
  }
}
