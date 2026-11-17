-- V024: personal-data erasure reaches AI feedback corrections (post-audit fix, reviewer finding D5).
--
-- The Phase 5 specification (section 7.9) says that correction text typed by a person into AI feedback is
-- covered by the erasure function, because it is free text and may name the data subject. V023 made
-- enrichment.feedback append-only and nothing cleared it. This migration:
--
-- * adds the erasure marker columns to enrichment.feedback;
-- * replaces its append-only trigger with a guard that allows exactly one change: the erasure role clearing
--   correction_text and setting the marker, every other column unchanged; DELETE stays impossible;
-- * adds enrichment.erase_feedback_corrections(request), a SECURITY DEFINER function owned by the NOLOGIN
--   erasure role, which clears the correction text of every feedback row on an enrichment whose context
--   package referred to an entity in the erasure scope (the same scope as memory.erase_subject).
--
-- Packages, raw outputs and enrichments are not touched: they hold aliases, pseudonyms and redaction markers,
-- not personal values (D5-13; since this change the context packager also redacts the names and identifiers
-- the tenant's memory holds wherever they appear in free text). Limits are those of V010: live tables only,
-- not backups, WAL, replicas or logs.

ALTER TABLE enrichment.feedback
  ADD COLUMN correction_erased_at timestamptz,
  ADD COLUMN erasure_request_id   uuid;

DROP TRIGGER feedback_append_only ON enrichment.feedback;

CREATE FUNCTION enrichment.feedback_update_guard() RETURNS trigger
  LANGUAGE plpgsql
  AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    RAISE EXCEPTION 'enrichment.feedback is append-only: DELETE rejected' USING ERRCODE = '55000';
  END IF;
  IF current_user <> 'continuum_eraser' THEN
    RAISE EXCEPTION 'enrichment.feedback is append-only: UPDATE rejected' USING ERRCODE = '55000';
  END IF;
  IF OLD.correction_erased_at IS NOT NULL
     OR NEW.correction_erased_at IS NULL
     OR NEW.erasure_request_id IS NULL
     OR NEW.correction_text IS NOT NULL
     OR (NEW.tenant_id, NEW.feedback_id, NEW.enrichment_id, NEW.statement_id, NEW.rating, NEW.rater_id,
         NEW.rated_at, NEW.blind_session_id, NEW.command_id)
        IS DISTINCT FROM
        (OLD.tenant_id, OLD.feedback_id, OLD.enrichment_id, OLD.statement_id, OLD.rating, OLD.rater_id,
         OLD.rated_at, OLD.blind_session_id, OLD.command_id)
  THEN
    RAISE EXCEPTION 'enrichment.feedback UPDATE is restricted to controlled erasure of correction text'
      USING ERRCODE = '55000';
  END IF;
  RETURN NEW;
END
$$;

CREATE TRIGGER feedback_update_guard BEFORE UPDATE OR DELETE ON enrichment.feedback
  FOR EACH ROW EXECUTE FUNCTION enrichment.feedback_update_guard();
CREATE TRIGGER feedback_no_truncate BEFORE TRUNCATE ON enrichment.feedback
  FOR EACH STATEMENT EXECUTE FUNCTION platform.reject_mutation();

GRANT USAGE ON SCHEMA enrichment TO continuum_eraser;
GRANT SELECT ON enrichment.feedback, enrichment.enrichment, enrichment.context_package TO continuum_eraser;
GRANT UPDATE (correction_text, correction_erased_at, erasure_request_id) ON enrichment.feedback TO continuum_eraser;

CREATE POLICY feedback_eraser_select ON enrichment.feedback
  FOR SELECT TO continuum_eraser USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY feedback_eraser_update ON enrichment.feedback
  FOR UPDATE TO continuum_eraser
  USING (tenant_id = (SELECT platform.current_tenant_id()))
  WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY enrichment_eraser_select ON enrichment.enrichment
  FOR SELECT TO continuum_eraser USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY context_package_eraser_select ON enrichment.context_package
  FOR SELECT TO continuum_eraser USING (tenant_id = (SELECT platform.current_tenant_id()));

CREATE FUNCTION enrichment.erase_feedback_corrections(p_request_id uuid)
  RETURNS integer
  LANGUAGE plpgsql SECURITY DEFINER
  SET search_path = pg_catalog, enrichment, memory, platform
  AS $$
DECLARE
  v_tenant  uuid := platform.current_tenant_id();
  v_subject uuid;
  v_scope   text[];
  v_now     timestamptz := clock_timestamp();
  v_count   integer;
BEGIN
  IF v_tenant IS NULL THEN
    RAISE EXCEPTION 'tenant context required' USING ERRCODE = '42501';
  END IF;
  SELECT r.subject_entity_id INTO v_subject
    FROM memory.erasure_request r
   WHERE r.tenant_id = v_tenant AND r.request_id = p_request_id;
  IF v_subject IS NULL THEN
    RAISE EXCEPTION 'erasure request not found in this tenant' USING ERRCODE = 'P0002';
  END IF;

  -- The same scope as memory.erase_subject: the subject and erasure-cascade relationships, depth 3.
  WITH RECURSIVE scope (entity_id, depth) AS (
    SELECT v_subject, 0
    UNION
    SELECT f.object_entity_id, s.depth + 1
      FROM scope s
      JOIN memory.fact f ON f.tenant_id = v_tenant AND f.subject_entity_id = s.entity_id AND f.kind = 'RELATIONSHIP'
      JOIN memory.predicate_def d ON d.predicate = f.predicate AND d.subject_type = f.subject_type
                                 AND d.object_type_key = f.object_type_key AND d.erasure_cascade
     WHERE s.depth < 3
  )
  SELECT array_agg(DISTINCT entity_id::text) INTO v_scope FROM scope;

  UPDATE enrichment.feedback fb
     SET correction_text = NULL, correction_erased_at = v_now, erasure_request_id = p_request_id
   WHERE fb.tenant_id = v_tenant
     AND fb.correction_text IS NOT NULL
     AND fb.correction_erased_at IS NULL
     AND EXISTS (
           SELECT 1
             FROM enrichment.enrichment e
             JOIN enrichment.context_package p
               ON p.tenant_id = e.tenant_id AND p.package_id = e.package_id
            CROSS JOIN LATERAL jsonb_each(p.alias_map) a(alias, item)
            WHERE e.tenant_id = fb.tenant_id AND e.enrichment_id = fb.enrichment_id
              AND (a.item ->> 'id' = ANY (v_scope) OR a.item ->> 'entityId' = ANY (v_scope)));
  GET DIAGNOSTICS v_count = ROW_COUNT;
  RETURN v_count;
END
$$;

GRANT CREATE ON SCHEMA enrichment TO continuum_eraser;
ALTER FUNCTION enrichment.erase_feedback_corrections(uuid) OWNER TO continuum_eraser;
REVOKE CREATE ON SCHEMA enrichment FROM continuum_eraser;

REVOKE ALL ON FUNCTION enrichment.erase_feedback_corrections(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION enrichment.erase_feedback_corrections(uuid) TO continuum_app;
