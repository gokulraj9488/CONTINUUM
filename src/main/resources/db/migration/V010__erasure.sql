-- V010: controlled personal-data erasure (SEC-72, FR-M-09, approved erasure decision).
--
-- * The application role has NO general UPDATE or DELETE privilege on any memory table.
-- * An erasure is first recorded as an insert-only erasure_request (who, why, legal basis reference), then
--   executed by memory.erase_subject(), a SECURITY DEFINER function owned by the NOLOGIN role
--   continuum_eraser. That role has column-level UPDATE only on the personal-content columns of facts and
--   evidence metadata, and the guard triggers (V007, V008) reject every other change.
-- * Erasure physically clears personal content in the live tables. It does NOT reach database backups, WAL
--   archives, replicas, dead tuples awaiting vacuum, application logs, or copies held in external systems.
--   Those limits are documented in PHASE2_SECURITY_REVIEW.md and must be handled operationally.

CREATE TABLE memory.erasure_request (
  tenant_id             uuid        NOT NULL REFERENCES platform.tenant (id),
  request_id            uuid        NOT NULL DEFAULT gen_random_uuid(),
  subject_entity_id     uuid        NOT NULL,
  requested_by          uuid        NOT NULL,
  reason                text        NOT NULL CHECK (length(reason) BETWEEN 1 AND 1000),
  legal_basis_reference text        NOT NULL CHECK (length(legal_basis_reference) BETWEEN 1 AND 500),
  recorded_at           timestamptz NOT NULL,
  command_id            uuid        NOT NULL,
  PRIMARY KEY (tenant_id, request_id),
  FOREIGN KEY (tenant_id, subject_entity_id) REFERENCES memory.entity (tenant_id, id)
);

CREATE TABLE memory.erasure_result (
  tenant_id         uuid        NOT NULL REFERENCES platform.tenant (id),
  request_id        uuid        NOT NULL,
  completed_at      timestamptz NOT NULL,
  entities_in_scope integer     NOT NULL,
  facts_cleared     integer     NOT NULL,
  evidence_cleared  integer     NOT NULL,
  PRIMARY KEY (tenant_id, request_id),
  FOREIGN KEY (tenant_id, request_id) REFERENCES memory.erasure_request (tenant_id, request_id)
);

ALTER TABLE memory.erasure_request ENABLE ROW LEVEL SECURITY;
ALTER TABLE memory.erasure_request FORCE ROW LEVEL SECURITY;
ALTER TABLE memory.erasure_result  ENABLE ROW LEVEL SECURITY;
ALTER TABLE memory.erasure_result  FORCE ROW LEVEL SECURITY;

CREATE POLICY erasure_request_isolation_select ON memory.erasure_request
  FOR SELECT TO continuum_app, continuum_eraser USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY erasure_request_isolation_insert ON memory.erasure_request
  FOR INSERT TO continuum_app WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY erasure_result_isolation_select ON memory.erasure_result
  FOR SELECT TO continuum_app, continuum_eraser USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY erasure_result_eraser_insert ON memory.erasure_result
  FOR INSERT TO continuum_eraser WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));

GRANT SELECT, INSERT ON memory.erasure_request TO continuum_app;
GRANT SELECT ON memory.erasure_request TO continuum_eraser;
GRANT SELECT ON memory.erasure_result TO continuum_app;
GRANT SELECT, INSERT ON memory.erasure_result TO continuum_eraser;

CREATE TRIGGER erasure_request_append_only BEFORE UPDATE OR DELETE ON memory.erasure_request
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
CREATE TRIGGER erasure_result_append_only BEFORE UPDATE OR DELETE ON memory.erasure_result
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();

CREATE FUNCTION memory.erase_subject(p_request_id uuid)
  RETURNS TABLE (entities_in_scope integer, facts_cleared integer, evidence_cleared integer)
  LANGUAGE plpgsql SECURITY DEFINER
  SET search_path = pg_catalog, memory, platform
  AS $$
DECLARE
  v_tenant   uuid := platform.current_tenant_id();
  v_subject  uuid;
  v_scope    uuid[];
  v_now      timestamptz := clock_timestamp();
  v_facts    integer;
  v_evidence integer;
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
  IF EXISTS (SELECT 1 FROM memory.erasure_result x WHERE x.tenant_id = v_tenant AND x.request_id = p_request_id) THEN
    RAISE EXCEPTION 'erasure request already executed' USING ERRCODE = '23505';
  END IF;

  -- Scope: the subject plus entities reached through erasure-cascade relationships (any point in time).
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
  SELECT array_agg(DISTINCT entity_id) INTO v_scope FROM scope;

  UPDATE memory.fact f
     SET value = CASE WHEN f.subject_entity_id = ANY (v_scope) AND d.personal_data THEN NULL ELSE f.value END,
         source_record_ref = NULL,
         content_hash = NULL,
         erased_at = v_now,
         erasure_request_id = p_request_id
    FROM memory.predicate_def d
   WHERE d.predicate = f.predicate AND d.subject_type = f.subject_type AND d.object_type_key = f.object_type_key
     AND f.tenant_id = v_tenant
     AND f.erased_at IS NULL
     AND ((f.subject_entity_id = ANY (v_scope) AND d.personal_data)
          OR ((f.subject_entity_id = ANY (v_scope) OR f.object_entity_id = ANY (v_scope))
              AND f.source_record_ref IS NOT NULL));
  GET DIAGNOSTICS v_facts = ROW_COUNT;

  UPDATE memory.evidence e
     SET title = NULL, description = NULL, source_reference = NULL,
         content_hash = NULL, content_hash_algorithm = NULL,
         erased_at = v_now, erasure_request_id = p_request_id
   WHERE e.tenant_id = v_tenant AND e.subject_entity_id = ANY (v_scope) AND e.erased_at IS NULL;
  GET DIAGNOSTICS v_evidence = ROW_COUNT;

  INSERT INTO memory.erasure_result (tenant_id, request_id, completed_at, entities_in_scope, facts_cleared, evidence_cleared)
    VALUES (v_tenant, p_request_id, v_now, COALESCE(cardinality(v_scope), 0), v_facts, v_evidence);

  RETURN QUERY SELECT COALESCE(cardinality(v_scope), 0), v_facts, v_evidence;
END
$$;

-- Hand ownership to the NOLOGIN erasure role (needs transient CREATE on the schema), then close the grant.
GRANT CREATE ON SCHEMA memory TO continuum_eraser;
ALTER FUNCTION memory.erase_subject(uuid) OWNER TO continuum_eraser;
REVOKE CREATE ON SCHEMA memory FROM continuum_eraser;

REVOKE ALL ON FUNCTION memory.erase_subject(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION memory.erase_subject(uuid) TO continuum_app;
