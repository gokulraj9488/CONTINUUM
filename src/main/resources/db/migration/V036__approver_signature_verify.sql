-- Showcase remediation (F5): the approver who signs a decision must be able to check the signature
-- of that decision. Verification is read-only: it recomputes a digest and checks it against the
-- stored signature and the public key; it changes nothing and signs nothing. Nothing else is
-- granted: the approver still cannot submit an assessment, import evidence, start a run, review
-- their own submission, or read signature internals beyond what verification reports.
-- New tenants receive the rule from the template; existing tenants receive it through the audited
-- policy rollout (platform.policy_rollout), which adds missing template rules as a new version.
INSERT INTO platform.policy_template_rule (rule_no, role, action, effect, condition) VALUES
  (380, 'approver', 'trust.signature.verify', 'ALLOW', '{}');
