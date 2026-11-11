-- V005: transactional outbox and consumer idempotency (ADR-005).
--
-- Producers (continuum_app) insert outbox rows in the same transaction as the business write.
-- The worker role (continuum_worker) is the only role that may claim and update rows across tenants,
-- and its privileges are limited to the delivery-state columns of this one table.

CREATE TABLE platform.outbox (
  tenant_id      uuid        NOT NULL REFERENCES platform.tenant (id),
  id             uuid        NOT NULL DEFAULT gen_random_uuid(),
  seq            bigint      GENERATED ALWAYS AS IDENTITY,
  aggregate_type text        NOT NULL,
  aggregate_id   text        NOT NULL,
  event_type     text        NOT NULL,
  partition_key  text        NOT NULL,       -- events with the same key are delivered in order
  payload        jsonb       NOT NULL,
  correlation_id text,
  created_at     timestamptz NOT NULL,
  available_at   timestamptz NOT NULL,
  status         text        NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'PROCESSING', 'DONE', 'DEAD')),
  attempts       integer     NOT NULL DEFAULT 0,
  locked_until   timestamptz,
  last_error     text,
  processed_at   timestamptz,
  PRIMARY KEY (tenant_id, id),
  UNIQUE (seq)
);
CREATE INDEX outbox_claimable ON platform.outbox (available_at, seq) WHERE status IN ('PENDING', 'PROCESSING');
CREATE INDEX outbox_partition ON platform.outbox (tenant_id, partition_key, seq) WHERE status IN ('PENDING', 'PROCESSING');
CREATE INDEX outbox_dead ON platform.outbox (tenant_id, seq) WHERE status = 'DEAD';

-- Idempotent consumption: a handler records (consumer, event) in the SAME transaction as its effects.
CREATE TABLE platform.processed_event (
  tenant_id    uuid        NOT NULL REFERENCES platform.tenant (id),
  consumer     text        NOT NULL,
  event_id     uuid        NOT NULL,
  processed_at timestamptz NOT NULL,
  PRIMARY KEY (tenant_id, consumer, event_id)
);

ALTER TABLE platform.outbox ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform.outbox FORCE ROW LEVEL SECURITY;
ALTER TABLE platform.processed_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform.processed_event FORCE ROW LEVEL SECURITY;

CREATE POLICY outbox_isolation_select ON platform.outbox
  FOR SELECT TO continuum_app USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY outbox_isolation_insert ON platform.outbox
  FOR INSERT TO continuum_app WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));
-- The worker is the one role intentionally able to see every tenant's outbox rows.
CREATE POLICY outbox_worker_select ON platform.outbox
  FOR SELECT TO continuum_worker USING (true);
CREATE POLICY outbox_worker_update ON platform.outbox
  FOR UPDATE TO continuum_worker USING (true) WITH CHECK (true);

CREATE POLICY processed_event_isolation_select ON platform.processed_event
  FOR SELECT TO continuum_app USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY processed_event_isolation_insert ON platform.processed_event
  FOR INSERT TO continuum_app WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));

GRANT SELECT, INSERT ON platform.outbox TO continuum_app;
GRANT SELECT ON platform.outbox TO continuum_worker;
GRANT UPDATE (status, attempts, available_at, locked_until, last_error, processed_at)
  ON platform.outbox TO continuum_worker;
GRANT SELECT, INSERT ON platform.processed_event TO continuum_app;

-- Outbox rows are never deleted by anyone in Phase 2 (history is evidence of delivery).
CREATE TRIGGER outbox_no_delete BEFORE DELETE ON platform.outbox
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
CREATE TRIGGER processed_event_append_only BEFORE UPDATE OR DELETE ON platform.processed_event
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
