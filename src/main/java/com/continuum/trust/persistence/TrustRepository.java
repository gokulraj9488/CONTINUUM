package com.continuum.trust.persistence;

import com.continuum.platform.tenancy.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for the trust schema and for reading the content of signed records. */
@Repository
public class TrustRepository {

  public record KeyRow(
      String kid,
      String algorithm,
      byte[] publicKey,
      String backend,
      String keyReference,
      Instant createdAt,
      String status,
      String reason,
      Instant statusAt) {}

  public record SignatureRow(
      UUID signatureId,
      String recordType,
      String recordId,
      String canonicalization,
      byte[] digest,
      String kid,
      String algorithm,
      byte[] signature,
      Instant signedAt) {}

  public record DecisionRow(
      UUID decisionId,
      String decisionType,
      String subjectType,
      String subjectId,
      String recommendation,
      String evidenceRefs,
      String context,
      String model,
      String rules,
      Integer policyVersion,
      UUID reviewerId,
      String disposition,
      String rationaleRef,
      Instant decidedAt,
      byte[] snapshotDigest,
      Instant createdAt) {}

  /** A signable table: its record type, table, id column and (optional) lawful-erasure column. */
  public record Signable(String type, String table, String idColumn, String erasedColumn) {}

  /** Every record type that is signed (the triggers of V027 request exactly these). */
  public static final Map<String, Signable> SIGNABLE =
      Map.ofEntries(
          Map.entry(
              "memory.evidence",
              new Signable("memory.evidence", "memory.evidence", "evidence_id", "erased_at")),
          Map.entry(
              "investigation.claim",
              new Signable("investigation.claim", "investigation.claim", "claim_id", null)),
          Map.entry(
              "investigation.verification_result",
              new Signable(
                  "investigation.verification_result",
                  "investigation.verification_result",
                  "result_id",
                  null)),
          Map.entry(
              "investigation.approval",
              new Signable(
                  "investigation.approval", "investigation.approval", "approval_id", null)),
          Map.entry(
              "investigation.outcome",
              new Signable("investigation.outcome", "investigation.outcome", "outcome_id", null)),
          Map.entry(
              "enrichment.enrichment",
              new Signable(
                  "enrichment.enrichment", "enrichment.enrichment", "enrichment_id", null)),
          Map.entry(
              "enrichment.feedback",
              new Signable(
                  "enrichment.feedback",
                  "enrichment.feedback",
                  "feedback_id",
                  "correction_erased_at")),
          Map.entry(
              "trust.decision_record",
              new Signable("trust.decision_record", "trust.decision_record", "decision_id", null)),
          Map.entry(
              "assurance.evidence_item",
              new Signable(
                  "assurance.evidence_item", "assurance.evidence_item", "evidence_id", null)),
          Map.entry(
              "assurance.assessment_version",
              new Signable(
                  "assurance.assessment_version",
                  "assurance.assessment_version",
                  "version_id",
                  null)),
          Map.entry(
              "assurance.assurance_run",
              new Signable("assurance.assurance_run", "assurance.assurance_run", "run_id", null)),
          Map.entry(
              "assurance.review",
              new Signable("assurance.review", "assurance.review", "review_id", null)));

  private final JdbcClient jdbc;

  public TrustRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  // -------------------------------------------------------------------------------------- keys

  public List<KeyRow> keys() {
    return jdbc.sql(
            """
            SELECT k.kid, k.algorithm, k.public_key, k.backend, k.key_reference, k.created_at,
                   e.status, e.reason, e.recorded_at
              FROM trust.signing_key k
              LEFT JOIN LATERAL (SELECT status, reason, recorded_at FROM trust.signing_key_event x
                                  WHERE x.kid = k.kid ORDER BY x.id DESC LIMIT 1) e ON true
             ORDER BY k.created_at, k.kid
            """)
        .query(TrustRepository::key)
        .list();
  }

  public Optional<KeyRow> key(String kid) {
    return keys().stream().filter(k -> k.kid().equals(kid)).findFirst();
  }

  /** Revocation time of a key, if any event revoked it. */
  public Optional<Instant> revokedAt(String kid) {
    return jdbc.sql(
            "SELECT min(recorded_at) FROM trust.signing_key_event WHERE kid = :k AND status = 'REVOKED'")
        .param("k", kid)
        .query((rs, i) -> rs.getTimestamp(1))
        .optional()
        .filter(java.util.Objects::nonNull)
        .map(Timestamp::toInstant);
  }

  public void insertKey(String kid, byte[] publicKey, String backend, String keyReference) {
    jdbc.sql(
            """
            INSERT INTO trust.signing_key (kid, algorithm, public_key, backend, key_reference)
            VALUES (:k, 'ES256', :p, :b, :r) ON CONFLICT (kid) DO NOTHING
            """)
        .param("k", kid)
        .param("p", publicKey)
        .param("b", backend)
        .param("r", keyReference)
        .update();
  }

  public void keyEvent(String kid, String status, String reason, String by) {
    jdbc.sql(
            """
            INSERT INTO trust.signing_key_event (kid, status, reason, recorded_by)
            VALUES (:k, :s, :r, :b)
            """)
        .param("k", kid)
        .param("s", status)
        .param("r", reason)
        .param("b", by)
        .update();
  }

  // ------------------------------------------------------------------------------ record content

  /**
   * The stored record as JSON ({@code to_jsonb}), read in UTC so timestamps render identically
   * every time. Runs inside a tenant transaction; RLS limits it to the tenant.
   */
  public Optional<String> recordJson(Signable s, String recordId) {
    jdbc.sql("SELECT set_config('TimeZone', 'UTC', true)").query((rs, i) -> 1).single();
    return jdbc.sql(
            "SELECT to_jsonb(t)::text FROM "
                + s.table()
                + " t WHERE t.tenant_id = :tenant AND t."
                + s.idColumn()
                + "::text = :id")
        .param("tenant", TenantContext.require())
        .param("id", recordId)
        .query(String.class)
        .optional();
  }

  // -------------------------------------------------------------------------------- signatures

  public boolean signatureExists(String recordType, String recordId) {
    return jdbc.sql(
                """
            SELECT count(*) FROM trust.signature
             WHERE tenant_id = :t AND record_type = :type AND record_id = :id
            """)
            .param("t", TenantContext.require())
            .param("type", recordType)
            .param("id", recordId)
            .query(Integer.class)
            .single()
        > 0;
  }

  public void insertSignature(
      UUID id,
      String recordType,
      String recordId,
      byte[] digest,
      String kid,
      byte[] signature,
      Instant at) {
    jdbc.sql(
            """
            INSERT INTO trust.signature (tenant_id, signature_id, record_type, record_id, canonicalization,
                                         digest, kid, algorithm, signature, signed_at)
            VALUES (:t, :id, :type, :rid, 'cjson-1', :d, :k, 'ES256', :s, :at)
            ON CONFLICT (tenant_id, record_type, record_id) DO NOTHING
            """)
        .param("t", TenantContext.require())
        .param("id", id)
        .param("type", recordType)
        .param("rid", recordId)
        .param("d", digest)
        .param("k", kid)
        .param("s", signature)
        .param("at", Timestamp.from(at))
        .update();
  }

  public Optional<SignatureRow> signature(String recordType, String recordId) {
    return jdbc.sql(
            """
            SELECT * FROM trust.signature WHERE tenant_id = :t AND record_type = :type AND record_id = :id
            """)
        .param("t", TenantContext.require())
        .param("type", recordType)
        .param("id", recordId)
        .query(TrustRepository::signature)
        .optional();
  }

  public List<SignatureRow> signatures(String recordType, int limit) {
    return jdbc.sql(
            """
            SELECT * FROM trust.signature WHERE tenant_id = :t
               AND (CAST(:type AS text) IS NULL OR record_type = :type)
             ORDER BY signed_at DESC LIMIT :l
            """)
        .param("t", TenantContext.require())
        .param("type", recordType)
        .param("l", limit)
        .query(TrustRepository::signature)
        .list();
  }

  public Map<String, Object> signatureCounts() {
    var rows =
        jdbc.sql(
                "SELECT record_type, count(*) AS n FROM trust.signature WHERE tenant_id = :t GROUP BY record_type")
            .param("t", TenantContext.require())
            .query((rs, i) -> Map.entry(rs.getString(1), (Object) rs.getLong(2)))
            .list();
    java.util.TreeMap<String, Object> out = new java.util.TreeMap<>();
    rows.forEach(e -> out.put(e.getKey(), e.getValue()));
    return out;
  }

  // ----------------------------------------------------------------------------- decision records

  public boolean decisionExists(String type, String subjectId) {
    return jdbc.sql(
                """
            SELECT count(*) FROM trust.decision_record
             WHERE tenant_id = :t AND decision_type = :type AND subject_id = :s
            """)
            .param("t", TenantContext.require())
            .param("type", type)
            .param("s", subjectId)
            .query(Integer.class)
            .single()
        > 0;
  }

  public void insertDecision(
      UUID id,
      String type,
      String subjectType,
      String subjectId,
      String recommendation,
      String evidenceRefs,
      String context,
      String model,
      String rules,
      Integer policyVersion,
      UUID reviewerId,
      String disposition,
      String rationaleRef,
      Instant decidedAt,
      byte[] snapshotDigest) {
    jdbc.sql(
            """
            INSERT INTO trust.decision_record (tenant_id, decision_id, decision_type, subject_type, subject_id,
                recommendation, evidence_refs, context, model, rules, policy_version, reviewer_id, disposition,
                rationale_ref, decided_at, snapshot_digest)
            VALUES (:t, :id, :type, :st, :sid, CAST(:rec AS jsonb), CAST(:ev AS jsonb), CAST(:ctx AS jsonb),
                    CAST(:model AS jsonb), CAST(:rules AS jsonb), :pv, :rev, :disp, CAST(:rat AS jsonb), :at, :dig)
            ON CONFLICT (tenant_id, decision_type, subject_id) DO NOTHING
            """)
        .param("t", TenantContext.require())
        .param("id", id)
        .param("type", type)
        .param("st", subjectType)
        .param("sid", subjectId)
        .param("rec", recommendation)
        .param("ev", evidenceRefs)
        .param("ctx", context)
        .param("model", model)
        .param("rules", rules)
        .param("pv", policyVersion)
        .param("rev", reviewerId)
        .param("disp", disposition)
        .param("rat", rationaleRef)
        .param("at", Timestamp.from(decidedAt))
        .param("dig", snapshotDigest)
        .update();
  }

  public List<DecisionRow> decisions(String type, int limit) {
    return jdbc.sql(
            """
            SELECT decision_id, decision_type, subject_type, subject_id, recommendation::text AS recommendation,
                   evidence_refs::text AS evidence_refs, context::text AS context, model::text AS model,
                   rules::text AS rules, policy_version, reviewer_id, disposition, rationale_ref::text AS rationale_ref,
                   decided_at, snapshot_digest, created_at
              FROM trust.decision_record
             WHERE tenant_id = :t AND (CAST(:type AS text) IS NULL OR decision_type = :type)
             ORDER BY decided_at DESC LIMIT :l
            """)
        .param("t", TenantContext.require())
        .param("type", type)
        .param("l", limit)
        .query(TrustRepository::decision)
        .list();
  }

  public Optional<DecisionRow> decision(UUID id) {
    return jdbc.sql(
            """
            SELECT decision_id, decision_type, subject_type, subject_id, recommendation::text AS recommendation,
                   evidence_refs::text AS evidence_refs, context::text AS context, model::text AS model,
                   rules::text AS rules, policy_version, reviewer_id, disposition, rationale_ref::text AS rationale_ref,
                   decided_at, snapshot_digest, created_at
              FROM trust.decision_record WHERE tenant_id = :t AND decision_id = :id
            """)
        .param("t", TenantContext.require())
        .param("id", id)
        .query(TrustRepository::decision)
        .optional();
  }

  /** Provenance of an AI recommendation review (feedback on an enrichment), read-only. */
  public Optional<Map<String, Object>> aiReview(String feedbackId) {
    return jdbc.sql(
            """
            SELECT fb.feedback_id, fb.rating, fb.rater_id, fb.rated_at, fb.statement_id,
                   (fb.correction_text IS NOT NULL) AS has_correction,
                   e.enrichment_id, e.capability, e.subject_kind, e.subject_id, e.subject_version,
                   e.content::text AS content, e.created_at AS enrichment_created_at,
                   i.invocation_id, i.provider_id, i.catalogue_key, i.model_id, i.template_id, i.template_version,
                   i.template_sha256, i.rendered_request_sha256,
                   cp.package_id, cp.content_sha256, cp.schema_version, cp.retrieval_version
              FROM enrichment.feedback fb
              JOIN enrichment.enrichment e ON e.tenant_id = fb.tenant_id AND e.enrichment_id = fb.enrichment_id
              JOIN enrichment.invocation i ON i.tenant_id = e.tenant_id AND i.invocation_id = e.invocation_id
              JOIN enrichment.context_package cp ON cp.tenant_id = e.tenant_id AND cp.package_id = e.package_id
             WHERE fb.tenant_id = :t AND fb.feedback_id::text = :id
            """)
        .param("t", TenantContext.require())
        .param("id", feedbackId)
        .query((rs, i) -> row(rs))
        .optional();
  }

  public Optional<Map<String, Object>> approval(String approvalId) {
    return jdbc.sql(
            """
            SELECT a.approval_id, a.approver_id, a.decision, a.decided_at,
                   encode(a.package_hash_seen, 'hex') AS package_hash_seen,
                   (a.justification IS NOT NULL) AS has_justification,
                   r.request_id, r.investigation_id, r.subject_kind, r.subject_id,
                   encode(r.package_hash, 'hex') AS package_hash
              FROM investigation.approval a
              JOIN investigation.approval_request r ON r.tenant_id = a.tenant_id AND r.request_id = a.request_id
             WHERE a.tenant_id = :t AND a.approval_id::text = :id
            """)
        .param("t", TenantContext.require())
        .param("id", approvalId)
        .query((rs, i) -> row(rs))
        .optional();
  }

  public Optional<Map<String, Object>> outcome(String outcomeId) {
    return jdbc.sql(
            """
            SELECT o.outcome_id, o.investigation_id, o.kind, o.recorded_by, o.recorded_at, o.approval_id,
                   o.expiry_at, o.reference_id, (o.summary IS NOT NULL) AS has_summary
              FROM investigation.outcome o
             WHERE o.tenant_id = :t AND o.outcome_id::text = :id
            """)
        .param("t", TenantContext.require())
        .param("id", outcomeId)
        .query((rs, i) -> row(rs))
        .optional();
  }

  /**
   * Latest version (rule, evidence) of a finding, or of every finding linked to an investigation.
   */
  public List<Map<String, Object>> findingRules(UUID findingId, UUID investigationId) {
    return jdbc.sql(
            """
            SELECT DISTINCT ON (fv.finding_id) fv.finding_id, fv.version, fv.rule_key, fv.rule_version,
                   array_to_json(fv.evidence_ids)::text AS evidence_ids
              FROM intelligence.finding_version fv
             WHERE fv.tenant_id = :t
               AND (fv.finding_id = :f OR fv.finding_id IN (SELECT finding_id FROM investigation.investigation_finding
                                                          WHERE tenant_id = :t AND investigation_id = :inv))
             ORDER BY fv.finding_id, fv.version DESC
            """)
        .param("t", TenantContext.require())
        .param("f", findingId)
        .param("inv", investigationId)
        .query((rs, i) -> row(rs))
        .list();
  }

  public Optional<Map<String, Object>> contextPackage(UUID packageId) {
    return jdbc.sql(
            "SELECT package_id, content_sha256 FROM enrichment.context_package WHERE tenant_id = :t AND package_id = :p")
        .param("t", TenantContext.require())
        .param("p", packageId)
        .query((rs, i) -> row(rs))
        .optional();
  }

  public Integer policyVersion() {
    return jdbc.sql("SELECT max(version) FROM platform.policy_version WHERE tenant_id = :t")
        .param("t", TenantContext.require())
        .query(Integer.class)
        .optional()
        .orElse(null);
  }

  // ------------------------------------------------------------------------------------ mappers

  private static Map<String, Object> row(ResultSet rs) throws SQLException {
    java.util.LinkedHashMap<String, Object> m = new java.util.LinkedHashMap<>();
    var md = rs.getMetaData();
    for (int c = 1; c <= md.getColumnCount(); c++) {
      Object v = rs.getObject(c);
      if (v instanceof Timestamp t) {
        v = t.toInstant().toString();
      } else if (v instanceof UUID u) {
        v = u.toString();
      } else if (v instanceof java.time.OffsetDateTime o) {
        v = o.toInstant().toString();
      }
      m.put(md.getColumnLabel(c), v);
    }
    return m;
  }

  private static Instant instant(ResultSet rs, String col) throws SQLException {
    Timestamp t = rs.getTimestamp(col);
    return t == null ? null : t.toInstant();
  }

  private static KeyRow key(ResultSet rs, int i) throws SQLException {
    return new KeyRow(
        rs.getString("kid"),
        rs.getString("algorithm"),
        rs.getBytes("public_key"),
        rs.getString("backend"),
        rs.getString("key_reference"),
        instant(rs, "created_at"),
        rs.getString("status"),
        rs.getString("reason"),
        instant(rs, "recorded_at"));
  }

  private static SignatureRow signature(ResultSet rs, int i) throws SQLException {
    return new SignatureRow(
        rs.getObject("signature_id", UUID.class),
        rs.getString("record_type"),
        rs.getString("record_id"),
        rs.getString("canonicalization"),
        rs.getBytes("digest"),
        rs.getString("kid"),
        rs.getString("algorithm"),
        rs.getBytes("signature"),
        instant(rs, "signed_at"));
  }

  private static DecisionRow decision(ResultSet rs, int i) throws SQLException {
    return new DecisionRow(
        rs.getObject("decision_id", UUID.class),
        rs.getString("decision_type"),
        rs.getString("subject_type"),
        rs.getString("subject_id"),
        rs.getString("recommendation"),
        rs.getString("evidence_refs"),
        rs.getString("context"),
        rs.getString("model"),
        rs.getString("rules"),
        (Integer) rs.getObject("policy_version"),
        rs.getObject("reviewer_id", UUID.class),
        rs.getString("disposition"),
        rs.getString("rationale_ref"),
        instant(rs, "decided_at"),
        rs.getBytes("snapshot_digest"),
        instant(rs, "created_at"));
  }
}
