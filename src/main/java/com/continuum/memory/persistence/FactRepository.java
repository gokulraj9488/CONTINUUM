package com.continuum.memory.persistence;

import com.continuum.memory.domain.Basis;
import com.continuum.memory.domain.Cardinality;
import com.continuum.memory.domain.Confidence;
import com.continuum.memory.domain.ConflictView;
import com.continuum.memory.domain.FactKind;
import com.continuum.memory.domain.FactView;
import com.continuum.memory.domain.StaleConclusion;
import com.continuum.memory.domain.SupersessionView;
import com.continuum.memory.domain.TimePrecision;
import com.continuum.memory.domain.ValidPeriod;
import com.continuum.platform.actor.ActorType;
import com.continuum.platform.tenancy.TenantContext;
import com.continuum.platform.time.TimeSupport;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Explicit SQL for immutable bitemporal facts, supersession and conflicts. There is no ORM and no
 * UPDATE or DELETE anywhere in this class: facts are only ever inserted, and supersession is an
 * inserted row naming the overlap range. Every statement carries the tenant explicitly, in addition
 * to database row-level security.
 */
@Repository
public class FactRepository {

  public record NewFact(
      UUID factId,
      FactKind kind,
      UUID subjectEntityId,
      String subjectType,
      String predicate,
      UUID objectEntityId,
      String objectType,
      String valueJson,
      ValidPeriod validPeriod,
      Instant recordedAt,
      Basis basis,
      Confidence confidence,
      TimePrecision timePrecision,
      String sourceSystemKey,
      String sourceRelationship,
      String sourceRecordRef,
      String idempotencyKey,
      UUID actorId,
      ActorType actorType,
      String authorisationRef,
      UUID commandId,
      byte[] contentHash) {}

  /** An existing fact that overlaps a new fact in valid time, with the overlapping piece. */
  public record Candidate(
      UUID factId,
      Basis basis,
      String sourceRelationship,
      boolean erased,
      boolean differs,
      Instant overlapFrom,
      Instant overlapTo) {}

  public record ExistingByKey(UUID factId, byte[] contentHash) {}

  private static final String FACT_COLUMNS =
      """
      f.fact_id, f.kind, f.subject_entity_id, f.subject_type, f.predicate, f.object_entity_id, f.object_type,
      f.value::text AS value_json,
      lower(f.valid_period) AS valid_from, upper(f.valid_period) AS valid_to,
      f.recorded_at, f.basis, f.confidence, f.time_precision, f.source_system_key, f.source_record_ref,
      f.actor_id, f.actor_type, f.authorisation_ref, f.command_id, (f.erased_at IS NOT NULL) AS erased,
      d.cardinality
      """;

  private static final String FACT_JOIN =
      """
      FROM memory.fact f
      JOIN memory.predicate_def d
        ON d.predicate = f.predicate AND d.subject_type = f.subject_type AND d.object_type_key = f.object_type_key
      """;

  private final JdbcClient jdbc;

  public FactRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The earliest valid-from among this entity's non-erased facts for a predicate that starts after
   * the given instant. Used to bound a late-arriving state so it cannot overwrite a newer one.
   */
  public java.util.Optional<java.time.Instant> nextValidFromAfter(
      UUID subjectEntityId, String predicate, java.time.Instant after) {
    return jdbc.sql(
            """
            SELECT min(lower(valid_period)) FROM memory.fact
             WHERE tenant_id = :tenant AND subject_entity_id = :subject AND predicate = :predicate
               AND kind = 'ATTRIBUTE' AND erased_at IS NULL AND lower(valid_period) > :after
            """)
        .param("tenant", TenantContext.require())
        .param("subject", subjectEntityId)
        .param("predicate", predicate)
        .param("after", com.continuum.platform.time.TimeSupport.toDb(after))
        .query((rs, n) -> rs.getObject(1, java.time.OffsetDateTime.class))
        .optional()
        .map(java.time.OffsetDateTime::toInstant);
  }

  // ---------------------------------------------------------------- locks

  /**
   * Serialises writes that could supersede each other: one writer per (subject, predicate) at a
   * time.
   */
  public void lockKey(UUID subjectEntityId, String predicate) {
    advisoryLock("fact-key:" + TenantContext.require() + ":" + subjectEntityId + ":" + predicate);
  }

  /** Serialises concurrent writes that reuse the same idempotency key. */
  public void lockIdempotency(String sourceRelationship, String idempotencyKey) {
    advisoryLock(
        "fact-idem:" + TenantContext.require() + ":" + sourceRelationship + ":" + idempotencyKey);
  }

  private void advisoryLock(String key) {
    jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
        .param("key", key)
        .query((rs, i) -> Boolean.TRUE) // the function returns void; only its side effect matters
        .optional();
  }

  // ---------------------------------------------------------------- writes (insert-only)

  public Optional<ExistingByKey> findByIdempotency(
      String sourceRelationship, String idempotencyKey) {
    return jdbc.sql(
            """
            SELECT fact_id, content_hash FROM memory.fact
             WHERE tenant_id = :tenant AND source_relationship = :rel AND idempotency_key = :key
            """)
        .param("tenant", TenantContext.require())
        .param("rel", sourceRelationship)
        .param("key", idempotencyKey)
        .query(
            (rs, i) ->
                new ExistingByKey(rs.getObject("fact_id", UUID.class), rs.getBytes("content_hash")))
        .optional();
  }

  public void insert(NewFact f) {
    jdbc.sql(
            """
            INSERT INTO memory.fact
              (tenant_id, fact_id, kind, subject_entity_id, subject_type, predicate, object_entity_id, object_type,
               value, valid_period, recorded_at, basis, basis_rank, confidence, time_precision,
               source_system_key, source_relationship, source_record_ref, idempotency_key,
               actor_id, actor_type, authorisation_ref, command_id, content_hash)
            VALUES
              (:tenant, :factId, :kind, :subjectId, :subjectType, :predicate, :objectId, :objectType,
               CAST(:value AS jsonb), CAST(:period AS tstzrange), :recordedAt, :basis, :rank, :confidence, :precision,
               :sourceKey, :sourceRelationship, :sourceRef, :idempotencyKey,
               :actorId, :actorType, :authorisationRef, :commandId, :contentHash)
            """)
        .param("tenant", TenantContext.require())
        .param("factId", f.factId())
        .param("kind", f.kind().name())
        .param("subjectId", f.subjectEntityId())
        .param("subjectType", f.subjectType())
        .param("predicate", f.predicate())
        .param("objectId", f.objectEntityId())
        .param("objectType", f.objectType())
        .param("value", f.valueJson())
        .param("period", f.validPeriod().toRangeLiteral())
        .param("recordedAt", TimeSupport.toDb(f.recordedAt()))
        .param("basis", f.basis().name())
        .param("rank", (short) f.basis().rank())
        .param("confidence", f.confidence().name())
        .param("precision", f.timePrecision().name())
        .param("sourceKey", f.sourceSystemKey())
        .param("sourceRelationship", f.sourceRelationship())
        .param("sourceRef", f.sourceRecordRef())
        .param("idempotencyKey", f.idempotencyKey())
        .param("actorId", f.actorId())
        .param("actorType", f.actorType().name())
        .param("authorisationRef", f.authorisationRef())
        .param("commandId", f.commandId())
        .param("contentHash", f.contentHash())
        .update();
  }

  /**
   * Existing facts of the same key that overlap {@code period} in EFFECTIVE valid time (their own
   * valid time minus everything already superseded), one row per contiguous overlapping piece.
   * Excludes the new fact itself.
   *
   * @param objectKey restricts the key to one related object for MANY-cardinality relationships;
   *     null otherwise
   * @param signatureJson the new fact's value (or related object id) as JSON, to detect
   *     disagreement
   */
  public List<Candidate> overlappingCandidates(
      UUID subjectEntityId,
      String predicate,
      UUID objectKey,
      UUID newFactId,
      ValidPeriod period,
      String signatureJson) {
    return jdbc.sql(
            """
            SELECT f.fact_id, f.basis, f.source_relationship,
                   (f.erased_at IS NOT NULL) AS erased,
                   (COALESCE(f.value, to_jsonb(f.object_entity_id::text)) IS DISTINCT FROM CAST(:signature AS jsonb)) AS differs,
                   lower(piece.rng) AS overlap_from, upper(piece.rng) AS overlap_to
              FROM memory.fact f
             CROSS JOIN LATERAL unnest(
                     (f.valid_period::tstzmultirange
                        - COALESCE((SELECT range_agg(s.overlap)
                                      FROM memory.fact_supersession s
                                     WHERE s.tenant_id = f.tenant_id AND s.superseded_fact_id = f.fact_id),
                                   '{}'::tstzmultirange))
                     * CAST(:period AS tstzrange)::tstzmultirange) AS piece(rng)
             WHERE f.tenant_id = :tenant
               AND f.subject_entity_id = :subject
               AND f.predicate = :predicate
               AND f.fact_id <> :newFactId
               AND (CAST(:objectKey AS uuid) IS NULL OR f.object_entity_id = CAST(:objectKey AS uuid))
             ORDER BY f.recorded_at, f.fact_id, lower(piece.rng)
            """)
        .param("signature", signatureJson)
        .param("period", period.toRangeLiteral())
        .param("tenant", TenantContext.require())
        .param("subject", subjectEntityId)
        .param("predicate", predicate)
        .param("newFactId", newFactId)
        .param("objectKey", objectKey)
        .query(
            (rs, i) ->
                new Candidate(
                    rs.getObject("fact_id", UUID.class),
                    Basis.valueOf(rs.getString("basis")),
                    rs.getString("source_relationship"),
                    rs.getBoolean("erased"),
                    rs.getBoolean("differs"),
                    instant(rs, "overlap_from"),
                    instant(rs, "overlap_to")))
        .list();
  }

  public void insertSupersession(
      UUID supersededFactId,
      UUID supersedingFactId,
      Instant overlapFrom,
      Instant overlapTo,
      String reason,
      Instant recordedAt,
      UUID actorId,
      String authorisationRef,
      UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO memory.fact_supersession
              (tenant_id, superseded_fact_id, superseding_fact_id, overlap, reason, recorded_at,
               actor_id, authorisation_ref, command_id)
            VALUES
              (:tenant, :superseded, :superseding, CAST(:overlap AS tstzrange), :reason, :recordedAt,
               :actorId, :authorisationRef, :commandId)
            """)
        .param("tenant", TenantContext.require())
        .param("superseded", supersededFactId)
        .param("superseding", supersedingFactId)
        .param("overlap", ValidPeriod.rangeLiteral(overlapFrom, overlapTo))
        .param("reason", reason)
        .param("recordedAt", TimeSupport.toDb(recordedAt))
        .param("actorId", actorId)
        .param("authorisationRef", authorisationRef)
        .param("commandId", commandId)
        .update();
  }

  public void insertConflict(
      UUID existingFactId,
      UUID newFactId,
      Instant overlapFrom,
      Instant overlapTo,
      String kind,
      Instant recordedAt,
      UUID commandId) {
    jdbc.sql(
            """
            INSERT INTO memory.fact_conflict
              (tenant_id, existing_fact_id, new_fact_id, overlap, kind, recorded_at, command_id)
            VALUES
              (:tenant, :existing, :new, CAST(:overlap AS tstzrange), :kind, :recordedAt, :commandId)
            """)
        .param("tenant", TenantContext.require())
        .param("existing", existingFactId)
        .param("new", newFactId)
        .param("overlap", ValidPeriod.rangeLiteral(overlapFrom, overlapTo))
        .param("kind", kind)
        .param("recordedAt", TimeSupport.toDb(recordedAt))
        .param("commandId", commandId)
        .update();
  }

  public void linkEvidence(UUID factId, UUID evidenceId) {
    jdbc.sql(
            """
            INSERT INTO memory.fact_evidence (tenant_id, fact_id, evidence_id)
            VALUES (:tenant, :fact, :evidence) ON CONFLICT DO NOTHING
            """)
        .param("tenant", TenantContext.require())
        .param("fact", factId)
        .param("evidence", evidenceId)
        .update();
  }

  public void insertDependency(UUID conclusionFactId, UUID inputFactId, Instant recordedAt) {
    jdbc.sql(
            """
            INSERT INTO memory.conclusion_dependency (tenant_id, conclusion_fact_id, input_fact_id, recorded_at)
            VALUES (:tenant, :conclusion, :input, :recordedAt)
            """)
        .param("tenant", TenantContext.require())
        .param("conclusion", conclusionFactId)
        .param("input", inputFactId)
        .param("recordedAt", TimeSupport.toDb(recordedAt))
        .update();
  }

  public long countExisting(Collection<UUID> factIds) {
    if (factIds.isEmpty()) {
      return 0;
    }
    return jdbc.sql(
            "SELECT count(*) FROM memory.fact WHERE tenant_id = :tenant AND fact_id IN (:ids)")
        .param("tenant", TenantContext.require())
        .param("ids", factIds)
        .query(Long.class)
        .single();
  }

  public long countExistingEvidence(Collection<UUID> evidenceIds) {
    if (evidenceIds.isEmpty()) {
      return 0;
    }
    return jdbc.sql(
            "SELECT count(*) FROM memory.evidence WHERE tenant_id = :tenant AND evidence_id IN (:ids)")
        .param("tenant", TenantContext.require())
        .param("ids", evidenceIds)
        .query(Long.class)
        .single();
  }

  // ---------------------------------------------------------------- reads

  /**
   * Facts of an entity whose VALID time contains {@code validAt}, whenever they were recorded, each
   * annotated with when it was superseded for that instant as of {@code knownAt} and after {@code
   * knownAt}. Classification and resolution happen in {@code FactResolver}.
   */
  public List<FactView> pointInTime(
      UUID entityId, boolean incoming, Instant validAt, Instant knownAt) {
    return pointInTime(entityId, incoming, validAt, knownAt, null);
  }

  /**
   * As {@link #pointInTime(UUID, boolean, Instant, Instant)}, restricted to one predicate when
   * {@code predicate} is not null. Resolution groups facts by predicate (and by object for
   * many-valued predicates), so restricting the rows before resolution gives exactly the entries of
   * that predicate that resolving all rows and filtering afterwards would give; it only avoids
   * fetching and resolving the others (a hub entity can have ten thousand incoming facts).
   */
  public List<FactView> pointInTime(
      UUID entityId, boolean incoming, Instant validAt, Instant knownAt, String predicate) {
    String sql = pointInTimeSql(incoming, predicate != null);
    var spec =
        jdbc.sql(sql)
            .param("tenant", TenantContext.require())
            .param("entity", entityId)
            .param("validAt", TimeSupport.toDb(validAt))
            .param("knownAt", TimeSupport.toDb(knownAt));
    if (predicate != null) {
      spec = spec.param("predicate", predicate);
    }
    return spec.query((rs, i) -> mapFact(rs, true)).list();
  }

  /**
   * The point-in-time query for one entity (outgoing: the entity is the subject; incoming: it is
   * the object). Public so that the benchmark can run EXPLAIN on exactly the SQL that production
   * executes. Named parameters: tenant, entity, validAt, knownAt.
   */
  public static String pointInTimeSql(boolean incoming) {
    return pointInTimeSql(incoming, false);
  }

  /** As above; with {@code byPredicate} the statement also takes the named parameter predicate. */
  public static String pointInTimeSql(boolean incoming, boolean byPredicate) {
    String entityPredicate =
        incoming ? "f.object_entity_id = :entity" : "f.subject_entity_id = :entity";
    return "SELECT "
        + FACT_COLUMNS
        + ", (SELECT min(s.recorded_at) FROM memory.fact_supersession s"
        + "     WHERE s.tenant_id = f.tenant_id AND s.superseded_fact_id = f.fact_id"
        + "       AND s.overlap @> CAST(:validAt AS timestamptz) AND s.recorded_at <= CAST(:knownAt AS timestamptz))"
        + "   AS superseded_at_known"
        + ", (SELECT min(s.recorded_at) FROM memory.fact_supersession s"
        + "     WHERE s.tenant_id = f.tenant_id AND s.superseded_fact_id = f.fact_id"
        + "       AND s.overlap @> CAST(:validAt AS timestamptz) AND s.recorded_at > CAST(:knownAt AS timestamptz))"
        + "   AS superseded_later_at "
        + FACT_JOIN
        + " WHERE f.tenant_id = :tenant AND "
        + entityPredicate
        + (byPredicate ? " AND f.predicate = :predicate" : "")
        + " AND f.valid_period @> CAST(:validAt AS timestamptz)"
        + " ORDER BY f.recorded_at, f.fact_id";
  }

  public Optional<FactView> findById(UUID factId) {
    String sql =
        "SELECT "
            + FACT_COLUMNS
            + " "
            + FACT_JOIN
            + " WHERE f.tenant_id = :tenant AND f.fact_id = :id";
    return jdbc.sql(sql)
        .param("tenant", TenantContext.require())
        .param("id", factId)
        .query((rs, i) -> mapFact(rs, false))
        .optional();
  }

  public List<SupersessionView> supersessionsInvolving(UUID factId) {
    return jdbc.sql(
            """
            SELECT supersession_id, superseded_fact_id, superseding_fact_id,
                   lower(overlap) AS overlap_from, upper(overlap) AS overlap_to,
                   reason, recorded_at, authorisation_ref
              FROM memory.fact_supersession
             WHERE tenant_id = :tenant AND (superseded_fact_id = :id OR superseding_fact_id = :id)
             ORDER BY recorded_at, supersession_id
            """)
        .param("tenant", TenantContext.require())
        .param("id", factId)
        .query(
            (rs, i) ->
                new SupersessionView(
                    rs.getObject("supersession_id", UUID.class),
                    rs.getObject("superseded_fact_id", UUID.class),
                    rs.getObject("superseding_fact_id", UUID.class),
                    instant(rs, "overlap_from"),
                    instant(rs, "overlap_to"),
                    rs.getString("reason"),
                    instant(rs, "recorded_at"),
                    rs.getString("authorisation_ref")))
        .list();
  }

  public List<ConflictView> conflictsInvolving(UUID factId) {
    return jdbc.sql(
            """
            SELECT conflict_id, existing_fact_id, new_fact_id,
                   lower(overlap) AS overlap_from, upper(overlap) AS overlap_to, kind, recorded_at
              FROM memory.fact_conflict
             WHERE tenant_id = :tenant AND (existing_fact_id = :id OR new_fact_id = :id)
             ORDER BY recorded_at, conflict_id
            """)
        .param("tenant", TenantContext.require())
        .param("id", factId)
        .query(
            (rs, i) ->
                new ConflictView(
                    rs.getObject("conflict_id", UUID.class),
                    rs.getObject("existing_fact_id", UUID.class),
                    rs.getObject("new_fact_id", UUID.class),
                    instant(rs, "overlap_from"),
                    instant(rs, "overlap_to"),
                    rs.getString("kind"),
                    instant(rs, "recorded_at")))
        .list();
  }

  public List<UUID> dependencies(UUID conclusionFactId) {
    return jdbc.sql(
            """
            SELECT input_fact_id FROM memory.conclusion_dependency
             WHERE tenant_id = :tenant AND conclusion_fact_id = :id ORDER BY input_fact_id
            """)
        .param("tenant", TenantContext.require())
        .param("id", conclusionFactId)
        .query((rs, i) -> rs.getObject("input_fact_id", UUID.class))
        .list();
  }

  public List<UUID> evidenceOf(UUID factId) {
    return jdbc.sql(
            """
            SELECT evidence_id FROM memory.fact_evidence
             WHERE tenant_id = :tenant AND fact_id = :id ORDER BY evidence_id
            """)
        .param("tenant", TenantContext.require())
        .param("id", factId)
        .query((rs, i) -> rs.getObject("evidence_id", UUID.class))
        .list();
  }

  public List<StaleConclusion> staleConclusions(int limit) {
    return jdbc.sql(
            """
            SELECT fl.conclusion_fact_id, f.subject_entity_id, f.predicate, f.basis,
                   fl.cause_fact_id, fl.recorded_at AS flagged_at
              FROM memory.conclusion_stale_flag fl
              JOIN memory.fact f ON f.tenant_id = fl.tenant_id AND f.fact_id = fl.conclusion_fact_id
             WHERE fl.tenant_id = :tenant
             ORDER BY fl.recorded_at, fl.flag_id
             LIMIT :limit
            """)
        .param("tenant", TenantContext.require())
        .param("limit", limit)
        .query(
            (rs, i) ->
                new StaleConclusion(
                    rs.getObject("conclusion_fact_id", UUID.class),
                    rs.getObject("subject_entity_id", UUID.class),
                    rs.getString("predicate"),
                    Basis.valueOf(rs.getString("basis")),
                    rs.getObject("cause_fact_id", UUID.class),
                    instant(rs, "flagged_at")))
        .list();
  }

  /**
   * Flags every conclusion that depends on any of the superseded facts. One set-based, idempotent
   * statement (a conclusion is flagged at most once per cause), so a thousand dependents cost one
   * round trip.
   */
  public int flagStale(
      Collection<UUID> supersededFactIds, UUID causeFactId, Instant recordedAt, UUID commandId) {
    if (supersededFactIds.isEmpty()) {
      return 0;
    }
    return jdbc.sql(
            """
            INSERT INTO memory.conclusion_stale_flag
              (tenant_id, conclusion_fact_id, cause_fact_id, reason, recorded_at, command_id)
            SELECT DISTINCT d.tenant_id, d.conclusion_fact_id, :cause, 'INPUT_SUPERSEDED', :recordedAt, :commandId
              FROM memory.conclusion_dependency d
             WHERE d.tenant_id = :tenant AND d.input_fact_id IN (:superseded)
            ON CONFLICT (tenant_id, conclusion_fact_id, cause_fact_id) DO NOTHING
            """)
        .param("tenant", TenantContext.require())
        .param("cause", causeFactId)
        .param("recordedAt", TimeSupport.toDb(recordedAt))
        .param("commandId", commandId)
        .param("superseded", supersededFactIds)
        .update();
  }

  public record RecordedFact(
      UUID factId,
      UUID subjectEntityId,
      UUID objectEntityId,
      String predicate,
      java.time.Instant recordedAt) {}

  /** Facts of the given predicates recorded in [from, to), oldest first, for dry-run and replay. */
  public List<RecordedFact> recordedBetween(
      Collection<String> predicates, java.time.Instant from, java.time.Instant to, int limit) {
    return jdbc.sql(
            """
            SELECT fact_id, subject_entity_id, object_entity_id, predicate, recorded_at
              FROM memory.fact
             WHERE tenant_id = :tenant AND predicate IN (:predicates)
               AND recorded_at >= :from AND recorded_at < :to
             ORDER BY recorded_at, fact_id
             LIMIT :limit
            """)
        .param("tenant", TenantContext.require())
        .param("predicates", predicates)
        .param("from", TimeSupport.toDb(from))
        .param("to", TimeSupport.toDb(to))
        .param("limit", limit)
        .query(
            (rs, i) ->
                new RecordedFact(
                    rs.getObject(1, UUID.class),
                    rs.getObject(2, UUID.class),
                    rs.getObject(3, UUID.class),
                    rs.getString(4),
                    instant(rs, "recorded_at")))
        .list();
  }

  /** Conclusions flagged by one command for one cause, so the flagging can be announced. */
  public List<UUID> conclusionsFlaggedBy(UUID causeFactId, UUID commandId) {
    return jdbc.sql(
            """
            SELECT conclusion_fact_id FROM memory.conclusion_stale_flag
             WHERE tenant_id = :tenant AND cause_fact_id = :cause AND command_id = :cmd
             ORDER BY conclusion_fact_id
            """)
        .param("tenant", TenantContext.require())
        .param("cause", causeFactId)
        .param("cmd", commandId)
        .query(UUID.class)
        .list();
  }

  // ---------------------------------------------------------------- mapping

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    return TimeSupport.fromDb(rs.getObject(column, OffsetDateTime.class));
  }

  private static FactView mapFact(ResultSet rs, boolean withSupersession) throws SQLException {
    return new FactView(
        rs.getObject("fact_id", UUID.class),
        FactKind.valueOf(rs.getString("kind")),
        rs.getObject("subject_entity_id", UUID.class),
        rs.getString("subject_type"),
        rs.getString("predicate"),
        rs.getObject("object_entity_id", UUID.class),
        rs.getString("object_type"),
        rs.getString("value_json"),
        instant(rs, "valid_from"),
        instant(rs, "valid_to"),
        instant(rs, "recorded_at"),
        Basis.valueOf(rs.getString("basis")),
        Confidence.valueOf(rs.getString("confidence")),
        TimePrecision.valueOf(rs.getString("time_precision")),
        rs.getString("source_system_key"),
        rs.getString("source_record_ref"),
        rs.getObject("actor_id", UUID.class),
        ActorType.valueOf(rs.getString("actor_type")),
        rs.getString("authorisation_ref"),
        rs.getObject("command_id", UUID.class),
        rs.getBoolean("erased"),
        Cardinality.valueOf(rs.getString("cardinality")),
        withSupersession ? instant(rs, "superseded_at_known") : null,
        withSupersession ? instant(rs, "superseded_later_at") : null);
  }

  /**
   * Every distinct string value of the given personal attributes ({@code "SUBJECT_TYPE|predicate"})
   * in the current tenant, current and historical, erased values excluded, newest first, at most
   * {@code limit}. Used to keep the names of people who are not part of a context package out of
   * free text sent to a model provider.
   */
  public List<com.continuum.memory.domain.PersonalValue> personalStringValues(
      java.util.Collection<String> keys, int limit) {
    if (keys.isEmpty()) {
      return List.of();
    }
    return jdbc.sql(
            """
            SELECT k, v FROM (
              SELECT f.subject_type || '|' || f.predicate AS k, f.value #>> '{}' AS v,
                     max(f.recorded_at) AS last_recorded
                FROM memory.fact f
               WHERE f.tenant_id = :tenant
                 AND f.kind = 'ATTRIBUTE'
                 AND f.erased_at IS NULL
                 AND jsonb_typeof(f.value) = 'string'
                 AND f.subject_type || '|' || f.predicate IN (:keys)
               GROUP BY 1, 2) d
             ORDER BY last_recorded DESC
             LIMIT :limit
            """)
        .param("tenant", TenantContext.require())
        .param("keys", List.copyOf(keys))
        .param("limit", limit)
        .query(
            (rs, i) ->
                new com.continuum.memory.domain.PersonalValue(rs.getString("k"), rs.getString("v")))
        .list();
  }
}
