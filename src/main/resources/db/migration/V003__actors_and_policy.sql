-- V003: actors, role assignments, source grants and policy-as-data (D-3).
-- Decisions are evaluated by one Java authorisation boundary over these rows. Rows are insert-only.

CREATE TABLE platform.actor (
  tenant_id    uuid        NOT NULL REFERENCES platform.tenant (id),
  id           uuid        NOT NULL DEFAULT gen_random_uuid(),
  actor_type   text        NOT NULL CHECK (actor_type IN ('HUMAN', 'SYSTEM')),
  subject      text        NOT NULL CHECK (length(subject) BETWEEN 1 AND 255),
  display_name text        NOT NULL CHECK (length(display_name) BETWEEN 1 AND 200),
  created_at   timestamptz NOT NULL DEFAULT now(),
  created_by   uuid,
  PRIMARY KEY (tenant_id, id),
  UNIQUE (tenant_id, subject)
);

CREATE TABLE platform.actor_role (
  tenant_id  uuid        NOT NULL,
  actor_id   uuid        NOT NULL,
  role       text        NOT NULL CHECK (role IN (
               'tenant_admin', 'analyst', 'auditor_readonly', 'privacy_admin',
               'source_system', 'derivation_engine', 'inference_engine', 'platform_system')),
  granted_at timestamptz NOT NULL DEFAULT now(),
  granted_by uuid,
  PRIMARY KEY (tenant_id, actor_id, role),
  FOREIGN KEY (tenant_id, actor_id) REFERENCES platform.actor (tenant_id, id)
);

-- A SOURCE_SYSTEM grant authorises a SYSTEM actor to write OBSERVED facts for one named source system.
CREATE TABLE platform.actor_grant (
  tenant_id   uuid        NOT NULL,
  actor_id    uuid        NOT NULL,
  grant_type  text        NOT NULL CHECK (grant_type IN ('SOURCE_SYSTEM')),
  grant_value text        NOT NULL CHECK (grant_value ~ '^[a-z0-9][a-z0-9._-]{0,62}$'),
  granted_at  timestamptz NOT NULL DEFAULT now(),
  granted_by  uuid,
  PRIMARY KEY (tenant_id, actor_id, grant_type, grant_value),
  FOREIGN KEY (tenant_id, actor_id) REFERENCES platform.actor (tenant_id, id)
);

CREATE TABLE platform.policy_version (
  tenant_id   uuid        NOT NULL REFERENCES platform.tenant (id),
  version     integer     NOT NULL CHECK (version > 0),
  description text        NOT NULL,
  created_at  timestamptz NOT NULL DEFAULT now(),
  created_by  uuid,
  PRIMARY KEY (tenant_id, version)
);

-- The active policy of a tenant is its highest version. Rules are immutable once written.
CREATE TABLE platform.policy_rule (
  tenant_id      uuid    NOT NULL,
  policy_version integer NOT NULL,
  rule_no        integer NOT NULL CHECK (rule_no > 0),
  role           text    NOT NULL,   -- a role name or '*' (any actor)
  action         text    NOT NULL,
  effect         text    NOT NULL CHECK (effect IN ('ALLOW', 'DENY')),
  condition      jsonb   NOT NULL DEFAULT '{}'::jsonb,
  PRIMARY KEY (tenant_id, policy_version, rule_no),
  FOREIGN KEY (tenant_id, policy_version) REFERENCES platform.policy_version (tenant_id, version)
);

-- Global template copied into each tenant at provisioning. Not tenant data, so no RLS.
CREATE TABLE platform.policy_template_rule (
  rule_no   integer PRIMARY KEY CHECK (rule_no > 0),
  role      text    NOT NULL,
  action    text    NOT NULL,
  effect    text    NOT NULL CHECK (effect IN ('ALLOW', 'DENY')),
  condition jsonb   NOT NULL DEFAULT '{}'::jsonb
);

INSERT INTO platform.policy_template_rule (rule_no, role, action, effect, condition) VALUES
  -- tenant_admin: administration and read access. No memory writes and no erasure (separation of duties).
  (1,  'tenant_admin', 'platform.actor.create',     'ALLOW', '{}'),
  (2,  'tenant_admin', 'platform.actor.read',       'ALLOW', '{}'),
  (3,  'tenant_admin', 'platform.outbox.read',      'ALLOW', '{}'),
  (4,  'tenant_admin', 'audit.read',                'ALLOW', '{}'),
  (5,  'tenant_admin', 'audit.verify',              'ALLOW', '{}'),
  (6,  'tenant_admin', 'memory.entity.read',        'ALLOW', '{}'),
  (7,  'tenant_admin', 'memory.fact.read',          'ALLOW', '{}'),
  (8,  'tenant_admin', 'memory.evidence.read',      'ALLOW', '{}'),
  (9,  'tenant_admin', 'memory.conclusion.read',    'ALLOW', '{}'),
  -- analyst: human assertions only.
  (10, 'analyst', 'memory.entity.create',           'ALLOW', '{"actorType":["HUMAN"]}'),
  (11, 'analyst', 'memory.fact.write',              'ALLOW', '{"basis":["ASSERTED"],"actorType":["HUMAN"]}'),
  (12, 'analyst', 'memory.evidence.register',       'ALLOW', '{"actorType":["HUMAN"]}'),
  (13, 'analyst', 'memory.entity.read',             'ALLOW', '{}'),
  (14, 'analyst', 'memory.fact.read',               'ALLOW', '{}'),
  (15, 'analyst', 'memory.evidence.read',           'ALLOW', '{}'),
  (16, 'analyst', 'memory.conclusion.read',         'ALLOW', '{}'),
  -- auditor_readonly
  (17, 'auditor_readonly', 'memory.entity.read',    'ALLOW', '{}'),
  (18, 'auditor_readonly', 'memory.fact.read',      'ALLOW', '{}'),
  (19, 'auditor_readonly', 'memory.evidence.read',  'ALLOW', '{}'),
  (20, 'auditor_readonly', 'memory.conclusion.read','ALLOW', '{}'),
  (21, 'auditor_readonly', 'audit.read',            'ALLOW', '{}'),
  (22, 'auditor_readonly', 'audit.verify',          'ALLOW', '{}'),
  -- privacy_admin: the only role that may execute erasure (SEC-72 explicit authorisation).
  (23, 'privacy_admin', 'memory.erasure.execute',   'ALLOW', '{"actorType":["HUMAN"]}'),
  (24, 'privacy_admin', 'memory.entity.read',       'ALLOW', '{}'),
  -- source_system: authorised source-system actors write OBSERVED facts, and only for granted sources.
  (25, 'source_system', 'memory.entity.create',     'ALLOW', '{"actorType":["SYSTEM"]}'),
  (26, 'source_system', 'memory.fact.write',        'ALLOW', '{"basis":["OBSERVED"],"actorType":["SYSTEM"],"requireSourceGrant":true}'),
  (27, 'source_system', 'memory.evidence.register', 'ALLOW', '{"actorType":["SYSTEM"]}'),
  (28, 'source_system', 'memory.entity.read',       'ALLOW', '{}'),
  (29, 'source_system', 'memory.fact.read',         'ALLOW', '{}'),
  -- Reserved system processes for later phases (rule engine, enrichment). No behaviour exists in Phase 2.
  (30, 'derivation_engine', 'memory.fact.write',    'ALLOW', '{"basis":["DERIVED"],"actorType":["SYSTEM"]}'),
  (31, 'derivation_engine', 'memory.entity.read',   'ALLOW', '{}'),
  (32, 'derivation_engine', 'memory.fact.read',     'ALLOW', '{}'),
  (33, 'inference_engine',  'memory.fact.write',    'ALLOW', '{"basis":["INFERRED"],"actorType":["SYSTEM"]}'),
  (34, 'inference_engine',  'memory.entity.read',   'ALLOW', '{}'),
  (35, 'inference_engine',  'memory.fact.read',     'ALLOW', '{}'),
  -- platform_system: internal processes (outbox handlers).
  (36, 'platform_system', 'memory.conclusion.flag', 'ALLOW', '{"actorType":["SYSTEM"]}'),
  -- Unconditional guards (DENY overrides ALLOW): claims are not observations (ADR-014).
  (37, '*', 'memory.fact.write', 'DENY', '{"basis":["OBSERVED","DERIVED","INFERRED"],"actorType":["HUMAN"]}'),
  (38, '*', 'memory.fact.write', 'DENY', '{"basis":["ASSERTED"],"actorType":["SYSTEM"]}');

ALTER TABLE platform.actor        ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform.actor        FORCE ROW LEVEL SECURITY;
ALTER TABLE platform.actor_role   ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform.actor_role   FORCE ROW LEVEL SECURITY;
ALTER TABLE platform.actor_grant  ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform.actor_grant  FORCE ROW LEVEL SECURITY;
ALTER TABLE platform.policy_version ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform.policy_version FORCE ROW LEVEL SECURITY;
ALTER TABLE platform.policy_rule  ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform.policy_rule  FORCE ROW LEVEL SECURITY;

DO $policies$
DECLARE
  t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['actor', 'actor_role', 'actor_grant', 'policy_version', 'policy_rule'] LOOP
    EXECUTE format($f$CREATE POLICY %I ON platform.%I FOR SELECT TO continuum_app
                      USING (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_select', t);
    EXECUTE format($f$CREATE POLICY %I ON platform.%I FOR INSERT TO continuum_app
                      WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_insert', t);
    -- The provisioning function (owned by continuum_owner) inserts under the new tenant's context.
    EXECUTE format($f$CREATE POLICY %I ON platform.%I FOR INSERT TO continuum_owner
                      WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_owner_insert', t);
  END LOOP;
END
$policies$;

-- Append-only: the application can read and insert, never update or delete.
GRANT SELECT, INSERT ON platform.actor, platform.actor_role, platform.actor_grant,
                        platform.policy_version, platform.policy_rule TO continuum_app;

CREATE TRIGGER actor_append_only        BEFORE UPDATE OR DELETE ON platform.actor
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
CREATE TRIGGER actor_role_append_only   BEFORE UPDATE OR DELETE ON platform.actor_role
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
CREATE TRIGGER actor_grant_append_only  BEFORE UPDATE OR DELETE ON platform.actor_grant
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
CREATE TRIGGER policy_version_append_only BEFORE UPDATE OR DELETE ON platform.policy_version
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
CREATE TRIGGER policy_rule_append_only  BEFORE UPDATE OR DELETE ON platform.policy_rule
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();

-- Tenant provisioning (operational procedure; no public API in Phase 2).
-- Creates the tenant, its token mapping, the first administrator, an internal system actor and policy v1.
CREATE FUNCTION platform.provision_tenant(
    p_slug text, p_name text, p_issuer text, p_claim_value text,
    p_admin_subject text, p_admin_display_name text) RETURNS uuid
  LANGUAGE plpgsql SECURITY DEFINER
  SET search_path = pg_catalog, platform
  AS $$
DECLARE
  v_tenant uuid := gen_random_uuid();
  v_admin  uuid := gen_random_uuid();
  v_system uuid := gen_random_uuid();
  v_prev   text := current_setting('app.tenant_id', true);
BEGIN
  PERFORM set_config('app.tenant_id', v_tenant::text, true);

  INSERT INTO platform.tenant (id, slug, name) VALUES (v_tenant, p_slug, p_name);
  INSERT INTO platform.tenant_identity_mapping (tenant_id, issuer, claim_value)
    VALUES (v_tenant, p_issuer, p_claim_value);

  INSERT INTO platform.actor (tenant_id, id, actor_type, subject, display_name)
    VALUES (v_tenant, v_admin,  'HUMAN',  p_admin_subject,   p_admin_display_name),
           (v_tenant, v_system, 'SYSTEM', 'system:continuum', 'CONTINUUM internal processes');
  INSERT INTO platform.actor_role (tenant_id, actor_id, role)
    VALUES (v_tenant, v_admin, 'tenant_admin'),
           (v_tenant, v_system, 'platform_system');

  INSERT INTO platform.policy_version (tenant_id, version, description)
    VALUES (v_tenant, 1, 'Default policy from platform template');
  INSERT INTO platform.policy_rule (tenant_id, policy_version, rule_no, role, action, effect, condition)
    SELECT v_tenant, 1, rule_no, role, action, effect, condition FROM platform.policy_template_rule;

  PERFORM set_config('app.tenant_id', COALESCE(v_prev, ''), true);
  RETURN v_tenant;
END
$$;

REVOKE ALL ON FUNCTION platform.provision_tenant(text, text, text, text, text, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION platform.provision_tenant(text, text, text, text, text, text) TO continuum_provisioner;
