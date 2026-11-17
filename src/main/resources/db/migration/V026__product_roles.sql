-- V026: product roles, role revocation, actor suspension and the new actions (docs/AUTHENTICATION_AND_IDENTITY.md).
--
-- platform.actor_role stays append-only: a grant is never deleted. Removing a role is a REVOKE row in
-- platform.actor_role_event; granting it again is a GRANT row. The effective state of a role is its latest event, or
-- GRANT when no event exists (every role granted before V026). Suspending an actor is a SUSPENDED row in
-- platform.actor_status_event; a suspended actor's tokens are refused on the next request. History is never rewritten.
--
-- The product roles (Organisation Owner, Administrator, GRC Manager, Risk Analyst, Investigator, Auditor) are bundles of
-- the existing policy roles; they change no policy rule and no separation-of-duty rule. The bundle table is the
-- reference the application reads.

CREATE TABLE platform.actor_role_event (
  tenant_id   uuid        NOT NULL DEFAULT platform.current_tenant_id(),
  id          bigint      GENERATED ALWAYS AS IDENTITY,
  actor_id    uuid        NOT NULL,
  role        text        NOT NULL,
  event       text        NOT NULL CHECK (event IN ('GRANT', 'REVOKE')),
  reason      text        CHECK (reason IS NULL OR length(reason) <= 300),
  recorded_at timestamptz NOT NULL DEFAULT now(),
  recorded_by uuid,
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, actor_id) REFERENCES platform.actor (tenant_id, id)
);
CREATE INDEX actor_role_event_by_actor ON platform.actor_role_event (tenant_id, actor_id, role, id DESC);

CREATE TABLE platform.actor_status_event (
  tenant_id   uuid        NOT NULL DEFAULT platform.current_tenant_id(),
  id          bigint      GENERATED ALWAYS AS IDENTITY,
  actor_id    uuid        NOT NULL,
  status      text        NOT NULL CHECK (status IN ('ACTIVE', 'SUSPENDED')),
  reason      text        CHECK (reason IS NULL OR length(reason) <= 300),
  recorded_at timestamptz NOT NULL DEFAULT now(),
  recorded_by uuid,
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, actor_id) REFERENCES platform.actor (tenant_id, id)
);
CREATE INDEX actor_status_event_by_actor ON platform.actor_status_event (tenant_id, actor_id, id DESC);

DO $events$
DECLARE
  t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['actor_role_event', 'actor_status_event'] LOOP
    EXECUTE format('ALTER TABLE platform.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE platform.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format($f$CREATE POLICY %I ON platform.%I FOR SELECT TO continuum_app
                      USING (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_select', t);
    EXECUTE format($f$CREATE POLICY %I ON platform.%I FOR INSERT TO continuum_app
                      WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_insert', t);
    EXECUTE format('GRANT SELECT, INSERT ON platform.%I TO continuum_app', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON platform.%I FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation()',
                   t || '_append_only', t);
  END LOOP;
END
$events$;

-- The provisioner creates product organisations: provision_tenant, then the owner's extra roles of the bundle.
CREATE FUNCTION platform.provision_product_tenant(
    p_slug text, p_name text, p_issuer text, p_claim_value text,
    p_owner_subject text, p_owner_display_name text) RETURNS uuid
  LANGUAGE plpgsql SECURITY DEFINER
  SET search_path = pg_catalog, platform
  AS $$
DECLARE
  v_tenant uuid;
  v_owner  uuid;
  v_prev   text := current_setting('app.tenant_id', true);
  r        text;
BEGIN
  v_tenant := platform.provision_tenant(p_slug, p_name, p_issuer, p_claim_value, p_owner_subject, p_owner_display_name);
  PERFORM set_config('app.tenant_id', v_tenant::text, true);
  SELECT id INTO v_owner FROM platform.actor WHERE tenant_id = v_tenant AND subject = p_owner_subject;
  FOREACH r IN ARRAY ARRAY['integration_admin', 'privacy_admin', 'approver', 'risk_acceptor'] LOOP
    INSERT INTO platform.actor_role (tenant_id, actor_id, role) VALUES (v_tenant, v_owner, r);
  END LOOP;
  PERFORM set_config('app.tenant_id', COALESCE(v_prev, ''), true);
  RETURN v_tenant;
END
$$;
REVOKE ALL ON FUNCTION platform.provision_product_tenant(text, text, text, text, text, text) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION platform.provision_product_tenant(text, text, text, text, text, text) TO continuum_provisioner;

-- New actions. Tenant administrators manage members, the organisation profile, AI providers and connector credentials;
-- every human role can read and verify signatures and decision records; platform_system signs records.
INSERT INTO platform.policy_template_rule (rule_no, role, action, effect, condition) VALUES
  (200, 'tenant_admin',      'organisation.read',              'ALLOW', '{}'),
  (201, 'tenant_admin',      'organisation.manage',            'ALLOW', '{"actorType":["HUMAN"]}'),
  (202, 'tenant_admin',      'organisation.member.read',       'ALLOW', '{}'),
  (203, 'tenant_admin',      'organisation.member.manage',     'ALLOW', '{"actorType":["HUMAN"]}'),
  (204, 'tenant_admin',      'ai.provider.read',               'ALLOW', '{}'),
  (205, 'tenant_admin',      'ai.provider.manage',             'ALLOW', '{"actorType":["HUMAN"]}'),
  (206, 'tenant_admin',      'integration.credential.manage',  'ALLOW', '{"actorType":["HUMAN"]}'),
  (207, 'integration_admin', 'integration.credential.manage',  'ALLOW', '{"actorType":["HUMAN"]}'),
  (208, 'analyst',           'organisation.read',              'ALLOW', '{}'),
  (209, 'analyst',           'organisation.member.read',       'ALLOW', '{}'),
  (210, 'analyst',           'ai.provider.read',               'ALLOW', '{}'),
  (211, 'auditor_readonly',  'organisation.read',              'ALLOW', '{}'),
  (212, 'auditor_readonly',  'organisation.member.read',       'ALLOW', '{}'),
  (213, 'auditor_readonly',  'ai.provider.read',               'ALLOW', '{}'),
  (220, 'tenant_admin',      'trust.signature.read',           'ALLOW', '{}'),
  (221, 'tenant_admin',      'trust.signature.verify',         'ALLOW', '{}'),
  (222, 'tenant_admin',      'trust.decision.read',            'ALLOW', '{}'),
  (223, 'tenant_admin',      'trust.decision.replay',          'ALLOW', '{}'),
  (224, 'analyst',           'trust.signature.read',           'ALLOW', '{}'),
  (225, 'analyst',           'trust.signature.verify',         'ALLOW', '{}'),
  (226, 'analyst',           'trust.decision.read',            'ALLOW', '{}'),
  (227, 'analyst',           'trust.decision.replay',          'ALLOW', '{}'),
  (228, 'auditor_readonly',  'trust.signature.read',           'ALLOW', '{}'),
  (229, 'auditor_readonly',  'trust.signature.verify',         'ALLOW', '{}'),
  (230, 'auditor_readonly',  'trust.decision.read',            'ALLOW', '{}'),
  (231, 'auditor_readonly',  'trust.decision.replay',          'ALLOW', '{}'),
  (232, 'approver',          'trust.signature.read',           'ALLOW', '{}'),
  (233, 'approver',          'trust.decision.read',            'ALLOW', '{}'),
  (234, 'verifier',          'trust.signature.read',           'ALLOW', '{}'),
  (235, 'verifier',          'trust.signature.verify',         'ALLOW', '{}'),
  (236, 'action_owner',      'trust.signature.read',           'ALLOW', '{}'),
  (237, 'risk_acceptor',     'trust.decision.read',            'ALLOW', '{}'),
  (238, 'privacy_admin',     'trust.signature.read',           'ALLOW', '{}'),
  (239, 'platform_system',   'trust.sign',                     'ALLOW', '{"actorType":["SYSTEM"]}'),
  (240, 'platform_system',   'trust.signature.read',           'ALLOW', '{"actorType":["SYSTEM"]}'),
  -- The AI actor may not touch any of them (AiActorPolicyIT: the DENY list covers every action).
  (250, 'ai_system', 'organisation.read',             'DENY', '{}'),
  (251, 'ai_system', 'organisation.manage',           'DENY', '{}'),
  (252, 'ai_system', 'organisation.member.read',      'DENY', '{}'),
  (253, 'ai_system', 'organisation.member.manage',    'DENY', '{}'),
  (254, 'ai_system', 'ai.provider.read',              'DENY', '{}'),
  (255, 'ai_system', 'ai.provider.manage',            'DENY', '{}'),
  (256, 'ai_system', 'integration.credential.manage', 'DENY', '{}'),
  (257, 'ai_system', 'trust.signature.read',          'DENY', '{}'),
  (258, 'ai_system', 'trust.signature.verify',        'DENY', '{}'),
  (259, 'ai_system', 'trust.decision.read',           'DENY', '{}'),
  (260, 'ai_system', 'trust.decision.replay',         'DENY', '{}'),
  (261, 'ai_system', 'trust.sign',                    'DENY', '{}');
