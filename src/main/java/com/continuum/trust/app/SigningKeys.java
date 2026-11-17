package com.continuum.trust.app;

import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.secret.SecretProvider;
import com.continuum.trust.TrustProperties;
import com.continuum.trust.persistence.TrustRepository;
import com.continuum.trust.persistence.TrustRepository.KeyRow;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.kms.KmsClient;

/**
 * The registry of signing keys. At startup every key of the configured backend is registered
 * (public key only); the newest is ACTIVE and any key it supersedes becomes RETIRED. A retired key
 * signs nothing more but verifies everything it signed. A REVOKED key signs nothing; its signatures
 * are reported with the revocation (a compromised key's signatures are not trusted).
 */
@Service
@Order(10)
public class SigningKeys implements ApplicationRunner {

  private static final Logger log = LoggerFactory.getLogger(SigningKeys.class);

  public record ActiveKey(String kid, String keyReference) {}

  private final TrustProperties properties;
  private final TrustRepository repository;
  private final RecordSigner signer;

  @org.springframework.beans.factory.annotation.Autowired
  public SigningKeys(
      TrustProperties properties, TrustRepository repository, SecretProvider secrets) {
    this.properties = properties;
    this.repository = repository;
    this.signer =
        switch (properties.backend().toUpperCase(Locale.ROOT)) {
          case "LOCAL" -> new LocalRecordSigner(secrets, properties.localKeyRef());
          case "AWS_KMS" ->
              new KmsRecordSigner(
                  KmsClient.builder()
                      .httpClient(UrlConnectionHttpClient.create())
                      .region(
                          properties.kmsRegion() == null
                              ? Region.AP_SOUTH_2
                              : Region.of(properties.kmsRegion()))
                      .build(),
                  properties.kmsKeyId());
          default ->
              throw new IllegalStateException("continuum.trust.backend must be LOCAL or AWS_KMS");
        };
  }

  /** For tests: a registry over an explicit signer. */
  public SigningKeys(TrustProperties properties, TrustRepository repository, RecordSigner signer) {
    this.properties = properties;
    this.repository = repository;
    this.signer = signer;
  }

  public RecordSigner signer() {
    return signer;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (!properties.enabled()) {
      log.warn("Record signing is disabled (continuum.trust.enabled=false)");
      return;
    }
    try {
      register();
    } catch (RuntimeException e) {
      log.error("Signing keys could not be registered: {}", e.getMessage());
      throw e;
    }
  }

  /** Registers the backend's keys; the newest becomes ACTIVE and supersedes the previous one. */
  public synchronized void register() {
    List<RecordSigner.KeyMaterial> material = signer.keys();
    if (material.isEmpty()) {
      throw new IllegalStateException(
          "No record signing key is configured (continuum.trust." + properties.backend() + ")");
    }
    for (RecordSigner.KeyMaterial m : material) {
      repository.insertKey(kid(m), m.publicKey(), m.backend(), m.keyReference());
    }
    String newest = kid(material.get(material.size() - 1));
    List<KeyRow> keys = repository.keys();
    KeyRow newestRow = keys.stream().filter(k -> k.kid().equals(newest)).findFirst().orElseThrow();
    if (newestRow.status() == null) {
      for (KeyRow k : keys) {
        if ("ACTIVE".equals(k.status()) && !k.kid().equals(newest)) {
          repository.keyEvent(k.kid(), "RETIRED", "ROTATED", "system");
          log.info("Signing key {} retired (superseded by {})", k.kid(), newest);
        }
      }
      repository.keyEvent(newest, "ACTIVE", null, "system");
      log.info("Signing key {} is active", newest);
    }
  }

  /** The key to sign with: ACTIVE, of this backend. */
  public Optional<ActiveKey> active() {
    return repository.keys().stream()
        .filter(k -> "ACTIVE".equals(k.status()) && k.backend().equals(signer.backend()))
        .reduce((a, b) -> b)
        .map(k -> new ActiveKey(k.kid(), k.keyReference()));
  }

  public List<KeyRow> keys() {
    return repository.keys();
  }

  /** Revokes a key (platform administrators). A compromised key's signatures are not trusted. */
  public void revoke(String kid, String reason, String by) {
    if (!List.of("COMPROMISED", "ADMINISTRATIVE", "SUPERSEDED").contains(reason)) {
      throw new ValidationException(
          "REASON_INVALID", "Reason: COMPROMISED, ADMINISTRATIVE or SUPERSEDED");
    }
    KeyRow k = repository.key(kid).orElseThrow(() -> new NotFoundException("No such key"));
    if ("REVOKED".equals(k.status())) {
      return;
    }
    repository.keyEvent(kid, "REVOKED", reason, by);
    log.warn("Signing key {} revoked ({})", kid, reason);
  }

  static String kid(RecordSigner.KeyMaterial m) {
    String base =
        m.backend().equals("LOCAL")
            ? "local-" + m.keyReference().substring("secret:".length()).replace('#', '-')
            : "kms-" + m.keyReference().substring(m.keyReference().lastIndexOf('/') + 1);
    return base.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._:-]", "-");
  }
}
