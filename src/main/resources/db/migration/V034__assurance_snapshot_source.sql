-- AP-3 M4 (ADR-032): live snapshot sources, Microsoft Entra ID first, read-only.
--   snapshot_source_config  which directory a tenant reads and which secret REFERENCE holds the credential
--                           (the secret itself is never stored; it is resolved through the SecretProvider)
--   snapshot_source_fetch   one row per synchronisation attempt: what happened, counts only, never content.
--                           A failed or incomplete fetch has no snapshot, so it can never be read as a population.
-- Both are insert-only with forced row-level security.

CREATE TABLE assurance.snapshot_source_config (
  tenant_id     uuid        NOT NULL REFERENCES platform.tenant (id),
  config_id     uuid        NOT NULL,
  source_key    text        NOT NULL CHECK (source_key IN ('entra-id')),
  directory_id  text        NOT NULL CHECK (directory_id ~ '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$'),
  client_id     text        NOT NULL CHECK (client_id ~ '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$'),
  secret_ref    text        NOT NULL CHECK (secret_ref ~ '^[a-z0-9][a-z0-9._-]{0,99}$'),
  configured_by uuid        NOT NULL,
  configured_at timestamptz NOT NULL,
  PRIMARY KEY (tenant_id, config_id)
);
CREATE INDEX snapshot_source_config_latest ON assurance.snapshot_source_config (tenant_id, source_key, configured_at DESC);

CREATE TABLE assurance.snapshot_source_fetch (
  tenant_id       uuid        NOT NULL REFERENCES platform.tenant (id),
  fetch_id        uuid        NOT NULL,
  source_key      text        NOT NULL,
  status          text        NOT NULL CHECK (status IN ('SUCCEEDED', 'FAILED')),
  failure_class   text        CHECK (failure_class IS NULL OR length(failure_class) <= 40),
  message         text        NOT NULL CHECK (length(message) <= 500),
  pages           integer     NOT NULL,
  users           integer     NOT NULL,
  roles           integer     NOT NULL,
  attempts        integer     NOT NULL,
  invalid_records integer     NOT NULL,
  duplicates      integer     NOT NULL,
  snapshot_id     uuid,
  started_at      timestamptz NOT NULL,
  completed_at    timestamptz NOT NULL,
  requested_by    uuid        NOT NULL,
  PRIMARY KEY (tenant_id, fetch_id),
  CHECK ((status = 'SUCCEEDED') = (failure_class IS NULL)),
  CHECK (status = 'SUCCEEDED' OR snapshot_id IS NULL),
  FOREIGN KEY (tenant_id, snapshot_id) REFERENCES assurance.snapshot (tenant_id, snapshot_id)
);
CREATE INDEX snapshot_source_fetch_recent ON assurance.snapshot_source_fetch (tenant_id, source_key, completed_at DESC);

DO $m4$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['snapshot_source_config', 'snapshot_source_fetch'] LOOP
    EXECUTE format('ALTER TABLE assurance.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE assurance.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format($f$CREATE POLICY %I ON assurance.%I FOR INSERT TO continuum_app
                      WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_insert', t);
    EXECUTE format($f$CREATE POLICY %I ON assurance.%I FOR SELECT TO continuum_app
                      USING (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_select', t);
    EXECUTE format('GRANT SELECT, INSERT ON assurance.%I TO continuum_app', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON assurance.%I FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation()',
                   t || '_append_only', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON assurance.%I FOR EACH STATEMENT EXECUTE FUNCTION platform.reject_mutation()',
                   t || '_no_truncate', t);
  END LOOP;
END
$m4$;

-- Policy template: who may configure, run and read a source. The AI actor may do none of it.
INSERT INTO platform.policy_template_rule (rule_no, role, action, effect, condition) VALUES
  (369, 'tenant_admin',      'assurance.source.manage', 'ALLOW', '{"actorType":["HUMAN"]}'),
  (370, 'integration_admin', 'assurance.source.manage', 'ALLOW', '{"actorType":["HUMAN"]}'),
  (371, 'analyst',           'assurance.source.sync',   'ALLOW', '{"actorType":["HUMAN"]}'),
  (372, 'integration_admin', 'assurance.source.sync',   'ALLOW', '{"actorType":["HUMAN"]}'),
  (373, 'analyst',           'assurance.source.read',   'ALLOW', '{}'),
  (374, 'tenant_admin',      'assurance.source.read',   'ALLOW', '{}'),
  (375, 'auditor_readonly',  'assurance.source.read',   'ALLOW', '{}'),
  (376, 'integration_admin', 'assurance.source.read',   'ALLOW', '{}'),
  (377, 'ai_system',         'assurance.source.manage', 'DENY',  '{}'),
  (378, 'ai_system',         'assurance.source.sync',   'DENY',  '{}'),
  (379, 'ai_system',         'assurance.source.read',   'DENY',  '{}');
