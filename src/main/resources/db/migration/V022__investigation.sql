-- V022: Phase 4: persistent investigation and independent verification.
--
-- Every table is insert-only (a trigger rejects UPDATE and DELETE) and forced row-level security isolates tenants.
-- Current state is the latest row; history is never rewritten, so closure history survives reopening and a
-- point-in-time view is "the latest row recorded at or before T". A claim is a row here with basis ASSERTED; it never
-- creates a memory fact. New roles and policy rules go into the policy template; existing tenants receive them only
-- through the audited platform.roll_out_policy_template.

CREATE SCHEMA investigation;
GRANT USAGE ON SCHEMA investigation TO continuum_app;
GRANT USAGE ON SCHEMA investigation TO continuum_worker;

ALTER TABLE platform.actor_role DROP CONSTRAINT actor_role_role_check;
ALTER TABLE platform.actor_role ADD CONSTRAINT actor_role_role_check CHECK (role IN (
  'tenant_admin', 'analyst', 'auditor_readonly', 'privacy_admin', 'integration_admin',
  'source_system', 'derivation_engine', 'inference_engine', 'platform_system',
  'action_owner', 'verifier', 'approver', 'risk_acceptor'));

CREATE TABLE investigation.investigation (
  tenant_id        uuid        NOT NULL REFERENCES platform.tenant (id),
  investigation_id uuid        NOT NULL,
  title            text        NOT NULL CHECK (length(title) BETWEEN 1 AND 200),
  priority         text        NOT NULL CHECK (priority IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
  created_by       uuid        NOT NULL,
  created_at       timestamptz NOT NULL,
  command_id       uuid        NOT NULL,
  PRIMARY KEY (tenant_id, investigation_id)
);

-- Owner, scope and hypothesis: a change is a new version.
CREATE TABLE investigation.investigation_version (
  tenant_id        uuid        NOT NULL REFERENCES platform.tenant (id),
  investigation_id uuid        NOT NULL,
  version          integer     NOT NULL CHECK (version > 0),
  owner_id         uuid,
  scope_entity_ids uuid[]      NOT NULL,
  hypothesis       text        CHECK (hypothesis IS NULL OR length(hypothesis) <= 2000),
  recorded_by      uuid        NOT NULL,
  recorded_at      timestamptz NOT NULL,
  command_id       uuid        NOT NULL,
  PRIMARY KEY (tenant_id, investigation_id, version),
  FOREIGN KEY (tenant_id, investigation_id) REFERENCES investigation.investigation (tenant_id, investigation_id)
);

-- A finding belongs to at most one investigation: raising it again returns the existing one (AC-11).
CREATE TABLE investigation.investigation_finding (
  tenant_id        uuid        NOT NULL REFERENCES platform.tenant (id),
  investigation_id uuid        NOT NULL,
  finding_id       uuid        NOT NULL,
  linked_by        uuid        NOT NULL,
  linked_at        timestamptz NOT NULL,
  command_id       uuid        NOT NULL,
  PRIMARY KEY (tenant_id, investigation_id, finding_id),
  UNIQUE (tenant_id, finding_id),
  FOREIGN KEY (tenant_id, investigation_id) REFERENCES investigation.investigation (tenant_id, investigation_id)
);

CREATE TABLE investigation.investigation_state (
  tenant_id        uuid        NOT NULL REFERENCES platform.tenant (id),
  seq              bigint      GENERATED ALWAYS AS IDENTITY,
  investigation_id uuid        NOT NULL,
  state            text        NOT NULL CHECK (state IN ('PROPOSED', 'OPEN', 'INVESTIGATING', 'AWAITING_APPROVAL',
                      'AWAITING_ACTION', 'ACTION_CLAIMED', 'AWAITING_VERIFICATION', 'VERIFIED', 'CLOSED')),
  outcome_kind     text        CHECK (outcome_kind IN ('RESOLVED_VERIFIED', 'RISK_ACCEPTED', 'FALSE_POSITIVE',
                      'DUPLICATE', 'SUPERSEDED', 'NOT_APPLICABLE')),
  reason           text        CHECK (reason IS NULL OR length(reason) <= 1000),
  actor_id         uuid        NOT NULL,
  recorded_at      timestamptz NOT NULL,
  command_id       uuid        NOT NULL,
  PRIMARY KEY (tenant_id, seq),
  CONSTRAINT state_outcome_iff_closed CHECK ((state = 'CLOSED') = (outcome_kind IS NOT NULL)),
  FOREIGN KEY (tenant_id, investigation_id) REFERENCES investigation.investigation (tenant_id, investigation_id)
);
CREATE INDEX investigation_state_latest ON investigation.investigation_state (tenant_id, investigation_id, seq DESC);

CREATE TABLE investigation.investigation_event (
  tenant_id        uuid        NOT NULL REFERENCES platform.tenant (id),
  seq              bigint      GENERATED ALWAYS AS IDENTITY,
  investigation_id uuid        NOT NULL,
  kind             text        NOT NULL CHECK (length(kind) BETWEEN 1 AND 64),
  actor_id         uuid        NOT NULL,
  recorded_at      timestamptz NOT NULL,
  payload          jsonb       NOT NULL,   -- identifiers, codes and counts; never personal content
  command_id       uuid        NOT NULL,
  PRIMARY KEY (tenant_id, seq),
  FOREIGN KEY (tenant_id, investigation_id) REFERENCES investigation.investigation (tenant_id, investigation_id)
);
CREATE INDEX investigation_event_by_investigation ON investigation.investigation_event (tenant_id, investigation_id, seq);

CREATE TABLE investigation.action (
  tenant_id           uuid        NOT NULL REFERENCES platform.tenant (id),
  action_id           uuid        NOT NULL,
  investigation_id    uuid        NOT NULL,
  description         text        NOT NULL CHECK (length(description) BETWEEN 1 AND 1000),
  assignee_id         uuid        NOT NULL,
  acceptance_criteria text        NOT NULL CHECK (length(acceptance_criteria) BETWEEN 1 AND 1000),
  due_at              timestamptz,
  impact_class        text        NOT NULL CHECK (impact_class IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
  requested_by        uuid        NOT NULL,
  created_at          timestamptz NOT NULL,
  command_id          uuid        NOT NULL,
  PRIMARY KEY (tenant_id, action_id),
  FOREIGN KEY (tenant_id, investigation_id) REFERENCES investigation.investigation (tenant_id, investigation_id)
);

CREATE TABLE investigation.action_state (
  tenant_id   uuid        NOT NULL REFERENCES platform.tenant (id),
  seq         bigint      GENERATED ALWAYS AS IDENTITY,
  action_id   uuid        NOT NULL,
  state       text        NOT NULL CHECK (state IN ('REQUESTED', 'IN_PROGRESS', 'COMPLETED_CLAIMED', 'VERIFIED',
                'VERIFICATION_FAILED', 'WITHDRAWN')),
  reason      text        CHECK (reason IS NULL OR length(reason) <= 1000),
  actor_id    uuid        NOT NULL,
  recorded_at timestamptz NOT NULL,
  command_id  uuid        NOT NULL,
  PRIMARY KEY (tenant_id, seq),
  FOREIGN KEY (tenant_id, action_id) REFERENCES investigation.action (tenant_id, action_id)
);
CREATE INDEX action_state_latest ON investigation.action_state (tenant_id, action_id, seq DESC);

-- A claim is an assertion by its claimant. It never creates a fact in memory.
CREATE TABLE investigation.claim (
  tenant_id    uuid        NOT NULL REFERENCES platform.tenant (id),
  claim_id     uuid        NOT NULL,
  action_id    uuid        NOT NULL,
  claimant_id  uuid        NOT NULL,
  basis        text        NOT NULL DEFAULT 'ASSERTED' CHECK (basis = 'ASSERTED'),
  statement    text        NOT NULL CHECK (length(statement) BETWEEN 1 AND 2000),
  evidence_ids uuid[]      NOT NULL,
  claimed_at   timestamptz NOT NULL,
  command_id   uuid        NOT NULL,
  PRIMARY KEY (tenant_id, claim_id),
  FOREIGN KEY (tenant_id, action_id) REFERENCES investigation.action (tenant_id, action_id)
);

-- The decision package is what the approver is shown. It is stored with its hash at request time; a decision records
-- the hash the approver saw and is refused if the package has changed since (P4-AC-07).
CREATE TABLE investigation.approval_request (
  tenant_id        uuid        NOT NULL REFERENCES platform.tenant (id),
  request_id       uuid        NOT NULL,
  investigation_id uuid        NOT NULL,
  subject_kind     text        NOT NULL CHECK (subject_kind IN ('ACTION', 'OUTCOME', 'EXCEPTION')),
  subject_id       uuid        NOT NULL,
  requested_by     uuid        NOT NULL,
  requested_at     timestamptz NOT NULL,
  package          jsonb       NOT NULL,
  package_hash     bytea       NOT NULL CHECK (length(package_hash) = 32),
  command_id       uuid        NOT NULL,
  PRIMARY KEY (tenant_id, request_id),
  FOREIGN KEY (tenant_id, investigation_id) REFERENCES investigation.investigation (tenant_id, investigation_id)
);

CREATE TABLE investigation.approval (
  tenant_id          uuid        NOT NULL REFERENCES platform.tenant (id),
  approval_id        uuid        NOT NULL,
  request_id         uuid        NOT NULL,
  approver_id        uuid        NOT NULL,
  decision           text        NOT NULL CHECK (decision IN ('APPROVED', 'REJECTED')),
  justification      text        NOT NULL CHECK (length(justification) BETWEEN 1 AND 2000),
  package_hash_seen  bytea       NOT NULL CHECK (length(package_hash_seen) = 32),
  decided_at         timestamptz NOT NULL,
  command_id         uuid        NOT NULL,
  PRIMARY KEY (tenant_id, approval_id),
  UNIQUE (tenant_id, request_id),
  FOREIGN KEY (tenant_id, request_id) REFERENCES investigation.approval_request (tenant_id, request_id)
);

CREATE TABLE investigation.verification_requirement (
  tenant_id         uuid        NOT NULL REFERENCES platform.tenant (id),
  requirement_id    uuid        NOT NULL,
  investigation_id  uuid        NOT NULL,
  action_id         uuid,
  predicate         jsonb       NOT NULL,   -- {entityId, attribute, expected, maxAgeSeconds, sourceKey, sourceRef}
  method            text        NOT NULL CHECK (method IN ('CONNECTOR_READBACK', 'INDEPENDENT_ATTESTATION',
                      'DOCUMENT_EVIDENCE', 'EXTERNAL_ATTESTATION')),
  independence_rule text        NOT NULL CHECK (independence_rule IN ('SOURCE_NOT_CLAIMANT', 'SOURCE_IS_SYSTEM_OF_RECORD',
                      'TWO_PERSON', 'NONE')),
  timing            jsonb       NOT NULL,
  retry_policy      jsonb       NOT NULL,   -- {intervalSeconds, maxAttempts}
  required          boolean     NOT NULL,
  created_by        uuid        NOT NULL,
  created_at        timestamptz NOT NULL,
  command_id        uuid        NOT NULL,
  PRIMARY KEY (tenant_id, requirement_id),
  FOREIGN KEY (tenant_id, investigation_id) REFERENCES investigation.investigation (tenant_id, investigation_id),
  FOREIGN KEY (tenant_id, action_id) REFERENCES investigation.action (tenant_id, action_id)
);

CREATE TABLE investigation.verification_result (
  tenant_id      uuid        NOT NULL REFERENCES platform.tenant (id),
  result_id      uuid        NOT NULL,
  requirement_id uuid        NOT NULL,
  attempt_no     integer     NOT NULL CHECK (attempt_no > 0),
  attempted_at   timestamptz NOT NULL,
  method_used    text        NOT NULL,
  source         text        NOT NULL CHECK (length(source) BETWEEN 1 AND 128),
  actor_id       uuid        NOT NULL,
  result         text        NOT NULL CHECK (result IN ('VERIFIED', 'FAILED', 'INCONCLUSIVE')),
  evidence       jsonb       NOT NULL,      -- snapshot: observed value, observation time, fact id, evidence ids
  failure_reason text        CHECK (failure_reason IS NULL OR length(failure_reason) <= 1000),
  command_id     uuid        NOT NULL,
  PRIMARY KEY (tenant_id, result_id),
  UNIQUE (tenant_id, requirement_id, attempt_no),
  FOREIGN KEY (tenant_id, requirement_id) REFERENCES investigation.verification_requirement (tenant_id, requirement_id)
);

CREATE TABLE investigation.outcome (
  tenant_id        uuid        NOT NULL REFERENCES platform.tenant (id),
  outcome_id       uuid        NOT NULL,
  investigation_id uuid        NOT NULL,
  kind             text        NOT NULL CHECK (kind IN ('RESOLVED_VERIFIED', 'RISK_ACCEPTED', 'FALSE_POSITIVE',
                     'DUPLICATE', 'SUPERSEDED', 'NOT_APPLICABLE')),
  recorded_by      uuid        NOT NULL,
  recorded_at      timestamptz NOT NULL,
  summary          text        NOT NULL CHECK (length(summary) BETWEEN 1 AND 2000),
  approval_id      uuid,
  expiry_at        timestamptz,
  reference_id     uuid,
  command_id       uuid        NOT NULL,
  PRIMARY KEY (tenant_id, outcome_id),
  CONSTRAINT outcome_risk_has_expiry CHECK ((kind = 'RISK_ACCEPTED') = (expiry_at IS NOT NULL AND approval_id IS NOT NULL)),
  FOREIGN KEY (tenant_id, investigation_id) REFERENCES investigation.investigation (tenant_id, investigation_id),
  FOREIGN KEY (tenant_id, approval_id) REFERENCES investigation.approval (tenant_id, approval_id)
);
CREATE INDEX outcome_by_investigation ON investigation.outcome (tenant_id, investigation_id, recorded_at);

CREATE TABLE investigation.notification (
  tenant_id        uuid        NOT NULL REFERENCES platform.tenant (id),
  seq              bigint      GENERATED ALWAYS AS IDENTITY,
  recipient_id     uuid        NOT NULL,
  kind             text        NOT NULL CHECK (kind IN ('ACTION_REOPENED', 'VERIFICATION_ESCALATED', 'INVESTIGATION_REOPENED')),
  investigation_id uuid        NOT NULL,
  subject_id       uuid        NOT NULL,
  detail           jsonb       NOT NULL,
  created_at       timestamptz NOT NULL,
  command_id       uuid        NOT NULL,
  PRIMARY KEY (tenant_id, seq),
  FOREIGN KEY (tenant_id, investigation_id) REFERENCES investigation.investigation (tenant_id, investigation_id)
);
CREATE INDEX notification_by_recipient ON investigation.notification (tenant_id, recipient_id, seq DESC);

DO $investigation$
DECLARE
  t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['investigation', 'investigation_version', 'investigation_finding', 'investigation_state',
                           'investigation_event', 'action', 'action_state', 'claim', 'approval_request', 'approval',
                           'verification_requirement', 'verification_result', 'outcome', 'notification'] LOOP
    EXECUTE format('ALTER TABLE investigation.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE investigation.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format($f$CREATE POLICY %I ON investigation.%I FOR SELECT TO continuum_app
                      USING (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_select', t);
    EXECUTE format($f$CREATE POLICY %I ON investigation.%I FOR INSERT TO continuum_app
                      WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_insert', t);
    EXECUTE format('GRANT SELECT, INSERT ON investigation.%I TO continuum_app', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON investigation.%I FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation()',
                   t || '_append_only', t);
  END LOOP;
END
$investigation$;

-- Policy template (new tenants). Existing tenants receive these through platform.roll_out_policy_template.
INSERT INTO platform.policy_template_rule (rule_no, role, action, effect, condition) VALUES
  (82,  'analyst',          'investigation.read',       'ALLOW', '{}'),
  (83,  'analyst',          'investigation.create',     'ALLOW', '{"actorType":["HUMAN"]}'),
  (84,  'analyst',          'investigation.update',     'ALLOW', '{"actorType":["HUMAN"]}'),
  (85,  'analyst',          'investigation.close',      'ALLOW', '{"actorType":["HUMAN"]}'),
  (86,  'analyst',          'investigation.reopen',     'ALLOW', '{"actorType":["HUMAN"]}'),
  (87,  'analyst',          'action.request',           'ALLOW', '{"actorType":["HUMAN"]}'),
  (88,  'analyst',          'action.update',            'ALLOW', '{"actorType":["HUMAN"]}'),
  (89,  'analyst',          'approval.request',         'ALLOW', '{"actorType":["HUMAN"]}'),
  (90,  'analyst',          'verification.run',         'ALLOW', '{"actorType":["HUMAN"]}'),
  (91,  'analyst',          'verification.define',      'ALLOW', '{"actorType":["HUMAN"]}'),
  (92,  'action_owner',     'investigation.read',       'ALLOW', '{}'),
  (93,  'action_owner',     'action.update',            'ALLOW', '{"actorType":["HUMAN"]}'),
  (94,  'action_owner',     'action.claim',             'ALLOW', '{"actorType":["HUMAN"]}'),
  (95,  'verifier',         'investigation.read',       'ALLOW', '{}'),
  (96,  'verifier',         'verification.attest',      'ALLOW', '{"actorType":["HUMAN"]}'),
  (97,  'approver',         'investigation.read',       'ALLOW', '{}'),
  (98,  'approver',         'approval.decide',          'ALLOW', '{"actorType":["HUMAN"]}'),
  (99,  'risk_acceptor',    'investigation.read',       'ALLOW', '{}'),
  (100, 'risk_acceptor',    'outcome.risk_accept',      'ALLOW', '{"actorType":["HUMAN"]}'),
  (101, 'auditor_readonly', 'investigation.read',       'ALLOW', '{}'),
  (102, 'auditor_readonly', 'investigation.export',     'ALLOW', '{}'),
  (103, 'tenant_admin',     'investigation.read',       'ALLOW', '{}'),
  (104, 'platform_system',  'investigation.system',     'ALLOW', '{"actorType":["SYSTEM"]}'),
  (105, 'platform_system',  'verification.run',         'ALLOW', '{"actorType":["SYSTEM"]}'),
  -- Claimants and verifiers cite evidence (SECURITY_AND_TRUST 5.1: "attach evidence"): they may read and register it.
  (106, 'action_owner',     'memory.evidence.read',     'ALLOW', '{}'),
  (107, 'action_owner',     'memory.evidence.register', 'ALLOW', '{"actorType":["HUMAN"]}'),
  (108, 'verifier',         'memory.evidence.read',     'ALLOW', '{}'),
  (109, 'verifier',         'memory.evidence.register', 'ALLOW', '{"actorType":["HUMAN"]}');
