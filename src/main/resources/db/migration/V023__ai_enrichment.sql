-- V023: Phase 5: AI enrichment (advisory and cited), the per-tenant AI policy, and the AI budget ledger.
--
-- * AI output is stored only in the new schema `enrichment`. Nothing here can change a finding, an
--   investigation, an approval, a verification result or a memory fact (SEC-54, ADR-022).
-- * Every table is insert-only (platform.reject_mutation) with forced row-level security, like Phase 4.
-- * The AI runs as its own named system actor, `system:continuum-ai`, holding only the role `ai_system`.
--   A trigger reserves that role for that actor (and that actor for that role), and the policy template
--   gives the role five reads plus `enrichment.system`, and an explicit DENY on every other action.
--   NOTE: the AI actor uses the same database role (continuum_app) as the rest of the application. The
--   actor separation is enforced by the application's authorisation boundary and by build-time module
--   rules, not by PostgreSQL privileges (documented residual risk, PHASE5_AI_SECURITY_MODEL.md).
-- * Existing tenants receive the new policy rules only through the audited platform.roll_out_policy_template.

-- ---------------------------------------------------------------------------------------------------
-- 1. The AI system actor and its reserved role
-- ---------------------------------------------------------------------------------------------------

ALTER TABLE platform.actor_role DROP CONSTRAINT actor_role_role_check;
ALTER TABLE platform.actor_role ADD CONSTRAINT actor_role_role_check CHECK (role IN (
  'tenant_admin', 'analyst', 'auditor_readonly', 'privacy_admin', 'integration_admin',
  'source_system', 'derivation_engine', 'inference_engine', 'platform_system',
  'action_owner', 'verifier', 'approver', 'risk_acceptor', 'ai_system'));

-- The role guard reads the actor a role is granted to. The owner (provisioning and migrations, always under a
-- tenant context) can read the tenant's actors through the policy actor_owner_select of V015.
CREATE FUNCTION platform.guard_ai_system_role() RETURNS trigger
  LANGUAGE plpgsql
  SET search_path = pg_catalog, platform
  AS $$
DECLARE
  v_subject text;
  v_type    text;
BEGIN
  SELECT a.subject, a.actor_type INTO v_subject, v_type
    FROM platform.actor a
   WHERE a.tenant_id = NEW.tenant_id AND a.id = NEW.actor_id;
  IF NEW.role = 'ai_system' AND (v_subject IS DISTINCT FROM 'system:continuum-ai' OR v_type IS DISTINCT FROM 'SYSTEM') THEN
    RAISE EXCEPTION 'the ai_system role is reserved for the actor system:continuum-ai' USING ERRCODE = '42501';
  END IF;
  IF v_subject = 'system:continuum-ai' AND NEW.role <> 'ai_system' THEN
    RAISE EXCEPTION 'system:continuum-ai can hold only the ai_system role' USING ERRCODE = '42501';
  END IF;
  RETURN NEW;
END
$$;

CREATE TRIGGER actor_role_ai_guard BEFORE INSERT ON platform.actor_role
  FOR EACH ROW EXECUTE FUNCTION platform.guard_ai_system_role();

-- Existing tenants: create the AI actor once.
DO $ai_actor$
DECLARE
  t       uuid;
  v_actor uuid;
  v_prev  text := current_setting('app.tenant_id', true);
BEGIN
  FOR t IN SELECT id FROM platform.tenant ORDER BY id LOOP
    PERFORM set_config('app.tenant_id', t::text, true);
    IF NOT EXISTS (SELECT 1 FROM platform.actor a WHERE a.tenant_id = t AND a.subject = 'system:continuum-ai') THEN
      v_actor := gen_random_uuid();
      INSERT INTO platform.actor (tenant_id, id, actor_type, subject, display_name)
        VALUES (t, v_actor, 'SYSTEM', 'system:continuum-ai', 'CONTINUUM AI enrichment (advisory only)');
      INSERT INTO platform.actor_role (tenant_id, actor_id, role) VALUES (t, v_actor, 'ai_system');
    END IF;
  END LOOP;
  PERFORM set_config('app.tenant_id', COALESCE(v_prev, ''), true);
END
$ai_actor$;

-- New tenants: provisioning also creates the AI actor (privileges of the function are unchanged).
CREATE OR REPLACE FUNCTION platform.provision_tenant(
    p_slug text, p_name text, p_issuer text, p_claim_value text,
    p_admin_subject text, p_admin_display_name text) RETURNS uuid
  LANGUAGE plpgsql SECURITY DEFINER
  SET search_path = pg_catalog, platform
  AS $$
DECLARE
  v_tenant uuid := gen_random_uuid();
  v_admin  uuid := gen_random_uuid();
  v_system uuid := gen_random_uuid();
  v_ai     uuid := gen_random_uuid();
  v_prev   text := current_setting('app.tenant_id', true);
BEGIN
  PERFORM set_config('app.tenant_id', v_tenant::text, true);

  INSERT INTO platform.tenant (id, slug, name) VALUES (v_tenant, p_slug, p_name);
  INSERT INTO platform.tenant_identity_mapping (tenant_id, issuer, claim_value)
    VALUES (v_tenant, p_issuer, p_claim_value);

  INSERT INTO platform.actor (tenant_id, id, actor_type, subject, display_name)
    VALUES (v_tenant, v_admin,  'HUMAN',  p_admin_subject,       p_admin_display_name),
           (v_tenant, v_system, 'SYSTEM', 'system:continuum',    'CONTINUUM internal processes'),
           (v_tenant, v_ai,     'SYSTEM', 'system:continuum-ai', 'CONTINUUM AI enrichment (advisory only)');
  INSERT INTO platform.actor_role (tenant_id, actor_id, role)
    VALUES (v_tenant, v_admin, 'tenant_admin'),
           (v_tenant, v_system, 'platform_system'),
           (v_tenant, v_ai, 'ai_system');

  INSERT INTO platform.policy_version (tenant_id, version, description)
    VALUES (v_tenant, 1, 'Default policy from platform template');
  INSERT INTO platform.policy_rule (tenant_id, policy_version, rule_no, role, action, effect, condition)
    SELECT v_tenant, 1, rule_no, role, action, effect, condition FROM platform.policy_template_rule;

  PERFORM set_config('app.tenant_id', COALESCE(v_prev, ''), true);
  RETURN v_tenant;
END
$$;

-- ---------------------------------------------------------------------------------------------------
-- 2. Policy template (new tenants; existing tenants through platform.roll_out_policy_template)
-- ---------------------------------------------------------------------------------------------------

INSERT INTO platform.policy_template_rule (rule_no, role, action, effect, condition) VALUES
  (110, 'analyst',          'enrichment.read',        'ALLOW', '{}'),
  (111, 'analyst',          'enrichment.trace.read',  'ALLOW', '{}'),
  (112, 'analyst',          'enrichment.request',     'ALLOW', '{"actorType":["HUMAN"]}'),
  (113, 'analyst',          'enrichment.feedback',    'ALLOW', '{"actorType":["HUMAN"]}'),
  (114, 'analyst',          'ai.budget.read',         'ALLOW', '{}'),
  (115, 'tenant_admin',     'enrichment.read',        'ALLOW', '{}'),
  (116, 'tenant_admin',     'enrichment.trace.read',  'ALLOW', '{}'),
  (117, 'tenant_admin',     'ai.policy.read',         'ALLOW', '{}'),
  (118, 'tenant_admin',     'ai.policy.manage',       'ALLOW', '{"actorType":["HUMAN"]}'),
  (119, 'tenant_admin',     'ai.budget.read',         'ALLOW', '{}'),
  (120, 'auditor_readonly', 'enrichment.read',        'ALLOW', '{}'),
  (121, 'auditor_readonly', 'enrichment.trace.read',  'ALLOW', '{}'),
  (122, 'auditor_readonly', 'enrichment.raw.read',    'ALLOW', '{}'),
  (123, 'auditor_readonly', 'ai.policy.read',         'ALLOW', '{}'),
  (124, 'auditor_readonly', 'ai.budget.read',         'ALLOW', '{}'),
  -- The AI actor: five reads and its own pipeline step, nothing else.
  (125, 'ai_system', 'enrichment.system',     'ALLOW', '{"actorType":["SYSTEM"]}'),
  (126, 'ai_system', 'finding.read',          'ALLOW', '{"actorType":["SYSTEM"]}'),
  (127, 'ai_system', 'memory.fact.read',      'ALLOW', '{"actorType":["SYSTEM"]}'),
  (128, 'ai_system', 'memory.entity.read',    'ALLOW', '{"actorType":["SYSTEM"]}'),
  (129, 'ai_system', 'memory.evidence.read',  'ALLOW', '{"actorType":["SYSTEM"]}'),
  (130, 'ai_system', 'investigation.read',    'ALLOW', '{"actorType":["SYSTEM"]}'),
  -- Explicit DENY for every other action. Default deny already refuses them; the explicit rule also defeats an
  -- ALLOW added by mistake later, because DENY overrides ALLOW (ADR-011). AiActorPolicyIT checks that this list
  -- covers every action the application defines.
  (131, 'ai_system', 'platform.actor.create',         'DENY', '{}'),
  (132, 'ai_system', 'platform.actor.read',           'DENY', '{}'),
  (133, 'ai_system', 'platform.outbox.read',          'DENY', '{}'),
  (134, 'ai_system', 'audit.read',                    'DENY', '{}'),
  (135, 'ai_system', 'audit.verify',                  'DENY', '{}'),
  (136, 'ai_system', 'memory.entity.create',          'DENY', '{}'),
  (137, 'ai_system', 'memory.fact.write',             'DENY', '{}'),
  (138, 'ai_system', 'memory.evidence.register',      'DENY', '{}'),
  (139, 'ai_system', 'memory.conclusion.read',        'DENY', '{}'),
  (140, 'ai_system', 'memory.conclusion.flag',        'DENY', '{}'),
  (141, 'ai_system', 'memory.erasure.execute',        'DENY', '{}'),
  (142, 'ai_system', 'integration.source.manage',     'DENY', '{}'),
  (143, 'ai_system', 'integration.source.read',       'DENY', '{}'),
  (144, 'ai_system', 'integration.event.ingest',      'DENY', '{}'),
  (145, 'ai_system', 'integration.event.read',        'DENY', '{}'),
  (146, 'ai_system', 'integration.rawevent.read',     'DENY', '{}'),
  (147, 'ai_system', 'integration.event.process',     'DENY', '{}'),
  (148, 'ai_system', 'integration.readback',          'DENY', '{}'),
  (149, 'ai_system', 'memory.match.read',             'DENY', '{}'),
  (150, 'ai_system', 'memory.match.decide',           'DENY', '{}'),
  (151, 'ai_system', 'rule.read',                     'DENY', '{}'),
  (152, 'ai_system', 'rule.author',                   'DENY', '{}'),
  (153, 'ai_system', 'rule.activate',                 'DENY', '{}'),
  (154, 'ai_system', 'rule.evaluate',                 'DENY', '{}'),
  (155, 'ai_system', 'finding.write',                 'DENY', '{}'),
  (156, 'ai_system', 'replay.run',                    'DENY', '{}'),
  (157, 'ai_system', 'webhook.manage',                'DENY', '{}'),
  (158, 'ai_system', 'webhook.deliver',               'DENY', '{}'),
  (159, 'ai_system', 'investigation.create',          'DENY', '{}'),
  (160, 'ai_system', 'investigation.update',          'DENY', '{}'),
  (161, 'ai_system', 'investigation.close',           'DENY', '{}'),
  (162, 'ai_system', 'investigation.reopen',          'DENY', '{}'),
  (163, 'ai_system', 'investigation.export',          'DENY', '{}'),
  (164, 'ai_system', 'investigation.system',          'DENY', '{}'),
  (165, 'ai_system', 'action.request',                'DENY', '{}'),
  (166, 'ai_system', 'action.update',                 'DENY', '{}'),
  (167, 'ai_system', 'action.claim',                  'DENY', '{}'),
  (168, 'ai_system', 'approval.request',              'DENY', '{}'),
  (169, 'ai_system', 'approval.decide',               'DENY', '{}'),
  (170, 'ai_system', 'outcome.risk_accept',           'DENY', '{}'),
  (171, 'ai_system', 'verification.define',           'DENY', '{}'),
  (172, 'ai_system', 'verification.run',              'DENY', '{}'),
  (173, 'ai_system', 'verification.attest',           'DENY', '{}'),
  (174, 'ai_system', 'platform.policy.read',          'DENY', '{}'),
  (175, 'ai_system', 'platform.policy.rollout.audit', 'DENY', '{}'),
  (176, 'ai_system', 'enrichment.read',               'DENY', '{}'),
  (177, 'ai_system', 'enrichment.trace.read',         'DENY', '{}'),
  (178, 'ai_system', 'enrichment.raw.read',           'DENY', '{}'),
  (179, 'ai_system', 'enrichment.request',            'DENY', '{}'),
  (180, 'ai_system', 'enrichment.feedback',           'DENY', '{}'),
  (181, 'ai_system', 'ai.policy.read',                'DENY', '{}'),
  (182, 'ai_system', 'ai.policy.manage',              'DENY', '{}'),
  (183, 'ai_system', 'ai.budget.read',                'DENY', '{}'),
  -- No human or other system role may run the AI pipeline step.
  (184, '*', 'enrichment.system', 'DENY', '{"actorType":["HUMAN"]}');

-- Existing tenants: the AI actor created above must hold its permissions and denials from the start (otherwise
-- every finding's enrichment trigger would be refused and retried until dead). This uses the same audited rollout
-- an operator would run: one new policy version per tenant, recorded in the audit chain by the outbox handler.
DO $rollout$
DECLARE
  t uuid;
BEGIN
  FOR t IN SELECT id FROM platform.tenant ORDER BY id LOOP
    PERFORM platform.roll_out_policy_template(
      t, 'Phase 5: AI enrichment actor permissions and explicit denials', 'migration V023');
  END LOOP;
END
$rollout$;

-- ---------------------------------------------------------------------------------------------------
-- 3. Tenant AI policy (versioned) and the budget ledger
-- ---------------------------------------------------------------------------------------------------

-- Version 0 is the built-in default (AI disabled) and is not stored. Each change inserts the next version.
CREATE TABLE platform.ai_policy_version (
  tenant_id    uuid        NOT NULL REFERENCES platform.tenant (id),
  version      integer     NOT NULL CHECK (version > 0),
  policy       jsonb       NOT NULL,
  changed_keys text[]      NOT NULL,
  recorded_by  uuid        NOT NULL,
  recorded_at  timestamptz NOT NULL,
  command_id   uuid        NOT NULL,
  PRIMARY KEY (tenant_id, version)
);

-- One RESERVE per invocation before the provider is called, and at most one terminal entry (SETTLE or RELEASE).
-- Usage of a period = settled amounts + every reservation without a terminal entry (in flight, or an invocation
-- whose outcome could not be established). A reservation is never released just because no response was recorded.
CREATE TABLE platform.ai_usage_entry (
  tenant_id      uuid        NOT NULL REFERENCES platform.tenant (id),
  entry_id       uuid        NOT NULL,
  period         date        NOT NULL CHECK (extract(day FROM period) = 1),
  kind           text        NOT NULL CHECK (kind IN ('RESERVE', 'SETTLE', 'RELEASE')),
  invocation_id  uuid        NOT NULL,
  input_tokens   integer     NOT NULL CHECK (input_tokens >= 0),
  output_tokens  integer     NOT NULL CHECK (output_tokens >= 0),
  cost_micro_usd bigint      NOT NULL CHECK (cost_micro_usd >= 0),
  basis          text        NOT NULL CHECK (basis IN ('ESTIMATE', 'REPORTED', 'ESTIMATED_CONSERVATIVE',
                                                       'NOT_BILLED', 'RECONCILED')),
  recorded_at    timestamptz NOT NULL,
  command_id     uuid        NOT NULL,
  PRIMARY KEY (tenant_id, entry_id)
);
CREATE UNIQUE INDEX ai_usage_one_reservation ON platform.ai_usage_entry (tenant_id, invocation_id)
  WHERE kind = 'RESERVE';
CREATE UNIQUE INDEX ai_usage_one_terminal ON platform.ai_usage_entry (tenant_id, invocation_id)
  WHERE kind IN ('SETTLE', 'RELEASE');
CREATE INDEX ai_usage_by_period ON platform.ai_usage_entry (tenant_id, period, kind);

DO $ai_platform$
DECLARE
  t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['ai_policy_version', 'ai_usage_entry'] LOOP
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
$ai_platform$;

-- ---------------------------------------------------------------------------------------------------
-- 4. Schema enrichment
-- ---------------------------------------------------------------------------------------------------

CREATE SCHEMA enrichment;
GRANT USAGE ON SCHEMA enrichment TO continuum_app;

-- One request per subject version and capability. Automatic requests are idempotent per subject version.
CREATE TABLE enrichment.request (
  tenant_id       uuid        NOT NULL REFERENCES platform.tenant (id),
  request_id      uuid        NOT NULL,
  subject_kind    text        NOT NULL CHECK (subject_kind IN ('FINDING', 'INVESTIGATION')),
  subject_id      uuid        NOT NULL,
  subject_version integer     NOT NULL CHECK (subject_version >= 0),
  capability      text        NOT NULL CHECK (capability IN ('CONSEQUENCE_ANALYSIS', 'SIMILAR_CASES',
                                                             'SCOPE_SUGGESTION', 'DRAFT_NARRATIVE')),
  origin          text        NOT NULL CHECK (origin IN ('AUTOMATIC', 'HUMAN')),
  bindings_hash   text,
  requested_by    uuid        NOT NULL,
  requested_at    timestamptz NOT NULL,
  correlation_id  text,
  command_id      uuid        NOT NULL,
  PRIMARY KEY (tenant_id, request_id)
);
CREATE UNIQUE INDEX request_automatic_once ON enrichment.request
  (tenant_id, subject_kind, subject_id, subject_version, capability) WHERE origin = 'AUTOMATIC';
CREATE INDEX request_by_subject ON enrichment.request (tenant_id, subject_kind, subject_id, requested_at DESC);

-- The request's lifecycle; the current state is the highest seq.
CREATE TABLE enrichment.request_state (
  tenant_id     uuid        NOT NULL,
  request_id    uuid        NOT NULL,
  seq           integer     NOT NULL CHECK (seq > 0),
  state         text        NOT NULL CHECK (state IN ('QUEUED', 'RUNNING', 'RETRY_SCHEDULED', 'COMPLETED',
                                                      'COMPLETED_NO_CASES', 'SKIPPED_DISABLED', 'SKIPPED_POLICY',
                                                      'SKIPPED_BUDGET', 'SKIPPED_BUDGET_RESERVE', 'REJECTED',
                                                      'FAILED', 'DISCARDED_KILLED')),
  reason        text        CHECK (reason IS NULL OR reason ~ '^[A-Z][A-Z0-9_]{0,63}$'),
  invocation_id uuid,
  recorded_at   timestamptz NOT NULL,
  command_id    uuid        NOT NULL,
  PRIMARY KEY (tenant_id, request_id, seq),
  FOREIGN KEY (tenant_id, request_id) REFERENCES enrichment.request (tenant_id, request_id)
);

-- Exactly what was sent (already redacted), plus what was never sent (the alias map and the redaction report).
CREATE TABLE enrichment.context_package (
  tenant_id         uuid        NOT NULL,
  package_id        uuid        NOT NULL,
  request_id        uuid        NOT NULL,
  schema_version    text        NOT NULL,
  retrieval_version text        NOT NULL,
  built_at          timestamptz NOT NULL,
  valid_at          timestamptz NOT NULL,
  known_at          timestamptz NOT NULL,
  model_view        jsonb       NOT NULL,
  alias_map         jsonb       NOT NULL,
  redaction_report  jsonb       NOT NULL,
  truncation        jsonb       NOT NULL,
  content_sha256    text        NOT NULL CHECK (content_sha256 ~ '^[0-9a-f]{64}$'),
  size_chars        integer     NOT NULL CHECK (size_chars >= 0),
  command_id        uuid        NOT NULL,
  PRIMARY KEY (tenant_id, package_id),
  UNIQUE (tenant_id, request_id),
  FOREIGN KEY (tenant_id, request_id) REFERENCES enrichment.request (tenant_id, request_id)
);

-- One row per provider attempt. lease_token is the ownership token: only the worker holding the current
-- invocation's token may complete it; a reclaimed invocation is closed as OUTCOME_UNKNOWN first.
CREATE TABLE enrichment.invocation (
  tenant_id               uuid        NOT NULL,
  invocation_id           uuid        NOT NULL,
  request_id              uuid        NOT NULL,
  package_id              uuid        NOT NULL,
  attempt                 integer     NOT NULL CHECK (attempt > 0),
  round                   integer     NOT NULL CHECK (round >= 0),
  provider_id             text        NOT NULL CHECK (provider_id ~ '^[a-z][a-z0-9-]{1,30}$'),
  catalogue_key           text        NOT NULL,
  model_id                text        NOT NULL,
  template_id             text        NOT NULL,
  template_version        integer     NOT NULL CHECK (template_version > 0),
  template_sha256         text        NOT NULL CHECK (template_sha256 ~ '^[0-9a-f]{64}$'),
  rendered_request_sha256 text        NOT NULL CHECK (rendered_request_sha256 ~ '^[0-9a-f]{64}$'),
  routing                 jsonb       NOT NULL,
  parameters              jsonb       NOT NULL,
  lease_token             uuid        NOT NULL,
  lease_expires_at        timestamptz NOT NULL,
  outbox_event_id         uuid,
  outbox_delivery         integer,
  duplicate_call_risk     boolean     NOT NULL,
  started_at              timestamptz NOT NULL,
  command_id              uuid        NOT NULL,
  PRIMARY KEY (tenant_id, invocation_id),
  UNIQUE (tenant_id, request_id, attempt),
  FOREIGN KEY (tenant_id, request_id) REFERENCES enrichment.request (tenant_id, request_id),
  FOREIGN KEY (tenant_id, package_id) REFERENCES enrichment.context_package (tenant_id, package_id)
);

CREATE TABLE enrichment.invocation_result (
  tenant_id              uuid        NOT NULL,
  invocation_id          uuid        NOT NULL,
  outcome                text        NOT NULL CHECK (outcome IN ('ACCEPTED', 'REJECTED_UNPARSEABLE', 'REJECTED_SCHEMA',
                                                                 'REJECTED_NO_VALID_CLAIM', 'REJECTED_STRUCTURE',
                                                                 'FAILED_TRANSIENT', 'FAILED_PERMANENT', 'REFUSED',
                                                                 'MALFORMED', 'DISCARDED_KILLED', 'OUTCOME_UNKNOWN')),
  outcome_certainty      text        NOT NULL CHECK (outcome_certainty IN ('KNOWN', 'UNKNOWN')),
  failure_code           text        CHECK (failure_code IS NULL OR failure_code ~ '^[A-Z][A-Z0-9_]{0,63}$'),
  finish_reason          text,
  reported_model_version text,
  provider_request_id    text,
  raw_output             text        CHECK (raw_output IS NULL OR length(raw_output) <= 65536),
  raw_output_sha256      text        CHECK (raw_output_sha256 IS NULL OR raw_output_sha256 ~ '^[0-9a-f]{64}$'),
  input_tokens           integer     NOT NULL CHECK (input_tokens >= 0),
  output_tokens          integer     NOT NULL CHECK (output_tokens >= 0),
  usage_basis            text        NOT NULL CHECK (usage_basis IN ('REPORTED', 'ESTIMATED_CONSERVATIVE',
                                                                     'NOT_BILLED', 'UNKNOWN')),
  cost_micro_usd         bigint      NOT NULL CHECK (cost_micro_usd >= 0),
  latency_ms             bigint      CHECK (latency_ms IS NULL OR latency_ms >= 0),
  validation_report      jsonb,
  completed_at           timestamptz NOT NULL,
  command_id             uuid        NOT NULL,
  PRIMARY KEY (tenant_id, invocation_id),
  FOREIGN KEY (tenant_id, invocation_id) REFERENCES enrichment.invocation (tenant_id, invocation_id)
);

-- The validated, advisory output: only statements that passed validation, with every alias resolved.
CREATE TABLE enrichment.enrichment (
  tenant_id           uuid        NOT NULL,
  enrichment_id       uuid        NOT NULL,
  invocation_id       uuid        NOT NULL,
  request_id          uuid        NOT NULL,
  package_id          uuid        NOT NULL,
  subject_kind        text        NOT NULL CHECK (subject_kind IN ('FINDING', 'INVESTIGATION')),
  subject_id          uuid        NOT NULL,
  subject_version     integer     NOT NULL,
  capability          text        NOT NULL,
  content             jsonb       NOT NULL,
  statements_total    integer     NOT NULL CHECK (statements_total >= 0),
  statements_valid    integer     NOT NULL CHECK (statements_valid >= 0),
  claims_valid        integer     NOT NULL CHECK (claims_valid >= 0),
  hypotheses_valid    integer     NOT NULL CHECK (hypotheses_valid >= 0),
  statements_rejected integer     NOT NULL CHECK (statements_rejected >= 0),
  created_at          timestamptz NOT NULL,
  command_id          uuid        NOT NULL,
  PRIMARY KEY (tenant_id, enrichment_id),
  UNIQUE (tenant_id, invocation_id),
  FOREIGN KEY (tenant_id, invocation_id) REFERENCES enrichment.invocation (tenant_id, invocation_id)
);
CREATE INDEX enrichment_by_subject ON enrichment.enrichment (tenant_id, subject_kind, subject_id, created_at DESC);

-- Human-asserted ratings and corrections (FR-E-03, SEC-46). Never used to change any model or template.
CREATE TABLE enrichment.feedback (
  tenant_id        uuid        NOT NULL,
  feedback_id      uuid        NOT NULL,
  enrichment_id    uuid        NOT NULL,
  statement_id     text        CHECK (statement_id IS NULL OR statement_id ~ '^S[1-9][0-9]?$'),
  rating           text        NOT NULL CHECK (rating IN ('USEFUL_CORRECT', 'USEFUL_WITH_ERRORS',
                                                          'CORRECT_NOT_USEFUL', 'NOT_USEFUL_INCORRECT')),
  correction_text  text        CHECK (correction_text IS NULL OR length(correction_text) BETWEEN 1 AND 2000),
  rater_id         uuid        NOT NULL,
  rated_at         timestamptz NOT NULL,
  blind_session_id uuid,
  command_id       uuid        NOT NULL,
  PRIMARY KEY (tenant_id, feedback_id),
  FOREIGN KEY (tenant_id, enrichment_id) REFERENCES enrichment.enrichment (tenant_id, enrichment_id)
);
CREATE INDEX feedback_by_enrichment ON enrichment.feedback (tenant_id, enrichment_id, rated_at);

DO $enrichment$
DECLARE
  t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['request', 'request_state', 'context_package', 'invocation', 'invocation_result',
                           'enrichment', 'feedback'] LOOP
    EXECUTE format('ALTER TABLE enrichment.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE enrichment.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format($f$CREATE POLICY %I ON enrichment.%I FOR SELECT TO continuum_app
                      USING (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_select', t);
    EXECUTE format($f$CREATE POLICY %I ON enrichment.%I FOR INSERT TO continuum_app
                      WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_insert', t);
    EXECUTE format('GRANT SELECT, INSERT ON enrichment.%I TO continuum_app', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON enrichment.%I FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation()',
                   t || '_append_only', t);
  END LOOP;
END
$enrichment$;
