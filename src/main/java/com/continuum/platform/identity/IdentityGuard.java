package com.continuum.platform.identity;

import com.continuum.platform.identity.internal.IdentityRepository;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/**
 * Startup rules for product identity, and the first platform administrator.
 *
 * <ul>
 *   <li>Product identity and the public demonstration never run in the same process: the demo
 *       issues anonymous sandboxes, the product holds real accounts.
 *   <li>When no account exists and continuum.identity.bootstrap names an e-mail and a password
 *       secret, that account is created once as the first platform administrator, with MFA
 *       required. Nothing happens once any account exists.
 * </ul>
 */
@Component
@ConditionalOnProperty(prefix = "continuum.identity", name = "enabled", havingValue = "true")
public final class IdentityGuard implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(IdentityGuard.class);

  private final IdentityProperties properties;
  private final IdentityRepository repository;
  private final AccountService accounts;
  private final com.continuum.platform.secret.SecretProvider secrets;

  public IdentityGuard(
      IdentityProperties properties,
      IdentityRepository repository,
      AccountService accounts,
      com.continuum.platform.secret.SecretProvider secrets,
      Environment env) {
    if (env.getProperty("continuum.demo.enabled", Boolean.class, false)) {
      throw new IllegalStateException(
          "continuum.identity.enabled must not be combined with the public demonstration");
    }
    this.properties = properties;
    this.repository = repository;
    this.accounts = accounts;
    this.secrets = secrets;
  }

  @Override
  public void run(ApplicationArguments args) {
    IdentityProperties.Bootstrap b = properties.bootstrap();
    if (b == null || b.email() == null || b.email().isBlank() || repository.countUsers() > 0) {
      return;
    }
    String password =
        secrets
            .current(b.passwordRef())
            .map(v -> new String(v.value(), StandardCharsets.UTF_8))
            .orElseThrow(
                () ->
                    new IllegalStateException(
                        "continuum.identity.bootstrap needs a password secret"));
    var id =
        accounts.createVerifiedAccount(
            b.email(),
            password,
            b.displayName() == null ? "Platform administrator" : b.displayName(),
            true);
    repository.setMfaRequired(id, true);
    log.info("The first platform administrator account was created (MFA enrolment required)");
  }
}
