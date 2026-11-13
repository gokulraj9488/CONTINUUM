-- V020: raw payload isolation (SEC-24, P3-4, P3-AC-08).
--
-- Until now the encrypted payload lived in integration.raw_event, which the application role (continuum_app) can
-- read, so "rule evaluation never reads raw payloads" was enforced by package boundaries and tests, not by the
-- database. The ciphertext now lives in its own table that continuum_app can INSERT into (ingestion) but can NOT
-- read. Only a separate role, continuum_payload, can SELECT it, through its own connection pool, which only the
-- integration module uses (the audited raw-access endpoint and normalisation).
--
-- What this gives: code that runs on the application connection, which includes rule evaluation and every other
-- outbox handler, is refused by PostgreSQL if it reads a payload. What it does not give: it is still one JVM, so
-- a code change that injects the payload pool into intelligence code would bypass it; ArchUnit and a source scan
-- forbid that, and the residual limitation is documented in PHASE3_SECURITY_REVIEW.md.
--
-- The role continuum_payload is created by ops/db/00-roles.sql (it needs credentials a migration must not hold).

CREATE TABLE integration.raw_payload (
  tenant_id          uuid    NOT NULL REFERENCES platform.tenant (id),
  event_id           uuid    NOT NULL,
  payload_ciphertext bytea   NOT NULL,
  payload_nonce      bytea   NOT NULL CHECK (length(payload_nonce) = 12),
  key_ref            text    NOT NULL,
  key_version        integer NOT NULL CHECK (key_version > 0),
  PRIMARY KEY (tenant_id, event_id),
  FOREIGN KEY (tenant_id, event_id) REFERENCES integration.raw_event (tenant_id, event_id)
);

-- Move the payloads of existing events. The owner is exempt from row-level security only while it is not
-- forced, so it is relaxed for the copy and forced again straight after.
ALTER TABLE integration.raw_event NO FORCE ROW LEVEL SECURITY;
INSERT INTO integration.raw_payload (tenant_id, event_id, payload_ciphertext, payload_nonce, key_ref, key_version)
  SELECT tenant_id, event_id, payload_ciphertext, payload_nonce, key_ref, key_version FROM integration.raw_event;
ALTER TABLE integration.raw_event FORCE ROW LEVEL SECURITY;

ALTER TABLE integration.raw_event
  DROP COLUMN payload_ciphertext,
  DROP COLUMN payload_nonce,
  DROP COLUMN key_ref,
  DROP COLUMN key_version;

ALTER TABLE integration.raw_payload ENABLE ROW LEVEL SECURITY;
ALTER TABLE integration.raw_payload FORCE ROW LEVEL SECURITY;

-- Ingestion writes the payload in the same transaction as the event. No SELECT policy and no SELECT grant for
-- continuum_app: it can add a payload and never read one back (INSERT without RETURNING needs no read access).
CREATE POLICY raw_payload_insert ON integration.raw_payload FOR INSERT TO continuum_app
  WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));
GRANT INSERT ON integration.raw_payload TO continuum_app;

-- The payload role reads one tenant at a time, under the same tenant setting as every other role.
CREATE POLICY raw_payload_read ON integration.raw_payload FOR SELECT TO continuum_payload
  USING (tenant_id = (SELECT platform.current_tenant_id()));
GRANT USAGE ON SCHEMA platform, integration TO continuum_payload;
GRANT EXECUTE ON FUNCTION platform.current_tenant_id() TO continuum_payload;
GRANT SELECT ON integration.raw_payload TO continuum_payload;

CREATE TRIGGER raw_payload_append_only BEFORE UPDATE OR DELETE ON integration.raw_payload
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
