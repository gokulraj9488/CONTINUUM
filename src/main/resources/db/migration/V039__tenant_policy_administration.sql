-- V039: per-tenant configuration of roles and permissions (FR-A-02; product-owner decision 2026-12-13, revising the
-- ADR-011 deferral of a policy publishing API).
--
-- A tenant administrator may give a human role, or a custom role of the tenant's own, a permission that some human
-- role holds in the default template, and may take such a permission away. Each change publishes a new version of the
-- tenant's policy (platform.policy_version and platform.policy_rule stay insert-only: earlier versions are never
-- touched) and is recorded here, in the command's audit record, and in the hash-chained audit log.
--
-- Guards enforced by the application (TenantPolicyService) and, where they protect the platform, here as well:
--   * only human roles and custom roles (custom_<name>) can be changed; system roles and ai_system never;
--   * a granted rule is always ALLOW with {"actorType":["HUMAN"]}, so it never reaches a system or AI actor;
--   * DENY rules (for example every AI denial) are never removed;
--   * the tenant administrator keeps the right to read and manage policy and members (no lock-out);
--   * separation-of-duty rules SEC-50 to SEC-52 are checked in code on every case and do not depend on roles.
-- A later template rollout does not re-add a permission the tenant has taken away.

CREATE TABLE platform.policy_change (
  tenant_id      uuid        NOT NULL DEFAULT platform.current_tenant_id() REFERENCES platform.tenant (id),
  change_id      bigint      GENERATED ALWAYS AS IDENTITY,
  policy_version integer     NOT NULL,
  role           text        NOT NULL CHECK (role ~ '^(custom_[a-z][a-z0-9_]{2,39}|tenant_admin|analyst|auditor_readonly|privacy_admin|integration_admin|action_owner|verifier|approver|risk_acceptor)$'),
  action         text        NOT NULL CHECK (length(action) BETWEEN 1 AND 100),
  change         text        NOT NULL CHECK (change IN ('GRANT', 'REVOKE')),
  reason         text        NOT NULL CHECK (length(reason) BETWEEN 1 AND 300),
  recorded_at    timestamptz NOT NULL DEFAULT now(),
  recorded_by    uuid        NOT NULL,
  command_id     uuid        NOT NULL,
  PRIMARY KEY (tenant_id, change_id),
  FOREIGN KEY (tenant_id, policy_version) REFERENCES platform.policy_version (tenant_id, version)
);
CREATE INDEX policy_change_by_role_action ON platform.policy_change (tenant_id, role, action, change_id DESC);

ALTER TABLE platform.policy_change ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform.policy_change FORCE ROW LEVEL SECURITY;
CREATE POLICY policy_change_isolation_select ON platform.policy_change FOR SELECT TO continuum_app
  USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY policy_change_isolation_insert ON platform.policy_change FOR INSERT TO continuum_app
  WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));
-- The rollout function (owned by continuum_owner) reads a tenant's revocations under that tenant's context.
CREATE POLICY policy_change_owner_select ON platform.policy_change FOR SELECT TO continuum_owner
  USING (tenant_id = (SELECT platform.current_tenant_id()));
GRANT SELECT, INSERT ON platform.policy_change TO continuum_app;
CREATE TRIGGER policy_change_append_only BEFORE UPDATE OR DELETE ON platform.policy_change
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();

-- Custom roles can be assigned to people. They hold only what the tenant's own policy grants them.
ALTER TABLE platform.actor_role DROP CONSTRAINT actor_role_role_check;
ALTER TABLE platform.actor_role ADD CONSTRAINT actor_role_role_check CHECK (
  role IN ('tenant_admin', 'analyst', 'auditor_readonly', 'privacy_admin', 'integration_admin',
           'source_system', 'derivation_engine', 'inference_engine', 'platform_system',
           'action_owner', 'verifier', 'approver', 'risk_acceptor', 'ai_system')
  OR role ~ '^custom_[a-z][a-z0-9_]{2,39}$');

-- A custom role is for people only: it can never be held by a system actor.
CREATE FUNCTION platform.guard_custom_role() RETURNS trigger
  LANGUAGE plpgsql
  SET search_path = pg_catalog, platform
  AS $$
DECLARE
  v_type text;
BEGIN
  IF NEW.role LIKE 'custom\_%' THEN
    SELECT a.actor_type INTO v_type FROM platform.actor a WHERE a.tenant_id = NEW.tenant_id AND a.id = NEW.actor_id;
    IF v_type IS DISTINCT FROM 'HUMAN' THEN
      RAISE EXCEPTION 'a custom role can be held by a person only' USING ERRCODE = '42501';
    END IF;
  END IF;
  RETURN NEW;
END
$$;
CREATE TRIGGER actor_role_custom_guard BEFORE INSERT ON platform.actor_role
  FOR EACH ROW EXECUTE FUNCTION platform.guard_custom_role();

-- The application reads the template to know which permissions a tenant may hand out (those some human role holds by
-- default). The template is global configuration, not tenant data.
GRANT SELECT ON platform.policy_template_rule TO continuum_app;

-- The right to change the tenant's policy. Tenant administrators only, people only; the AI actor is denied.
INSERT INTO platform.policy_template_rule (rule_no, role, action, effect, condition) VALUES
  (394, 'tenant_admin', 'platform.policy.manage', 'ALLOW', '{"actorType":["HUMAN"]}'),
  (395, 'ai_system',    'platform.policy.manage', 'DENY',  '{}');

-- True when the tenant's latest change for an ALLOW of (role, action) is a REVOKE. Runs inside the rollout function,
-- under the tenant's context.
CREATE FUNCTION platform.policy_revoked_by_tenant(p_tenant uuid, p_role text, p_action text, p_effect text)
  RETURNS boolean
  LANGUAGE sql STABLE
  SET search_path = pg_catalog, platform
  AS $$
  SELECT p_effect = 'ALLOW'
     AND COALESCE((SELECT c.change FROM platform.policy_change c
                    WHERE c.tenant_id = p_tenant AND c.role = p_role AND c.action = p_action
                    ORDER BY c.change_id DESC LIMIT 1), 'GRANT') = 'REVOKE'
$$;
REVOKE ALL ON FUNCTION platform.policy_revoked_by_tenant(uuid, text, text, text) FROM PUBLIC;

-- The rollout adds template rules a tenant lacks, except a (role, action) whose latest tenant change is a REVOKE.
CREATE OR REPLACE FUNCTION platform.roll_out_policy_template(p_tenant uuid, p_reason text, p_performed_by text) RETURNS integer
  LANGUAGE plpgsql SECURITY DEFINER
  SET search_path = pg_catalog, platform
  AS $$
DECLARE
  v_prev    text := current_setting('app.tenant_id', true);
  v_cur     integer;
  v_new     integer;
  v_max_no  integer;
  v_added   integer;
  v_rollout uuid;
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
                        AND r.effect = t.effect AND r.condition = t.condition)
     AND NOT platform.policy_revoked_by_tenant(p_tenant, t.role, t.action, t.effect);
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
                          AND r.effect = t.effect AND r.condition = t.condition)
       AND NOT platform.policy_revoked_by_tenant(p_tenant, t.role, t.action, t.effect);
  INSERT INTO platform.policy_rollout (tenant_id, from_version, to_version, rules_added, reason, performed_by)
    VALUES (p_tenant, v_cur, v_new, v_added, p_reason, p_performed_by)
    RETURNING rollout_id INTO v_rollout;

  -- Same transaction: the audit-chain record exists if and only if the rollout does.
  INSERT INTO platform.outbox (tenant_id, aggregate_type, aggregate_id, event_type, partition_key, payload,
                               correlation_id, created_at, available_at)
    VALUES (p_tenant, 'policy', v_new::text, 'platform.policy.rolled_out', p_tenant::text,
            jsonb_build_object('rolloutId', v_rollout, 'fromVersion', v_cur, 'toVersion', v_new,
                               'rulesAdded', v_added, 'performedBy', p_performed_by,
                               'reasonSha256', encode(sha256(convert_to(p_reason, 'UTF8')), 'hex')),
            NULL, now(), now());

  PERFORM set_config('app.tenant_id', COALESCE(v_prev, ''), true);
  RETURN v_new;
END
$$;
