package com.continuum.testsupport;

import com.continuum.platform.secret.SecretProvider;
import com.continuum.platform.secret.SecretVersion;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory secrets for tests. Values are random per run; nothing here is a real credential. */
public final class TestSecretProvider implements SecretProvider {

  private final ConcurrentHashMap<String, List<SecretVersion>> secrets = new ConcurrentHashMap<>();
  private final SecureRandom random = new SecureRandom();

  public TestSecretProvider() {
    put("payload-default", 1, randomKey());
  }

  public byte[] randomKey() {
    byte[] k = new byte[32];
    random.nextBytes(k);
    return k;
  }

  public void put(String ref, int version, byte[] value) {
    secrets.compute(
        ref,
        (r, list) -> {
          List<SecretVersion> out = list == null ? new ArrayList<>() : new ArrayList<>(list);
          out.removeIf(v -> v.version() == version);
          out.add(new SecretVersion(version, value));
          out.sort(Comparator.comparingInt(SecretVersion::version).reversed());
          return out;
        });
  }

  public void remove(String ref) {
    secrets.remove(ref);
  }

  @Override
  public List<SecretVersion> versions(String ref) {
    return secrets.getOrDefault(ref, List.of());
  }
}
