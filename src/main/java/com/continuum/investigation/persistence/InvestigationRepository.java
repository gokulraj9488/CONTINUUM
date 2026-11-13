package com.continuum.investigation.persistence;

import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.time.TimeSupport;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Explicit SQL for the investigation schema. Every statement runs inside a tenant transaction. All
 * tables are insert-only: current state is the latest row, and a historical view is the latest row
 * recorded at or before the requested instant.
 */
@Repository
public class InvestigationRepository {

  public record InvestigationRow(
      UUID investigationId, String title, String priority, UUID createdBy, Instant createdAt) {}

  public record VersionRow(
      int version,
      UUID ownerId,
      List<UUID> scopeEntityIds,
      String hypothesis,
      UUID recordedBy,
      Instant recordedAt) {}

  public record StateRow(
      long seq,
      String state,
      String outcomeKind,
      String reason,
      UUID actorId,
      Instant recordedAt) {}

  public record EventRow(
      long seq, String kind, UUID actorId, Instant recordedAt, String payloadJson) {}

  public record ActionRow(
      UUID actionId,
      UUID investigationId,
      String description,
      UUID assigneeId,
      String acceptanceCriteria,
      Instant dueAt,
      String impactClass,
      UUID requestedBy,
      Instant createdAt) {}

  public record ActionStateRow(
      long seq, UUID actionId, String state, String reason, UUID actorId, Instant recordedAt) {}

  public record ClaimRow(
      UUID claimId,
      UUID actionId,
      UUID claimantId,
      String statement,
      List<UUID> evidenceIds,
      Instant claimedAt) {}

  public record RequestRow(
      UUID requestId,
      UUID investigationId,
      String subjectKind,
      UUID subjectId,
      UUID requestedBy,
      Instant requestedAt,
      String packageJson,
      String packageHashHex) {}

  public record ApprovalRow(
      UUID approvalId,
      UUID requestId,
      UUID approverId,
      String decision,
      String justification,
      String packageHashSeenHex,
      Instant decidedAt) {}

  public record RequirementRow(
      UUID requirementId,
      UUID investigationId,
      UUID actionId,
      String predicateJson,
      String method,
      String independenceRule,
      String timingJson,
      String retryPolicyJson,
      boolean required,
      UUID createdBy,
      Instant createdAt) {}

  public record ResultRow(
      UUID resultId,
      UUID requirementId,
      int attemptNo,
      Instant attemptedAt,
      String methodUsed,
      String source,
      UUID actorId,
      String result,
      String evidenceJson,
      String failureReason) {}

  public record OutcomeRow(
      UUID outcomeId,
      UUID investigationId,
      String kind,
      UUID recordedBy,
      Instant recordedAt,
      String summary,
      UUID approvalId,
      Instant expiryAt,
      UUID referenceId) {}

  public record NotificationRow(
      long seq,
      UUID recipientId,
      String kind,
      UUID investigationId,
      UUID subjectId,
      String detailJson,
      Instant createdAt) {}

  private final JdbcClient jdbc;

  public InvestigationRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  private static UUID tenant() {
    return TenantContext.require();
  }

  private static String pgArray(List<UUID> ids) {
    StringBuilder b = new StringBuilder("{");
    for (int i = 0; i < ids.size(); i++) {
      if (i > 0) {
        b.append(',');
      }
      b.append(ids.get(i));
    }
    return b.append('}').toString();
  }

  private static List<UUID> uuids(ResultSet rs, String column) throws SQLException {
    java.sql.Array a = rs.getArray(column);
    if (a == null) {
      return List.of();
    }
    Object[] raw = (Object[]) a.getArray();
    List<UUID> out = new ArrayList<>();
    for (Object o : raw) {
      out.add(o instanceof UUID u ? u : UUID.fromString(o.toString()));
    }
    return out;
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    java.sql.Timestamp t = rs.getTimestamp(column);
    return t == null ? null : t.toInstant();
  }

  private static UUID uuid(ResultSet rs, String column) throws SQLException {
    Object o = rs.getObject(column);
    return o == null ? null : (o instanceof UUID u ? u : UUID.fromString(o.toString()));
  }

  private static String hex(byte[] bytes) {
    return java.util.HexFormat.of().formatHex(bytes);
  }

  // --------------------------------------------------------------- investigations

  public void insertInvestigation(
      UUID id, String title, String priority, UUID by, Instant now, UUID cmd) {
    jdbc.sql(
            """
            INSERT INTO investigation.investigation
              (tenant_id, investigation_id, title, priority, created_by, created_at, command_id)
            VALUES (:tenant, :id, :title, :priority, :by, :now, :cmd)
            """)
        .param("tenant", tenant())
        .param("id", id)
        .param("title", title)
        .param("priority", priority)
        .param("by", by)
        .param("now", TimeSupport.toDb(now))
        .param("cmd", cmd)
        .update();
  }

  private static InvestigationRow investigation(ResultSet rs) throws SQLException {
    return new InvestigationRow(
        uuid(rs, "investigation_id"),
        rs.getString("title"),
        rs.getString("priority"),
        uuid(rs, "created_by"),
        instant(rs, "created_at"));
  }

  public Optional<InvestigationRow> findInvestigation(UUID id) {
    return jdbc.sql(
            "SELECT * FROM investigation.investigation WHERE tenant_id = :tenant AND investigation_id = :id")
        .param("tenant", tenant())
        .param("id", id)
        .query((rs, i) -> investigation(rs))
        .optional();
  }

  /** Investigations whose latest state is {@code state} (all when null), newest first. */
  public List<InvestigationRow> listInvestigations(String state, int limit) {
    return jdbc.sql(
            """
            SELECT i.* FROM investigation.investigation i
            JOIN LATERAL (SELECT s.state FROM investigation.investigation_state s
                           WHERE s.tenant_id = i.tenant_id AND s.investigation_id = i.investigation_id
                           ORDER BY s.seq DESC LIMIT 1) st ON true
            WHERE i.tenant_id = :tenant AND (CAST(:state AS text) IS NULL OR st.state = CAST(:state AS text))
            ORDER BY i.created_at DESC, i.investigation_id LIMIT :limit
            """)
        .param("tenant", tenant())
        .param("state", state)
        .param("limit", limit)
        .query((rs, i) -> investigation(rs))
        .list();
  }

  public void insertVersion(
      UUID id,
      int version,
      UUID owner,
      List<UUID> scope,
      String hypothesis,
      UUID by,
      Instant now,
      UUID cmd) {
    jdbc.sql(
            """
            INSERT INTO investigation.investigation_version
              (tenant_id, investigation_id, version, owner_id, scope_entity_ids, hypothesis, recorded_by,
               recorded_at, command_id)
            VALUES (:tenant, :id, :version, :owner, CAST(:scope AS uuid[]), :hyp, :by, :now, :cmd)
            """)
        .param("tenant", tenant())
        .param("id", id)
        .param("version", version)
        .param("owner", owner)
        .param("scope", pgArray(scope))
        .param("hyp", hypothesis)
        .param("by", by)
        .param("now", TimeSupport.toDb(now))
        .param("cmd", cmd)
        .update();
  }

  private static VersionRow version(ResultSet rs) throws SQLException {
    return new VersionRow(
        rs.getInt("version"),
        uuid(rs, "owner_id"),
        uuids(rs, "scope_entity_ids"),
        rs.getString("hypothesis"),
        uuid(rs, "recorded_by"),
        instant(rs, "recorded_at"));
  }

  public Optional<VersionRow> latestVersion(UUID id) {
    return versionAsOf(id, null);
  }

  /** The latest version recorded at or before {@code asOf} (the latest overall when null). */
  public Optional<VersionRow> versionAsOf(UUID id, Instant asOf) {
    return jdbc.sql(
            """
            SELECT * FROM investigation.investigation_version
            WHERE tenant_id = :tenant AND investigation_id = :id
              AND (CAST(:asOf AS timestamptz) IS NULL OR recorded_at <= CAST(:asOf AS timestamptz))
            ORDER BY version DESC LIMIT 1
            """)
        .param("tenant", tenant())
        .param("id", id)
        .param("asOf", TimeSupport.toDb(asOf))
        .query((rs, i) -> version(rs))
        .optional();
  }

  public List<VersionRow> versions(UUID id) {
    return jdbc.sql(
            "SELECT * FROM investigation.investigation_version WHERE tenant_id = :tenant"
                + " AND investigation_id = :id ORDER BY version")
        .param("tenant", tenant())
        .param("id", id)
        .query((rs, i) -> version(rs))
        .list();
  }

  public void linkFinding(UUID investigationId, UUID findingId, UUID by, Instant now, UUID cmd) {
    jdbc.sql(
            """
            INSERT INTO investigation.investigation_finding
              (tenant_id, investigation_id, finding_id, linked_by, linked_at, command_id)
            VALUES (:tenant, :inv, :finding, :by, :now, :cmd)
            """)
        .param("tenant", tenant())
        .param("inv", investigationId)
        .param("finding", findingId)
        .param("by", by)
        .param("now", TimeSupport.toDb(now))
        .param("cmd", cmd)
        .update();
  }

  public Optional<UUID> investigationOfFinding(UUID findingId) {
    return jdbc.sql(
            "SELECT investigation_id FROM investigation.investigation_finding"
                + " WHERE tenant_id = :tenant AND finding_id = :finding")
        .param("tenant", tenant())
        .param("finding", findingId)
        .query((rs, i) -> uuid(rs, "investigation_id"))
        .optional();
  }

  public List<UUID> findingsOf(UUID investigationId) {
    return jdbc.sql(
            "SELECT finding_id FROM investigation.investigation_finding"
                + " WHERE tenant_id = :tenant AND investigation_id = :inv ORDER BY linked_at, finding_id")
        .param("tenant", tenant())
        .param("inv", investigationId)
        .query((rs, i) -> uuid(rs, "finding_id"))
        .list();
  }

  // --------------------------------------------------------------- state and timeline

  public void insertState(
      UUID investigationId,
      String state,
      String outcomeKind,
      String reason,
      UUID actor,
      Instant now,
      UUID cmd) {
    jdbc.sql(
            """
            INSERT INTO investigation.investigation_state
              (tenant_id, investigation_id, state, outcome_kind, reason, actor_id, recorded_at, command_id)
            VALUES (:tenant, :inv, :state, :outcome, :reason, :actor, :now, :cmd)
            """)
        .param("tenant", tenant())
        .param("inv", investigationId)
        .param("state", state)
        .param("outcome", outcomeKind)
        .param("reason", reason)
        .param("actor", actor)
        .param("now", TimeSupport.toDb(now))
        .param("cmd", cmd)
        .update();
  }

  private static StateRow state(ResultSet rs) throws SQLException {
    return new StateRow(
        rs.getLong("seq"),
        rs.getString("state"),
        rs.getString("outcome_kind"),
        rs.getString("reason"),
        uuid(rs, "actor_id"),
        instant(rs, "recorded_at"));
  }

  public Optional<StateRow> latestState(UUID investigationId) {
    return stateAsOf(investigationId, null);
  }

  public Optional<StateRow> stateAsOf(UUID investigationId, Instant asOf) {
    return jdbc.sql(
            """
            SELECT * FROM investigation.investigation_state
            WHERE tenant_id = :tenant AND investigation_id = :inv
              AND (CAST(:asOf AS timestamptz) IS NULL OR recorded_at <= CAST(:asOf AS timestamptz))
            ORDER BY seq DESC LIMIT 1
            """)
        .param("tenant", tenant())
        .param("inv", investigationId)
        .param("asOf", TimeSupport.toDb(asOf))
        .query((rs, i) -> state(rs))
        .optional();
  }

  public List<StateRow> states(UUID investigationId) {
    return jdbc.sql(
            "SELECT * FROM investigation.investigation_state WHERE tenant_id = :tenant"
                + " AND investigation_id = :inv ORDER BY seq")
        .param("tenant", tenant())
        .param("inv", investigationId)
        .query((rs, i) -> state(rs))
        .list();
  }

  /** When the investigation was last reopened (an OPEN state after a CLOSED one), if ever. */
  public Optional<Instant> lastReopenedAt(UUID investigationId) {
    return jdbc.sql(
            """
            SELECT s.recorded_at FROM investigation.investigation_state s
            WHERE s.tenant_id = :tenant AND s.investigation_id = :inv AND s.state = 'OPEN'
              AND EXISTS (SELECT 1 FROM investigation.investigation_state p
                           WHERE p.tenant_id = s.tenant_id AND p.investigation_id = s.investigation_id
                             AND p.seq < s.seq AND p.state = 'CLOSED')
            ORDER BY s.seq DESC LIMIT 1
            """)
        .param("tenant", tenant())
        .param("inv", investigationId)
        .query((rs, i) -> instant(rs, "recorded_at"))
        .optional();
  }

  public void insertEvent(
      UUID investigationId, String kind, UUID actor, Instant now, String payloadJson, UUID cmd) {
    jdbc.sql(
            """
            INSERT INTO investigation.investigation_event
              (tenant_id, investigation_id, kind, actor_id, recorded_at, payload, command_id)
            VALUES (:tenant, :inv, :kind, :actor, :now, CAST(:payload AS jsonb), :cmd)
            """)
        .param("tenant", tenant())
        .param("inv", investigationId)
        .param("kind", kind)
        .param("actor", actor)
        .param("now", TimeSupport.toDb(now))
        .param("payload", payloadJson)
        .param("cmd", cmd)
        .update();
  }

  public List<EventRow> events(UUID investigationId, Instant asOf) {
    return jdbc.sql(
            """
            SELECT seq, kind, actor_id, recorded_at, payload::text AS payload
            FROM investigation.investigation_event
            WHERE tenant_id = :tenant AND investigation_id = :inv
              AND (CAST(:asOf AS timestamptz) IS NULL OR recorded_at <= CAST(:asOf AS timestamptz))
            ORDER BY seq
            """)
        .param("tenant", tenant())
        .param("inv", investigationId)
        .param("asOf", TimeSupport.toDb(asOf))
        .query(
            (rs, i) ->
                new EventRow(
                    rs.getLong("seq"),
                    rs.getString("kind"),
                    uuid(rs, "actor_id"),
                    instant(rs, "recorded_at"),
                    rs.getString("payload")))
        .list();
  }

  // --------------------------------------------------------------- actions and claims

  public void insertAction(ActionRow a, UUID cmd) {
    jdbc.sql(
            """
            INSERT INTO investigation.action
              (tenant_id, action_id, investigation_id, description, assignee_id, acceptance_criteria, due_at,
               impact_class, requested_by, created_at, command_id)
            VALUES (:tenant, :id, :inv, :desc, :assignee, :criteria, :due, :impact, :by, :now, :cmd)
            """)
        .param("tenant", tenant())
        .param("id", a.actionId())
        .param("inv", a.investigationId())
        .param("desc", a.description())
        .param("assignee", a.assigneeId())
        .param("criteria", a.acceptanceCriteria())
        .param("due", TimeSupport.toDb(a.dueAt()))
        .param("impact", a.impactClass())
        .param("by", a.requestedBy())
        .param("now", TimeSupport.toDb(a.createdAt()))
        .param("cmd", cmd)
        .update();
  }

  private static ActionRow action(ResultSet rs) throws SQLException {
    return new ActionRow(
        uuid(rs, "action_id"),
        uuid(rs, "investigation_id"),
        rs.getString("description"),
        uuid(rs, "assignee_id"),
        rs.getString("acceptance_criteria"),
        instant(rs, "due_at"),
        rs.getString("impact_class"),
        uuid(rs, "requested_by"),
        instant(rs, "created_at"));
  }

  public Optional<ActionRow> findAction(UUID actionId) {
    return jdbc.sql(
            "SELECT * FROM investigation.action WHERE tenant_id = :tenant AND action_id = :id")
        .param("tenant", tenant())
        .param("id", actionId)
        .query((rs, i) -> action(rs))
        .optional();
  }

  /** Actions created at or before {@code asOf} (all when null). */
  public List<ActionRow> actionsOf(UUID investigationId, Instant asOf) {
    return jdbc.sql(
            """
            SELECT * FROM investigation.action
            WHERE tenant_id = :tenant AND investigation_id = :inv
              AND (CAST(:asOf AS timestamptz) IS NULL OR created_at <= CAST(:asOf AS timestamptz))
            ORDER BY created_at, action_id
            """)
        .param("tenant", tenant())
        .param("inv", investigationId)
        .param("asOf", TimeSupport.toDb(asOf))
        .query((rs, i) -> action(rs))
        .list();
  }

  public void insertActionState(
      UUID actionId, String state, String reason, UUID actor, Instant now, UUID cmd) {
    jdbc.sql(
            """
            INSERT INTO investigation.action_state
              (tenant_id, action_id, state, reason, actor_id, recorded_at, command_id)
            VALUES (:tenant, :action, :state, :reason, :actor, :now, :cmd)
            """)
        .param("tenant", tenant())
        .param("action", actionId)
        .param("state", state)
        .param("reason", reason)
        .param("actor", actor)
        .param("now", TimeSupport.toDb(now))
        .param("cmd", cmd)
        .update();
  }

  private static ActionStateRow actionState(ResultSet rs) throws SQLException {
    return new ActionStateRow(
        rs.getLong("seq"),
        uuid(rs, "action_id"),
        rs.getString("state"),
        rs.getString("reason"),
        uuid(rs, "actor_id"),
        instant(rs, "recorded_at"));
  }

  public Optional<ActionStateRow> actionStateAsOf(UUID actionId, Instant asOf) {
    return jdbc.sql(
            """
            SELECT * FROM investigation.action_state
            WHERE tenant_id = :tenant AND action_id = :action
              AND (CAST(:asOf AS timestamptz) IS NULL OR recorded_at <= CAST(:asOf AS timestamptz))
            ORDER BY seq DESC LIMIT 1
            """)
        .param("tenant", tenant())
        .param("action", actionId)
        .param("asOf", TimeSupport.toDb(asOf))
        .query((rs, i) -> actionState(rs))
        .optional();
  }

  public List<ActionStateRow> actionStates(UUID actionId) {
    return jdbc.sql(
            "SELECT * FROM investigation.action_state WHERE tenant_id = :tenant"
                + " AND action_id = :action ORDER BY seq")
        .param("tenant", tenant())
        .param("action", actionId)
        .query((rs, i) -> actionState(rs))
        .list();
  }

  public void insertClaim(ClaimRow c, UUID cmd) {
    jdbc.sql(
            """
            INSERT INTO investigation.claim
              (tenant_id, claim_id, action_id, claimant_id, statement, evidence_ids, claimed_at, command_id)
            VALUES (:tenant, :id, :action, :claimant, :statement, CAST(:evidence AS uuid[]), :now, :cmd)
            """)
        .param("tenant", tenant())
        .param("id", c.claimId())
        .param("action", c.actionId())
        .param("claimant", c.claimantId())
        .param("statement", c.statement())
        .param("evidence", pgArray(c.evidenceIds()))
        .param("now", TimeSupport.toDb(c.claimedAt()))
        .param("cmd", cmd)
        .update();
  }

  public List<ClaimRow> claimsOf(UUID actionId) {
    return jdbc.sql(
            "SELECT * FROM investigation.claim WHERE tenant_id = :tenant AND action_id = :action"
                + " ORDER BY claimed_at, claim_id")
        .param("tenant", tenant())
        .param("action", actionId)
        .query(
            (rs, i) ->
                new ClaimRow(
                    uuid(rs, "claim_id"),
                    uuid(rs, "action_id"),
                    uuid(rs, "claimant_id"),
                    rs.getString("statement"),
                    uuids(rs, "evidence_ids"),
                    instant(rs, "claimed_at")))
        .list();
  }

  // --------------------------------------------------------------- approvals

  public void insertRequest(RequestRow r, byte[] hash, UUID cmd) {
    jdbc.sql(
            """
            INSERT INTO investigation.approval_request
              (tenant_id, request_id, investigation_id, subject_kind, subject_id, requested_by, requested_at,
               package, package_hash, command_id)
            VALUES (:tenant, :id, :inv, :kind, :subject, :by, :now, CAST(:package AS jsonb), :hash, :cmd)
            """)
        .param("tenant", tenant())
        .param("id", r.requestId())
        .param("inv", r.investigationId())
        .param("kind", r.subjectKind())
        .param("subject", r.subjectId())
        .param("by", r.requestedBy())
        .param("now", TimeSupport.toDb(r.requestedAt()))
        .param("package", r.packageJson())
        .param("hash", hash)
        .param("cmd", cmd)
        .update();
  }

  private static RequestRow request(ResultSet rs) throws SQLException {
    return new RequestRow(
        uuid(rs, "request_id"),
        uuid(rs, "investigation_id"),
        rs.getString("subject_kind"),
        uuid(rs, "subject_id"),
        uuid(rs, "requested_by"),
        instant(rs, "requested_at"),
        rs.getString("package"),
        hex(rs.getBytes("package_hash")));
  }

  public Optional<RequestRow> findRequest(UUID requestId) {
    return jdbc.sql(
            """
            SELECT request_id, investigation_id, subject_kind, subject_id, requested_by, requested_at,
                   package::text AS package, package_hash
            FROM investigation.approval_request WHERE tenant_id = :tenant AND request_id = :id
            """)
        .param("tenant", tenant())
        .param("id", requestId)
        .query((rs, i) -> request(rs))
        .optional();
  }

  public List<RequestRow> requestsOf(UUID investigationId) {
    return jdbc.sql(
            """
            SELECT request_id, investigation_id, subject_kind, subject_id, requested_by, requested_at,
                   package::text AS package, package_hash
            FROM investigation.approval_request WHERE tenant_id = :tenant AND investigation_id = :inv
            ORDER BY requested_at, request_id
            """)
        .param("tenant", tenant())
        .param("inv", investigationId)
        .query((rs, i) -> request(rs))
        .list();
  }

  public void insertApproval(ApprovalRow a, byte[] hashSeen, UUID cmd) {
    jdbc.sql(
            """
            INSERT INTO investigation.approval
              (tenant_id, approval_id, request_id, approver_id, decision, justification, package_hash_seen,
               decided_at, command_id)
            VALUES (:tenant, :id, :request, :approver, :decision, :justification, :hash, :now, :cmd)
            """)
        .param("tenant", tenant())
        .param("id", a.approvalId())
        .param("request", a.requestId())
        .param("approver", a.approverId())
        .param("decision", a.decision())
        .param("justification", a.justification())
        .param("hash", hashSeen)
        .param("now", TimeSupport.toDb(a.decidedAt()))
        .param("cmd", cmd)
        .update();
  }

  private static ApprovalRow approval(ResultSet rs) throws SQLException {
    return new ApprovalRow(
        uuid(rs, "approval_id"),
        uuid(rs, "request_id"),
        uuid(rs, "approver_id"),
        rs.getString("decision"),
        rs.getString("justification"),
        hex(rs.getBytes("package_hash_seen")),
        instant(rs, "decided_at"));
  }

  public Optional<ApprovalRow> approvalOfRequest(UUID requestId) {
    return jdbc.sql(
            "SELECT * FROM investigation.approval WHERE tenant_id = :tenant AND request_id = :id")
        .param("tenant", tenant())
        .param("id", requestId)
        .query((rs, i) -> approval(rs))
        .optional();
  }

  public Optional<ApprovalRow> findApproval(UUID approvalId) {
    return jdbc.sql(
            "SELECT * FROM investigation.approval WHERE tenant_id = :tenant AND approval_id = :id")
        .param("tenant", tenant())
        .param("id", approvalId)
        .query((rs, i) -> approval(rs))
        .optional();
  }

  // --------------------------------------------------------------- verification

  public void insertRequirement(RequirementRow r, UUID cmd) {
    jdbc.sql(
            """
            INSERT INTO investigation.verification_requirement
              (tenant_id, requirement_id, investigation_id, action_id, predicate, method, independence_rule,
               timing, retry_policy, required, created_by, created_at, command_id)
            VALUES (:tenant, :id, :inv, :action, CAST(:predicate AS jsonb), :method, :rule,
                    CAST(:timing AS jsonb), CAST(:retry AS jsonb), :required, :by, :now, :cmd)
            """)
        .param("tenant", tenant())
        .param("id", r.requirementId())
        .param("inv", r.investigationId())
        .param("action", r.actionId())
        .param("predicate", r.predicateJson())
        .param("method", r.method())
        .param("rule", r.independenceRule())
        .param("timing", r.timingJson())
        .param("retry", r.retryPolicyJson())
        .param("required", r.required())
        .param("by", r.createdBy())
        .param("now", TimeSupport.toDb(r.createdAt()))
        .param("cmd", cmd)
        .update();
  }

  private static RequirementRow requirement(ResultSet rs) throws SQLException {
    return new RequirementRow(
        uuid(rs, "requirement_id"),
        uuid(rs, "investigation_id"),
        uuid(rs, "action_id"),
        rs.getString("predicate"),
        rs.getString("method"),
        rs.getString("independence_rule"),
        rs.getString("timing"),
        rs.getString("retry_policy"),
        rs.getBoolean("required"),
        uuid(rs, "created_by"),
        instant(rs, "created_at"));
  }

  private static final String REQUIREMENT_COLUMNS =
      "requirement_id, investigation_id, action_id, predicate::text AS predicate, method,"
          + " independence_rule, timing::text AS timing, retry_policy::text AS retry_policy, required,"
          + " created_by, created_at";

  public Optional<RequirementRow> findRequirement(UUID requirementId) {
    return jdbc.sql(
            "SELECT "
                + REQUIREMENT_COLUMNS
                + " FROM investigation.verification_requirement"
                + " WHERE tenant_id = :tenant AND requirement_id = :id")
        .param("tenant", tenant())
        .param("id", requirementId)
        .query((rs, i) -> requirement(rs))
        .optional();
  }

  public List<RequirementRow> requirementsOf(UUID investigationId, Instant asOf) {
    return jdbc.sql(
            "SELECT "
                + REQUIREMENT_COLUMNS
                + " FROM investigation.verification_requirement"
                + " WHERE tenant_id = :tenant AND investigation_id = :inv"
                + " AND (CAST(:asOf AS timestamptz) IS NULL OR created_at <= CAST(:asOf AS timestamptz))"
                + " ORDER BY created_at, requirement_id")
        .param("tenant", tenant())
        .param("inv", investigationId)
        .param("asOf", TimeSupport.toDb(asOf))
        .query((rs, i) -> requirement(rs))
        .list();
  }

  public List<RequirementRow> requirementsOfAction(UUID actionId) {
    return jdbc.sql(
            "SELECT "
                + REQUIREMENT_COLUMNS
                + " FROM investigation.verification_requirement"
                + " WHERE tenant_id = :tenant AND action_id = :action ORDER BY created_at, requirement_id")
        .param("tenant", tenant())
        .param("action", actionId)
        .query((rs, i) -> requirement(rs))
        .list();
  }

  public int nextAttempt(UUID requirementId) {
    return jdbc.sql(
            "SELECT COALESCE(max(attempt_no), 0) + 1 FROM investigation.verification_result"
                + " WHERE tenant_id = :tenant AND requirement_id = :id")
        .param("tenant", tenant())
        .param("id", requirementId)
        .query(Integer.class)
        .single();
  }

  public void insertResult(ResultRow r, UUID cmd) {
    jdbc.sql(
            """
            INSERT INTO investigation.verification_result
              (tenant_id, result_id, requirement_id, attempt_no, attempted_at, method_used, source, actor_id,
               result, evidence, failure_reason, command_id)
            VALUES (:tenant, :id, :req, :attempt, :now, :method, :source, :actor, :result,
                    CAST(:evidence AS jsonb), :reason, :cmd)
            """)
        .param("tenant", tenant())
        .param("id", r.resultId())
        .param("req", r.requirementId())
        .param("attempt", r.attemptNo())
        .param("now", TimeSupport.toDb(r.attemptedAt()))
        .param("method", r.methodUsed())
        .param("source", r.source())
        .param("actor", r.actorId())
        .param("result", r.result())
        .param("evidence", r.evidenceJson())
        .param("reason", r.failureReason())
        .param("cmd", cmd)
        .update();
  }

  private static ResultRow result(ResultSet rs) throws SQLException {
    return new ResultRow(
        uuid(rs, "result_id"),
        uuid(rs, "requirement_id"),
        rs.getInt("attempt_no"),
        instant(rs, "attempted_at"),
        rs.getString("method_used"),
        rs.getString("source"),
        uuid(rs, "actor_id"),
        rs.getString("result"),
        rs.getString("evidence"),
        rs.getString("failure_reason"));
  }

  private static final String RESULT_COLUMNS =
      "result_id, requirement_id, attempt_no, attempted_at, method_used, source, actor_id, result,"
          + " evidence::text AS evidence, failure_reason";

  public List<ResultRow> resultsOf(UUID requirementId, Instant asOf) {
    return jdbc.sql(
            "SELECT "
                + RESULT_COLUMNS
                + " FROM investigation.verification_result"
                + " WHERE tenant_id = :tenant AND requirement_id = :id"
                + " AND (CAST(:asOf AS timestamptz) IS NULL OR attempted_at <= CAST(:asOf AS timestamptz))"
                + " ORDER BY attempt_no")
        .param("tenant", tenant())
        .param("id", requirementId)
        .param("asOf", TimeSupport.toDb(asOf))
        .query((rs, i) -> result(rs))
        .list();
  }

  public Optional<ResultRow> latestResult(UUID requirementId) {
    return jdbc.sql(
            "SELECT "
                + RESULT_COLUMNS
                + " FROM investigation.verification_result"
                + " WHERE tenant_id = :tenant AND requirement_id = :id ORDER BY attempt_no DESC LIMIT 1")
        .param("tenant", tenant())
        .param("id", requirementId)
        .query((rs, i) -> result(rs))
        .optional();
  }

  // --------------------------------------------------------------- outcomes and notifications

  public void insertOutcome(OutcomeRow o, UUID cmd) {
    jdbc.sql(
            """
            INSERT INTO investigation.outcome
              (tenant_id, outcome_id, investigation_id, kind, recorded_by, recorded_at, summary, approval_id,
               expiry_at, reference_id, command_id)
            VALUES (:tenant, :id, :inv, :kind, :by, :now, :summary, :approval, :expiry, :ref, :cmd)
            """)
        .param("tenant", tenant())
        .param("id", o.outcomeId())
        .param("inv", o.investigationId())
        .param("kind", o.kind())
        .param("by", o.recordedBy())
        .param("now", TimeSupport.toDb(o.recordedAt()))
        .param("summary", o.summary())
        .param("approval", o.approvalId())
        .param("expiry", TimeSupport.toDb(o.expiryAt()))
        .param("ref", o.referenceId())
        .param("cmd", cmd)
        .update();
  }

  public List<OutcomeRow> outcomesOf(UUID investigationId, Instant asOf) {
    return jdbc.sql(
            """
            SELECT * FROM investigation.outcome
            WHERE tenant_id = :tenant AND investigation_id = :inv
              AND (CAST(:asOf AS timestamptz) IS NULL OR recorded_at <= CAST(:asOf AS timestamptz))
            ORDER BY recorded_at, outcome_id
            """)
        .param("tenant", tenant())
        .param("inv", investigationId)
        .param("asOf", TimeSupport.toDb(asOf))
        .query(
            (rs, i) ->
                new OutcomeRow(
                    uuid(rs, "outcome_id"),
                    uuid(rs, "investigation_id"),
                    rs.getString("kind"),
                    uuid(rs, "recorded_by"),
                    instant(rs, "recorded_at"),
                    rs.getString("summary"),
                    uuid(rs, "approval_id"),
                    instant(rs, "expiry_at"),
                    uuid(rs, "reference_id")))
        .list();
  }

  public void insertNotification(
      UUID recipient,
      String kind,
      UUID investigationId,
      UUID subjectId,
      String detailJson,
      Instant now,
      UUID cmd) {
    jdbc.sql(
            """
            INSERT INTO investigation.notification
              (tenant_id, recipient_id, kind, investigation_id, subject_id, detail, created_at, command_id)
            VALUES (:tenant, :recipient, :kind, :inv, :subject, CAST(:detail AS jsonb), :now, :cmd)
            """)
        .param("tenant", tenant())
        .param("recipient", recipient)
        .param("kind", kind)
        .param("inv", investigationId)
        .param("subject", subjectId)
        .param("detail", detailJson)
        .param("now", TimeSupport.toDb(now))
        .param("cmd", cmd)
        .update();
  }

  public List<NotificationRow> notificationsFor(UUID recipient, int limit) {
    return jdbc.sql(
            """
            SELECT seq, recipient_id, kind, investigation_id, subject_id, detail::text AS detail, created_at
            FROM investigation.notification
            WHERE tenant_id = :tenant AND recipient_id = :recipient ORDER BY seq DESC LIMIT :limit
            """)
        .param("tenant", tenant())
        .param("recipient", recipient)
        .param("limit", limit)
        .query(
            (rs, i) ->
                new NotificationRow(
                    rs.getLong("seq"),
                    uuid(rs, "recipient_id"),
                    rs.getString("kind"),
                    uuid(rs, "investigation_id"),
                    uuid(rs, "subject_id"),
                    rs.getString("detail"),
                    instant(rs, "created_at")))
        .list();
  }
}
