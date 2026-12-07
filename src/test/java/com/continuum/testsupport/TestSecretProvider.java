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

  /** The console key every identity test call presents. */
  public static final String CONSOLE_KEY = "test-console-key-0123456789abcdef0123456789";

  private final ConcurrentHashMap<String, List<SecretVersion>> secrets = new ConcurrentHashMap<>();
  private final SecureRandom random = new SecureRandom();

  public TestSecretProvider() {
    put("payload-default", 1, randomKey());
    // Record signing (V027) and product identity (V025): present in every test context.
    put(
        "trustsigning",
        1,
        com.continuum.platform.secret.EcKeys.generate().getPrivate().getEncoded());
    put(
        "identitytoken",
        1,
        com.continuum.platform.secret.EcKeys.generate().getPrivate().getEncoded());
    put("identitymfa", 1, randomKey());
    put("aicredential", 1, randomKey());
    // Independent assurance: seals evidence bytes (AES-256-GCM through SecretBox).
    put("assuranceevidence", 1, randomKey());
    put("identityconsole", 1, CONSOLE_KEY.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    put(
        "bootstrapadmin",
        1,
        "Bootstrap-Admin-Passphrase-42".getBytes(java.nio.charset.StandardCharsets.UTF_8));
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
