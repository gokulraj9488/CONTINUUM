-- V004: tamper-evident audit log (ADR-006, SEC-30..35). One record per command.
--
-- Each record stores the hash of its predecessor, forming a per-tenant chain. The chain detects
-- modification, deletion or reordering of records inside it. It does NOT, on its own, detect
-- truncation of the tail or a full rewrite of the chain by someone with write access to the database;
-- that requires external anchoring (post-build milestone 1).

CREATE TABLE platform.audit_record (
  tenant_id     uuid        NOT NULL REFERENCES platform.tenant (id),
  sequence      bigint      NOT NULL CHECK (sequence > 0),
  id            uuid        NOT NULL,
  occurred_at   timestamptz NOT NULL,
  actor_id      uuid        NOT NULL,
  actor_type    text        NOT NULL CHECK (actor_type IN ('HUMAN', 'SYSTEM')),
  command_type  text        NOT NULL CHECK (length(command_type) BETWEEN 1 AND 120),
  outcome       text        NOT NULL CHECK (outcome IN ('SUCCESS', 'DENIED', 'REJECTED', 'DUPLICATE', 'FAILED')),
  correlation_id text,
  details       text        NOT NULL,       -- canonical JSON (sorted keys, ASCII only); never personal content
  hash_version  smallint    NOT NULL DEFAULT 1,
  previous_hash bytea,
  record_hash   bytea       NOT NULL CHECK (length(record_hash) = 32),
  PRIMARY KEY (tenant_id, sequence),
  UNIQUE (tenant_id, id),
  CONSTRAINT audit_first_has_no_previous CHECK ((sequence = 1) = (previous_hash IS NULL)),
  CONSTRAINT audit_previous_hash_length CHECK (previous_hash IS NULL OR length(previous_hash) = 32)
);

ALTER TABLE platform.audit_record ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform.audit_record FORCE ROW LEVEL SECURITY;

CREATE POLICY audit_isolation_select ON platform.audit_record
  FOR SELECT TO continuum_app USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY audit_isolation_insert ON platform.audit_record
  FOR INSERT TO continuum_app WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));

GRANT SELECT, INSERT ON platform.audit_record TO continuum_app;

CREATE TRIGGER audit_record_append_only BEFORE UPDATE OR DELETE ON platform.audit_record
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
CREATE TRIGGER audit_record_no_truncate BEFORE TRUNCATE ON platform.audit_record
  FOR EACH STATEMENT EXECUTE FUNCTION platform.reject_mutation();
