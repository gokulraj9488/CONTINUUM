-- V014: change intelligence: rules, activation, evaluations, findings, dry-run and replay runs.
--
-- Rule versions, activations, evaluations, finding versions, runs and run results are insert-only.
-- A finding's current state is its latest version. Sandbox (DRY_RUN and REPLAY) evaluations live in the same
-- table as live ones but carry a run id and are never linked to a finding (enforced by the service and by tests).

CREATE TABLE intelligence.rule_version (
  tenant_id     uuid        NOT NULL REFERENCES platform.tenant (id),
  rule_key      text        NOT NULL CHECK (rule_key ~ '^[A-Za-z][A-Za-z0-9._-]{0,63}$'),
  version       integer     NOT NULL CHECK (version > 0),
  document      jsonb       NOT NULL,
  document_hash bytea       NOT NULL CHECK (length(document_hash) = 32),
  authored_by   uuid        NOT NULL,
  created_at    timestamptz NOT NULL,
  command_id    uuid        NOT NULL,
  PRIMARY KEY (tenant_id, rule_key, version)
);

CREATE TABLE intelligence.rule_activation (
  tenant_id      uuid        NOT NULL REFERENCES platform.tenant (id),
  seq            bigint      GENERATED ALWAYS AS IDENTITY,
  rule_key       text        NOT NULL,
  version        integer     NOT NULL,
  state          text        NOT NULL CHECK (state IN ('ACTIVE', 'INACTIVE')),
  effective_from timestamptz NOT NULL,
  recorded_at    timestamptz NOT NULL,
  actor_id       uuid        NOT NULL,
  command_id     uuid        NOT NULL,
  PRIMARY KEY (tenant_id, seq),
  FOREIGN KEY (tenant_id, rule_key, version) REFERENCES intelligence.rule_version (tenant_id, rule_key, version)
);
CREATE INDEX rule_activation_latest ON intelligence.rule_activation (tenant_id, rule_key, seq DESC);

CREATE TABLE intelligence.run (
  tenant_id    uuid        NOT NULL REFERENCES platform.tenant (id),
  run_id       uuid        NOT NULL,
  kind         text        NOT NULL CHECK (kind IN ('DRY_RUN', 'REPLAY')),
  rule_key     text        NOT NULL,
  rule_version integer     NOT NULL,
  scope        jsonb       NOT NULL,
  requested_by uuid        NOT NULL,
  created_at   timestamptz NOT NULL,
  command_id   uuid        NOT NULL,
  PRIMARY KEY (tenant_id, run_id)
);

CREATE TABLE intelligence.evaluation (
  tenant_id       uuid        NOT NULL REFERENCES platform.tenant (id),
  evaluation_id   uuid        NOT NULL,
  run_id          uuid,
  mode            text        NOT NULL CHECK (mode IN ('LIVE', 'DRY_RUN', 'REPLAY')),
  rule_key        text        NOT NULL,
  rule_version    integer     NOT NULL,
  root_entity_id  uuid        NOT NULL,
  trigger_kind    text        NOT NULL CHECK (trigger_kind IN ('EVENT', 'FACT', 'DUE', 'REASSESSMENT', 'REVIEW', 'MANUAL')),
  trigger_ref     text        NOT NULL,
  valid_at        timestamptz NOT NULL,
  known_at        timestamptz NOT NULL,
  evaluated_at    timestamptz NOT NULL,
  result          text        NOT NULL CHECK (result IN ('MATCH', 'NO_MATCH', 'INDETERMINATE')),
  result_hash     bytea       NOT NULL CHECK (length(result_hash) = 32),
  trace           jsonb       NOT NULL,
  input_fact_ids  uuid[]      NOT NULL,
  created_at      timestamptz NOT NULL,
  command_id      uuid        NOT NULL,
  PRIMARY KEY (tenant_id, evaluation_id),
  CONSTRAINT evaluation_run_iff_sandbox CHECK ((mode = 'LIVE') = (run_id IS NULL)),
  FOREIGN KEY (tenant_id, rule_key, rule_version) REFERENCES intelligence.rule_version (tenant_id, rule_key, version),
  FOREIGN KEY (tenant_id, run_id) REFERENCES intelligence.run (tenant_id, run_id)
);
-- A live evaluation is idempotent: the same rule version, root, trigger and knowledge time is evaluated once.
CREATE UNIQUE INDEX evaluation_live_idempotent ON intelligence.evaluation
  (tenant_id, rule_key, rule_version, root_entity_id, trigger_kind, trigger_ref, known_at) WHERE mode = 'LIVE';
CREATE INDEX evaluation_by_run ON intelligence.evaluation (tenant_id, run_id) WHERE run_id IS NOT NULL;
CREATE INDEX evaluation_by_root ON intelligence.evaluation (tenant_id, root_entity_id, created_at);

CREATE TABLE intelligence.finding (
  tenant_id      uuid        NOT NULL REFERENCES platform.tenant (id),
  finding_id     uuid        NOT NULL,
  finding_key    text        NOT NULL CHECK (length(finding_key) = 64),
  episode        integer     NOT NULL CHECK (episode > 0),
  predecessor_id uuid,
  rule_key       text        NOT NULL,
  finding_type   text        NOT NULL,
  root_entity_id uuid        NOT NULL,
  created_at     timestamptz NOT NULL,
  command_id     uuid        NOT NULL,
  PRIMARY KEY (tenant_id, finding_id),
  UNIQUE (tenant_id, finding_key, episode),
  FOREIGN KEY (tenant_id, predecessor_id) REFERENCES intelligence.finding (tenant_id, finding_id)
);
CREATE INDEX finding_by_root ON intelligence.finding (tenant_id, root_entity_id);

CREATE TABLE intelligence.finding_version (
  tenant_id           uuid        NOT NULL REFERENCES platform.tenant (id),
  finding_id          uuid        NOT NULL,
  version             integer     NOT NULL CHECK (version > 0),
  assessment          text        NOT NULL CHECK (assessment IN
                        ('OPEN_ASSESSED', 'STALE_PENDING_REASSESSMENT', 'CONDITION_NOT_CURRENTLY_OBSERVED')),
  severity            text        NOT NULL CHECK (severity IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
  confidence_class    text        NOT NULL CHECK (confidence_class IN ('HIGH', 'MEDIUM', 'LOW')),
  confidence_score    numeric(4,3) NOT NULL CHECK (confidence_score BETWEEN 0 AND 1),
  evaluation_id       uuid        NOT NULL,
  rule_key            text        NOT NULL,
  rule_version        integer     NOT NULL,
  affected_entity_ids uuid[]      NOT NULL,
  supporting_fact_ids uuid[]      NOT NULL,
  evidence_ids        uuid[]      NOT NULL,
  detail              jsonb       NOT NULL,   -- paths, freshness statements, unknowns, structured summary (never payload text)
  conclusion_fact_id  uuid,
  recorded_at         timestamptz NOT NULL,
  command_id          uuid        NOT NULL,
  PRIMARY KEY (tenant_id, finding_id, version),
  FOREIGN KEY (tenant_id, finding_id)    REFERENCES intelligence.finding (tenant_id, finding_id),
  FOREIGN KEY (tenant_id, evaluation_id) REFERENCES intelligence.evaluation (tenant_id, evaluation_id)
);

CREATE TABLE intelligence.finding_trigger (
  tenant_id    uuid        NOT NULL REFERENCES platform.tenant (id),
  finding_id   uuid        NOT NULL,
  trigger_kind text        NOT NULL,
  trigger_ref  text        NOT NULL,
  event_id     uuid,
  linked_at    timestamptz NOT NULL,
  command_id   uuid        NOT NULL,
  PRIMARY KEY (tenant_id, finding_id, trigger_kind, trigger_ref),
  FOREIGN KEY (tenant_id, finding_id) REFERENCES intelligence.finding (tenant_id, finding_id)
);

CREATE TABLE intelligence.run_result (
  tenant_id            uuid        NOT NULL REFERENCES platform.tenant (id),
  run_id               uuid        NOT NULL,
  evaluated            integer     NOT NULL,
  matches              integer     NOT NULL,
  identical            integer     NOT NULL,
  different            integer     NOT NULL,
  would_create         integer     NOT NULL,
  live_findings_before integer     NOT NULL,
  live_findings_after  integer     NOT NULL,
  report               jsonb       NOT NULL,
  report_hash          bytea       NOT NULL CHECK (length(report_hash) = 32),
  completed_at         timestamptz NOT NULL,
  PRIMARY KEY (tenant_id, run_id),
  FOREIGN KEY (tenant_id, run_id) REFERENCES intelligence.run (tenant_id, run_id),
  CONSTRAINT run_result_no_live_mutation CHECK (live_findings_before = live_findings_after)
);

-- Outbound finding webhooks (ADR-016). Destinations are validated against a configured allowlist at creation and
-- again at every delivery. The signing secret is referenced, never stored.
CREATE TABLE intelligence.webhook_subscription (
  tenant_id       uuid        NOT NULL REFERENCES platform.tenant (id),
  subscription_id uuid        NOT NULL,
  name            text        NOT NULL CHECK (length(name) BETWEEN 1 AND 100),
  destination_url text        NOT NULL CHECK (length(destination_url) <= 500),
  secret_ref      text        NOT NULL CHECK (secret_ref ~ '^[a-z0-9][a-z0-9_-]{0,63}$'),
  created_at      timestamptz NOT NULL,
  created_by      uuid        NOT NULL,
  command_id      uuid        NOT NULL,
  PRIMARY KEY (tenant_id, subscription_id)
);

CREATE TABLE intelligence.webhook_subscription_state (
  tenant_id       uuid        NOT NULL REFERENCES platform.tenant (id),
  seq             bigint      GENERATED ALWAYS AS IDENTITY,
  subscription_id uuid        NOT NULL,
  state           text        NOT NULL CHECK (state IN ('ACTIVE', 'DISABLED')),
  recorded_at     timestamptz NOT NULL,
  actor_id        uuid        NOT NULL,
  PRIMARY KEY (tenant_id, seq),
  FOREIGN KEY (tenant_id, subscription_id) REFERENCES intelligence.webhook_subscription (tenant_id, subscription_id)
);
CREATE INDEX webhook_state_latest ON intelligence.webhook_subscription_state (tenant_id, subscription_id, seq DESC);

CREATE TABLE intelligence.webhook_delivery (
  tenant_id       uuid        NOT NULL REFERENCES platform.tenant (id),
  seq             bigint      GENERATED ALWAYS AS IDENTITY,
  subscription_id uuid        NOT NULL,
  delivery_key    text        NOT NULL,   -- idempotency: subscription + finding + version
  attempt         integer     NOT NULL,
  status          text        NOT NULL CHECK (status IN ('DELIVERED', 'FAILED', 'BLOCKED')),
  http_status     integer,
  error_class     text,
  recorded_at     timestamptz NOT NULL,
  PRIMARY KEY (tenant_id, seq),
  FOREIGN KEY (tenant_id, subscription_id) REFERENCES intelligence.webhook_subscription (tenant_id, subscription_id)
);
CREATE INDEX webhook_delivery_by_key ON intelligence.webhook_delivery (tenant_id, delivery_key, seq DESC);

DO $intelligence$
DECLARE
  t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['rule_version', 'rule_activation', 'run', 'evaluation', 'finding', 'finding_version',
                           'finding_trigger', 'run_result', 'webhook_subscription', 'webhook_subscription_state',
                           'webhook_delivery'] LOOP
    EXECUTE format('ALTER TABLE intelligence.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE intelligence.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format($f$CREATE POLICY %I ON intelligence.%I FOR SELECT TO continuum_app
                      USING (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_select', t);
    EXECUTE format($f$CREATE POLICY %I ON intelligence.%I FOR INSERT TO continuum_app
                      WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_insert', t);
    EXECUTE format('GRANT SELECT, INSERT ON intelligence.%I TO continuum_app', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON intelligence.%I FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation()',
                   t || '_append_only', t);
  END LOOP;
END
$intelligence$;
