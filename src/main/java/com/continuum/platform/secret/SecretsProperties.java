package com.continuum.platform.secret;

import java.util.List;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Secret references and their base64 values, supplied by the environment (injected by a secrets
 * manager in a deployment). There are no defaults and no values in the repository.
 */
@ConfigurationProperties(prefix = "continuum.secrets")
public record SecretsProperties(@DefaultValue Map<String, List<Entry>> refs) {

  public record Entry(int version, String value) {
    @Override
    public String toString() {
      return "Entry[version=" + version + ", value=***]";
    }
  }
}
