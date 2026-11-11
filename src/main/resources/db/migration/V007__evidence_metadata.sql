-- V007: evidence METADATA only (FR-M-11, decision B7).
--
-- This table records that someone REFERS to an artefact. It does not store the artefact, and it does not
-- assert that the artefact was retained, fetched or verified. The CHECK constraints below make that
-- impossible to misrepresent in Phase 2: hash_verified is always false and storage_status is always
-- REFERENCE_ONLY. content_hash is whatever the registering actor declared.

CREATE TABLE memory.evidence (
  tenant_id            uuid        NOT NULL,
  evidence_id          uuid        NOT NULL,
  entity_type          text        NOT NULL DEFAULT 'EVIDENCE' CHECK (entity_type = 'EVIDENCE'),
  evidence_type        text        NOT NULL CHECK (evidence_type IN
                         ('DOCUMENT', 'SCREENSHOT', 'CONNECTOR_SNAPSHOT', 'LOG_EXTRACT', 'ATTESTATION', 'OTHER')),
  title                text,
  description          text,
  source_system_key    text        NOT NULL CHECK (source_system_key ~ '^[a-z0-9][a-z0-9._:-]{0,127}$'),
  source_reference     text,
  content_hash         bytea       CHECK (content_hash IS NULL OR length(content_hash) = 32),
  content_hash_algorithm text      CHECK (content_hash_algorithm IS NULL OR content_hash_algorithm = 'SHA-256'),
  hash_verified        boolean     NOT NULL DEFAULT false CHECK (hash_verified = false),
  storage_status       text        NOT NULL DEFAULT 'REFERENCE_ONLY' CHECK (storage_status = 'REFERENCE_ONLY'),
  captured_at          timestamptz,
  retention_class      text        NOT NULL CHECK (retention_class IN ('STANDARD', 'EXTENDED', 'LEGAL_HOLD')),
  sensitivity          text        NOT NULL CHECK (sensitivity IN ('LOW', 'MEDIUM', 'HIGH', 'RESTRICTED')),
  subject_entity_id    uuid,       -- data subject, when the metadata relates to a person
  registered_at        timestamptz NOT NULL,
  registered_by        uuid        NOT NULL,
  registered_by_type   text        NOT NULL CHECK (registered_by_type IN ('HUMAN', 'SYSTEM')),
  command_id           uuid        NOT NULL,
  erased_at            timestamptz,
  erasure_request_id   uuid,
  PRIMARY KEY (tenant_id, evidence_id),
  CONSTRAINT evidence_content_hash_pair CHECK ((content_hash IS NULL) = (content_hash_algorithm IS NULL)),
  FOREIGN KEY (tenant_id, evidence_id, entity_type) REFERENCES memory.entity (tenant_id, id, entity_type),
  FOREIGN KEY (tenant_id, subject_entity_id) REFERENCES memory.entity (tenant_id, id)
);
CREATE INDEX evidence_by_subject ON memory.evidence (tenant_id, subject_entity_id) WHERE subject_entity_id IS NOT NULL;

ALTER TABLE memory.evidence ENABLE ROW LEVEL SECURITY;
ALTER TABLE memory.evidence FORCE ROW LEVEL SECURITY;
CREATE POLICY evidence_isolation_select ON memory.evidence
  FOR SELECT TO continuum_app, continuum_eraser USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY evidence_isolation_insert ON memory.evidence
  FOR INSERT TO continuum_app WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY evidence_eraser_update ON memory.evidence
  FOR UPDATE TO continuum_eraser
  USING (tenant_id = (SELECT platform.current_tenant_id()))
  WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));

GRANT SELECT, INSERT ON memory.evidence TO continuum_app;
GRANT SELECT ON memory.evidence TO continuum_eraser;
GRANT UPDATE (title, description, source_reference, content_hash, content_hash_algorithm, erased_at, erasure_request_id)
  ON memory.evidence TO continuum_eraser;

-- Guard: only the erasure role may change a row, and only to clear personal content (see V010).
CREATE FUNCTION memory.evidence_update_guard() RETURNS trigger
  LANGUAGE plpgsql
  AS $$
BEGIN
  IF current_user <> 'continuum_eraser' THEN
    RAISE EXCEPTION 'memory.evidence is append-only: UPDATE rejected' USING ERRCODE = '55000';
  END IF;
  IF OLD.erased_at IS NOT NULL
     OR NEW.erased_at IS NULL
     OR NEW.title IS NOT NULL OR NEW.description IS NOT NULL OR NEW.source_reference IS NOT NULL
     OR NEW.content_hash IS NOT NULL OR NEW.content_hash_algorithm IS NOT NULL
     OR (NEW.tenant_id, NEW.evidence_id, NEW.evidence_type, NEW.source_system_key, NEW.hash_verified,
         NEW.storage_status, NEW.captured_at, NEW.retention_class, NEW.sensitivity, NEW.subject_entity_id,
         NEW.registered_at, NEW.registered_by, NEW.registered_by_type, NEW.command_id)
        IS DISTINCT FROM
        (OLD.tenant_id, OLD.evidence_id, OLD.evidence_type, OLD.source_system_key, OLD.hash_verified,
         OLD.storage_status, OLD.captured_at, OLD.retention_class, OLD.sensitivity, OLD.subject_entity_id,
         OLD.registered_at, OLD.registered_by, OLD.registered_by_type, OLD.command_id)
  THEN
    RAISE EXCEPTION 'memory.evidence UPDATE is restricted to controlled erasure' USING ERRCODE = '55000';
  END IF;
  RETURN NEW;
END
$$;

CREATE TRIGGER evidence_update_guard BEFORE UPDATE ON memory.evidence
  FOR EACH ROW EXECUTE FUNCTION memory.evidence_update_guard();
CREATE TRIGGER evidence_no_delete BEFORE DELETE ON memory.evidence
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
