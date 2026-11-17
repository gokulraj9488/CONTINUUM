-- V028: organisation-held AI provider credentials (docs/AI_PROVIDER_ARCHITECTURE.md).
--
-- An organisation administrator may give CONTINUUM the organisation's own API key for a provider. The key is sealed
-- with AES-256-GCM under a versioned key-encryption key from the secret store (associated data: tenant and provider),
-- so a copied ciphertext opens nowhere else. It is written once and never returned, logged or shown; the console sees
-- only a fingerprint and the last four characters. Setting, rotating and revoking are append-only events; the current
-- credential is the latest event, if it is a SET. A REVOKE carries no ciphertext.

CREATE TABLE platform.ai_credential_event (
  tenant_id     uuid        NOT NULL DEFAULT platform.current_tenant_id() REFERENCES platform.tenant (id),
  id            bigint      GENERATED ALWAYS AS IDENTITY,
  provider_id   text        NOT NULL CHECK (provider_id ~ '^[a-z][a-z0-9-]{1,30}$'),
  action        text        NOT NULL CHECK (action IN ('SET', 'REVOKE')),
  ciphertext    bytea,
  fingerprint   text        CHECK (fingerprint IS NULL OR fingerprint ~ '^[0-9a-f]{16}$'),
  last_four     text        CHECK (last_four IS NULL OR length(last_four) = 4),
  recorded_at   timestamptz NOT NULL DEFAULT now(),
  recorded_by   uuid,
  PRIMARY KEY (tenant_id, id),
  CHECK ((action = 'SET') = (ciphertext IS NOT NULL))
);
CREATE INDEX ai_credential_event_by_provider ON platform.ai_credential_event (tenant_id, provider_id, id DESC);

ALTER TABLE platform.ai_credential_event ENABLE ROW LEVEL SECURITY;
ALTER TABLE platform.ai_credential_event FORCE ROW LEVEL SECURITY;
CREATE POLICY ai_credential_event_isolation_select ON platform.ai_credential_event FOR SELECT TO continuum_app
  USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY ai_credential_event_isolation_insert ON platform.ai_credential_event FOR INSERT TO continuum_app
  WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));
GRANT SELECT, INSERT ON platform.ai_credential_event TO continuum_app;
CREATE TRIGGER ai_credential_event_append_only BEFORE UPDATE OR DELETE ON platform.ai_credential_event
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
