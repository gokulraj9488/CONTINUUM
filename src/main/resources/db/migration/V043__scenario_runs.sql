-- V043: persisted end-to-end scenario runs (docs/UNIFIED_DEMONSTRATION.md).
--
--   scenario.run           one row per run of the end-to-end scenario: a SHOWCASE run (at most one per tenant, the
--                          completed scenario a reviewer sees first) or a FRESH run started later. The synthetic dataset
--                          of the run and its SHA-256 are stored with it.
--   scenario.stage_result  what the evaluator found for one stage of one run, from persisted product data. A stage may be
--                          evaluated more than once; the latest row wins and every earlier row stays (insert-only).
--   scenario.replay        a later re-evaluation of a finished run: the rule replay and every stage evaluated again,
--                          with nothing live changed. Insert-only.
--
-- Every table is tenant data under forced row-level security, insert-only for the application role, like the rest of the
-- product. No row holds a credential, a token or a raw payload.

CREATE SCHEMA scenario;
GRANT USAGE ON SCHEMA scenario TO continuum_app;

CREATE TABLE scenario.run (
  tenant_id     uuid        NOT NULL REFERENCES platform.tenant (id),
  run_id        uuid        NOT NULL,
  run_no        integer     NOT NULL CHECK (run_no > 0),
  kind          text        NOT NULL CHECK (kind IN ('SHOWCASE', 'FRESH')),
  label         text        NOT NULL CHECK (length(label) BETWEEN 1 AND 200),
  requested_by  uuid        NOT NULL,
  requested_at  timestamptz NOT NULL,
  dataset       jsonb       NOT NULL,
  dataset_hash  text        NOT NULL CHECK (dataset_hash ~ '^[0-9a-f]{64}$'),
  PRIMARY KEY (tenant_id, run_id),
  UNIQUE (tenant_id, run_no)
);
CREATE UNIQUE INDEX scenario_run_one_showcase ON scenario.run (tenant_id) WHERE kind = 'SHOWCASE';

CREATE TABLE scenario.stage_result (
  tenant_id    uuid        NOT NULL,
  result_id    uuid        NOT NULL,
  run_id       uuid        NOT NULL,
  stage_no     integer     NOT NULL CHECK (stage_no BETWEEN 0 AND 12),
  stage_key    text        NOT NULL CHECK (stage_key ~ '^[A-Z_]{3,40}$'),
  status       text        NOT NULL CHECK (status IN ('RUNNING', 'COMPLETE', 'FAILED', 'BLOCKED', 'PENDING')),
  summary      text        NOT NULL CHECK (length(summary) BETWEEN 1 AND 2000),
  detail       jsonb       NOT NULL,
  recorded_by  uuid        NOT NULL,
  recorded_at  timestamptz NOT NULL,
  PRIMARY KEY (tenant_id, result_id),
  FOREIGN KEY (tenant_id, run_id) REFERENCES scenario.run (tenant_id, run_id)
);
CREATE INDEX stage_result_latest ON scenario.stage_result (tenant_id, run_id, stage_no, recorded_at DESC);

CREATE TABLE scenario.replay (
  tenant_id     uuid        NOT NULL,
  replay_id     uuid        NOT NULL,
  run_id        uuid        NOT NULL,
  requested_by  uuid        NOT NULL,
  requested_at  timestamptz NOT NULL,
  result        jsonb       NOT NULL,
  result_hash   text        NOT NULL CHECK (result_hash ~ '^[0-9a-f]{64}$'),
  PRIMARY KEY (tenant_id, replay_id),
  FOREIGN KEY (tenant_id, run_id) REFERENCES scenario.run (tenant_id, run_id)
);
CREATE INDEX replay_of_run ON scenario.replay (tenant_id, run_id, requested_at DESC);

DO $tables$
DECLARE
  tbl text;
BEGIN
  FOREACH tbl IN ARRAY ARRAY['run', 'stage_result', 'replay'] LOOP
    EXECUTE format('ALTER TABLE scenario.%I ENABLE ROW LEVEL SECURITY', tbl);
    EXECUTE format('ALTER TABLE scenario.%I FORCE ROW LEVEL SECURITY', tbl);
    EXECUTE format('CREATE POLICY %I ON scenario.%I FOR INSERT TO continuum_app '
                   'WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()))', tbl || '_isolation_insert', tbl);
    EXECUTE format('CREATE POLICY %I ON scenario.%I FOR SELECT TO continuum_app '
                   'USING (tenant_id = (SELECT platform.current_tenant_id()))', tbl || '_isolation_select', tbl);
    EXECUTE format('GRANT SELECT, INSERT ON scenario.%I TO continuum_app', tbl);
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON scenario.%I '
                   'FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation()', tbl || '_append_only', tbl);
    EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON scenario.%I '
                   'FOR EACH STATEMENT EXECUTE FUNCTION platform.reject_mutation()', tbl || '_no_truncate', tbl);
  END LOOP;
END
$tables$;

-- Reading the scenario: every human role (each still needs its own permissions to open the records a run points at).
-- Starting a run or a replay: tenant administrators, analysts and read-only reviewers, people only. The application
-- additionally refuses to start anything unless the operator has designated the tenant as a synthetic showcase tenant
-- (continuum.scenario.showcase-tenants); in every other tenant the permission does nothing.
INSERT INTO platform.policy_template_rule (rule_no, role, action, effect, condition) VALUES
  (399, 'tenant_admin',      'scenario.read', 'ALLOW', '{}'),
  (400, 'analyst',           'scenario.read', 'ALLOW', '{}'),
  (401, 'auditor_readonly',  'scenario.read', 'ALLOW', '{}'),
  (402, 'integration_admin', 'scenario.read', 'ALLOW', '{}'),
  (403, 'action_owner',      'scenario.read', 'ALLOW', '{}'),
  (404, 'verifier',          'scenario.read', 'ALLOW', '{}'),
  (405, 'approver',          'scenario.read', 'ALLOW', '{}'),
  (406, 'risk_acceptor',     'scenario.read', 'ALLOW', '{}'),
  (407, 'tenant_admin',      'scenario.run',  'ALLOW', '{"actorType":["HUMAN"]}'),
  (408, 'analyst',           'scenario.run',  'ALLOW', '{"actorType":["HUMAN"]}'),
  (409, 'auditor_readonly',  'scenario.run',  'ALLOW', '{"actorType":["HUMAN"]}'),
  -- The AI actor is denied every action it does not need, explicitly (see AiActorPolicyIT).
  (410, 'ai_system',         'scenario.read', 'DENY',  '{}'),
  (411, 'ai_system',         'scenario.run',  'DENY',  '{}');

-- New tenants receive these rules from the template. Existing tenants receive them through the audited policy
-- rollout when their administrator applies it; a migration never changes an existing tenant's policy
-- (MigrationUpgradeIT).
