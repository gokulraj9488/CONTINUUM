package com.continuum.platform.secret;

import java.util.List;
import java.util.Optional;

/**
 * The single place secrets enter the application. Implementations resolve a secret reference to its
 * versions, newest first. The shipped implementation reads configuration supplied by the
 * environment or a mounted secret; a secrets manager or KMS client implements this same interface.
 * Nothing stores or logs a secret value; the database stores only references and versions.
 */
public interface SecretProvider {

  /** All usable versions of the secret, newest first. Empty when the reference is unknown. */
  List<SecretVersion> versions(String ref);

  default Optional<SecretVersion> current(String ref) {
    return versions(ref).stream().findFirst();
  }

  default Optional<SecretVersion> version(String ref, int version) {
    return versions(ref).stream().filter(v -> v.version() == version).findFirst();
  }
}
