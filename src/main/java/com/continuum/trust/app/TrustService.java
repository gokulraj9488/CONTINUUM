package com.continuum.trust.app;

import com.continuum.intelligence.app.ReplayService;
import com.continuum.platform.actor.CommandContext;
import com.continuum.platform.authz.Action;
import com.continuum.platform.authz.AuthorisationService;
import com.continuum.platform.command.CommandRunner;
import com.continuum.platform.error.AuthorisationDeniedException;
import com.continuum.platform.error.NotFoundException;
import com.continuum.platform.error.ValidationException;
import com.continuum.platform.secret.EcKeys;
import com.continuum.platform.tenancy.TenantTransactions;
import com.continuum.trust.domain.CanonicalJson;
import com.continuum.trust.persistence.TrustRepository;
import com.continuum.trust.persistence.TrustRepository.DecisionRow;
import com.continuum.trust.persistence.TrustRepository.KeyRow;
import com.continuum.trust.persistence.TrustRepository.SignatureRow;
import java.security.Signature;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Signature verification, decision records and replay.
 *
 * <p>Every verification result carries the same reminder: a valid signature shows the record has
 * not changed since it was signed, by the holder of the key; it does not show the record is
 * correct.
 */
@Service
public class TrustService {

  public static final String MEANING =
      "A valid signature shows that this record has not changed since it was signed, and that it was"
          + " signed with this key. It does not show that the record is correct.";

  public enum Status {
    VALID,
    PENDING,
    TAMPERED,
    ERASED_AFTER_SIGNING,
    SIGNATURE_INVALID,
    KEY_COMPROMISED,
    RECORD_MISSING,
    NOT_SIGNABLE
  }

  public record KeyView(
      String kid,
      String algorithm,
      String backend,
      String status,
      String reason,
      Instant createdAt,
      Instant statusAt,
      String publicKeyPem) {}

  public record Verification(
      String recordType,
      String recordId,
      Status status,
      String kid,
      String keyStatus,
      Instant signedAt,
      String digest,
      boolean digestMatches,
      boolean signatureValid,
      String explanation,
      String meaning) {}

  public record SignatureView(
      String recordType, String recordId, String kid, String digest, Instant signedAt) {}

  public record Decision(
      UUID decisionId,
      String decisionType,
      String subjectType,
      String subjectId,
      JsonNode recommendation,
      List<JsonNode> evidenceRefs,
      JsonNode context,
      JsonNode model,
      List<JsonNode> rules,
      Integer policyVersion,
      UUID reviewerId,
      String disposition,
      JsonNode rationaleRef,
      Instant decidedAt,
      String snapshotDigest,
      Verification signature) {}

  public record Check(String check, String result, String detail) {}

  public record Replay(UUID decisionId, String verdict, List<Check> checks, String statement) {}

  private final TrustRepository repository;
  private final TenantTransactions transactions;
  private final AuthorisationService authorisation;
  private final CommandRunner runner;
  private final ReplayService replay;
  private final JsonMapper json;

  public TrustService(
      TrustRepository repository,
      TenantTransactions transactions,
      AuthorisationService authorisation,
      CommandRunner runner,
      ReplayService replay) {
    this.repository = repository;
    this.transactions = transactions;
    this.authorisation = authorisation;
    this.runner = runner;
    this.replay = replay;
    this.json = TrustJson.reader();
  }

  // -------------------------------------------------------------------------------------- keys

  public List<KeyView> publicKeys() {
    List<KeyView> out = new ArrayList<>();
    for (KeyRow k : repository.keys()) {
      out.add(
          new KeyView(
              k.kid(),
              k.algorithm(),
              k.backend(),
              k.status(),
              k.reason(),
              k.createdAt(),
              k.statusAt(),
              pem(k.publicKey())));
    }
    return out;
  }

  // -------------------------------------------------------------------------------- signatures

  public List<SignatureView> signatures(CommandContext ctx, String recordType, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.SIGNATURE_READ);
          return repository.signatures(recordType, Math.min(Math.max(limit, 1), 500)).stream()
              .map(
                  s ->
                      new SignatureView(
                          s.recordType(), s.recordId(), s.kid(), hex(s.digest()), s.signedAt()))
              .toList();
        });
  }

  public Map<String, Object> summary(CommandContext ctx) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.SIGNATURE_READ);
          Map<String, Object> out = new LinkedHashMap<>();
          out.put("signedRecords", repository.signatureCounts());
          out.put(
              "signableRecordTypes", TrustRepository.SIGNABLE.keySet().stream().sorted().toList());
          out.put(
              "decisionRecords",
              repository.decisions(null, 1).isEmpty()
                  ? 0
                  : repository.decisions(null, 10_000).size());
          out.put("meaning", MEANING);
          return out;
        });
  }

  public Verification verify(CommandContext ctx, String recordType, String recordId) {
    if (recordType == null || recordId == null || recordId.length() > 100) {
      throw new ValidationException("RECORD_INVALID", "recordType and recordId are required");
    }
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.SIGNATURE_VERIFY);
          return verifyInTransaction(recordType, recordId);
        });
  }

  /** Verifies a record; must run inside a tenant transaction. */
  Verification verifyInTransaction(String recordType, String recordId) {
    TrustRepository.Signable s = TrustRepository.SIGNABLE.get(recordType);
    if (s == null) {
      return result(
          recordType,
          recordId,
          Status.NOT_SIGNABLE,
          null,
          null,
          null,
          null,
          false,
          false,
          "This kind of record is not signed");
    }
    Optional<String> content = repository.recordJson(s, recordId);
    Optional<SignatureRow> sig = repository.signature(recordType, recordId);
    if (content.isEmpty()) {
      return result(
          recordType,
          recordId,
          Status.RECORD_MISSING,
          null,
          null,
          null,
          null,
          false,
          false,
          "The record does not exist in this organisation");
    }
    if (sig.isEmpty()) {
      return result(
          recordType,
          recordId,
          Status.PENDING,
          null,
          null,
          null,
          null,
          false,
          false,
          "The record has not been signed yet (signing runs shortly after the record is written)");
    }
    SignatureRow row = sig.get();
    JsonNode node = json.readTree(content.get());
    byte[] now = CanonicalJson.sha256(CanonicalJson.bytes(node));
    boolean digestMatches = Arrays.equals(now, row.digest());
    KeyRow key = repository.key(row.kid()).orElse(null);
    boolean signatureValid =
        key != null && verifyEcdsa(key.publicKey(), row.digest(), row.signature());
    String keyStatus = key == null ? "UNKNOWN" : key.status();
    Optional<Instant> revokedAt = key == null ? Optional.empty() : repository.revokedAt(key.kid());
    Status status;
    String explanation;
    if (!signatureValid) {
      status = Status.SIGNATURE_INVALID;
      explanation = "The signature does not verify with the recorded key";
    } else if ("REVOKED".equals(keyStatus) && "COMPROMISED".equals(key.reason())) {
      status = Status.KEY_COMPROMISED;
      explanation = "The signing key was revoked as compromised; this signature cannot be trusted";
    } else if (revokedAt.isPresent() && !row.signedAt().isBefore(revokedAt.get())) {
      status = Status.SIGNATURE_INVALID;
      explanation = "The signature was made after its key was revoked";
    } else if (!digestMatches) {
      boolean erased = s.erasedColumn() != null && node.hasNonNull(s.erasedColumn());
      status = erased ? Status.ERASED_AFTER_SIGNING : Status.TAMPERED;
      explanation =
          erased
              ? "Personal content was lawfully erased after signing; the original content can no longer be"
                  + " re-checked, and the erasure itself is recorded"
              : "The record has changed since it was signed";
    } else {
      status = Status.VALID;
      explanation =
          "ACTIVE".equals(keyStatus)
              ? "The record is unchanged since it was signed with the active key"
              : "The record is unchanged since it was signed; the key is now "
                  + keyStatus.toLowerCase()
                  + " and still verifies what it signed before";
    }
    return result(
        recordType,
        recordId,
        status,
        row.kid(),
        keyStatus,
        row.signedAt(),
        hex(row.digest()),
        digestMatches,
        signatureValid,
        explanation);
  }

  // ------------------------------------------------------------------------------ decisions

  public List<Decision> decisions(CommandContext ctx, String type, int limit) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.DECISION_RECORD_READ);
          List<Decision> out = new ArrayList<>();
          for (DecisionRow d : repository.decisions(type, Math.min(Math.max(limit, 1), 500))) {
            out.add(view(d, null));
          }
          return out;
        });
  }

  public Decision decision(CommandContext ctx, UUID id) {
    return transactions.executeReadOnly(
        ctx.tenantId(),
        () -> {
          authorisation.require(ctx, Action.DECISION_RECORD_READ);
          DecisionRow d =
              repository
                  .decision(id)
                  .orElseThrow(() -> new NotFoundException("No such decision record"));
          return view(d, verifyInTransaction("trust.decision_record", id.toString()));
        });
  }

  /**
   * Replays a decision: re-checks every stored fingerprint and signature, and re-runs the
   * deterministic rules at their recorded versions. It never asks an AI model again: a model's
   * answer is not reproducible, and regenerating it would not be a replay.
   */
  public Replay replay(CommandContext ctx, UUID id) {
    List<Check> checks = new ArrayList<>();
    DecisionRow d =
        transactions.executeReadOnly(
            ctx.tenantId(),
            () -> {
              authorisation.require(ctx, Action.DECISION_RECORD_REPLAY);
              DecisionRow row =
                  repository
                      .decision(id)
                      .orElseThrow(() -> new NotFoundException("No such decision record"));
              fingerprintChecks(row, checks);
              return row;
            });
    // Deterministic rules, at the versions the decision relied on (each run is its own audited
    // command).
    for (JsonNode rule : json.readTree(d.rules())) {
      String key = rule.path("ruleKey").asString(null);
      String version = rule.path("ruleVersion").asString(null);
      if (key == null || version == null) {
        continue;
      }
      try {
        ReplayService.RunView run = replay.replay(ctx, key, Integer.parseInt(version), 5_000);
        JsonNode report = run.report();
        boolean identical = report.path("allIdentical").asBoolean(false);
        checks.add(
            new Check(
                "rule " + key + " v" + version + " re-run",
                identical ? "PASS" : "FAIL",
                report.path("evaluations").asInt(0)
                    + " stored evaluations re-run, "
                    + report.path("different").asInt(0)
                    + " different (run "
                    + run.runId()
                    + ")"));
      } catch (AuthorisationDeniedException e) {
        checks.add(
            new Check(
                "rule " + key + " v" + version + " re-run",
                "UNAVAILABLE",
                "Your role may not re-run rules (replay.run)"));
      } catch (RuntimeException e) {
        checks.add(
            new Check(
                "rule " + key + " v" + version + " re-run",
                "UNAVAILABLE",
                "The rule could not be re-run: " + e.getClass().getSimpleName()));
      }
    }
    boolean failed = checks.stream().anyMatch(c -> c.result().equals("FAIL"));
    String verdict = failed ? "ALTERED" : "INTACT";
    runner.execute(
        ctx,
        "trust.decision.replay",
        scope -> {
          scope.detail("decisionId", id);
          scope.detail("verdict", verdict);
          scope.detail("checks", checks.size());
          return null;
        });
    return new Replay(
        id,
        verdict,
        checks,
        "Replay re-checked the stored fingerprints and signatures and re-ran the deterministic rules at"
            + " their recorded versions. It did not ask an AI model again. "
            + MEANING);
  }

  private void fingerprintChecks(DecisionRow d, List<Check> checks) {
    // 1. The decision record's own snapshot digest.
    Map<String, Object> snapshot = new LinkedHashMap<>();
    snapshot.put("decisionType", d.decisionType());
    snapshot.put("subjectType", d.subjectType());
    snapshot.put("subjectId", d.subjectId());
    snapshot.put("recommendation", json.readTree(d.recommendation()));
    snapshot.put("evidenceRefs", json.readTree(d.evidenceRefs()));
    snapshot.put("context", json.readTree(d.context()));
    snapshot.put("model", d.model() == null ? null : json.readTree(d.model()));
    snapshot.put("rules", json.readTree(d.rules()));
    snapshot.put("policyVersion", d.policyVersion());
    snapshot.put("reviewerId", d.reviewerId() == null ? null : d.reviewerId().toString());
    snapshot.put("disposition", d.disposition());
    snapshot.put("rationaleRef", d.rationaleRef() == null ? null : json.readTree(d.rationaleRef()));
    snapshot.put("decidedAt", d.decidedAt().toString());
    byte[] digest = CanonicalJson.sha256(CanonicalJson.bytes(json.valueToTree(snapshot)));
    checks.add(
        new Check(
            "decision snapshot fingerprint",
            Arrays.equals(digest, d.snapshotDigest()) ? "PASS" : "FAIL",
            "SHA-256 " + hex(d.snapshotDigest())));
    // 2. Signatures: the decision record and the record decided upon.
    addSignatureCheck(
        checks, "decision record signature", "trust.decision_record", d.decisionId().toString());
    addSignatureCheck(checks, "decided record signature", d.subjectType(), d.subjectId());
    // 3. The recommendation's fingerprint and signature (AI).
    JsonNode rec = json.readTree(d.recommendation());
    if ("enrichment.enrichment".equals(rec.path("recordType").asString(""))) {
      String enrichmentId = rec.path("enrichmentId").asString("");
      String recorded = rec.path("recordDigest").asString("");
      String current =
          repository
              .recordJson(TrustRepository.SIGNABLE.get("enrichment.enrichment"), enrichmentId)
              .map(j -> hex(CanonicalJson.sha256(CanonicalJson.bytes(json.readTree(j)))))
              .orElse("missing");
      checks.add(
          new Check(
              "AI recommendation fingerprint",
              recorded.equals(current) ? "PASS" : "FAIL",
              "recorded " + abbreviate(recorded) + ", now " + abbreviate(current)));
      addSignatureCheck(
          checks, "AI recommendation signature", "enrichment.enrichment", enrichmentId);
    }
    // 4. The context package the model saw.
    JsonNode ctxNode = json.readTree(d.context());
    if (ctxNode.has("contextPackageId")) {
      String recorded = ctxNode.path("contentSha256").asString("");
      String current =
          repository
              .contextPackage(UUID.fromString(ctxNode.path("contextPackageId").asString()))
              .map(m -> String.valueOf(m.get("content_sha256")))
              .orElse("missing");
      checks.add(
          new Check(
              "context package fingerprint",
              recorded.equals(current) ? "PASS" : "FAIL",
              "content SHA-256 " + abbreviate(recorded)));
    }
    if (ctxNode.has("approverSawRequestedPackage")) {
      boolean same = ctxNode.path("approverSawRequestedPackage").asBoolean(false);
      checks.add(
          new Check(
              "approver saw the requested decision package",
              same ? "PASS" : "FAIL",
              same
                  ? "package hash seen equals package hash requested"
                  : "the approver saw a different package"));
    }
    // 5. Cited evidence.
    for (JsonNode ev : json.readTree(d.evidenceRefs())) {
      addSignatureCheck(
          checks,
          "evidence " + abbreviate(ev.path("evidenceId").asString("")),
          "memory.evidence",
          ev.path("evidenceId").asString(""));
    }
  }

  private void addSignatureCheck(List<Check> checks, String name, String type, String id) {
    Verification v = verifyInTransaction(type, id);
    String result =
        switch (v.status()) {
          case VALID -> "PASS";
          case PENDING, ERASED_AFTER_SIGNING, NOT_SIGNABLE -> "UNAVAILABLE";
          default -> "FAIL";
        };
    checks.add(new Check(name, result, v.status() + ": " + v.explanation()));
  }

  private Decision view(DecisionRow d, Verification signature) {
    return new Decision(
        d.decisionId(),
        d.decisionType(),
        d.subjectType(),
        d.subjectId(),
        json.readTree(d.recommendation()),
        elements(d.evidenceRefs()),
        json.readTree(d.context()),
        d.model() == null ? null : json.readTree(d.model()),
        elements(d.rules()),
        d.policyVersion(),
        d.reviewerId(),
        d.disposition(),
        d.rationaleRef() == null ? null : json.readTree(d.rationaleRef()),
        d.decidedAt(),
        hex(d.snapshotDigest()),
        signature);
  }

  // ------------------------------------------------------------------------------- helpers

  private List<JsonNode> elements(String jsonArray) {
    List<JsonNode> out = new ArrayList<>();
    for (JsonNode n : json.readTree(jsonArray)) {
      out.add(n);
    }
    return out;
  }

  static boolean verifyEcdsa(byte[] spki, byte[] digest, byte[] der) {
    try {
      Signature s = Signature.getInstance("NONEwithECDSA");
      s.initVerify(EcKeys.publicKey(spki));
      s.update(digest);
      return s.verify(der);
    } catch (Exception e) {
      return false;
    }
  }

  private static Verification result(
      String type,
      String id,
      Status status,
      String kid,
      String keyStatus,
      Instant signedAt,
      String digest,
      boolean digestMatches,
      boolean signatureValid,
      String explanation) {
    return new Verification(
        type,
        id,
        status,
        kid,
        keyStatus,
        signedAt,
        digest,
        digestMatches,
        signatureValid,
        explanation,
        MEANING);
  }

  private static String hex(byte[] b) {
    return b == null ? null : HexFormat.of().formatHex(b);
  }

  private static String abbreviate(String s) {
    return s == null || s.length() <= 12 ? s : s.substring(0, 12) + "…";
  }

  private static String pem(byte[] spki) {
    String b64 =
        Base64.getMimeEncoder(64, "\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII))
            .encodeToString(spki);
    return "-----BEGIN PUBLIC KEY-----\n" + b64 + "\n-----END PUBLIC KEY-----\n";
  }
}
