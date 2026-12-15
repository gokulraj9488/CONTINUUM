package com.continuum.intelligence.persistence;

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

/** Explicit SQL for the intelligence schema. Every statement runs inside a tenant transaction. */
@Repository
public class IntelligenceRepository {

  public record RuleVersionRow(
      String ruleKey, int version, String documentJson, String hashHex, Instant createdAt) {}

  public record ActiveRule(
      String ruleKey, int version, String documentJson, Instant effectiveFrom) {}

  public record EvaluationRow(
      UUID evaluationId,
      UUID runId,
      String mode,
      String ruleKey,
      int ruleVersion,
      UUID rootEntityId,
      String triggerKind,
      String triggerRef,
      Instant validAt,
      Instant knownAt,
      Instant evaluatedAt,
      String result,
      String resultHashHex,
      String traceJson,
      List<UUID> inputFactIds) {}

  public record FindingRow(
      UUID findingId,
      String findingKey,
      int episode,
      UUID predecessorId,
      String ruleKey,
      String findingType,
      UUID rootEntityId,
      Instant createdAt) {}

  public record FindingVersionRow(
      UUID findingId,
      int version,
      String assessment,
      String severity,
      String confidenceClass,
      double confidenceScore,
      UUID evaluationId,
      String ruleKey,
      int ruleVersion,
      List<UUID> affectedEntityIds,
      List<UUID> supportingFactIds,
      List<UUID> evidenceIds,
      String detailJson,
      UUID conclusionFactId,
      Instant recordedAt) {}

  private final JdbcClient jdbc;

  public IntelligenceRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  private static UUID tenant() {
    return TenantContext.require();
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
    return t == null ? null : t.toInstant();
  }

  static String pgArray(List<UUID> ids) {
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
    java.util.ArrayList<UUID> out = new java.util.ArrayList<>();
    for (Object o : raw) {
      out.add(o instanceof UUID u ? u : UUID.fromString(o.toString()));
    }
    return out;
  }

  // ------------------------------------------------------------------ rules

  public int nextRuleVersion(String ruleKey) {
    return jdbc.sql(
            "SELECT COALESCE(max(version), 0) + 1 FROM intelligence.rule_version"
                + " WHERE tenant_id = :tenant AND rule_key = :key")
        .param("tenant", tenant())
        .param("key", ruleKey)
        .query(Integer.class)
        .single();
  }

  public void insertRuleVersion(
      String ruleKey,
      int version,
      String documentJson,
      byte[] hash,
      UUID authoredBy,
      Instant now,
      UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO intelligence.rule_version
              (tenant_id, rule_key, version, document, document_hash, authored_by, created_at, command_id)
            VALUES (:tenant, :key, :version, CAST(:doc AS jsonb), :hash, :by, :now, :cmd)
            """)
        .param("tenant", tenant())
        .param("key", ruleKey)
        .param("version", version)
        .param("doc", documentJson)
        .param("hash", hash)
        .param("by", authoredBy)
        .param("now", TimeSupport.toDb(now))
        .param("cmd", commandId)
        .update();
  }

  public Optional<RuleVersionRow> findRuleVersion(String ruleKey, int version) {
    return jdbc.sql(
            "SELECT rule_key, version, document::text AS doc, encode(document_hash, 'hex') AS hash, created_at"
                + " FROM intelligence.rule_version WHERE tenant_id = :tenant AND rule_key = :key AND version = :v")
        .param("tenant", tenant())
        .param("key", ruleKey)
        .param("v", version)
        .query(
            (rs, i) ->
                new RuleVersionRow(
                    rs.getString("rule_key"),
                    rs.getInt("version"),
                    rs.getString("doc"),
                    rs.getString("hash"),
                    instant(rs, "created_at")))
        .optional();
  }

  public List<RuleVersionRow> listRuleVersions() {
    return jdbc.sql(
            "SELECT rule_key, version, document::text AS doc, encode(document_hash, 'hex') AS hash, created_at"
                + " FROM intelligence.rule_version WHERE tenant_id = :tenant ORDER BY rule_key, version")
        .param("tenant", tenant())
        .query(
            (rs, i) ->
                new RuleVersionRow(
                    rs.getString("rule_key"),
                    rs.getInt("version"),
                    rs.getString("doc"),
                    rs.getString("hash"),
                    instant(rs, "created_at")))
        .list();
  }

  public void insertActivation(
      String ruleKey,
      int version,
      String state,
      Instant effectiveFrom,
      Instant now,
      UUID actor,
      UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO intelligence.rule_activation
              (tenant_id, rule_key, version, state, effective_from, recorded_at, actor_id, command_id)
            VALUES (:tenant, :key, :version, :state, :eff, :now, :actor, :cmd)
            """)
        .param("tenant", tenant())
        .param("key", ruleKey)
        .param("version", version)
        .param("state", state)
        .param("eff", TimeSupport.toDb(effectiveFrom))
        .param("now", TimeSupport.toDb(now))
        .param("actor", actor)
        .param("cmd", commandId)
        .update();
  }

  /**
   * The rule versions whose latest activation record says ACTIVE and whose effective date has
   * begun.
   */
  public List<ActiveRule> activeRules(Instant at) {
    return jdbc.sql(
            """
            SELECT a.rule_key, a.version, v.document::text AS doc, a.effective_from
              FROM intelligence.rule_activation a
              JOIN intelligence.rule_version v
                ON v.tenant_id = a.tenant_id AND v.rule_key = a.rule_key AND v.version = a.version
             WHERE a.tenant_id = :tenant AND a.state = 'ACTIVE' AND a.effective_from <= :at
               AND a.seq = (SELECT max(x.seq) FROM intelligence.rule_activation x
                             WHERE x.tenant_id = a.tenant_id AND x.rule_key = a.rule_key)
             ORDER BY a.rule_key
            """)
        .param("tenant", tenant())
        .param("at", TimeSupport.toDb(at))
        .query(
            (rs, i) ->
                new ActiveRule(
                    rs.getString("rule_key"),
                    rs.getInt("version"),
                    rs.getString("doc"),
                    instant(rs, "effective_from")))
        .list();
  }

  public Optional<String> latestActivationState(String ruleKey) {
    return jdbc.sql(
            "SELECT state FROM intelligence.rule_activation WHERE tenant_id = :tenant AND rule_key = :key"
                + " ORDER BY seq DESC LIMIT 1")
        .param("tenant", tenant())
        .param("key", ruleKey)
        .query(String.class)
        .optional();
  }

  // ------------------------------------------------------------------ evaluations

  /**
   * Inserts the evaluation. For a live evaluation, false means the trigger was already evaluated.
   */
  public boolean insertEvaluation(EvaluationRow e, Instant now, UUID commandId) {
    return jdbc.sql(
                """
                INSERT INTO intelligence.evaluation
                  (tenant_id, evaluation_id, run_id, mode, rule_key, rule_version, root_entity_id, trigger_kind,
                   trigger_ref, valid_at, known_at, evaluated_at, result, result_hash, trace, input_fact_ids,
                   created_at, command_id)
                VALUES (:tenant, :id, :run, :mode, :key, :version, :root, :kind, :ref, :valid, :known, :evaluated,
                        :result, decode(:hash, 'hex'), CAST(:trace AS jsonb), CAST(:inputs AS uuid[]), :now, :cmd)
                ON CONFLICT DO NOTHING
                """)
            .param("tenant", tenant())
            .param("id", e.evaluationId())
            .param("run", e.runId())
            .param("mode", e.mode())
            .param("key", e.ruleKey())
            .param("version", e.ruleVersion())
            .param("root", e.rootEntityId())
            .param("kind", e.triggerKind())
            .param("ref", e.triggerRef())
            .param("valid", TimeSupport.toDb(e.validAt()))
            .param("known", TimeSupport.toDb(e.knownAt()))
            .param("evaluated", TimeSupport.toDb(e.evaluatedAt()))
            .param("result", e.result())
            .param("hash", e.resultHashHex())
            .param("trace", e.traceJson())
            .param("inputs", pgArray(e.inputFactIds()))
            .param("now", TimeSupport.toDb(now))
            .param("cmd", commandId)
            .update()
        == 1;
  }

  private static EvaluationRow evaluation(ResultSet rs) throws SQLException {
    return new EvaluationRow(
        rs.getObject("evaluation_id", UUID.class),
        rs.getObject("run_id", UUID.class),
        rs.getString("mode"),
        rs.getString("rule_key"),
        rs.getInt("rule_version"),
        rs.getObject("root_entity_id", UUID.class),
        rs.getString("trigger_kind"),
        rs.getString("trigger_ref"),
        instant(rs, "valid_at"),
        instant(rs, "known_at"),
        instant(rs, "evaluated_at"),
        rs.getString("result"),
        rs.getString("hash"),
        rs.getString("trace"),
        uuids(rs, "input_fact_ids"));
  }

  private static final String EVALUATION_SELECT =
      "SELECT evaluation_id, run_id, mode, rule_key, rule_version, root_entity_id, trigger_kind, trigger_ref,"
          + " valid_at, known_at, evaluated_at, result, encode(result_hash, 'hex') AS hash, trace::text AS trace,"
          + " input_fact_ids FROM intelligence.evaluation WHERE tenant_id = :tenant";

  public Optional<EvaluationRow> findEvaluation(UUID id) {
    return jdbc.sql(EVALUATION_SELECT + " AND evaluation_id = :id")
        .param("tenant", tenant())
        .param("id", id)
        .query((rs, i) -> evaluation(rs))
        .optional();
  }

  public Optional<EvaluationRow> findLiveEvaluation(
      String ruleKey, int version, UUID root, String kind, String ref) {
    return jdbc.sql(
            EVALUATION_SELECT
                + " AND mode = 'LIVE' AND rule_key = :key AND rule_version = :v AND root_entity_id = :root"
                + " AND trigger_kind = :kind AND trigger_ref = :ref")
        .param("tenant", tenant())
        .param("key", ruleKey)
        .param("v", version)
        .param("root", root)
        .param("kind", kind)
        .param("ref", ref)
        .query((rs, i) -> evaluation(rs))
        .optional();
  }

  /** Live evaluations of a rule version in a window, oldest first, for replay. */
  public List<EvaluationRow> liveEvaluations(String ruleKey, int version, int limit) {
    return jdbc.sql(
            EVALUATION_SELECT
                + " AND mode = 'LIVE' AND rule_key = :key AND rule_version = :v"
                + " ORDER BY created_at, evaluation_id LIMIT :limit")
        .param("tenant", tenant())
        .param("key", ruleKey)
        .param("v", version)
        .param("limit", limit)
        .query((rs, i) -> evaluation(rs))
        .list();
  }

  public List<EvaluationRow> evaluationsOfRun(UUID runId) {
    return jdbc.sql(EVALUATION_SELECT + " AND run_id = :run ORDER BY created_at, evaluation_id")
        .param("tenant", tenant())
        .param("run", runId)
        .query((rs, i) -> evaluation(rs))
        .list();
  }

  // ------------------------------------------------------------------ findings

  private static FindingRow finding(ResultSet rs) throws SQLException {
    return new FindingRow(
        rs.getObject("finding_id", UUID.class),
        rs.getString("finding_key"),
        rs.getInt("episode"),
        rs.getObject("predecessor_id", UUID.class),
        rs.getString("rule_key"),
        rs.getString("finding_type"),
        rs.getObject("root_entity_id", UUID.class),
        instant(rs, "created_at"));
  }

  private static final String FINDING_SELECT =
      "SELECT finding_id, finding_key, episode, predecessor_id, rule_key, finding_type, root_entity_id, created_at"
          + " FROM intelligence.finding WHERE tenant_id = :tenant";

  public Optional<FindingRow> latestEpisode(String findingKey) {
    return jdbc.sql(FINDING_SELECT + " AND finding_key = :key ORDER BY episode DESC LIMIT 1")
        .param("tenant", tenant())
        .param("key", findingKey)
        .query((rs, i) -> finding(rs))
        .optional();
  }

  public Optional<FindingRow> findFinding(UUID id) {
    return jdbc.sql(FINDING_SELECT + " AND finding_id = :id")
        .param("tenant", tenant())
        .param("id", id)
        .query((rs, i) -> finding(rs))
        .optional();
  }

  public List<FindingRow> listFindings(UUID rootEntityId, String ruleKey, int limit) {
    return jdbc.sql(
            FINDING_SELECT
                + " AND (CAST(:root AS uuid) IS NULL OR root_entity_id = CAST(:root AS uuid))"
                + " AND (CAST(:rule AS text) IS NULL OR rule_key = CAST(:rule AS text))"
                + " ORDER BY created_at DESC, finding_id LIMIT :limit")
        .param("tenant", tenant())
        .param("root", rootEntityId)
        .param("rule", ruleKey)
        .param("limit", limit)
        .query((rs, i) -> finding(rs))
        .list();
  }

  public void insertFinding(
      UUID id,
      String key,
      int episode,
      UUID predecessor,
      String ruleKey,
      String type,
      UUID root,
      Instant now,
      UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO intelligence.finding
              (tenant_id, finding_id, finding_key, episode, predecessor_id, rule_key, finding_type,
               root_entity_id, created_at, command_id)
            VALUES (:tenant, :id, :key, :episode, :pred, :rule, :type, :root, :now, :cmd)
            """)
        .param("tenant", tenant())
        .param("id", id)
        .param("key", key)
        .param("episode", episode)
        .param("pred", predecessor)
        .param("rule", ruleKey)
        .param("type", type)
        .param("root", root)
        .param("now", TimeSupport.toDb(now))
        .param("cmd", commandId)
        .update();
  }

  public void insertVersion(FindingVersionRow v, UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO intelligence.finding_version
              (tenant_id, finding_id, version, assessment, severity, confidence_class, confidence_score,
               evaluation_id, rule_key, rule_version, affected_entity_ids, supporting_fact_ids, evidence_ids,
               detail, conclusion_fact_id, recorded_at, command_id)
            VALUES (:tenant, :finding, :version, :assessment, :severity, :cclass, :cscore, :eval, :rule, :rv,
                    CAST(:affected AS uuid[]), CAST(:facts AS uuid[]), CAST(:evidence AS uuid[]),
                    CAST(:detail AS jsonb), :conclusion, :now, :cmd)
            """)
        .param("tenant", tenant())
        .param("finding", v.findingId())
        .param("version", v.version())
        .param("assessment", v.assessment())
        .param("severity", v.severity())
        .param("cclass", v.confidenceClass())
        .param("cscore", v.confidenceScore())
        .param("eval", v.evaluationId())
        .param("rule", v.ruleKey())
        .param("rv", v.ruleVersion())
        .param("affected", pgArray(v.affectedEntityIds()))
        .param("facts", pgArray(v.supportingFactIds()))
        .param("evidence", pgArray(v.evidenceIds()))
        .param("detail", v.detailJson())
        .param("conclusion", v.conclusionFactId())
        .param("now", TimeSupport.toDb(v.recordedAt()))
        .param("cmd", commandId)
        .update();
  }

  private static FindingVersionRow version(ResultSet rs) throws SQLException {
    return new FindingVersionRow(
        rs.getObject("finding_id", UUID.class),
        rs.getInt("version"),
        rs.getString("assessment"),
        rs.getString("severity"),
        rs.getString("confidence_class"),
        rs.getDouble("confidence_score"),
        rs.getObject("evaluation_id", UUID.class),
        rs.getString("rule_key"),
        rs.getInt("rule_version"),
        uuids(rs, "affected_entity_ids"),
        uuids(rs, "supporting_fact_ids"),
        uuids(rs, "evidence_ids"),
        rs.getString("detail"),
        rs.getObject("conclusion_fact_id", UUID.class),
        instant(rs, "recorded_at"));
  }

  private static final String VERSION_SELECT =
      "SELECT finding_id, version, assessment, severity, confidence_class, confidence_score, evaluation_id, rule_key,"
          + " rule_version, affected_entity_ids, supporting_fact_ids, evidence_ids, detail::text AS detail,"
          + " conclusion_fact_id, recorded_at FROM intelligence.finding_version WHERE tenant_id = :tenant";

  public Optional<FindingVersionRow> latestVersion(UUID findingId) {
    return jdbc.sql(VERSION_SELECT + " AND finding_id = :id ORDER BY version DESC LIMIT 1")
        .param("tenant", tenant())
        .param("id", findingId)
        .query((rs, i) -> version(rs))
        .optional();
  }

  public List<FindingVersionRow> versions(UUID findingId) {
    return jdbc.sql(VERSION_SELECT + " AND finding_id = :id ORDER BY version")
        .param("tenant", tenant())
        .param("id", findingId)
        .query((rs, i) -> version(rs))
        .list();
  }

  public Optional<UUID> findingOfConclusion(UUID conclusionFactId) {
    return jdbc.sql(
            "SELECT finding_id FROM intelligence.finding_version"
                + " WHERE tenant_id = :tenant AND conclusion_fact_id = :fact LIMIT 1")
        .param("tenant", tenant())
        .param("fact", conclusionFactId)
        .query(UUID.class)
        .optional();
  }

  public boolean insertTrigger(
      UUID findingId, String kind, String ref, UUID eventId, Instant now, UUID commandId) {
    return jdbc.sql(
                """
                INSERT INTO intelligence.finding_trigger
                  (tenant_id, finding_id, trigger_kind, trigger_ref, event_id, linked_at, command_id)
                VALUES (:tenant, :finding, :kind, :ref, :event, :now, :cmd)
                ON CONFLICT DO NOTHING
                """)
            .param("tenant", tenant())
            .param("finding", findingId)
            .param("kind", kind)
            .param("ref", ref)
            .param("event", eventId)
            .param("now", TimeSupport.toDb(now))
            .param("cmd", commandId)
            .update()
        == 1;
  }

  public List<String[]> triggers(UUID findingId) {
    return jdbc.sql(
            "SELECT trigger_kind, trigger_ref, COALESCE(event_id::text, '') FROM intelligence.finding_trigger"
                + " WHERE tenant_id = :tenant AND finding_id = :id ORDER BY linked_at, trigger_ref")
        .param("tenant", tenant())
        .param("id", findingId)
        .query((rs, i) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3)})
        .list();
  }

  public long countFindingVersions() {
    return jdbc.sql("SELECT count(*) FROM intelligence.finding_version WHERE tenant_id = :tenant")
        .param("tenant", tenant())
        .query(Long.class)
        .single();
  }

  public long countFindings() {
    return jdbc.sql("SELECT count(*) FROM intelligence.finding WHERE tenant_id = :tenant")
        .param("tenant", tenant())
        .query(Long.class)
        .single();
  }

  public Optional<String> findingContentHashOfEvaluation(UUID evaluationId) {
    return jdbc.sql(
            "SELECT detail->>'contentHash' FROM intelligence.finding_version"
                + " WHERE tenant_id = :tenant AND evaluation_id = :e LIMIT 1")
        .param("tenant", tenant())
        .param("e", evaluationId)
        .query(String.class)
        .optional();
  }

  /** Findings whose latest version is still open (not "no longer observed"). */
  public List<UUID> openFindingIds(int limit) {
    return jdbc.sql(
            """
            SELECT f.finding_id FROM intelligence.finding f
             WHERE f.tenant_id = :tenant
               AND (SELECT v.assessment FROM intelligence.finding_version v
                     WHERE v.tenant_id = f.tenant_id AND v.finding_id = f.finding_id
                     ORDER BY v.version DESC LIMIT 1) <> 'CONDITION_NOT_CURRENTLY_OBSERVED'
             ORDER BY f.created_at, f.finding_id LIMIT :limit
            """)
        .param("tenant", tenant())
        .param("limit", limit)
        .query(UUID.class)
        .list();
  }

  public record RunRow(
      UUID runId, String kind, String ruleKey, int ruleVersion, Instant createdAt) {}

  public Optional<RunRow> findRun(UUID runId) {
    return jdbc.sql(
            "SELECT run_id, kind, rule_key, rule_version, created_at FROM intelligence.run"
                + " WHERE tenant_id = :tenant AND run_id = :run")
        .param("tenant", tenant())
        .param("run", runId)
        .query(
            (rs, i) ->
                new RunRow(
                    rs.getObject(1, UUID.class),
                    rs.getString(2),
                    rs.getString(3),
                    rs.getInt(4),
                    instant(rs, "created_at")))
        .optional();
  }

  // ------------------------------------------------------------------ webhooks

  public record SubscriptionRow(
      UUID subscriptionId,
      String name,
      String url,
      String secretRef,
      String state,
      Instant createdAt,
      List<String> eventKinds) {

    /** Whether this subscription receives changes of the given kind (FINDING, INVESTIGATION). */
    public boolean receives(String kind) {
      return eventKinds.contains(kind);
    }
  }

  public record DeliveryRow(
      UUID subscriptionId,
      String deliveryKey,
      int attempt,
      String status,
      Integer httpStatus,
      String errorClass,
      Instant recordedAt) {}

  private static final String SUBSCRIPTION_SELECT =
      """
      SELECT s.subscription_id, s.name, s.destination_url, s.secret_ref,
             COALESCE((SELECT st.state FROM intelligence.webhook_subscription_state st
                        WHERE st.tenant_id = s.tenant_id AND st.subscription_id = s.subscription_id
                        ORDER BY st.seq DESC LIMIT 1), 'DISABLED') AS state,
             s.created_at, array_to_string(s.event_kinds, ',') AS event_kinds
        FROM intelligence.webhook_subscription s WHERE s.tenant_id = :tenant
      """;

  private static SubscriptionRow subscription(ResultSet rs) throws SQLException {
    return new SubscriptionRow(
        rs.getObject("subscription_id", UUID.class),
        rs.getString("name"),
        rs.getString("destination_url"),
        rs.getString("secret_ref"),
        rs.getString("state"),
        instant(rs, "created_at"),
        List.of(rs.getString("event_kinds").split(",")));
  }

  public void insertSubscription(
      UUID id,
      String name,
      String url,
      String secretRef,
      List<String> eventKinds,
      Instant now,
      UUID by,
      UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO intelligence.webhook_subscription
              (tenant_id, subscription_id, name, destination_url, secret_ref, event_kinds,
               created_at, created_by, command_id)
            VALUES (:tenant, :id, :name, :url, :secret, string_to_array(:kinds, ','),
                    :now, :by, :cmd)
            """)
        .param("tenant", tenant())
        .param("id", id)
        .param("name", name)
        .param("url", url)
        .param("secret", secretRef)
        .param("kinds", String.join(",", eventKinds))
        .param("now", TimeSupport.toDb(now))
        .param("by", by)
        .param("cmd", commandId)
        .update();
  }

  public void insertSubscriptionState(UUID id, String state, Instant now, UUID actor) {
    jdbc.sql(
            "INSERT INTO intelligence.webhook_subscription_state"
                + " (tenant_id, subscription_id, state, recorded_at, actor_id)"
                + " VALUES (:tenant, :id, :state, :now, :actor)")
        .param("tenant", tenant())
        .param("id", id)
        .param("state", state)
        .param("now", TimeSupport.toDb(now))
        .param("actor", actor)
        .update();
  }

  public Optional<SubscriptionRow> findSubscription(UUID id) {
    return jdbc.sql(SUBSCRIPTION_SELECT + " AND s.subscription_id = :id")
        .param("tenant", tenant())
        .param("id", id)
        .query((rs, i) -> subscription(rs))
        .optional();
  }

  public List<SubscriptionRow> listSubscriptions() {
    return jdbc.sql(SUBSCRIPTION_SELECT + " ORDER BY s.created_at, s.subscription_id")
        .param("tenant", tenant())
        .query((rs, i) -> subscription(rs))
        .list();
  }

  public void insertDelivery(
      UUID subscriptionId,
      String deliveryKey,
      int attempt,
      String status,
      Integer httpStatus,
      String errorClass,
      Instant now) {
    jdbc.sql(
            """
            INSERT INTO intelligence.webhook_delivery
              (tenant_id, subscription_id, delivery_key, attempt, status, http_status, error_class, recorded_at)
            VALUES (:tenant, :sub, :key, :attempt, :status, :http, :err, :now)
            """)
        .param("tenant", tenant())
        .param("sub", subscriptionId)
        .param("key", deliveryKey)
        .param("attempt", attempt)
        .param("status", status)
        .param("http", httpStatus)
        .param("err", errorClass)
        .param("now", TimeSupport.toDb(now))
        .update();
  }

  private static DeliveryRow delivery(ResultSet rs) throws SQLException {
    return new DeliveryRow(
        rs.getObject(1, UUID.class),
        rs.getString(2),
        rs.getInt(3),
        rs.getString(4),
        (Integer) rs.getObject(5),
        rs.getString(6),
        instant(rs, "recorded_at"));
  }

  public Optional<DeliveryRow> latestDelivery(String deliveryKey) {
    return jdbc.sql(
            "SELECT subscription_id, delivery_key, attempt, status, http_status, error_class, recorded_at"
                + " FROM intelligence.webhook_delivery WHERE tenant_id = :tenant AND delivery_key = :key"
                + " ORDER BY seq DESC LIMIT 1")
        .param("tenant", tenant())
        .param("key", deliveryKey)
        .query((rs, i) -> delivery(rs))
        .optional();
  }

  public List<DeliveryRow> deliveriesOf(UUID subscriptionId, int limit) {
    return jdbc.sql(
            "SELECT subscription_id, delivery_key, attempt, status, http_status, error_class, recorded_at"
                + " FROM intelligence.webhook_delivery WHERE tenant_id = :tenant AND subscription_id = :sub"
                + " ORDER BY seq DESC LIMIT :limit")
        .param("tenant", tenant())
        .param("sub", subscriptionId)
        .param("limit", limit)
        .query((rs, i) -> delivery(rs))
        .list();
  }

  // ------------------------------------------------------------------ runs

  public void insertRun(
      UUID runId,
      String kind,
      String ruleKey,
      int version,
      String scopeJson,
      UUID by,
      Instant now,
      UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO intelligence.run
              (tenant_id, run_id, kind, rule_key, rule_version, scope, requested_by, created_at, command_id)
            VALUES (:tenant, :run, :kind, :key, :version, CAST(:scope AS jsonb), :by, :now, :cmd)
            """)
        .param("tenant", tenant())
        .param("run", runId)
        .param("kind", kind)
        .param("key", ruleKey)
        .param("version", version)
        .param("scope", scopeJson)
        .param("by", by)
        .param("now", TimeSupport.toDb(now))
        .param("cmd", commandId)
        .update();
  }

  public void insertRunResult(
      UUID runId,
      int evaluated,
      int matches,
      int identical,
      int different,
      int wouldCreate,
      long findingsBefore,
      long findingsAfter,
      String reportJson,
      byte[] reportHash,
      Instant now) {
    jdbc.sql(
            """
            INSERT INTO intelligence.run_result
              (tenant_id, run_id, evaluated, matches, identical, different, would_create,
               live_findings_before, live_findings_after, report, report_hash, completed_at)
            VALUES (:tenant, :run, :evaluated, :matches, :identical, :different, :would, :before, :after,
                    CAST(:report AS jsonb), :hash, :now)
            """)
        .param("tenant", tenant())
        .param("run", runId)
        .param("evaluated", evaluated)
        .param("matches", matches)
        .param("identical", identical)
        .param("different", different)
        .param("would", wouldCreate)
        .param("before", (int) findingsBefore)
        .param("after", (int) findingsAfter)
        .param("report", reportJson)
        .param("hash", reportHash)
        .param("now", TimeSupport.toDb(now))
        .update();
  }

  public Optional<String> runReport(UUID runId) {
    return jdbc.sql(
            "SELECT report::text FROM intelligence.run_result WHERE tenant_id = :tenant AND run_id = :run")
        .param("tenant", tenant())
        .param("run", runId)
        .query(String.class)
        .optional();
  }
}
