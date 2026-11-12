-- V012: source systems, raw event store, processing log, rejections, event-to-fact links, connector health.
--
-- Every table: tenant_id first, forced row-level security, insert-only for continuum_app.
-- Raw payloads are stored only as AES-256-GCM ciphertext. No query of the intelligence package may name
-- integration.raw_event (enforced by an architecture test and a SQL text scan).

CREATE TABLE integration.source_system (
  tenant_id         uuid        NOT NULL REFERENCES platform.tenant (id),
  source_id         uuid        NOT NULL,
  source_key        text        NOT NULL CHECK (source_key ~ '^[a-z0-9][a-z0-9._-]{0,62}$'),
  display_name      text        NOT NULL CHECK (length(display_name) BETWEEN 1 AND 200),
  kind              text        NOT NULL CHECK (kind IN ('HRIS', 'IDP', 'OTHER')),
  actor_id          uuid        NOT NULL,
  connector_version text        NOT NULL CHECK (length(connector_version) BETWEEN 1 AND 64),
  created_at        timestamptz NOT NULL,
  created_by        uuid        NOT NULL,
  command_id        uuid        NOT NULL,
  PRIMARY KEY (tenant_id, source_id),
  UNIQUE (tenant_id, source_key),
  FOREIGN KEY (tenant_id, actor_id) REFERENCES platform.actor (tenant_id, id)
);

CREATE TABLE integration.source_system_state (
  tenant_id   uuid        NOT NULL REFERENCES platform.tenant (id),
  seq         bigint      GENERATED ALWAYS AS IDENTITY,
  source_id   uuid        NOT NULL,
  state       text        NOT NULL CHECK (state IN ('ACTIVE', 'SUSPENDED')),
  reason      text        CHECK (reason IS NULL OR length(reason) <= 500),
  recorded_at timestamptz NOT NULL,
  actor_id    uuid        NOT NULL,
  command_id  uuid        NOT NULL,
  PRIMARY KEY (tenant_id, seq),
  FOREIGN KEY (tenant_id, source_id) REFERENCES integration.source_system (tenant_id, source_id)
);
CREATE INDEX source_state_latest ON integration.source_system_state (tenant_id, source_id, seq DESC);

CREATE TABLE integration.raw_event (
  tenant_id          uuid        NOT NULL REFERENCES platform.tenant (id),
  event_id           uuid        NOT NULL,
  source_id          uuid        NOT NULL,
  source_key         text        NOT NULL,
  dedup_key          text        NOT NULL CHECK (length(dedup_key) BETWEEN 1 AND 256),
  canonical_type     text        NOT NULL,
  schema_version     text        NOT NULL,
  occurred_at        timestamptz NOT NULL,
  received_at        timestamptz NOT NULL,
  envelope_hash      bytea       NOT NULL CHECK (length(envelope_hash) = 32),
  payload_ciphertext bytea       NOT NULL,
  payload_nonce      bytea       NOT NULL CHECK (length(payload_nonce) = 12),
  key_ref            text        NOT NULL,
  key_version        integer     NOT NULL CHECK (key_version > 0),
  ingress            text        NOT NULL CHECK (ingress IN ('API', 'WEBHOOK')),
  correlation_id     text,
  actor_id           uuid        NOT NULL,
  command_id         uuid        NOT NULL,
  seq                bigint      GENERATED ALWAYS AS IDENTITY,
  PRIMARY KEY (tenant_id, event_id),
  UNIQUE (tenant_id, source_id, dedup_key),
  FOREIGN KEY (tenant_id, source_id) REFERENCES integration.source_system (tenant_id, source_id)
);
CREATE INDEX raw_event_by_received ON integration.raw_event (tenant_id, received_at, event_id);
CREATE INDEX raw_event_by_type ON integration.raw_event (tenant_id, canonical_type, occurred_at);

-- The processing log is a state history: the current status of an event is its latest row.
CREATE TABLE integration.event_processing (
  tenant_id       uuid        NOT NULL REFERENCES platform.tenant (id),
  seq             bigint      GENERATED ALWAYS AS IDENTITY,
  event_id        uuid        NOT NULL,
  status          text        NOT NULL CHECK (status IN
                    ('RECEIVED', 'NORMALISED', 'NO_FACTS', 'REVIEW_REQUIRED', 'RETRYING', 'FAILED_PERMANENT', 'DEAD')),
  attempt         integer     NOT NULL DEFAULT 0,
  failure_class   text        CHECK (failure_class IS NULL OR failure_class IN
                    ('VALIDATION', 'MAPPING', 'IDENTITY', 'TRANSIENT', 'EXHAUSTED')),
  detail          text        CHECK (detail IS NULL OR length(detail) <= 300),
  mapping_version text,
  recorded_at     timestamptz NOT NULL,
  command_id      uuid,
  PRIMARY KEY (tenant_id, seq),
  FOREIGN KEY (tenant_id, event_id) REFERENCES integration.raw_event (tenant_id, event_id)
);
CREATE INDEX event_processing_latest ON integration.event_processing (tenant_id, event_id, seq DESC);

-- Events that were refused before acceptance. Metadata only: never a payload.
CREATE TABLE integration.event_rejection (
  tenant_id      uuid        NOT NULL REFERENCES platform.tenant (id),
  rejection_id   uuid        NOT NULL DEFAULT gen_random_uuid(),
  source_key     text,
  actor_id       uuid,
  reason_code    text        NOT NULL CHECK (length(reason_code) BETWEEN 1 AND 64),
  ingress        text        NOT NULL CHECK (ingress IN ('API', 'WEBHOOK')),
  envelope_hash  bytea,
  correlation_id text,
  received_at    timestamptz NOT NULL,
  PRIMARY KEY (tenant_id, rejection_id)
);
CREATE INDEX event_rejection_by_time ON integration.event_rejection (tenant_id, received_at);

-- Which facts an event produced, under which mapping version. The basis of the facts-per-event measurement.
CREATE TABLE integration.event_fact_link (
  tenant_id       uuid        NOT NULL REFERENCES platform.tenant (id),
  event_id        uuid        NOT NULL,
  ordinal         integer     NOT NULL CHECK (ordinal >= 0),
  fact_id         uuid        NOT NULL,
  mapping_version text        NOT NULL,
  duplicate       boolean     NOT NULL DEFAULT false,
  PRIMARY KEY (tenant_id, event_id, ordinal),
  FOREIGN KEY (tenant_id, event_id) REFERENCES integration.raw_event (tenant_id, event_id),
  FOREIGN KEY (tenant_id, fact_id)  REFERENCES memory.fact (tenant_id, fact_id)
);
CREATE INDEX event_fact_link_by_fact ON integration.event_fact_link (tenant_id, fact_id);

CREATE TABLE integration.connector_health (
  tenant_id    uuid        NOT NULL REFERENCES platform.tenant (id),
  seq          bigint      GENERATED ALWAYS AS IDENTITY,
  source_id    uuid        NOT NULL,
  probed_at    timestamptz NOT NULL,
  status       text        NOT NULL CHECK (status IN ('HEALTHY', 'DEGRADED', 'DOWN')),
  last_success timestamptz,
  lag_seconds  integer     CHECK (lag_seconds IS NULL OR lag_seconds >= 0),
  detail       text        CHECK (detail IS NULL OR length(detail) <= 300),
  PRIMARY KEY (tenant_id, seq),
  FOREIGN KEY (tenant_id, source_id) REFERENCES integration.source_system (tenant_id, source_id)
);
CREATE INDEX connector_health_latest ON integration.connector_health (tenant_id, source_id, seq DESC);

DO $integration$
DECLARE
  t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['source_system', 'source_system_state', 'raw_event', 'event_processing',
                           'event_rejection', 'event_fact_link', 'connector_health'] LOOP
    EXECUTE format('ALTER TABLE integration.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE integration.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format($f$CREATE POLICY %I ON integration.%I FOR SELECT TO continuum_app
                      USING (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_select', t);
    EXECUTE format($f$CREATE POLICY %I ON integration.%I FOR INSERT TO continuum_app
                      WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_insert', t);
    EXECUTE format('GRANT SELECT, INSERT ON integration.%I TO continuum_app', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON integration.%I FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation()',
                   t || '_append_only', t);
  END LOOP;
END
$integration$;
