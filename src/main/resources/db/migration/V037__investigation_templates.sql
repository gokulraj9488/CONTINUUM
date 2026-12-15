-- V037 (FR-I-14): investigation templates. A tenant defines, for a recurring finding type, the standard
-- hypothesis, remediation actions and verification requirements. A template is versioned and insert-only: a change
-- is a new version, and an investigation that applied version N keeps pointing at version N. Applying a template
-- creates ordinary actions and requirements through the same rules as a person defining them by hand (one audited
-- command; a high-impact action still needs approval; the independence rules are unchanged). A template holds no
-- account identifiers or personal data: the account and its reference at the source are supplied when applied.

CREATE TABLE investigation.template (
  tenant_id     uuid        NOT NULL REFERENCES platform.tenant (id),
  template_id   uuid        NOT NULL,
  version       integer     NOT NULL CHECK (version > 0),
  name          text        NOT NULL CHECK (length(name) BETWEEN 1 AND 200),
  description   text        CHECK (description IS NULL OR length(description) <= 2000),
  rule_key      text        CHECK (rule_key IS NULL OR length(rule_key) BETWEEN 1 AND 200),
  hypothesis    text        CHECK (hypothesis IS NULL OR length(hypothesis) <= 2000),
  actions       jsonb       NOT NULL CHECK (jsonb_typeof(actions) = 'array'),
  requirements  jsonb       NOT NULL CHECK (jsonb_typeof(requirements) = 'array'),
  retired       boolean     NOT NULL DEFAULT false,
  recorded_by   uuid        NOT NULL,
  recorded_at   timestamptz NOT NULL,
  command_id    uuid        NOT NULL,
  PRIMARY KEY (tenant_id, template_id, version)
);
CREATE INDEX template_latest ON investigation.template (tenant_id, template_id, version DESC);

ALTER TABLE investigation.template ENABLE ROW LEVEL SECURITY;
ALTER TABLE investigation.template FORCE ROW LEVEL SECURITY;
CREATE POLICY template_isolation_select ON investigation.template FOR SELECT TO continuum_app
  USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY template_isolation_insert ON investigation.template FOR INSERT TO continuum_app
  WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));
GRANT SELECT, INSERT ON investigation.template TO continuum_app;
CREATE TRIGGER template_append_only BEFORE UPDATE OR DELETE ON investigation.template
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();

-- Reading templates follows reading investigations; writing them is for the people who run investigations and the
-- tenant administrator. Applying one needs, in addition, the rights to request actions and define requirements.
-- New tenants receive the rules from the template; existing tenants through the audited policy rollout.
INSERT INTO platform.policy_template_rule (rule_no, role, action, effect, condition) VALUES
  (381, 'analyst',          'investigation.template.read',   'ALLOW', '{}'),
  (382, 'analyst',          'investigation.template.manage', 'ALLOW', '{"actorType":["HUMAN"]}'),
  (383, 'tenant_admin',     'investigation.template.read',   'ALLOW', '{}'),
  (384, 'tenant_admin',     'investigation.template.manage', 'ALLOW', '{"actorType":["HUMAN"]}'),
  (385, 'auditor_readonly', 'investigation.template.read',   'ALLOW', '{}'),
  -- The AI actor is denied every action it does not need, explicitly (see AiActorPolicyIT).
  (386, 'ai_system',        'investigation.template.read',   'DENY',  '{}'),
  (387, 'ai_system',        'investigation.template.manage', 'DENY',  '{}');
