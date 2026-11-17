package com.continuum.enrichment.persistence;

import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.time.TimeSupport;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * SQL of the enrichment schema. Every table is insert-only and isolated by row-level security; the
 * current state of a request is its latest state row. Concurrent transitions of one request are
 * serialised by a transaction-scoped advisory lock (insert-only tables cannot be row-locked by the
 * application role).
 */
@Repository
public class EnrichmentRepository {

  public record RequestRow(
      UUID requestId,
      String subjectKind,
      UUID subjectId,
      int subjectVersion,
      String capability,
      String origin,
      String bindingsHash,
      UUID requestedBy,
      Instant requestedAt,
      String correlationId) {}

  public record StateRow(
      UUID requestId,
      int seq,
      String state,
      String reason,
      UUID invocationId,
      Instant recordedAt) {}

  public record PackageRow(
      UUID packageId,
      UUID requestId,
      String schemaVersion,
      String retrievalVersion,
      Instant builtAt,
      Instant validAt,
      Instant knownAt,
      String modelViewJson,
      String aliasMapJson,
      String redactionReportJson,
      String truncationJson,
      String contentSha256,
      int sizeChars) {}

  public record InvocationRow(
      UUID invocationId,
      UUID requestId,
      UUID packageId,
      int attempt,
      int round,
      String providerId,
      String catalogueKey,
      String modelId,
      String templateId,
      int templateVersion,
      String templateSha256,
      String renderedRequestSha256,
      String routingJson,
      String parametersJson,
      UUID leaseToken,
      Instant leaseExpiresAt,
      UUID outboxEventId,
      Integer outboxDelivery,
      boolean duplicateCallRisk,
      Instant startedAt) {}

  public record ResultRow(
      UUID invocationId,
      String outcome,
      String outcomeCertainty,
      String failureCode,
      String finishReason,
      String reportedModelVersion,
      String providerRequestId,
      String rawOutput,
      String rawOutputSha256,
      int inputTokens,
      int outputTokens,
      String usageBasis,
      long costMicroUsd,
      Long latencyMs,
      String validationReportJson,
      Instant completedAt) {}

  public record EnrichmentRow(
      UUID enrichmentId,
      UUID invocationId,
      UUID requestId,
      UUID packageId,
      String subjectKind,
      UUID subjectId,
      int subjectVersion,
      String capability,
      String contentJson,
      int statementsTotal,
      int statementsValid,
      int claimsValid,
      int hypothesesValid,
      int statementsRejected,
      Instant createdAt) {}

  public record FeedbackRow(
      UUID feedbackId,
      UUID enrichmentId,
      String statementId,
      String rating,
      String correctionText,
      UUID raterId,
      Instant ratedAt,
      UUID blindSessionId) {}

  /** One AI recommendation in the organisation-wide list. */
  public record RecentRow(
      UUID enrichmentId,
      String subjectKind,
      UUID subjectId,
      String capability,
      String providerId,
      String modelId,
      String templateId,
      int templateVersion,
      int statementsTotal,
      int statementsValid,
      int statementsRejected,
      int feedbackCount,
      java.time.Instant createdAt) {}

  private final JdbcClient jdbc;

  public EnrichmentRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  private static UUID tenant() {
    return TenantContext.require();
  }

  private static Instant ts(ResultSet rs, String col) throws SQLException {
    OffsetDateTime v = rs.getObject(col, OffsetDateTime.class);
    return v == null ? null : TimeSupport.fromDb(v);
  }

  /** Serialises transitions of one request for the rest of the transaction. */
  public void lockRequest(UUID requestId) {
    jdbc.sql(
            "SELECT pg_advisory_xact_lock(hashtextextended('continuum.enrichment.request:' || :id, 0))")
        .param("id", requestId.toString())
        .query((rs, i) -> 1)
        .single();
  }

  /** Serialises automatic triggering for one subject. */
  public void lockSubject(UUID subjectId) {
    jdbc.sql(
            "SELECT pg_advisory_xact_lock(hashtextextended('continuum.enrichment.subject:' || :id, 0))")
        .param("id", subjectId.toString())
        .query((rs, i) -> 1)
        .single();
  }

  // ------------------------------------------------------------------ requests and states

  /**
   * Inserts a request; an automatic request that already exists for the same subject version is
   * ignored.
   */
  public boolean insertRequest(RequestRow r, UUID commandId) {
    return jdbc.sql(
                """
                INSERT INTO enrichment.request
                  (tenant_id, request_id, subject_kind, subject_id, subject_version, capability, origin,
                   bindings_hash, requested_by, requested_at, correlation_id, command_id)
                VALUES (:tenant, :id, :kind, :subject, :version, :capability, :origin, :hash, :by, :at,
                        :correlation, :command)
                ON CONFLICT DO NOTHING
                """)
            .param("tenant", tenant())
            .param("id", r.requestId())
            .param("kind", r.subjectKind())
            .param("subject", r.subjectId())
            .param("version", r.subjectVersion())
            .param("capability", r.capability())
            .param("origin", r.origin())
            .param("hash", r.bindingsHash())
            .param("by", r.requestedBy())
            .param("at", TimeSupport.toDb(r.requestedAt()))
            .param("correlation", r.correlationId())
            .param("command", commandId)
            .update()
        == 1;
  }

  private static final String REQUEST_SELECT =
      """
      SELECT request_id, subject_kind, subject_id, subject_version, capability, origin, bindings_hash,
             requested_by, requested_at, correlation_id
        FROM enrichment.request WHERE tenant_id = :tenant
      """;

  private static RequestRow request(ResultSet rs) throws SQLException {
    return new RequestRow(
        rs.getObject("request_id", UUID.class),
        rs.getString("subject_kind"),
        rs.getObject("subject_id", UUID.class),
        rs.getInt("subject_version"),
        rs.getString("capability"),
        rs.getString("origin"),
        rs.getString("bindings_hash"),
        rs.getObject("requested_by", UUID.class),
        ts(rs, "requested_at"),
        rs.getString("correlation_id"));
  }

  public Optional<RequestRow> findRequest(UUID requestId) {
    return jdbc.sql(REQUEST_SELECT + " AND request_id = :id")
        .param("tenant", tenant())
        .param("id", requestId)
        .query((rs, i) -> request(rs))
        .optional();
  }

  public Optional<RequestRow> automaticRequest(
      String subjectKind, UUID subjectId, int subjectVersion, String capability) {
    return jdbc.sql(
            REQUEST_SELECT
                + " AND subject_kind = :kind AND subject_id = :subject AND subject_version = :version"
                + " AND capability = :capability AND origin = 'AUTOMATIC'")
        .param("tenant", tenant())
        .param("kind", subjectKind)
        .param("subject", subjectId)
        .param("version", subjectVersion)
        .param("capability", capability)
        .query((rs, i) -> request(rs))
        .optional();
  }

  /** Requests of a subject, newest first. */
  public List<RequestRow> requestsOfSubject(String subjectKind, UUID subjectId, int limit) {
    return jdbc.sql(
            REQUEST_SELECT
                + " AND subject_kind = :kind AND subject_id = :subject"
                + " ORDER BY requested_at DESC, request_id LIMIT :limit")
        .param("tenant", tenant())
        .param("kind", subjectKind)
        .param("subject", subjectId)
        .param("limit", limit)
        .query((rs, i) -> request(rs))
        .list();
  }

  public void appendState(
      UUID requestId, String state, String reason, UUID invocationId, Instant at, UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO enrichment.request_state
              (tenant_id, request_id, seq, state, reason, invocation_id, recorded_at, command_id)
            VALUES (:tenant, :id,
                    (SELECT coalesce(max(seq), 0) + 1 FROM enrichment.request_state
                      WHERE tenant_id = :tenant AND request_id = :id),
                    :state, :reason, :invocation, :at, :command)
            """)
        .param("tenant", tenant())
        .param("id", requestId)
        .param("state", state)
        .param("reason", reason)
        .param("invocation", invocationId)
        .param("at", TimeSupport.toDb(at))
        .param("command", commandId)
        .update();
  }

  private static StateRow state(ResultSet rs) throws SQLException {
    return new StateRow(
        rs.getObject("request_id", UUID.class),
        rs.getInt("seq"),
        rs.getString("state"),
        rs.getString("reason"),
        rs.getObject("invocation_id", UUID.class),
        ts(rs, "recorded_at"));
  }

  public Optional<StateRow> latestState(UUID requestId) {
    return jdbc.sql(
            """
            SELECT request_id, seq, state, reason, invocation_id, recorded_at FROM enrichment.request_state
             WHERE tenant_id = :tenant AND request_id = :id ORDER BY seq DESC LIMIT 1
            """)
        .param("tenant", tenant())
        .param("id", requestId)
        .query((rs, i) -> state(rs))
        .optional();
  }

  public List<StateRow> states(UUID requestId) {
    return jdbc.sql(
            """
            SELECT request_id, seq, state, reason, invocation_id, recorded_at FROM enrichment.request_state
             WHERE tenant_id = :tenant AND request_id = :id ORDER BY seq
            """)
        .param("tenant", tenant())
        .param("id", requestId)
        .query((rs, i) -> state(rs))
        .list();
  }

  // ------------------------------------------------------------------ packages

  public void insertPackage(PackageRow p, UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO enrichment.context_package
              (tenant_id, package_id, request_id, schema_version, retrieval_version, built_at, valid_at,
               known_at, model_view, alias_map, redaction_report, truncation, content_sha256, size_chars,
               command_id)
            VALUES (:tenant, :id, :request, :schema, :retrieval, :built, :valid, :known,
                    CAST(:view AS jsonb), CAST(:aliases AS jsonb), CAST(:redaction AS jsonb),
                    CAST(:truncation AS jsonb), :sha, :size, :command)
            """)
        .param("tenant", tenant())
        .param("id", p.packageId())
        .param("request", p.requestId())
        .param("schema", p.schemaVersion())
        .param("retrieval", p.retrievalVersion())
        .param("built", TimeSupport.toDb(p.builtAt()))
        .param("valid", TimeSupport.toDb(p.validAt()))
        .param("known", TimeSupport.toDb(p.knownAt()))
        .param("view", p.modelViewJson())
        .param("aliases", p.aliasMapJson())
        .param("redaction", p.redactionReportJson())
        .param("truncation", p.truncationJson())
        .param("sha", p.contentSha256())
        .param("size", p.sizeChars())
        .param("command", commandId)
        .update();
  }

  private static final String PACKAGE_SELECT =
      """
      SELECT package_id, request_id, schema_version, retrieval_version, built_at, valid_at, known_at,
             model_view::text AS model_view, alias_map::text AS alias_map,
             redaction_report::text AS redaction_report, truncation::text AS truncation,
             content_sha256, size_chars
        FROM enrichment.context_package WHERE tenant_id = :tenant
      """;

  private static PackageRow pkg(ResultSet rs) throws SQLException {
    return new PackageRow(
        rs.getObject("package_id", UUID.class),
        rs.getObject("request_id", UUID.class),
        rs.getString("schema_version"),
        rs.getString("retrieval_version"),
        ts(rs, "built_at"),
        ts(rs, "valid_at"),
        ts(rs, "known_at"),
        rs.getString("model_view"),
        rs.getString("alias_map"),
        rs.getString("redaction_report"),
        rs.getString("truncation"),
        rs.getString("content_sha256"),
        rs.getInt("size_chars"));
  }

  public Optional<PackageRow> packageOfRequest(UUID requestId) {
    return jdbc.sql(PACKAGE_SELECT + " AND request_id = :id")
        .param("tenant", tenant())
        .param("id", requestId)
        .query((rs, i) -> pkg(rs))
        .optional();
  }

  public Optional<PackageRow> findPackage(UUID packageId) {
    return jdbc.sql(PACKAGE_SELECT + " AND package_id = :id")
        .param("tenant", tenant())
        .param("id", packageId)
        .query((rs, i) -> pkg(rs))
        .optional();
  }

  // ------------------------------------------------------------------ invocations and results

  public void insertInvocation(InvocationRow v, UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO enrichment.invocation
              (tenant_id, invocation_id, request_id, package_id, attempt, round, provider_id, catalogue_key,
               model_id, template_id, template_version, template_sha256, rendered_request_sha256, routing,
               parameters, lease_token, lease_expires_at, outbox_event_id, outbox_delivery,
               duplicate_call_risk, started_at, command_id)
            VALUES (:tenant, :id, :request, :package, :attempt, :round, :provider, :key, :model, :template,
                    :templateVersion, :templateSha, :renderedSha, CAST(:routing AS jsonb),
                    CAST(:parameters AS jsonb), :lease, :leaseUntil, :event, :delivery, :duplicate, :started,
                    :command)
            """)
        .param("tenant", tenant())
        .param("id", v.invocationId())
        .param("request", v.requestId())
        .param("package", v.packageId())
        .param("attempt", v.attempt())
        .param("round", v.round())
        .param("provider", v.providerId())
        .param("key", v.catalogueKey())
        .param("model", v.modelId())
        .param("template", v.templateId())
        .param("templateVersion", v.templateVersion())
        .param("templateSha", v.templateSha256())
        .param("renderedSha", v.renderedRequestSha256())
        .param("routing", v.routingJson())
        .param("parameters", v.parametersJson())
        .param("lease", v.leaseToken())
        .param("leaseUntil", TimeSupport.toDb(v.leaseExpiresAt()))
        .param("event", v.outboxEventId())
        .param("delivery", v.outboxDelivery())
        .param("duplicate", v.duplicateCallRisk())
        .param("started", TimeSupport.toDb(v.startedAt()))
        .param("command", commandId)
        .update();
  }

  private static final String INVOCATION_SELECT =
      """
      SELECT invocation_id, request_id, package_id, attempt, round, provider_id, catalogue_key, model_id,
             template_id, template_version, template_sha256, rendered_request_sha256,
             routing::text AS routing, parameters::text AS parameters, lease_token, lease_expires_at,
             outbox_event_id, outbox_delivery, duplicate_call_risk, started_at
        FROM enrichment.invocation WHERE tenant_id = :tenant
      """;

  private static InvocationRow invocation(ResultSet rs) throws SQLException {
    return new InvocationRow(
        rs.getObject("invocation_id", UUID.class),
        rs.getObject("request_id", UUID.class),
        rs.getObject("package_id", UUID.class),
        rs.getInt("attempt"),
        rs.getInt("round"),
        rs.getString("provider_id"),
        rs.getString("catalogue_key"),
        rs.getString("model_id"),
        rs.getString("template_id"),
        rs.getInt("template_version"),
        rs.getString("template_sha256"),
        rs.getString("rendered_request_sha256"),
        rs.getString("routing"),
        rs.getString("parameters"),
        rs.getObject("lease_token", UUID.class),
        ts(rs, "lease_expires_at"),
        rs.getObject("outbox_event_id", UUID.class),
        (Integer) rs.getObject("outbox_delivery"),
        rs.getBoolean("duplicate_call_risk"),
        ts(rs, "started_at"));
  }

  public List<InvocationRow> invocations(UUID requestId) {
    return jdbc.sql(INVOCATION_SELECT + " AND request_id = :id ORDER BY attempt")
        .param("tenant", tenant())
        .param("id", requestId)
        .query((rs, i) -> invocation(rs))
        .list();
  }

  public Optional<InvocationRow> findInvocation(UUID invocationId) {
    return jdbc.sql(INVOCATION_SELECT + " AND invocation_id = :id")
        .param("tenant", tenant())
        .param("id", invocationId)
        .query((rs, i) -> invocation(rs))
        .optional();
  }

  /** Inserts the result of an invocation; a second result for the same invocation is ignored. */
  public boolean insertResult(ResultRow r, UUID commandId) {
    return jdbc.sql(
                """
                INSERT INTO enrichment.invocation_result
                  (tenant_id, invocation_id, outcome, outcome_certainty, failure_code, finish_reason,
                   reported_model_version, provider_request_id, raw_output, raw_output_sha256, input_tokens,
                   output_tokens, usage_basis, cost_micro_usd, latency_ms, validation_report, completed_at,
                   command_id)
                VALUES (:tenant, :id, :outcome, :certainty, :failure, :finish, :version, :providerRequest,
                        :raw, :rawSha, :in, :out, :basis, :cost, :latency, CAST(:report AS jsonb), :at, :command)
                ON CONFLICT DO NOTHING
                """)
            .param("tenant", tenant())
            .param("id", r.invocationId())
            .param("outcome", r.outcome())
            .param("certainty", r.outcomeCertainty())
            .param("failure", r.failureCode())
            .param("finish", r.finishReason())
            .param("version", r.reportedModelVersion())
            .param("providerRequest", r.providerRequestId())
            .param("raw", r.rawOutput())
            .param("rawSha", r.rawOutputSha256())
            .param("in", r.inputTokens())
            .param("out", r.outputTokens())
            .param("basis", r.usageBasis())
            .param("cost", r.costMicroUsd())
            .param("latency", r.latencyMs())
            .param("report", r.validationReportJson())
            .param("at", TimeSupport.toDb(r.completedAt()))
            .param("command", commandId)
            .update()
        == 1;
  }

  public Optional<ResultRow> result(UUID invocationId) {
    return jdbc.sql(
            """
            SELECT invocation_id, outcome, outcome_certainty, failure_code, finish_reason,
                   reported_model_version, provider_request_id, raw_output, raw_output_sha256, input_tokens,
                   output_tokens, usage_basis, cost_micro_usd, latency_ms,
                   validation_report::text AS validation_report, completed_at
              FROM enrichment.invocation_result WHERE tenant_id = :tenant AND invocation_id = :id
            """)
        .param("tenant", tenant())
        .param("id", invocationId)
        .query(
            (rs, i) ->
                new ResultRow(
                    rs.getObject("invocation_id", UUID.class),
                    rs.getString("outcome"),
                    rs.getString("outcome_certainty"),
                    rs.getString("failure_code"),
                    rs.getString("finish_reason"),
                    rs.getString("reported_model_version"),
                    rs.getString("provider_request_id"),
                    rs.getString("raw_output"),
                    rs.getString("raw_output_sha256"),
                    rs.getInt("input_tokens"),
                    rs.getInt("output_tokens"),
                    rs.getString("usage_basis"),
                    rs.getLong("cost_micro_usd"),
                    (Long) rs.getObject("latency_ms"),
                    rs.getString("validation_report"),
                    ts(rs, "completed_at")))
        .optional();
  }

  // ------------------------------------------------------------------ enrichments

  public void insertEnrichment(EnrichmentRow e, UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO enrichment.enrichment
              (tenant_id, enrichment_id, invocation_id, request_id, package_id, subject_kind, subject_id,
               subject_version, capability, content, statements_total, statements_valid, claims_valid,
               hypotheses_valid, statements_rejected, created_at, command_id)
            VALUES (:tenant, :id, :invocation, :request, :package, :kind, :subject, :version, :capability,
                    CAST(:content AS jsonb), :total, :valid, :claims, :hypotheses, :rejected, :at, :command)
            """)
        .param("tenant", tenant())
        .param("id", e.enrichmentId())
        .param("invocation", e.invocationId())
        .param("request", e.requestId())
        .param("package", e.packageId())
        .param("kind", e.subjectKind())
        .param("subject", e.subjectId())
        .param("version", e.subjectVersion())
        .param("capability", e.capability())
        .param("content", e.contentJson())
        .param("total", e.statementsTotal())
        .param("valid", e.statementsValid())
        .param("claims", e.claimsValid())
        .param("hypotheses", e.hypothesesValid())
        .param("rejected", e.statementsRejected())
        .param("at", TimeSupport.toDb(e.createdAt()))
        .param("command", commandId)
        .update();
  }

  private static final String ENRICHMENT_SELECT =
      """
      SELECT enrichment_id, invocation_id, request_id, package_id, subject_kind, subject_id, subject_version,
             capability, content::text AS content, statements_total, statements_valid, claims_valid,
             hypotheses_valid, statements_rejected, created_at
        FROM enrichment.enrichment WHERE tenant_id = :tenant
      """;

  private static EnrichmentRow enrichment(ResultSet rs) throws SQLException {
    return new EnrichmentRow(
        rs.getObject("enrichment_id", UUID.class),
        rs.getObject("invocation_id", UUID.class),
        rs.getObject("request_id", UUID.class),
        rs.getObject("package_id", UUID.class),
        rs.getString("subject_kind"),
        rs.getObject("subject_id", UUID.class),
        rs.getInt("subject_version"),
        rs.getString("capability"),
        rs.getString("content"),
        rs.getInt("statements_total"),
        rs.getInt("statements_valid"),
        rs.getInt("claims_valid"),
        rs.getInt("hypotheses_valid"),
        rs.getInt("statements_rejected"),
        ts(rs, "created_at"));
  }

  public Optional<EnrichmentRow> findEnrichment(UUID enrichmentId) {
    return jdbc.sql(ENRICHMENT_SELECT + " AND enrichment_id = :id")
        .param("tenant", tenant())
        .param("id", enrichmentId)
        .query((rs, i) -> enrichment(rs))
        .optional();
  }

  public Optional<EnrichmentRow> enrichmentOfRequest(UUID requestId) {
    return jdbc.sql(ENRICHMENT_SELECT + " AND request_id = :id ORDER BY created_at DESC LIMIT 1")
        .param("tenant", tenant())
        .param("id", requestId)
        .query((rs, i) -> enrichment(rs))
        .optional();
  }

  /** All enrichments of the tenant (the invariant re-validation and the evaluation harness). */
  public List<EnrichmentRow> allEnrichments(int limit) {
    return jdbc.sql(ENRICHMENT_SELECT + " ORDER BY created_at, enrichment_id LIMIT :limit")
        .param("tenant", tenant())
        .param("limit", limit)
        .query((rs, i) -> enrichment(rs))
        .list();
  }

  // ------------------------------------------------------------------ feedback

  public void insertFeedback(FeedbackRow f, UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO enrichment.feedback
              (tenant_id, feedback_id, enrichment_id, statement_id, rating, correction_text, rater_id,
               rated_at, blind_session_id, command_id)
            VALUES (:tenant, :id, :enrichment, :statement, :rating, :correction, :rater, :at, :session,
                    :command)
            """)
        .param("tenant", tenant())
        .param("id", f.feedbackId())
        .param("enrichment", f.enrichmentId())
        .param("statement", f.statementId())
        .param("rating", f.rating())
        .param("correction", f.correctionText())
        .param("rater", f.raterId())
        .param("at", TimeSupport.toDb(f.ratedAt()))
        .param("session", f.blindSessionId())
        .param("command", commandId)
        .update();
  }

  public List<FeedbackRow> feedbackOf(UUID enrichmentId) {
    return jdbc.sql(
            """
            SELECT feedback_id, enrichment_id, statement_id, rating, correction_text, rater_id, rated_at,
                   blind_session_id
              FROM enrichment.feedback WHERE tenant_id = :tenant AND enrichment_id = :id
             ORDER BY rated_at, feedback_id
            """)
        .param("tenant", tenant())
        .param("id", enrichmentId)
        .query(
            (rs, i) ->
                new FeedbackRow(
                    rs.getObject("feedback_id", UUID.class),
                    rs.getObject("enrichment_id", UUID.class),
                    rs.getString("statement_id"),
                    rs.getString("rating"),
                    rs.getString("correction_text"),
                    rs.getObject("rater_id", UUID.class),
                    ts(rs, "rated_at"),
                    rs.getObject("blind_session_id", UUID.class)))
        .list();
  }

  /** The organisation's AI recommendations, newest first, with model identity and review count. */
  public java.util.List<RecentRow> recent(int limit) {
    return jdbc.sql(
            """
            SELECT e.enrichment_id, e.subject_kind, e.subject_id, e.capability, i.provider_id, i.model_id,
                   i.template_id, i.template_version, e.statements_total, e.statements_valid,
                   e.statements_rejected, e.created_at,
                   (SELECT count(*) FROM enrichment.feedback f
                     WHERE f.tenant_id = e.tenant_id AND f.enrichment_id = e.enrichment_id) AS feedback_count
              FROM enrichment.enrichment e
              JOIN enrichment.invocation i ON i.tenant_id = e.tenant_id AND i.invocation_id = e.invocation_id
             WHERE e.tenant_id = :tenant
             ORDER BY e.created_at DESC, e.enrichment_id LIMIT :limit
            """)
        .param("tenant", com.continuum.platform.tenancy.TenantContext.require())
        .param("limit", limit)
        .query(
            (rs, n) ->
                new RecentRow(
                    rs.getObject("enrichment_id", UUID.class),
                    rs.getString("subject_kind"),
                    rs.getObject("subject_id", UUID.class),
                    rs.getString("capability"),
                    rs.getString("provider_id"),
                    rs.getString("model_id"),
                    rs.getString("template_id"),
                    rs.getInt("template_version"),
                    rs.getInt("statements_total"),
                    rs.getInt("statements_valid"),
                    rs.getInt("statements_rejected"),
                    rs.getInt("feedback_count"),
                    rs.getTimestamp("created_at").toInstant()))
        .list();
  }
}
