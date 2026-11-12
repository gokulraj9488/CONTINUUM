package com.continuum.platform.secret;

import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import org.springframework.stereotype.Component;

/** Reads secret versions from {@link SecretsProperties}. Newest version first. */
@Component
public class ConfiguredSecretProvider implements SecretProvider {

  private final SecretsProperties properties;

  public ConfiguredSecretProvider(SecretsProperties properties) {
    this.properties = properties;
  }

  @Override
  public List<SecretVersion> versions(String ref) {
    List<SecretsProperties.Entry> entries = properties.refs().get(ref);
    if (entries == null) {
      return List.of();
    }
    return entries.stream()
        .map(e -> new SecretVersion(e.version(), Base64.getDecoder().decode(e.value())))
        .sorted(Comparator.comparingInt(SecretVersion::version).reversed())
        .toList();
  }
}
