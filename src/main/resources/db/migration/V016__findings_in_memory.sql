-- V016: a finding is represented in memory by a FINDING entity whose derived conclusion fact carries its
-- assessment. Each new finding version supersedes the previous conclusion (one value at a time, derived by the
-- same source relationship), and the existing staleness machinery flags the current conclusion when one of its
-- supporting input facts is superseded.
--
-- Also: a live evaluation is idempotent per (rule version, root, trigger). The earlier index included the
-- knowledge time, which would let a retry evaluate again; the trigger itself is the logical key.

INSERT INTO memory.entity_type (code, description) VALUES
  ('FINDING', 'A change-intelligence finding: an assessed condition with its evidence');

INSERT INTO memory.predicate_def (predicate, subject_type, kind, value_type, cardinality, personal_data, description) VALUES
  ('finding_state', 'FINDING', 'ATTRIBUTE', 'STRING', 'ONE', false,
   'Derived conclusion: the assessment of a finding, with the version it belongs to');

INSERT INTO platform.policy_template_rule (rule_no, role, action, effect, condition) VALUES
  (80, 'platform_system', 'memory.entity.create', 'ALLOW', '{"actorType":["SYSTEM"]}');

DROP INDEX intelligence.evaluation_live_idempotent;
CREATE UNIQUE INDEX evaluation_live_idempotent ON intelligence.evaluation
  (tenant_id, rule_key, rule_version, root_entity_id, trigger_kind, trigger_ref) WHERE mode = 'LIVE';
