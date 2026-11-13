-- V021: a policy rollout is also a record in the hash-chained audit log (P3-8, SR-19).
--
-- Until now a rollout (platform.roll_out_policy_template, run by an operator through the provisioning role) was recorded
-- in the insert-only platform.policy_rollout table only. The audit chain is written by the application, so the function
-- now publishes an outbox event in the same transaction, and a handler written for it (PolicyRolloutAuditHandler) records
-- the rollout as an audited command by the tenant's internal system actor. The operator's identity is carried in the
-- record; the free-text reason is carried as a hash (audit details hold identifiers, counts, hashes and codes).
--
-- The event is published only when a rollout actually creates a new version, so an idempotent no-op rollout adds nothing.
-- Rule 81 below gives the system actor the permission the handler needs; the first rollout after this migration adds it
-- to a tenant that lacks it, in the same new version that the event is about.

INSERT INTO platform.policy_template_rule (rule_no, role, action, effect, condition) VALUES
  (81, 'platform_system', 'platform.policy.rollout.audit', 'ALLOW', '{"actorType":["SYSTEM"]}');

-- The rollout function runs as the owner and must be able to publish for the tenant it is rolling out.
CREATE POLICY outbox_owner_insert ON platform.outbox FOR INSERT TO continuum_owner
  WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));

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
