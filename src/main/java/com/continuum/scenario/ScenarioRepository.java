package com.continuum.scenario;

import com.continuum.platform.tenancy.TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * The scenario tables (V043). Every method runs inside a tenant transaction; row-level security
 * limits every statement to that tenant, and the tables accept inserts only.
 */
@Repository
public class ScenarioRepository {

  public record RunRow(
      UUID runId,
      int runNo,
      String kind,
      String label,
      UUID requestedBy,
      Instant requestedAt,
      String dataset,
      String datasetHash) {}

  public record StageRow(
      UUID resultId,
      UUID runId,
      int stageNo,
      String stageKey,
      String status,
      String summary,
      String detail,
      UUID recordedBy,
      Instant recordedAt) {}

  public record ReplayRow(
      UUID replayId,
      UUID runId,
      UUID requestedBy,
      Instant requestedAt,
      String result,
      String resultHash) {}

  private final JdbcClient jdbc;

  public ScenarioRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** The slug of the tenant of the current transaction (the application role sees only its own). */
  public Optional<String> currentTenantSlug() {
    return jdbc.sql("SELECT slug FROM platform.tenant WHERE id = :t")
        .param("t", tenant())
        .query(String.class)
        .optional();
  }

  public int nextRunNo() {
    return jdbc.sql("SELECT coalesce(max(run_no), 0) + 1 FROM scenario.run WHERE tenant_id = :t")
        .param("t", tenant())
        .query(Integer.class)
        .single();
  }

  public long runsRequestedSince(Instant since) {
    return jdbc.sql(
            "SELECT count(*) FROM scenario.run WHERE tenant_id = :t AND requested_at >= :since")
        .param("t", tenant())
        .param("since", Timestamp.from(since))
        .query(Long.class)
        .single();
  }

  public void insertRun(RunRow r) {
    jdbc.sql(
            """
            INSERT INTO scenario.run (tenant_id, run_id, run_no, kind, label, requested_by,
                requested_at, dataset, dataset_hash)
            VALUES (:t, :id, :no, :kind, :label, :by, :at, CAST(:dataset AS jsonb), :hash)
            """)
        .param("t", tenant())
        .param("id", r.runId())
        .param("no", r.runNo())
        .param("kind", r.kind())
        .param("label", r.label())
        .param("by", r.requestedBy())
        .param("at", Timestamp.from(r.requestedAt()))
        .param("dataset", r.dataset())
        .param("hash", r.datasetHash())
        .update();
  }

  public Optional<RunRow> run(UUID runId) {
    return jdbc.sql(RUN_SELECT + " WHERE tenant_id = :t AND run_id = :id")
        .param("t", tenant())
        .param("id", runId)
        .query(ScenarioRepository::runRow)
        .optional();
  }

  public Optional<RunRow> showcaseRun() {
    return jdbc.sql(RUN_SELECT + " WHERE tenant_id = :t AND kind = 'SHOWCASE'")
        .param("t", tenant())
        .query(ScenarioRepository::runRow)
        .optional();
  }

  public List<RunRow> runs() {
    return jdbc.sql(RUN_SELECT + " WHERE tenant_id = :t ORDER BY run_no DESC")
        .param("t", tenant())
        .query(ScenarioRepository::runRow)
        .list();
  }

  public void insertStage(StageRow s) {
    jdbc.sql(
            """
            INSERT INTO scenario.stage_result (tenant_id, result_id, run_id, stage_no, stage_key,
                status, summary, detail, recorded_by, recorded_at)
            VALUES (:t, :id, :run, :no, :key, :status, :summary, CAST(:detail AS jsonb), :by, :at)
            """)
        .param("t", tenant())
        .param("id", s.resultId())
        .param("run", s.runId())
        .param("no", s.stageNo())
        .param("key", s.stageKey())
        .param("status", s.status())
        .param("summary", s.summary())
        .param("detail", s.detail())
        .param("by", s.recordedBy())
        .param("at", Timestamp.from(s.recordedAt()))
        .update();
  }

  /** The latest result of each stage of a run, in stage order. */
  public List<StageRow> latestStages(UUID runId) {
    return jdbc.sql(
            """
            SELECT DISTINCT ON (stage_no) result_id, run_id, stage_no, stage_key, status, summary,
                   detail::text AS detail, recorded_by, recorded_at
              FROM scenario.stage_result
             WHERE tenant_id = :t AND run_id = :run
             ORDER BY stage_no, recorded_at DESC, result_id
            """)
        .param("t", tenant())
        .param("run", runId)
        .query(ScenarioRepository::stageRow)
        .list();
  }

  /** Every stage result of a run, oldest first: the run's execution history. */
  public List<StageRow> stageHistory(UUID runId) {
    return jdbc.sql(
            """
            SELECT result_id, run_id, stage_no, stage_key, status, summary,
                   detail::text AS detail, recorded_by, recorded_at
              FROM scenario.stage_result
             WHERE tenant_id = :t AND run_id = :run
             ORDER BY recorded_at, stage_no, result_id
            """)
        .param("t", tenant())
        .param("run", runId)
        .query(ScenarioRepository::stageRow)
        .list();
  }

  public void insertReplay(ReplayRow r) {
    jdbc.sql(
            """
            INSERT INTO scenario.replay (tenant_id, replay_id, run_id, requested_by, requested_at,
                result, result_hash)
            VALUES (:t, :id, :run, :by, :at, CAST(:result AS jsonb), :hash)
            """)
        .param("t", tenant())
        .param("id", r.replayId())
        .param("run", r.runId())
        .param("by", r.requestedBy())
        .param("at", Timestamp.from(r.requestedAt()))
        .param("result", r.result())
        .param("hash", r.resultHash())
        .update();
  }

  public List<ReplayRow> replays(UUID runId) {
    return jdbc.sql(
            """
            SELECT replay_id, run_id, requested_by, requested_at, result::text AS result, result_hash
              FROM scenario.replay
             WHERE tenant_id = :t AND run_id = :run
             ORDER BY requested_at DESC, replay_id
            """)
        .param("t", tenant())
        .param("run", runId)
        .query(
            (rs, i) ->
                new ReplayRow(
                    uuid(rs, "replay_id"),
                    uuid(rs, "run_id"),
                    uuid(rs, "requested_by"),
                    instant(rs, "requested_at"),
                    rs.getString("result"),
                    rs.getString("result_hash")))
        .list();
  }

  private static final String RUN_SELECT =
      """
      SELECT run_id, run_no, kind, label, requested_by, requested_at, dataset::text AS dataset,
             dataset_hash
        FROM scenario.run
      """;

  private static RunRow runRow(ResultSet rs, int i) throws SQLException {
    return new RunRow(
        uuid(rs, "run_id"),
        rs.getInt("run_no"),
        rs.getString("kind"),
        rs.getString("label"),
        uuid(rs, "requested_by"),
        instant(rs, "requested_at"),
        rs.getString("dataset"),
        rs.getString("dataset_hash"));
  }

  private static StageRow stageRow(ResultSet rs, int i) throws SQLException {
    return new StageRow(
        uuid(rs, "result_id"),
        uuid(rs, "run_id"),
        rs.getInt("stage_no"),
        rs.getString("stage_key"),
        rs.getString("status"),
        rs.getString("summary"),
        rs.getString("detail"),
        uuid(rs, "recorded_by"),
        instant(rs, "recorded_at"));
  }

  private static UUID tenant() {
    return TenantContext.require();
  }

  private static Instant instant(ResultSet rs, String col) throws SQLException {
    Timestamp t = rs.getTimestamp(col);
    return t == null ? null : t.toInstant();
  }

  private static UUID uuid(ResultSet rs, String col) throws SQLException {
    return rs.getObject(col, UUID.class);
  }
}
