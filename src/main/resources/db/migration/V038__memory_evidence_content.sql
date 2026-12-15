-- V038: retained content for memory evidence (FR-M-11; ADR-026 option A, extended from assurance evidence to memory
-- evidence; the gap recorded in PHASE_1_REPORT.md section 1).
--
-- Until now memory.evidence was a REFERENCE only: V007's CHECK constraints forced hash_verified = false and
-- storage_status = 'REFERENCE_ONLY'. This migration (a forward change; V007 is not edited) allows a second kind of
-- row, written only by the evidence service:
--   * storage_status 'RETAINED': CONTINUUM received the bytes, computed their SHA-256 itself (hash_verified = true),
--     and stored them sealed (SecretBox, AES-256-GCM, versioned key, bound to tenant, evidence id and digest) in
--     memory.evidence_content. content_type and size_bytes describe the bytes.
--   * storage_status 'REFERENCE_ONLY': unchanged meaning; hash_verified stays false and no content exists.
-- The constraint below makes the two kinds impossible to mix up.
--
-- memory.evidence_content mirrors assurance.evidence_content (V029): the application role may INSERT but not
-- read it; only the payload role reads it (sealed bytes, under row-level security); nobody updates it; only the
-- erasure role deletes it, through memory.erase_evidence_content(), when a personal-data erasure reaches the
-- evidence's data subject. Limits are those of V010: live tables only, not backups, WAL, replicas or logs.

ALTER TABLE memory.evidence DROP CONSTRAINT evidence_hash_verified_check;
ALTER TABLE memory.evidence DROP CONSTRAINT evidence_storage_status_check;
ALTER TABLE memory.evidence
  ADD COLUMN content_type text,
  ADD COLUMN size_bytes   bigint;
ALTER TABLE memory.evidence ADD CONSTRAINT evidence_storage_kind CHECK (
  (storage_status = 'REFERENCE_ONLY' AND hash_verified = false AND content_type IS NULL AND size_bytes IS NULL)
  OR
  (storage_status = 'RETAINED' AND hash_verified = true
   AND content_type IN ('application/pdf', 'image/png', 'image/jpeg', 'text/plain', 'text/csv', 'application/json')
   AND size_bytes > 0
   AND (content_hash IS NOT NULL OR erased_at IS NOT NULL))
);

CREATE TABLE memory.evidence_content (
  tenant_id   uuid  NOT NULL,
  evidence_id uuid  NOT NULL,
  sealed      bytea NOT NULL,
  key_ref     text  NOT NULL,
  PRIMARY KEY (tenant_id, evidence_id),
  FOREIGN KEY (tenant_id, evidence_id) REFERENCES memory.evidence (tenant_id, evidence_id)
);

ALTER TABLE memory.evidence_content ENABLE ROW LEVEL SECURITY;
ALTER TABLE memory.evidence_content FORCE ROW LEVEL SECURITY;
CREATE POLICY evidence_content_isolation_insert ON memory.evidence_content
  FOR INSERT TO continuum_app WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY evidence_content_payload_read ON memory.evidence_content
  FOR SELECT TO continuum_payload USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY evidence_content_eraser_select ON memory.evidence_content
  FOR SELECT TO continuum_eraser USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY evidence_content_eraser_delete ON memory.evidence_content
  FOR DELETE TO continuum_eraser USING (tenant_id = (SELECT platform.current_tenant_id()));
GRANT INSERT ON memory.evidence_content TO continuum_app;
-- The payload role reaches the memory schema for this one table only (no other memory grant exists for it).
GRANT USAGE ON SCHEMA memory TO continuum_payload;
GRANT SELECT ON memory.evidence_content TO continuum_payload;
GRANT SELECT, DELETE ON memory.evidence_content TO continuum_eraser;

CREATE FUNCTION memory.evidence_content_guard() RETURNS trigger
  LANGUAGE plpgsql
  AS $$
BEGIN
  IF TG_OP = 'DELETE' AND current_user = 'continuum_eraser' THEN
    RETURN OLD;
  END IF;
  RAISE EXCEPTION 'memory.evidence_content is append-only; rows are removed only by memory.erase_evidence_content()'
    USING ERRCODE = '55000';
END
$$;
CREATE TRIGGER evidence_content_guard BEFORE UPDATE OR DELETE ON memory.evidence_content
  FOR EACH ROW EXECUTE FUNCTION memory.evidence_content_guard();
CREATE TRIGGER evidence_content_no_truncate BEFORE TRUNCATE ON memory.evidence_content
  FOR EACH STATEMENT EXECUTE FUNCTION platform.reject_mutation();

-- Runs after memory.erase_subject (same command, same transaction): deletes the retained bytes of every evidence row
-- that erasure request cleared. What remains is the row with its personal fields and digest cleared (V010).
CREATE FUNCTION memory.erase_evidence_content(p_request_id uuid)
  RETURNS integer
  LANGUAGE plpgsql SECURITY DEFINER
  SET search_path = pg_catalog, memory, platform
  AS $$
DECLARE
  v_tenant uuid := platform.current_tenant_id();
  v_count  integer;
BEGIN
  IF v_tenant IS NULL THEN
    RAISE EXCEPTION 'tenant context required' USING ERRCODE = '42501';
  END IF;
  DELETE FROM memory.evidence_content c
   USING memory.evidence e
   WHERE c.tenant_id = v_tenant AND e.tenant_id = v_tenant
     AND c.evidence_id = e.evidence_id
     AND e.erasure_request_id = p_request_id;
  GET DIAGNOSTICS v_count = ROW_COUNT;
  RETURN v_count;
END
$$;

GRANT CREATE ON SCHEMA memory TO continuum_eraser;
ALTER FUNCTION memory.erase_evidence_content(uuid) OWNER TO continuum_eraser;
REVOKE CREATE ON SCHEMA memory FROM continuum_eraser;
REVOKE ALL ON FUNCTION memory.erase_evidence_content(uuid) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION memory.erase_evidence_content(uuid) TO continuum_app;

-- Reading retained bytes is a separate right from reading evidence metadata: the AI actor may read metadata
-- (V023 rule 129) but never the bytes. New tenants receive these rules from the template; existing tenants
-- receive them through the audited policy rollout (platform.policy_rollout), as for V036 and V037.
INSERT INTO platform.policy_template_rule (rule_no, role, action, effect, condition) VALUES
  (388, 'analyst',          'memory.evidence.content.read', 'ALLOW', '{"actorType":["HUMAN"]}'),
  (389, 'action_owner',     'memory.evidence.content.read', 'ALLOW', '{"actorType":["HUMAN"]}'),
  (390, 'verifier',         'memory.evidence.content.read', 'ALLOW', '{"actorType":["HUMAN"]}'),
  (391, 'auditor_readonly', 'memory.evidence.content.read', 'ALLOW', '{"actorType":["HUMAN"]}'),
  (392, 'tenant_admin',     'memory.evidence.content.read', 'ALLOW', '{"actorType":["HUMAN"]}'),
  (393, 'ai_system',        'memory.evidence.content.read', 'DENY',  '{}');
