package com.continuum.trust.app;

import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.command.CommandScope;
import com.continuum.platform.outbox.OutboxEvent;
import com.continuum.platform.outbox.TwoPhaseOutboxHandler;
import com.continuum.trust.domain.CanonicalJson;
import com.continuum.trust.persistence.TrustRepository;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Signs one record (event trust.signature.requested, raised by the V027 triggers). Prepare reads
 * the stored record in its canonical form and computes the digest; the signature is computed with
 * no transaction open (a KMS call is a network call); complete stores it. Each step is an audited
 * command, so every signature has a signing audit trail.
 */
@Component
public class SignatureHandler implements TwoPhaseOutboxHandler<SignatureHandler.Prepared, byte[]> {

  public static final String EVENT = "trust.signature.requested";

  public record Prepared(
      String recordType, String recordId, byte[] digest, String kid, String keyReference) {}

  private final TrustRepository repository;
  private final SigningKeys keys;
  private final JsonMapper canonicalReader;
  private final Clock clock;

  public SignatureHandler(TrustRepository repository, SigningKeys keys, Clock clock) {
    this.repository = repository;
    this.keys = keys;
    this.clock = clock;
    this.canonicalReader = TrustJson.reader();
  }

  @Override
  public String consumer() {
    return "trust.sign";
  }

  @Override
  public String eventType() {
    return EVENT;
  }

  @Override
  public String commandType() {
    return "trust.sign.prepare";
  }

  @Override
  public String completeCommandType() {
    return "trust.sign.complete";
  }

  @Override
  public Action requiredAction() {
    return Action.TRUST_SIGN;
  }

  @Override
  public Optional<Prepared> prepare(OutboxEvent event, CommandScope scope, CommandContext ctx) {
    JsonNode payload = canonicalReader.readTree(event.payloadJson());
    String type = payload.path("recordType").asString("");
    String id = payload.path("recordId").asString("");
    TrustRepository.Signable s = TrustRepository.SIGNABLE.get(type);
    scope.detail("recordType", type);
    scope.detail("recordId", id);
    if (s == null || repository.signatureExists(type, id)) {
      return Optional.empty();
    }
    String json =
        repository
            .recordJson(s, id)
            .orElseThrow(() -> new IllegalStateException("The record to sign does not exist"));
    byte[] digest = CanonicalJson.sha256(CanonicalJson.bytes(canonicalReader.readTree(json)));
    SigningKeys.ActiveKey key =
        keys.active().orElseThrow(() -> new IllegalStateException("No active signing key"));
    scope.detail("kid", key.kid());
    return Optional.of(new Prepared(type, id, digest, key.kid(), key.keyReference()));
  }

  @Override
  public byte[] call(Prepared p) {
    return keys.signer().signDigest(p.keyReference(), p.digest());
  }

  @Override
  public void complete(
      OutboxEvent event, Prepared p, byte[] signature, CommandScope scope, CommandContext ctx) {
    scope.detail("recordType", p.recordType());
    scope.detail("recordId", p.recordId());
    scope.detail("kid", p.kid());
    repository.insertSignature(
        UUID.randomUUID(),
        p.recordType(),
        p.recordId(),
        p.digest(),
        p.kid(),
        signature,
        clock.instant());
  }
}
