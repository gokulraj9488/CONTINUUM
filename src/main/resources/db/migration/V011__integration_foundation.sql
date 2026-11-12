-- V011: Phase 3 foundation: schemas, the integration_admin role, new permissions in the policy template,
-- and an audited, versioned policy rollout for EXISTING tenants.
--
-- Nothing here changes an existing tenant's permissions. New tenants receive the extended template at
-- provisioning. Existing tenants change only when an operator calls platform.roll_out_policy_template,
-- which creates a new policy version and an insert-only rollout record.

CREATE SCHEMA integration;
CREATE SCHEMA intelligence;
GRANT USAGE ON SCHEMA integration, intelligence TO continuum_app;
GRANT USAGE ON SCHEMA integration, intelligence TO continuum_worker;

ALTER TABLE platform.actor_role DROP CONSTRAINT actor_role_role_check;
ALTER TABLE platform.actor_role ADD CONSTRAINT actor_role_role_check CHECK (role IN (
  'tenant_admin', 'analyst', 'auditor_readonly', 'privacy_admin', 'integration_admin',
  'source_system', 'derivation_engine', 'inference_engine', 'platform_system'));

INSERT INTO platform.policy_template_rule (rule_no, role, action, effect, condition) VALUES
  (39, 'tenant_admin', 'integration.source.manage', 'ALLOW', '{"actorType":["HUMAN"]}'),
  (40, 'tenant_admin', 'integration.source.read',   'ALLOW', '{}'),
  (41, 'tenant_admin', 'integration.event.read',    'ALLOW', '{}'),
  (42, 'tenant_admin', 'rule.read',                 'ALLOW', '{}'),
  (43, 'tenant_admin', 'rule.author',               'ALLOW', '{"actorType":["HUMAN"]}'),
  (44, 'tenant_admin', 'rule.activate',             'ALLOW', '{"actorType":["HUMAN"]}'),
  (45, 'tenant_admin', 'finding.read',              'ALLOW', '{}'),
  (46, 'tenant_admin', 'memory.match.read',         'ALLOW', '{}'),
  (47, 'tenant_admin', 'memory.match.decide',       'ALLOW', '{"actorType":["HUMAN"]}'),
  (48, 'tenant_admin', 'webhook.manage',            'ALLOW', '{"actorType":["HUMAN"]}'),
  (49, 'tenant_admin', 'replay.run',                'ALLOW', '{"actorType":["HUMAN"]}'),
  (50, 'tenant_admin', 'platform.policy.read',      'ALLOW', '{}'),
  (51, 'analyst', 'rule.read',                      'ALLOW', '{}'),
  (52, 'analyst', 'rule.author',                    'ALLOW', '{"actorType":["HUMAN"]}'),
  (53, 'analyst', 'finding.read',                   'ALLOW', '{}'),
  (54, 'analyst', 'memory.match.read',              'ALLOW', '{}'),
  (55, 'analyst', 'memory.match.decide',            'ALLOW', '{"actorType":["HUMAN"]}'),
  (56, 'analyst', 'replay.run',                     'ALLOW', '{"actorType":["HUMAN"]}'),
  (57, 'auditor_readonly', 'integration.source.read',  'ALLOW', '{}'),
  (58, 'auditor_readonly', 'integration.event.read',   'ALLOW', '{}'),
  (59, 'auditor_readonly', 'integration.rawevent.read','ALLOW', '{}'),
  (60, 'auditor_readonly', 'rule.read',                'ALLOW', '{}'),
  (61, 'auditor_readonly', 'finding.read',             'ALLOW', '{}'),
  (62, 'auditor_readonly', 'memory.match.read',        'ALLOW', '{}'),
  (63, 'auditor_readonly', 'platform.policy.read',     'ALLOW', '{}'),
  (64, 'integration_admin', 'integration.source.manage','ALLOW', '{"actorType":["HUMAN"]}'),
  (65, 'integration_admin', 'integration.source.read',  'ALLOW', '{}'),
  (66, 'integration_admin', 'integration.event.read',   'ALLOW', '{}'),
  (67, 'integration_admin', 'integration.rawevent.read','ALLOW', '{}'),
  (68, 'source_system', 'integration.event.ingest',  'ALLOW', '{"actorType":["SYSTEM"]}'),
  (69, 'source_system', 'integration.source.read',   'ALLOW', '{}'),
  (70, 'platform_system', 'memory.fact.read',        'ALLOW', '{}'),
  (71, 'platform_system', 'memory.entity.read',      'ALLOW', '{}'),
  (72, 'platform_system', 'memory.fact.write',       'ALLOW', '{"basis":["DERIVED"],"actorType":["SYSTEM"]}'),
  (73, 'platform_system', 'integration.event.process','ALLOW', '{"actorType":["SYSTEM"]}'),
  (74, 'platform_system', 'rule.evaluate',           'ALLOW', '{"actorType":["SYSTEM"]}'),
  (75, 'platform_system', 'finding.write',           'ALLOW', '{"actorType":["SYSTEM"]}'),
  (76, 'platform_system', 'webhook.deliver',         'ALLOW', '{"actorType":["SYSTEM"]}'),
  (77, 'platform_system', 'integration.readback',    'ALLOW', '{"actorType":["SYSTEM"]}'),
  (78, 'platform_system', 'rule.read',               'ALLOW', '{}'),
  (79, 'platform_system', 'memory.match.read',       'ALLOW', '{}');

-- Rollout records: one row per policy rollout, insert-only.
CREATE TABLE platform.policy_rollout (
  tenant_id     uuid        NOT NULL REFERENCES platform.tenant (id),
  rollout_id    uuid        NOT NULL DEFAULT gen_random_uuid(),
  from_version  integer     NOT NULL,
  to_version    integer     NOT NULL,
  rules_added   integer     NOT NULL CHECK (rules_added > 0),
  reason        text        NOT NULL CHECK (length(reason) BETWEEN 1 AND 500),
  performed_at  timestamptz NOT NULL DEFAULT now(),
  performed_by  text        NOT NULL,
  PRIMARY KEY (tenant_id, rollout_id)
);
ALTER TABLE platform.policy_rollout ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform.policy_rollout FORCE ROW LEVEL SECURITY;
CREATE POLICY policy_rollout_select ON platform.policy_rollout FOR SELECT TO continuum_app
  USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY policy_rollout_owner_all ON platform.policy_rollout FOR ALL TO continuum_owner
  USING (tenant_id = (SELECT platform.current_tenant_id()))
  WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));
GRANT SELECT ON platform.policy_rollout TO continuum_app;
CREATE TRIGGER policy_rollout_append_only BEFORE UPDATE OR DELETE ON platform.policy_rollout
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();

-- The rollout function runs as the owner and must read the tenant's current policy under forced RLS.
CREATE POLICY policy_version_owner_select ON platform.policy_version FOR SELECT TO continuum_owner
  USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY policy_rule_owner_select ON platform.policy_rule FOR SELECT TO continuum_owner
  USING (tenant_id = (SELECT platform.current_tenant_id()));

-- Creates the next policy version: every rule of the current version plus any template rule the tenant does not
-- yet have. Returns the new version, or the current version when nothing is missing (idempotent).
CREATE FUNCTION platform.roll_out_policy_template(p_tenant uuid, p_reason text, p_performed_by text) RETURNS integer
  LANGUAGE plpgsql SECURITY DEFINER
  SET search_path = pg_catalog, platform
  AS $$
DECLARE
  v_prev    text := current_setting('app.tenant_id', true);
  v_cur     integer;
  v_new     integer;
  v_max_no  integer;
  v_added   integer;
BEGIN
  PERFORM set_config('app.tenant_id', p_tenant::text, true);
  SELECT max(version) INTO v_cur FROM platform.policy_version WHERE tenant_id = p_tenant;
  IF v_cur IS NULL THEN
    PERFORM set_config('app.tenant_id', COALESCE(v_prev, ''), true);
    RAISE EXCEPTION 'unknown tenant' USING ERRCODE = 'P0002';
  END IF;

  SELECT count(*) INTO v_added
    FROM platform.policy_template_rule t
   WHERE NOT EXISTS (SELECT 1 FROM platform.policy_rule r
                      WHERE r.tenant_id = p_tenant AND r.policy_version = v_cur
                        AND r.role = t.role AND r.action = t.action
                        AND r.effect = t.effect AND r.condition = t.condition);
  IF v_added = 0 THEN
    PERFORM set_config('app.tenant_id', COALESCE(v_prev, ''), true);
    RETURN v_cur;
  END IF;

  v_new := v_cur + 1;
  SELECT max(rule_no) INTO v_max_no FROM platform.policy_rule WHERE tenant_id = p_tenant AND policy_version = v_cur;
  INSERT INTO platform.policy_version (tenant_id, version, description)
    VALUES (p_tenant, v_new, left('Rollout: ' || p_reason, 500));
  INSERT INTO platform.policy_rule (tenant_id, policy_version, rule_no, role, action, effect, condition)
    SELECT p_tenant, v_new, rule_no, role, action, effect, condition
      FROM platform.policy_rule WHERE tenant_id = p_tenant AND policy_version = v_cur;
  INSERT INTO platform.policy_rule (tenant_id, policy_version, rule_no, role, action, effect, condition)
    SELECT p_tenant, v_new, v_max_no + row_number() OVER (ORDER BY t.rule_no), t.role, t.action, t.effect, t.condition
      FROM platform.policy_template_rule t
     WHERE NOT EXISTS (SELECT 1 FROM platform.policy_rule r
                        WHERE r.tenant_id = p_tenant AND r.policy_version = v_cur
                          AND r.role = t.role AND r.action = t.action
                          AND r.effect = t.effect AND r.condition = t.condition);
  INSERT INTO platform.policy_rollout (tenant_id, from_version, to_version, rules_added, reason, performed_by)
    VALUES (p_tenant, v_cur, v_new, v_added, p_reason, p_performed_by);

  PERFORM set_config('app.tenant_id', COALESCE(v_prev, ''), true);
  RETURN v_new;
END
$$;
REVOKE ALL ON FUNCTION platform.roll_out_policy_template(uuid, text, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION platform.roll_out_policy_template(uuid, text, text) TO continuum_provisioner;

-- New provisioning: nothing changes (provision_tenant already copies the whole template).
