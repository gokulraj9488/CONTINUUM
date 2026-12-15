package com.continuum.assurance.persistence;

import com.continuum.assurance.domain.AssuranceModel.Issue;
import com.continuum.platform.tenancy.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** SQL for the assurance schema. Every statement runs inside a tenant transaction. */
@Repository
public class AssuranceRepository {

  // ------------------------------------------------------------------------------------ rows

  public record EvidenceRow(
      UUID evidenceId,
      String logicalRef,
      int version,
      String purpose,
      String sourceSystemKey,
      String contentType,
      long sizeBytes,
      byte[] sha256,
      byte[] declaredSha256,
      String sensitivity,
      Instant retainUntil,
      Instant ingestedAt,
      UUID ingestedBy,
      boolean purged,
      boolean legalHold,
      String lastIntegrity) {
    public String sha256Hex() {
      return HexFormat.of().formatHex(sha256);
    }
  }

  public record SnapshotRow(
      UUID snapshotId,
      String kind,
      String sourceSystemKey,
      Instant asOf,
      UUID evidenceId,
      String schemaVersion,
      int rowsTotal,
      int rowsAccepted,
      int rowsRejected,
      Instant ingestedAt,
      UUID ingestedBy) {}

  public record IssueRow(Integer row, String code, String detail, boolean blocking) {}

  public record HrRow(
      int row,
      String employeeId,
      String status,
      java.time.LocalDate startDate,
      java.time.LocalDate endDate,
      String sourceRecordId) {}

  public record DecisionRow(
      int row,
      String campaignRef,
      String provider,
      String accountId,
      String reviewerRef,
      String decision,
      Instant decidedAt,
      String sourceRecordId) {}

  public record IdentityRow(
      int row,
      String provider,
      String accountId,
      String employeeRef,
      boolean enabled,
      boolean privileged,
      String role,
      String sourceRecordId) {}

  public record AssessmentRow(
      UUID assessmentId,
      String sourceSystemKey,
      String sourceRef,
      String controlRef,
      Instant createdAt) {}

  public record VersionRow(
      UUID versionId,
      UUID assessmentId,
      int versionNo,
      String schemaVersion,
      String controlRef,
      String sourceSystemKey,
      String sourceRef,
      Instant asOf,
      String conclusion,
      int declaredCount,
      String producedBy,
      String content,
      byte[] contentHash,
      Instant submittedAt,
      UUID submittedBy,
      String controlFamily) {
    public String contentHashHex() {
      return HexFormat.of().formatHex(contentHash);
    }
  }

  public record ClaimRow(String key, String type, String statement, Long value, String basis) {}

  public record AccountRow(String provider, String accountId, String reviewOutcome) {}

  public record RefRow(String logicalRef, UUID evidenceId) {}

  public record RunRow(
      UUID runId,
      UUID versionId,
      UUID hrSnapshotId,
      UUID identitySnapshotId,
      String registryVersion,
      String policy,
      String status,
      String verdict,
      String verdictReasons,
      byte[] resultHash,
      String errorClass,
      Instant startedAt,
      Instant completedAt,
      UUID startedBy,
      String controlFamily,
      UUID decisionSnapshotId) {
    public String resultHashHex() {
      return resultHash == null ? null : HexFormat.of().formatHex(resultHash);
    }
  }

  public record TestResultRow(
      String testId, int testVersion, String outcome, String summary, String stats) {}

  public record ClaimResultRow(String key, String type, String outcome, String tests) {}

  public record FindingRow(
      int findingNo,
      String testId,
      int testVersion,
      String type,
      String classification,
      String severity,
      String subjectRef,
      String explanation,
      String sourceRefs) {}

  public record EntryRow(
      int entryNo,
      String testId,
      String provider,
      String accountId,
      String employeeRef,
      String outcome,
      boolean assessed,
      String detail) {}

  public record ReplayRow(
      UUID replayId,
      UUID runId,
      String outcome,
      byte[] recomputedHash,
      String detail,
      Instant executedAt,
      UUID executedBy) {
    public String recomputedHashHex() {
      return recomputedHash == null ? null : HexFormat.of().formatHex(recomputedHash);
    }
  }

  public record ReviewRow(
      UUID reviewId,
      UUID runId,
      UUID versionId,
      String verdictReviewed,
      String disposition,
      String reason,
      UUID reviewedBy,
      Instant reviewedAt,
      UUID supersedesReviewId,
      String findingNos,
      String evidenceIds) {}

  private final JdbcClient jdbc;

  public AssuranceRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  private static UUID tenant() {
    return TenantContext.require();
  }

  private static Timestamp ts(Instant i) {
    return Timestamp.from(i);
  }

  private static Instant instant(ResultSet rs, String col) throws SQLException {
    Timestamp t = rs.getTimestamp(col);
    return t == null ? null : t.toInstant();
  }

  private static UUID uuid(ResultSet rs, String col) throws SQLException {
    return rs.getObject(col, UUID.class);
  }

  // ------------------------------------------------------------------------------ retention

  public Optional<Integer> retentionDays(String sensitivity) {
    return jdbc.sql(
            """
            SELECT retention_days FROM assurance.retention_policy
             WHERE tenant_id = :t AND sensitivity = :s ORDER BY id DESC LIMIT 1
            """)
        .param("t", tenant())
        .param("s", sensitivity)
        .query((rs, i) -> rs.getInt(1))
        .optional();
  }

  public void setRetention(String sensitivity, int days, UUID by, Instant at) {
    jdbc.sql(
            """
            INSERT INTO assurance.retention_policy (tenant_id, sensitivity, retention_days, set_by, set_at)
            VALUES (:t, :s, :d, :by, :at)
            """)
        .param("t", tenant())
        .param("s", sensitivity)
        .param("d", days)
        .param("by", by)
        .param("at", ts(at))
        .update();
  }

  public List<String[]> retentionPolicies() {
    return jdbc.sql(
            """
            SELECT DISTINCT ON (sensitivity) sensitivity, retention_days::text
              FROM assurance.retention_policy WHERE tenant_id = :t
             ORDER BY sensitivity, id DESC
            """)
        .param("t", tenant())
        .query((rs, i) -> new String[] {rs.getString(1), rs.getString(2)})
        .list();
  }

  // ------------------------------------------------------------------------------- evidence

  private static final String EVIDENCE_SELECT =
      """
      SELECT e.*,
             EXISTS (SELECT 1 FROM assurance.evidence_deletion d
                      WHERE d.tenant_id = e.tenant_id AND d.evidence_id = e.evidence_id) AS purged,
             COALESCE((SELECT h.action = 'PLACE' FROM assurance.legal_hold_event h
                        WHERE h.tenant_id = e.tenant_id AND h.evidence_id = e.evidence_id
                        ORDER BY h.id DESC LIMIT 1), false) AS legal_hold,
             (SELECT i.result FROM assurance.evidence_integrity_event i
               WHERE i.tenant_id = e.tenant_id AND i.evidence_id = e.evidence_id
               ORDER BY i.id DESC LIMIT 1) AS last_integrity
        FROM assurance.evidence_item e
      """;

  private static EvidenceRow evidence(ResultSet rs, int i) throws SQLException {
    return new EvidenceRow(
        uuid(rs, "evidence_id"),
        rs.getString("logical_ref"),
        rs.getInt("version"),
        rs.getString("purpose"),
        rs.getString("source_system_key"),
        rs.getString("content_type"),
        rs.getLong("size_bytes"),
        rs.getBytes("sha256"),
        rs.getBytes("declared_sha256"),
        rs.getString("sensitivity"),
        instant(rs, "retain_until"),
        instant(rs, "ingested_at"),
        uuid(rs, "ingested_by"),
        rs.getBoolean("purged"),
        rs.getBoolean("legal_hold"),
        rs.getString("last_integrity"));
  }

  public int nextEvidenceVersion(String logicalRef) {
    return jdbc.sql(
            """
            SELECT COALESCE(MAX(version), 0) + 1 FROM assurance.evidence_item
             WHERE tenant_id = :t AND logical_ref = :r
            """)
        .param("t", tenant())
        .param("r", logicalRef)
        .query((rs, i) -> rs.getInt(1))
        .single();
  }

  public void insertEvidence(EvidenceRow e) {
    jdbc.sql(
            """
            INSERT INTO assurance.evidence_item (tenant_id, evidence_id, logical_ref, version, purpose,
                source_system_key, content_type, size_bytes, sha256, declared_sha256, sensitivity,
                retain_until, ingested_at, ingested_by)
            VALUES (:t, :id, :ref, :ver, :purpose, :src, :ct, :size, :sha, :declared, :sens, :retain, :at, :by)
            """)
        .param("t", tenant())
        .param("id", e.evidenceId())
        .param("ref", e.logicalRef())
        .param("ver", e.version())
        .param("purpose", e.purpose())
        .param("src", e.sourceSystemKey())
        .param("ct", e.contentType())
        .param("size", e.sizeBytes())
        .param("sha", e.sha256())
        .param("declared", e.declaredSha256())
        .param("sens", e.sensitivity())
        .param("retain", ts(e.retainUntil()))
        .param("at", ts(e.ingestedAt()))
        .param("by", e.ingestedBy())
        .update();
  }

  public Optional<EvidenceRow> evidence(UUID id) {
    return jdbc.sql(EVIDENCE_SELECT + " WHERE e.tenant_id = :t AND e.evidence_id = :id")
        .param("t", tenant())
        .param("id", id)
        .query(AssuranceRepository::evidence)
        .optional();
  }

  /** The newest non-purged version of a logical reference with the given purpose. */
  public Optional<EvidenceRow> latestEvidence(String logicalRef, String purpose) {
    return jdbc.sql(
            EVIDENCE_SELECT
                + """
                 WHERE e.tenant_id = :t AND e.logical_ref = :r AND e.purpose = :p
                   AND NOT EXISTS (SELECT 1 FROM assurance.evidence_deletion d
                                    WHERE d.tenant_id = e.tenant_id AND d.evidence_id = e.evidence_id)
                 ORDER BY e.version DESC LIMIT 1
                """)
        .param("t", tenant())
        .param("r", logicalRef)
        .param("p", purpose)
        .query(AssuranceRepository::evidence)
        .optional();
  }

  public List<EvidenceRow> evidenceList(int limit) {
    return jdbc.sql(
            EVIDENCE_SELECT
                + " WHERE e.tenant_id = :t ORDER BY e.ingested_at DESC, e.evidence_id LIMIT :n")
        .param("t", tenant())
        .param("n", limit)
        .query(AssuranceRepository::evidence)
        .list();
  }

  public void insertIntegrityEvent(UUID evidenceId, String result, UUID by, Instant at) {
    jdbc.sql(
            """
            INSERT INTO assurance.evidence_integrity_event (tenant_id, evidence_id, result, recorded_by, recorded_at)
            VALUES (:t, :e, :r, :by, :at)
            """)
        .param("t", tenant())
        .param("e", evidenceId)
        .param("r", result)
        .param("by", by)
        .param("at", ts(at))
        .update();
  }

  public void insertHold(UUID evidenceId, String action, String reason, UUID by, Instant at) {
    jdbc.sql(
            """
            INSERT INTO assurance.legal_hold_event (tenant_id, evidence_id, action, reason, recorded_by, recorded_at)
            VALUES (:t, :e, :a, :reason, :by, :at)
            """)
        .param("t", tenant())
        .param("e", evidenceId)
        .param("a", action)
        .param("reason", reason)
        .param("by", by)
        .param("at", ts(at))
        .update();
  }

  /** Calls the controlled purge. Returns the number of personal-data or payload rows removed. */
  public int purge(UUID evidenceId, UUID actor, String reason, boolean early, Instant now) {
    return jdbc.sql("SELECT assurance.purge_evidence(:e, :a, :r, :early, :now)")
        .param("e", evidenceId)
        .param("a", actor)
        .param("r", reason)
        .param("early", early)
        .param("now", ts(now))
        .query((rs, i) -> rs.getInt(1))
        .single();
  }

  public record DeletionRow(
      UUID evidenceId,
      String logicalRef,
      int version,
      String purpose,
      String contentType,
      long sizeBytes,
      String sha256Hex,
      Instant deletedAt,
      UUID deletedBy,
      String reason,
      boolean early) {}

  public List<DeletionRow> deletions(int limit) {
    return jdbc.sql(
            """
            SELECT * FROM assurance.evidence_deletion WHERE tenant_id = :t ORDER BY deleted_at DESC LIMIT :n
            """)
        .param("t", tenant())
        .param("n", limit)
        .query(
            (rs, i) ->
                new DeletionRow(
                    uuid(rs, "evidence_id"),
                    rs.getString("logical_ref"),
                    rs.getInt("version"),
                    rs.getString("purpose"),
                    rs.getString("content_type"),
                    rs.getLong("size_bytes"),
                    HexFormat.of().formatHex(rs.getBytes("sha256")),
                    instant(rs, "deleted_at"),
                    uuid(rs, "deleted_by"),
                    rs.getString("reason"),
                    rs.getBoolean("early")))
        .list();
  }

  // ------------------------------------------------------------------------------ snapshots

  public void insertSnapshot(SnapshotRow s) {
    jdbc.sql(
            """
            INSERT INTO assurance.snapshot (tenant_id, snapshot_id, kind, source_system_key, as_of, evidence_id,
                schema_version, rows_total, rows_accepted, rows_rejected, ingested_at, ingested_by)
            VALUES (:t, :id, :kind, :src, :asof, :ev, :schema, :total, :ok, :bad, :at, :by)
            """)
        .param("t", tenant())
        .param("id", s.snapshotId())
        .param("kind", s.kind())
        .param("src", s.sourceSystemKey())
        .param("asof", ts(s.asOf()))
        .param("ev", s.evidenceId())
        .param("schema", s.schemaVersion())
        .param("total", s.rowsTotal())
        .param("ok", s.rowsAccepted())
        .param("bad", s.rowsRejected())
        .param("at", ts(s.ingestedAt()))
        .param("by", s.ingestedBy())
        .update();
  }

  public void insertHr(UUID snapshot, HrRow r) {
    jdbc.sql(
            """
            INSERT INTO assurance.hr_record (tenant_id, snapshot_id, row_no, employee_id, employment_status,
                start_date, end_date, source_record_id)
            VALUES (:t, :s, :row, :emp, :st, :start, :end, :src)
            """)
        .param("t", tenant())
        .param("s", snapshot)
        .param("row", r.row())
        .param("emp", r.employeeId())
        .param("st", r.status())
        .param("start", java.sql.Date.valueOf(r.startDate()))
        .param(
            "end",
            r.endDate() == null ? null : java.sql.Date.valueOf(r.endDate()),
            java.sql.Types.DATE)
        .param("src", r.sourceRecordId())
        .update();
  }

  public void insertIdentity(UUID snapshot, IdentityRow r) {
    jdbc.sql(
            """
            INSERT INTO assurance.identity_record (tenant_id, snapshot_id, row_no, provider, account_id,
                employee_ref, account_status, privileged, role, source_record_id)
            VALUES (:t, :s, :row, :prov, :acct, :emp, :st, :priv, :role, :src)
            """)
        .param("t", tenant())
        .param("s", snapshot)
        .param("row", r.row())
        .param("prov", r.provider())
        .param("acct", r.accountId())
        .param("emp", r.employeeRef())
        .param("st", r.enabled() ? "ENABLED" : "DISABLED")
        .param("priv", r.privileged())
        .param("role", r.role())
        .param("src", r.sourceRecordId())
        .update();
  }

  public void insertIssues(UUID snapshot, List<Issue> issues) {
    int n = 0;
    for (Issue x : issues) {
      jdbc.sql(
              """
              INSERT INTO assurance.ingestion_issue (tenant_id, snapshot_id, id, row_no, code, detail, blocking)
              VALUES (:t, :s, :id, :row, :code, :detail, :blocking)
              """)
          .param("t", tenant())
          .param("s", snapshot)
          .param("id", ++n)
          .param("row", x.row(), java.sql.Types.INTEGER)
          .param("code", x.code())
          .param("detail", x.detail())
          .param("blocking", x.blocking())
          .update();
    }
  }

  private static SnapshotRow snapshot(ResultSet rs, int i) throws SQLException {
    return new SnapshotRow(
        uuid(rs, "snapshot_id"),
        rs.getString("kind"),
        rs.getString("source_system_key"),
        instant(rs, "as_of"),
        uuid(rs, "evidence_id"),
        rs.getString("schema_version"),
        rs.getInt("rows_total"),
        rs.getInt("rows_accepted"),
        rs.getInt("rows_rejected"),
        instant(rs, "ingested_at"),
        uuid(rs, "ingested_by"));
  }

  public Optional<SnapshotRow> snapshot(UUID id) {
    return jdbc.sql("SELECT * FROM assurance.snapshot WHERE tenant_id = :t AND snapshot_id = :id")
        .param("t", tenant())
        .param("id", id)
        .query(AssuranceRepository::snapshot)
        .optional();
  }

  public List<SnapshotRow> snapshots(String kind, int limit) {
    return jdbc.sql(
            """
            SELECT * FROM assurance.snapshot WHERE tenant_id = :t AND (CAST(:kind AS text) IS NULL OR kind = :kind)
             ORDER BY ingested_at DESC, snapshot_id LIMIT :n
            """)
        .param("t", tenant())
        .param("kind", kind, java.sql.Types.VARCHAR)
        .param("n", limit)
        .query(AssuranceRepository::snapshot)
        .list();
  }

  public List<IssueRow> issues(UUID snapshot) {
    return jdbc.sql(
            """
            SELECT row_no, code, detail, blocking FROM assurance.ingestion_issue
             WHERE tenant_id = :t AND snapshot_id = :s ORDER BY id
            """)
        .param("t", tenant())
        .param("s", snapshot)
        .query(
            (rs, i) -> {
              int row = rs.getInt("row_no");
              return new IssueRow(
                  rs.wasNull() ? null : row,
                  rs.getString("code"),
                  rs.getString("detail"),
                  rs.getBoolean("blocking"));
            })
        .list();
  }

  public void insertDecision(UUID snapshot, DecisionRow r) {
    jdbc.sql(
            """
            INSERT INTO assurance.review_decision_record (tenant_id, snapshot_id, row_no, campaign_ref, provider,
                account_id, reviewer_ref, decision, decided_at, source_record_id)
            VALUES (:t, :s, :row, :camp, :prov, :acct, :rev, :dec, :at, :src)
            """)
        .param("t", tenant())
        .param("s", snapshot)
        .param("row", r.row())
        .param("camp", r.campaignRef())
        .param("prov", r.provider())
        .param("acct", r.accountId())
        .param("rev", r.reviewerRef())
        .param("dec", r.decision())
        .param("at", ts(r.decidedAt()))
        .param("src", r.sourceRecordId())
        .update();
  }

  public List<DecisionRow> decisionRecords(UUID snapshot) {
    return jdbc.sql(
            """
            SELECT * FROM assurance.review_decision_record WHERE tenant_id = :t AND snapshot_id = :s ORDER BY row_no
            """)
        .param("t", tenant())
        .param("s", snapshot)
        .query(
            (rs, i) ->
                new DecisionRow(
                    rs.getInt("row_no"),
                    rs.getString("campaign_ref"),
                    rs.getString("provider"),
                    rs.getString("account_id"),
                    rs.getString("reviewer_ref"),
                    rs.getString("decision"),
                    instant(rs, "decided_at"),
                    rs.getString("source_record_id")))
        .list();
  }

  public List<HrRow> hrRecords(UUID snapshot) {
    return jdbc.sql(
            """
            SELECT * FROM assurance.hr_record WHERE tenant_id = :t AND snapshot_id = :s ORDER BY row_no
            """)
        .param("t", tenant())
        .param("s", snapshot)
        .query(
            (rs, i) ->
                new HrRow(
                    rs.getInt("row_no"),
                    rs.getString("employee_id"),
                    rs.getString("employment_status"),
                    rs.getDate("start_date").toLocalDate(),
                    rs.getDate("end_date") == null ? null : rs.getDate("end_date").toLocalDate(),
                    rs.getString("source_record_id")))
        .list();
  }

  public List<IdentityRow> identityRecords(UUID snapshot) {
    return jdbc.sql(
            """
            SELECT * FROM assurance.identity_record WHERE tenant_id = :t AND snapshot_id = :s ORDER BY row_no
            """)
        .param("t", tenant())
        .param("s", snapshot)
        .query(
            (rs, i) ->
                new IdentityRow(
                    rs.getInt("row_no"),
                    rs.getString("provider"),
                    rs.getString("account_id"),
                    rs.getString("employee_ref"),
                    "ENABLED".equals(rs.getString("account_status")),
                    rs.getBoolean("privileged"),
                    rs.getString("role"),
                    rs.getString("source_record_id")))
        .list();
  }

  // ---------------------------------------------------------------------------- assessments

  public Optional<AssessmentRow> assessmentBySource(String sourceSystemKey, String sourceRef) {
    return jdbc.sql(
            """
            SELECT * FROM assurance.assessment
             WHERE tenant_id = :t AND source_system_key = :s AND source_ref = :r
            """)
        .param("t", tenant())
        .param("s", sourceSystemKey)
        .param("r", sourceRef)
        .query(
            (rs, i) ->
                new AssessmentRow(
                    uuid(rs, "assessment_id"),
                    rs.getString("source_system_key"),
                    rs.getString("source_ref"),
                    rs.getString("control_ref"),
                    instant(rs, "created_at")))
        .optional();
  }

  public void insertAssessment(AssessmentRow a) {
    jdbc.sql(
            """
            INSERT INTO assurance.assessment (tenant_id, assessment_id, source_system_key, source_ref, control_ref, created_at)
            VALUES (:t, :id, :src, :ref, :ctl, :at)
            """)
        .param("t", tenant())
        .param("id", a.assessmentId())
        .param("src", a.sourceSystemKey())
        .param("ref", a.sourceRef())
        .param("ctl", a.controlRef())
        .param("at", ts(a.createdAt()))
        .update();
  }

  public Optional<VersionRow> latestVersion(UUID assessmentId) {
    return jdbc.sql(
            VERSION_SELECT
                + " WHERE tenant_id = :t AND assessment_id = :a ORDER BY version_no DESC LIMIT 1")
        .param("t", tenant())
        .param("a", assessmentId)
        .query(AssuranceRepository::version)
        .optional();
  }

  private static final String VERSION_SELECT =
      "SELECT version_id, assessment_id, version_no, schema_version, control_ref, source_system_key,"
          + " source_ref, as_of, conclusion, declared_count, produced_by::text AS produced_by,"
          + " content::text AS content, content_hash, submitted_at, submitted_by, control_family"
          + " FROM assurance.assessment_version";

  private static VersionRow version(ResultSet rs, int i) throws SQLException {
    return new VersionRow(
        uuid(rs, "version_id"),
        uuid(rs, "assessment_id"),
        rs.getInt("version_no"),
        rs.getString("schema_version"),
        rs.getString("control_ref"),
        rs.getString("source_system_key"),
        rs.getString("source_ref"),
        instant(rs, "as_of"),
        rs.getString("conclusion"),
        rs.getInt("declared_count"),
        rs.getString("produced_by"),
        rs.getString("content"),
        rs.getBytes("content_hash"),
        instant(rs, "submitted_at"),
        uuid(rs, "submitted_by"),
        rs.getString("control_family"));
  }

  public void insertVersion(VersionRow v) {
    jdbc.sql(
            """
            INSERT INTO assurance.assessment_version (tenant_id, version_id, assessment_id, version_no, schema_version,
                control_ref, source_system_key, source_ref, as_of, conclusion, declared_count, produced_by, content,
                content_hash, submitted_at, submitted_by, control_family)
            VALUES (:t, :id, :a, :no, :schema, :ctl, :src, :ref, :asof, :concl, :declared,
                    CAST(:produced AS jsonb), CAST(:content AS jsonb), :hash, :at, :by, :family)
            """)
        .param("t", tenant())
        .param("id", v.versionId())
        .param("a", v.assessmentId())
        .param("no", v.versionNo())
        .param("schema", v.schemaVersion())
        .param("ctl", v.controlRef())
        .param("src", v.sourceSystemKey())
        .param("ref", v.sourceRef())
        .param("asof", ts(v.asOf()))
        .param("concl", v.conclusion())
        .param("declared", v.declaredCount())
        .param("produced", v.producedBy())
        .param("content", v.content())
        .param("hash", v.contentHash())
        .param("at", ts(v.submittedAt()))
        .param("by", v.submittedBy())
        .param("family", v.controlFamily())
        .update();
  }

  public void insertRef(UUID version, String logicalRef, UUID evidenceId) {
    jdbc.sql(
            """
            INSERT INTO assurance.assessment_evidence_ref (tenant_id, version_id, logical_ref, evidence_id)
            VALUES (:t, :v, :r, :e)
            """)
        .param("t", tenant())
        .param("v", version)
        .param("r", logicalRef)
        .param("e", evidenceId)
        .update();
  }

  public void insertClaim(UUID version, ClaimRow c) {
    jdbc.sql(
            """
            INSERT INTO assurance.claim (tenant_id, claim_id, version_id, claim_key, claim_type, statement, value, basis)
            VALUES (:t, :id, :v, :key, :type, :stmt, :value, 'ASSERTED')
            """)
        .param("t", tenant())
        .param("id", UUID.randomUUID())
        .param("v", version)
        .param("key", c.key())
        .param("type", c.type())
        .param("stmt", c.statement())
        .param("value", c.value(), java.sql.Types.NUMERIC)
        .update();
  }

  public void insertAccount(UUID version, AccountRow a) {
    jdbc.sql(
            """
            INSERT INTO assurance.assessed_account (tenant_id, version_id, provider, account_id, review_outcome)
            VALUES (:t, :v, :p, :a, :o)
            """)
        .param("t", tenant())
        .param("v", version)
        .param("p", a.provider())
        .param("a", a.accountId())
        .param("o", a.reviewOutcome())
        .update();
  }

  public Optional<VersionRow> version(UUID versionId) {
    return jdbc.sql(VERSION_SELECT + " WHERE tenant_id = :t AND version_id = :id")
        .param("t", tenant())
        .param("id", versionId)
        .query(AssuranceRepository::version)
        .optional();
  }

  public List<VersionRow> versions(int limit) {
    return jdbc.sql(
            VERSION_SELECT
                + " WHERE tenant_id = :t ORDER BY submitted_at DESC, version_id LIMIT :n")
        .param("t", tenant())
        .param("n", limit)
        .query(AssuranceRepository::version)
        .list();
  }

  public List<ClaimRow> claims(UUID version) {
    return jdbc.sql(
            """
            SELECT claim_key, claim_type, statement, value, basis FROM assurance.claim
             WHERE tenant_id = :t AND version_id = :v ORDER BY claim_key
            """)
        .param("t", tenant())
        .param("v", version)
        .query(
            (rs, i) -> {
              long value = rs.getLong("value");
              return new ClaimRow(
                  rs.getString("claim_key"),
                  rs.getString("claim_type"),
                  rs.getString("statement"),
                  rs.wasNull() ? null : value,
                  rs.getString("basis"));
            })
        .list();
  }

  public List<AccountRow> accounts(UUID version) {
    return jdbc.sql(
            """
            SELECT provider, account_id, review_outcome FROM assurance.assessed_account
             WHERE tenant_id = :t AND version_id = :v ORDER BY provider, account_id
            """)
        .param("t", tenant())
        .param("v", version)
        .query(
            (rs, i) ->
                new AccountRow(
                    rs.getString("provider"),
                    rs.getString("account_id"),
                    rs.getString("review_outcome")))
        .list();
  }

  public List<RefRow> refs(UUID version) {
    return jdbc.sql(
            """
            SELECT logical_ref, evidence_id FROM assurance.assessment_evidence_ref
             WHERE tenant_id = :t AND version_id = :v ORDER BY logical_ref
            """)
        .param("t", tenant())
        .param("v", version)
        .query((rs, i) -> new RefRow(rs.getString("logical_ref"), uuid(rs, "evidence_id")))
        .list();
  }

  // --------------------------------------------------------------------------------- runs

  private static final String RUN_SELECT =
      "SELECT run_id, version_id, hr_snapshot_id, identity_snapshot_id, registry_version,"
          + " policy::text AS policy, status, verdict, verdict_reasons::text AS verdict_reasons,"
          + " result_hash, error_class, started_at, completed_at, started_by, control_family,"
          + " decision_snapshot_id FROM assurance.assurance_run";

  private static RunRow run(ResultSet rs, int i) throws SQLException {
    return new RunRow(
        uuid(rs, "run_id"),
        uuid(rs, "version_id"),
        uuid(rs, "hr_snapshot_id"),
        uuid(rs, "identity_snapshot_id"),
        rs.getString("registry_version"),
        rs.getString("policy"),
        rs.getString("status"),
        rs.getString("verdict"),
        rs.getString("verdict_reasons"),
        rs.getBytes("result_hash"),
        rs.getString("error_class"),
        instant(rs, "started_at"),
        instant(rs, "completed_at"),
        uuid(rs, "started_by"),
        rs.getString("control_family"),
        uuid(rs, "decision_snapshot_id"));
  }

  public void insertRun(RunRow r) {
    jdbc.sql(
            """
            INSERT INTO assurance.assurance_run (tenant_id, run_id, version_id, hr_snapshot_id, identity_snapshot_id,
                registry_version, policy, status, verdict, verdict_reasons, result_hash, error_class, started_at,
                completed_at, started_by, control_family, decision_snapshot_id)
            VALUES (:t, :id, :v, :hr, :idn, :reg, CAST(:policy AS jsonb), :status, :verdict,
                    CAST(:reasons AS jsonb), :hash, :err, :start, :end, :by, :family, :dec)
            """)
        .param("t", tenant())
        .param("id", r.runId())
        .param("v", r.versionId())
        .param("hr", r.hrSnapshotId())
        .param("idn", r.identitySnapshotId())
        .param("reg", r.registryVersion())
        .param("policy", r.policy())
        .param("status", r.status())
        .param("verdict", r.verdict(), java.sql.Types.VARCHAR)
        .param("reasons", r.verdictReasons())
        .param("hash", r.resultHash(), java.sql.Types.BINARY)
        .param("err", r.errorClass(), java.sql.Types.VARCHAR)
        .param("start", ts(r.startedAt()))
        .param("end", ts(r.completedAt()))
        .param("by", r.startedBy())
        .param("family", r.controlFamily())
        .param("dec", r.decisionSnapshotId(), java.sql.Types.OTHER)
        .update();
  }

  public void insertTestResult(UUID run, TestResultRow r) {
    jdbc.sql(
            """
            INSERT INTO assurance.test_result (tenant_id, run_id, test_id, test_version, outcome, summary, stats)
            VALUES (:t, :run, :id, :ver, :outcome, :summary, CAST(:stats AS jsonb))
            """)
        .param("t", tenant())
        .param("run", run)
        .param("id", r.testId())
        .param("ver", r.testVersion())
        .param("outcome", r.outcome())
        .param("summary", r.summary())
        .param("stats", r.stats())
        .update();
  }

  public void insertClaimResult(UUID run, ClaimResultRow r) {
    jdbc.sql(
            """
            INSERT INTO assurance.claim_result (tenant_id, run_id, claim_key, claim_type, outcome, tests)
            VALUES (:t, :run, :key, :type, :outcome, CAST(:tests AS jsonb))
            """)
        .param("t", tenant())
        .param("run", run)
        .param("key", r.key())
        .param("type", r.type())
        .param("outcome", r.outcome())
        .param("tests", r.tests())
        .update();
  }

  public void insertFinding(UUID run, FindingRow f) {
    jdbc.sql(
            """
            INSERT INTO assurance.finding (tenant_id, run_id, finding_no, test_id, test_version, finding_type,
                classification, severity, subject_ref, explanation, source_refs)
            VALUES (:t, :run, :no, :test, :ver, :type, :cls, :sev, :subject, :why, CAST(:refs AS jsonb))
            """)
        .param("t", tenant())
        .param("run", run)
        .param("no", f.findingNo())
        .param("test", f.testId())
        .param("ver", f.testVersion())
        .param("type", f.type())
        .param("cls", f.classification())
        .param("sev", f.severity())
        .param("subject", f.subjectRef(), java.sql.Types.VARCHAR)
        .param("why", f.explanation())
        .param("refs", f.sourceRefs())
        .update();
  }

  public void insertEntry(UUID run, EntryRow e) {
    jdbc.sql(
            """
            INSERT INTO assurance.reconciliation_entry (tenant_id, run_id, entry_no, test_id, provider, account_id,
                employee_ref, outcome, assessed, detail)
            VALUES (:t, :run, :no, :test, :prov, :acct, :emp, :outcome, :assessed, CAST(:detail AS jsonb))
            """)
        .param("t", tenant())
        .param("run", run)
        .param("no", e.entryNo())
        .param("test", e.testId())
        .param("prov", e.provider(), java.sql.Types.VARCHAR)
        .param("acct", e.accountId(), java.sql.Types.VARCHAR)
        .param("emp", e.employeeRef(), java.sql.Types.VARCHAR)
        .param("outcome", e.outcome())
        .param("assessed", e.assessed())
        .param("detail", e.detail())
        .update();
  }

  public Optional<RunRow> run(UUID id) {
    return jdbc.sql(RUN_SELECT + " WHERE tenant_id = :t AND run_id = :id")
        .param("t", tenant())
        .param("id", id)
        .query(AssuranceRepository::run)
        .optional();
  }

  public List<RunRow> runs(int limit) {
    return jdbc.sql(RUN_SELECT + " WHERE tenant_id = :t ORDER BY started_at DESC, run_id LIMIT :n")
        .param("t", tenant())
        .param("n", limit)
        .query(AssuranceRepository::run)
        .list();
  }

  public List<TestResultRow> testResults(UUID run) {
    return jdbc.sql(
            """
            SELECT test_id, test_version, outcome, summary, stats::text AS stats FROM assurance.test_result
             WHERE tenant_id = :t AND run_id = :r ORDER BY test_id
            """)
        .param("t", tenant())
        .param("r", run)
        .query(
            (rs, i) ->
                new TestResultRow(
                    rs.getString("test_id"),
                    rs.getInt("test_version"),
                    rs.getString("outcome"),
                    rs.getString("summary"),
                    rs.getString("stats")))
        .list();
  }

  public List<ClaimResultRow> claimResults(UUID run) {
    return jdbc.sql(
            """
            SELECT claim_key, claim_type, outcome, tests::text AS tests FROM assurance.claim_result
             WHERE tenant_id = :t AND run_id = :r ORDER BY claim_key
            """)
        .param("t", tenant())
        .param("r", run)
        .query(
            (rs, i) ->
                new ClaimResultRow(
                    rs.getString("claim_key"),
                    rs.getString("claim_type"),
                    rs.getString("outcome"),
                    rs.getString("tests")))
        .list();
  }

  public List<FindingRow> findings(UUID run) {
    return jdbc.sql(
            """
            SELECT finding_no, test_id, test_version, finding_type, classification, severity, subject_ref,
                   explanation, source_refs::text AS source_refs
              FROM assurance.finding WHERE tenant_id = :t AND run_id = :r ORDER BY finding_no
            """)
        .param("t", tenant())
        .param("r", run)
        .query(
            (rs, i) ->
                new FindingRow(
                    rs.getInt("finding_no"),
                    rs.getString("test_id"),
                    rs.getInt("test_version"),
                    rs.getString("finding_type"),
                    rs.getString("classification"),
                    rs.getString("severity"),
                    rs.getString("subject_ref"),
                    rs.getString("explanation"),
                    rs.getString("source_refs")))
        .list();
  }

  public List<EntryRow> entries(UUID run) {
    return jdbc.sql(
            """
            SELECT entry_no, test_id, provider, account_id, employee_ref, outcome, assessed, detail::text AS detail
              FROM assurance.reconciliation_entry WHERE tenant_id = :t AND run_id = :r ORDER BY entry_no
            """)
        .param("t", tenant())
        .param("r", run)
        .query(
            (rs, i) ->
                new EntryRow(
                    rs.getInt("entry_no"),
                    rs.getString("test_id"),
                    rs.getString("provider"),
                    rs.getString("account_id"),
                    rs.getString("employee_ref"),
                    rs.getString("outcome"),
                    rs.getBoolean("assessed"),
                    rs.getString("detail")))
        .list();
  }

  // ------------------------------------------------------------------------------- replays

  public void insertReplay(ReplayRow r) {
    jdbc.sql(
            """
            INSERT INTO assurance.run_replay (tenant_id, replay_id, run_id, outcome, recomputed_hash, detail,
                executed_at, executed_by)
            VALUES (:t, :id, :run, :outcome, :hash, CAST(:detail AS jsonb), :at, :by)
            """)
        .param("t", tenant())
        .param("id", r.replayId())
        .param("run", r.runId())
        .param("outcome", r.outcome())
        .param("hash", r.recomputedHash(), java.sql.Types.BINARY)
        .param("detail", r.detail())
        .param("at", ts(r.executedAt()))
        .param("by", r.executedBy())
        .update();
  }

  public List<ReplayRow> replays(UUID run) {
    return jdbc.sql(
            """
            SELECT replay_id, run_id, outcome, recomputed_hash, detail::text AS detail, executed_at, executed_by
              FROM assurance.run_replay WHERE tenant_id = :t AND run_id = :r ORDER BY executed_at DESC
            """)
        .param("t", tenant())
        .param("r", run)
        .query(
            (rs, i) ->
                new ReplayRow(
                    uuid(rs, "replay_id"),
                    uuid(rs, "run_id"),
                    rs.getString("outcome"),
                    rs.getBytes("recomputed_hash"),
                    rs.getString("detail"),
                    instant(rs, "executed_at"),
                    uuid(rs, "executed_by")))
        .list();
  }

  // ------------------------------------------------------------------------------- reviews

  private static final String REVIEW_SELECT =
      "SELECT review_id, run_id, version_id, verdict_reviewed, disposition, reason, reviewed_by, reviewed_at,"
          + " supersedes_review_id, finding_nos::text AS finding_nos, evidence_ids::text AS evidence_ids"
          + " FROM assurance.review";

  private static ReviewRow review(ResultSet rs, int i) throws SQLException {
    return new ReviewRow(
        uuid(rs, "review_id"),
        uuid(rs, "run_id"),
        uuid(rs, "version_id"),
        rs.getString("verdict_reviewed"),
        rs.getString("disposition"),
        rs.getString("reason"),
        uuid(rs, "reviewed_by"),
        instant(rs, "reviewed_at"),
        uuid(rs, "supersedes_review_id"),
        rs.getString("finding_nos"),
        rs.getString("evidence_ids"));
  }

  public void insertReview(ReviewRow r) {
    jdbc.sql(
            """
            INSERT INTO assurance.review (tenant_id, review_id, run_id, version_id, verdict_reviewed, disposition,
                reason, reviewed_by, reviewed_at, supersedes_review_id, finding_nos, evidence_ids)
            VALUES (:t, :id, :run, :v, :verdict, :disp, :reason, :by, :at, :sup, CAST(:findings AS jsonb),
                    CAST(:evidence AS jsonb))
            """)
        .param("t", tenant())
        .param("id", r.reviewId())
        .param("run", r.runId())
        .param("v", r.versionId())
        .param("verdict", r.verdictReviewed())
        .param("disp", r.disposition())
        .param("reason", r.reason(), java.sql.Types.VARCHAR)
        .param("by", r.reviewedBy())
        .param("at", ts(r.reviewedAt()))
        .param("sup", r.supersedesReviewId(), java.sql.Types.OTHER)
        .param("findings", r.findingNos())
        .param("evidence", r.evidenceIds())
        .update();
  }

  // ------------------------------------------------------------- AP-3 M3: change intelligence

  public record LinkRow(
      UUID linkId,
      UUID runId,
      int findingNo,
      UUID investigationId,
      UUID linkedBy,
      Instant linkedAt,
      String note) {}

  public record ReassessmentRow(
      UUID reassessmentId,
      UUID priorRunId,
      UUID newRunId,
      String reason,
      String staleReasons,
      String differences,
      UUID startedBy,
      Instant startedAt) {}

  public void insertRunEvidenceStatus(UUID run, UUID evidenceId, String status) {
    jdbc.sql(
            """
            INSERT INTO assurance.run_evidence_status (tenant_id, run_id, evidence_id, status)
            VALUES (:t, :r, :e, :s) ON CONFLICT DO NOTHING
            """)
        .param("t", tenant())
        .param("r", run)
        .param("e", evidenceId)
        .param("s", status)
        .update();
  }

  public Map<UUID, String> runEvidenceStatus(UUID run) {
    Map<UUID, String> out = new java.util.LinkedHashMap<>();
    jdbc.sql(
            "SELECT evidence_id, status FROM assurance.run_evidence_status WHERE tenant_id = :t AND run_id = :r"
                + " ORDER BY evidence_id")
        .param("t", tenant())
        .param("r", run)
        .query((rs, i) -> out.put(uuid(rs, "evidence_id"), rs.getString("status")))
        .list();
    return out;
  }

  public void insertLink(LinkRow l) {
    jdbc.sql(
            """
            INSERT INTO assurance.finding_investigation_link (tenant_id, link_id, run_id, finding_no,
                investigation_id, linked_by, linked_at, note)
            VALUES (:t, :id, :r, :f, :inv, :by, :at, :note)
            """)
        .param("t", tenant())
        .param("id", l.linkId())
        .param("r", l.runId())
        .param("f", l.findingNo())
        .param("inv", l.investigationId())
        .param("by", l.linkedBy())
        .param("at", ts(l.linkedAt()))
        .param("note", l.note(), java.sql.Types.VARCHAR)
        .update();
  }

  private static LinkRow link(ResultSet rs, int i) throws SQLException {
    return new LinkRow(
        uuid(rs, "link_id"),
        uuid(rs, "run_id"),
        rs.getInt("finding_no"),
        uuid(rs, "investigation_id"),
        uuid(rs, "linked_by"),
        instant(rs, "linked_at"),
        rs.getString("note"));
  }

  private static final String LINK_SELECT =
      "SELECT link_id, run_id, finding_no, investigation_id, linked_by, linked_at, note"
          + " FROM assurance.finding_investigation_link";

  public Optional<LinkRow> linkOfFinding(UUID run, int findingNo) {
    return jdbc.sql(LINK_SELECT + " WHERE tenant_id = :t AND run_id = :r AND finding_no = :f")
        .param("t", tenant())
        .param("r", run)
        .param("f", findingNo)
        .query(AssuranceRepository::link)
        .optional();
  }

  public List<LinkRow> linksOfInvestigation(UUID investigation) {
    return jdbc.sql(
            LINK_SELECT
                + " WHERE tenant_id = :t AND investigation_id = :i ORDER BY linked_at, run_id, finding_no")
        .param("t", tenant())
        .param("i", investigation)
        .query(AssuranceRepository::link)
        .list();
  }

  public List<LinkRow> linksOfRun(UUID run) {
    return jdbc.sql(LINK_SELECT + " WHERE tenant_id = :t AND run_id = :r ORDER BY finding_no")
        .param("t", tenant())
        .param("r", run)
        .query(AssuranceRepository::link)
        .list();
  }

  public void insertReassessment(ReassessmentRow r) {
    jdbc.sql(
            """
            INSERT INTO assurance.run_reassessment (tenant_id, reassessment_id, prior_run_id, new_run_id, reason,
                stale_reasons, differences, started_by, started_at)
            VALUES (:t, :id, :prior, :new, :reason, CAST(:stale AS jsonb), CAST(:diff AS jsonb), :by, :at)
            """)
        .param("t", tenant())
        .param("id", r.reassessmentId())
        .param("prior", r.priorRunId())
        .param("new", r.newRunId())
        .param("reason", r.reason())
        .param("stale", r.staleReasons())
        .param("diff", r.differences())
        .param("by", r.startedBy())
        .param("at", ts(r.startedAt()))
        .update();
  }

  public List<ReassessmentRow> reassessmentsOf(UUID run) {
    return jdbc.sql(
            """
            SELECT reassessment_id, prior_run_id, new_run_id, reason, stale_reasons::text AS stale_reasons,
                   differences::text AS differences, started_by, started_at
              FROM assurance.run_reassessment
             WHERE tenant_id = :t AND (prior_run_id = :r OR new_run_id = :r) ORDER BY started_at, reassessment_id
            """)
        .param("t", tenant())
        .param("r", run)
        .query(
            (rs, i) ->
                new ReassessmentRow(
                    uuid(rs, "reassessment_id"),
                    uuid(rs, "prior_run_id"),
                    uuid(rs, "new_run_id"),
                    rs.getString("reason"),
                    rs.getString("stale_reasons"),
                    rs.getString("differences"),
                    uuid(rs, "started_by"),
                    instant(rs, "started_at")))
        .list();
  }

  // ---------------------------------------------------------- AP-3 M4: live snapshot sources

  public record SourceConfigRow(
      UUID configId,
      String sourceKey,
      String directoryId,
      String clientId,
      String secretRef,
      UUID configuredBy,
      Instant configuredAt) {}

  public record FetchRow(
      UUID fetchId,
      String sourceKey,
      String status,
      String failureClass,
      String message,
      int pages,
      int users,
      int roles,
      int attempts,
      int invalidRecords,
      int duplicates,
      UUID snapshotId,
      Instant startedAt,
      Instant completedAt,
      UUID requestedBy,
      String triggerKind) {}

  public record ScheduleRow(
      UUID scheduleId, String sourceKey, int intervalHours, UUID setBy, Instant setAt) {}

  public void insertSourceConfig(SourceConfigRow c) {
    jdbc.sql(
            """
            INSERT INTO assurance.snapshot_source_config (tenant_id, config_id, source_key, directory_id, client_id,
                secret_ref, configured_by, configured_at)
            VALUES (:t, :id, :key, :dir, :client, :ref, :by, :at)
            """)
        .param("t", tenant())
        .param("id", c.configId())
        .param("key", c.sourceKey())
        .param("dir", c.directoryId())
        .param("client", c.clientId())
        .param("ref", c.secretRef())
        .param("by", c.configuredBy())
        .param("at", ts(c.configuredAt()))
        .update();
  }

  public Optional<SourceConfigRow> latestSourceConfig(String sourceKey) {
    return jdbc.sql(
            """
            SELECT config_id, source_key, directory_id, client_id, secret_ref, configured_by, configured_at
              FROM assurance.snapshot_source_config WHERE tenant_id = :t AND source_key = :key
             ORDER BY configured_at DESC, config_id LIMIT 1
            """)
        .param("t", tenant())
        .param("key", sourceKey)
        .query(
            (rs, i) ->
                new SourceConfigRow(
                    uuid(rs, "config_id"),
                    rs.getString("source_key"),
                    rs.getString("directory_id"),
                    rs.getString("client_id"),
                    rs.getString("secret_ref"),
                    uuid(rs, "configured_by"),
                    instant(rs, "configured_at")))
        .optional();
  }

  public void insertFetch(FetchRow f) {
    jdbc.sql(
            """
            INSERT INTO assurance.snapshot_source_fetch (tenant_id, fetch_id, source_key, status, failure_class, message,
                pages, users, roles, attempts, invalid_records, duplicates, snapshot_id, started_at, completed_at,
                requested_by, trigger_kind)
            VALUES (:t, :id, :key, :status, :fc, :msg, :pages, :users, :roles, :attempts, :invalid, :dup, :snap,
                :started, :completed, :by, :trigger)
            """)
        .param("t", tenant())
        .param("id", f.fetchId())
        .param("key", f.sourceKey())
        .param("status", f.status())
        .param("fc", f.failureClass(), java.sql.Types.VARCHAR)
        .param("msg", f.message())
        .param("pages", f.pages())
        .param("users", f.users())
        .param("roles", f.roles())
        .param("attempts", f.attempts())
        .param("invalid", f.invalidRecords())
        .param("dup", f.duplicates())
        .param("snap", f.snapshotId(), java.sql.Types.OTHER)
        .param("started", ts(f.startedAt()))
        .param("completed", ts(f.completedAt()))
        .param("by", f.requestedBy())
        .param("trigger", f.triggerKind())
        .update();
  }

  public List<FetchRow> recentFetches(String sourceKey, int limit) {
    return jdbc.sql(
            """
            SELECT fetch_id, source_key, status, failure_class, message, pages, users, roles, attempts,
                   invalid_records, duplicates, snapshot_id, started_at, completed_at, requested_by, trigger_kind
              FROM assurance.snapshot_source_fetch WHERE tenant_id = :t AND source_key = :key
             ORDER BY completed_at DESC, fetch_id LIMIT :n
            """)
        .param("t", tenant())
        .param("key", sourceKey)
        .param("n", limit)
        .query(
            (rs, i) ->
                new FetchRow(
                    uuid(rs, "fetch_id"),
                    rs.getString("source_key"),
                    rs.getString("status"),
                    rs.getString("failure_class"),
                    rs.getString("message"),
                    rs.getInt("pages"),
                    rs.getInt("users"),
                    rs.getInt("roles"),
                    rs.getInt("attempts"),
                    rs.getInt("invalid_records"),
                    rs.getInt("duplicates"),
                    rs.getObject("snapshot_id", UUID.class),
                    instant(rs, "started_at"),
                    instant(rs, "completed_at"),
                    uuid(rs, "requested_by"),
                    rs.getString("trigger_kind")))
        .list();
  }

  public void insertSchedule(ScheduleRow s) {
    jdbc.sql(
            """
            INSERT INTO assurance.snapshot_source_schedule (tenant_id, schedule_id, source_key, interval_hours, set_by, set_at)
            VALUES (:t, :id, :key, :hours, :by, :at)
            """)
        .param("t", tenant())
        .param("id", s.scheduleId())
        .param("key", s.sourceKey())
        .param("hours", s.intervalHours())
        .param("by", s.setBy())
        .param("at", ts(s.setAt()))
        .update();
  }

  public Optional<ScheduleRow> latestSchedule(String sourceKey) {
    return jdbc.sql(
            """
            SELECT schedule_id, source_key, interval_hours, set_by, set_at
              FROM assurance.snapshot_source_schedule WHERE tenant_id = :t AND source_key = :key
             ORDER BY set_at DESC, schedule_id LIMIT 1
            """)
        .param("t", tenant())
        .param("key", sourceKey)
        .query(
            (rs, i) ->
                new ScheduleRow(
                    uuid(rs, "schedule_id"),
                    rs.getString("source_key"),
                    rs.getInt("interval_hours"),
                    uuid(rs, "set_by"),
                    instant(rs, "set_at")))
        .optional();
  }

  public List<ReviewRow> reviews(UUID run) {
    return jdbc.sql(
            REVIEW_SELECT + " WHERE tenant_id = :t AND run_id = :r ORDER BY reviewed_at, review_id")
        .param("t", tenant())
        .param("r", run)
        .query(AssuranceRepository::review)
        .list();
  }

  public Optional<ReviewRow> review(UUID id) {
    return jdbc.sql(REVIEW_SELECT + " WHERE tenant_id = :t AND review_id = :id")
        .param("t", tenant())
        .param("id", id)
        .query(AssuranceRepository::review)
        .optional();
  }

  // ------------------------------------------------------------------------ subject vault and
  // erasure

  public record VaultRow(String token, byte[] lookup, byte[] sealed) {}

  public List<VaultRow> vaultByLookups(List<byte[]> lookups) {
    if (lookups.isEmpty()) {
      return List.of();
    }
    return jdbc.sql(
            """
            SELECT token, lookup, sealed FROM assurance.subject_vault
             WHERE tenant_id = :t AND lookup = ANY (:l)
            """)
        .param("t", tenant())
        .param("l", lookups.toArray(new byte[0][]))
        .query(
            (rs, i) ->
                new VaultRow(rs.getString("token"), rs.getBytes("lookup"), rs.getBytes("sealed")))
        .list();
  }

  public List<VaultRow> vaultByTokens(java.util.Collection<String> tokens) {
    if (tokens.isEmpty()) {
      return List.of();
    }
    return jdbc.sql(
            """
            SELECT token, lookup, sealed FROM assurance.subject_vault
             WHERE tenant_id = :t AND token = ANY (:k)
            """)
        .param("t", tenant())
        .param("k", tokens.toArray(new String[0]))
        .query(
            (rs, i) ->
                new VaultRow(rs.getString("token"), rs.getBytes("lookup"), rs.getBytes("sealed")))
        .list();
  }

  /** Inserts a vault entry; returns false when another transaction already created it. */
  public boolean vaultInsert(String token, byte[] lookup, byte[] sealed, Instant at) {
    return jdbc.sql(
                """
                INSERT INTO assurance.subject_vault (tenant_id, token, lookup, sealed, created_at)
                VALUES (:t, :k, :l, :s, :at) ON CONFLICT DO NOTHING
                """)
            .param("t", tenant())
            .param("k", token)
            .param("l", lookup)
            .param("s", sealed)
            .param("at", ts(at))
            .update()
        > 0;
  }

  /** Identifiers held by the parsed population copies of one evidence item. */
  public java.util.Set<String> identifiersOfEvidence(UUID evidenceId) {
    return new java.util.TreeSet<>(
        jdbc.sql(
                """
                SELECT h.employee_id AS v FROM assurance.hr_record h
                  JOIN assurance.snapshot s ON s.tenant_id = h.tenant_id AND s.snapshot_id = h.snapshot_id
                 WHERE h.tenant_id = :t AND s.evidence_id = :e
                UNION
                SELECT i.account_id FROM assurance.identity_record i
                  JOIN assurance.snapshot s ON s.tenant_id = i.tenant_id AND s.snapshot_id = i.snapshot_id
                 WHERE i.tenant_id = :t AND s.evidence_id = :e
                UNION
                SELECT i.employee_ref FROM assurance.identity_record i
                  JOIN assurance.snapshot s ON s.tenant_id = i.tenant_id AND s.snapshot_id = i.snapshot_id
                 WHERE i.tenant_id = :t AND s.evidence_id = :e AND i.employee_ref IS NOT NULL
                """)
            .param("t", tenant())
            .param("e", evidenceId)
            .query(String.class)
            .list());
  }

  /** Of the given identifiers, those that still appear in any retained population record. */
  public java.util.Set<String> identifiersStillPresent(java.util.Collection<String> ids) {
    if (ids.isEmpty()) {
      return java.util.Set.of();
    }
    return new java.util.TreeSet<>(
        jdbc.sql(
                """
                SELECT employee_id AS v FROM assurance.hr_record WHERE tenant_id = :t AND employee_id = ANY (:i)
                UNION
                SELECT account_id FROM assurance.identity_record WHERE tenant_id = :t AND account_id = ANY (:i)
                UNION
                SELECT employee_ref FROM assurance.identity_record WHERE tenant_id = :t AND employee_ref = ANY (:i)
                """)
            .param("t", tenant())
            .param("i", ids.toArray(new String[0]))
            .query(String.class)
            .list());
  }

  /**
   * Evidence items whose parsed copies contain any of the identifiers, with their legal-hold state.
   */
  public record SubjectEvidence(UUID evidenceId, boolean legalHold) {}

  public List<SubjectEvidence> evidenceContaining(java.util.Collection<String> ids) {
    if (ids.isEmpty()) {
      return List.of();
    }
    return jdbc.sql(
            """
            SELECT e.evidence_id,
                   COALESCE((SELECT h.action = 'PLACE' FROM assurance.legal_hold_event h
                              WHERE h.tenant_id = e.tenant_id AND h.evidence_id = e.evidence_id
                              ORDER BY h.id DESC LIMIT 1), false) AS held
              FROM assurance.evidence_item e
             WHERE e.tenant_id = :t AND e.evidence_id IN (
                   SELECT s.evidence_id FROM assurance.snapshot s
                     JOIN assurance.hr_record h ON h.tenant_id = s.tenant_id AND h.snapshot_id = s.snapshot_id
                    WHERE s.tenant_id = :t AND h.employee_id = ANY (:i)
                   UNION
                   SELECT s.evidence_id FROM assurance.snapshot s
                     JOIN assurance.identity_record r ON r.tenant_id = s.tenant_id AND r.snapshot_id = s.snapshot_id
                    WHERE s.tenant_id = :t AND (r.account_id = ANY (:i) OR r.employee_ref = ANY (:i)))
            """)
        .param("t", tenant())
        .param("i", ids.toArray(new String[0]))
        .query((rs, i) -> new SubjectEvidence(uuid(rs, "evidence_id"), rs.getBoolean("held")))
        .list();
  }

  /** Calls the controlled erasure; returns the id of the non-identifying erasure record. */
  public UUID eraseSubjects(
      List<byte[]> lookups,
      List<String> identifiers,
      boolean removeRows,
      String kind,
      UUID evidenceId,
      UUID actor,
      String reason,
      Instant now) {
    return jdbc.sql("SELECT assurance.erase_subjects(:l, :i, :rm, :k, :e, :a, :r, :now)")
        .param("l", lookups.toArray(new byte[0][]))
        .param("i", identifiers.toArray(new String[0]))
        .param("rm", removeRows)
        .param("k", kind)
        .param("e", evidenceId)
        .param("a", actor)
        .param("r", reason)
        .param("now", ts(now))
        .query((rs, i) -> rs.getObject(1, UUID.class))
        .single();
  }

  public record ErasureRow(
      UUID erasureId,
      String kind,
      UUID evidenceId,
      int subjectsErased,
      int populationRowsRemoved,
      String reason,
      UUID performedBy,
      Instant performedAt,
      int runsAffected) {}

  public List<ErasureRow> erasures(int limit) {
    return jdbc.sql(
            """
            SELECT e.*, (SELECT count(*) FROM assurance.erasure_affected_run a
                          WHERE a.tenant_id = e.tenant_id AND a.erasure_id = e.erasure_id) AS runs
              FROM assurance.erasure_event e WHERE e.tenant_id = :t ORDER BY e.performed_at DESC LIMIT :n
            """)
        .param("t", tenant())
        .param("n", limit)
        .query(
            (rs, i) ->
                new ErasureRow(
                    uuid(rs, "erasure_id"),
                    rs.getString("kind"),
                    uuid(rs, "evidence_id"),
                    rs.getInt("subjects_erased"),
                    rs.getInt("population_rows_removed"),
                    rs.getString("reason"),
                    uuid(rs, "performed_by"),
                    instant(rs, "performed_at"),
                    rs.getInt("runs")))
        .list();
  }

  /** True when personal data used by this run was erased after it ran. */
  public boolean runAffectedByErasure(UUID runId) {
    return jdbc.sql(
            """
            SELECT EXISTS (SELECT 1 FROM assurance.erasure_affected_run
                            WHERE tenant_id = :t AND run_id = :r)
            """)
        .param("t", tenant())
        .param("r", runId)
        .query(Boolean.class)
        .single();
  }
}
