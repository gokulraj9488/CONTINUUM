-- V027: cryptographic trust: signing keys, record signatures and replayable decision records
-- (docs/CRYPTOGRAPHIC_TRUST_ARCHITECTURE.md).
--
-- Every table is insert-only (a trigger rejects UPDATE and DELETE). A key's status is its latest event in
-- trust.signing_key_event; signatures live apart from the records they cover; decision records reference the
-- provenance the product already keeps (context package, model invocation, rule version) instead of copying it.
--
-- What a signature means: the signed content has not changed since it was signed, and it was signed by the holder of
-- the key. It does NOT mean that the content is correct.
--
-- Signing is requested by database triggers on the signed tables, inside the same transaction as the record, so no
-- write path can skip it. The request is an outbox event; the signature itself is computed outside any transaction
-- (a KMS call is a network call) by the two-phase handler trust.sign.

CREATE SCHEMA trust;
GRANT USAGE ON SCHEMA trust TO continuum_app, continuum_worker;

-- Platform keys (verification needs them for every tenant). Only public keys and key references are stored.
CREATE TABLE trust.signing_key (
  kid           text        PRIMARY KEY CHECK (kid ~ '^[a-z0-9][a-z0-9._:-]{2,120}$'),
  algorithm     text        NOT NULL CHECK (algorithm = 'ES256'),
  public_key    bytea       NOT NULL,
  backend       text        NOT NULL CHECK (backend IN ('LOCAL', 'AWS_KMS')),
  key_reference text        NOT NULL CHECK (length(key_reference) BETWEEN 1 AND 300),
  created_at    timestamptz NOT NULL DEFAULT now()
);

CREATE TABLE trust.signing_key_event (
  id          bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  kid         text        NOT NULL REFERENCES trust.signing_key (kid),
  status      text        NOT NULL CHECK (status IN ('ACTIVE', 'RETIRED', 'REVOKED')),
  reason      text        CHECK (reason IS NULL OR reason IN ('ROTATED', 'SUPERSEDED', 'COMPROMISED', 'ADMINISTRATIVE')),
  recorded_at timestamptz NOT NULL DEFAULT now(),
  recorded_by text        CHECK (recorded_by IS NULL OR length(recorded_by) <= 100)
);
CREATE INDEX signing_key_event_by_kid ON trust.signing_key_event (kid, id DESC);

CREATE TABLE trust.signature (
  tenant_id        uuid        NOT NULL REFERENCES platform.tenant (id),
  signature_id     uuid        NOT NULL,
  record_type      text        NOT NULL CHECK (record_type ~ '^[a-z]+\.[a-z_]+$'),
  record_id        text        NOT NULL CHECK (length(record_id) BETWEEN 1 AND 100),
  canonicalization text        NOT NULL CHECK (canonicalization = 'cjson-1'),
  digest           bytea       NOT NULL CHECK (length(digest) = 32),
  kid              text        NOT NULL REFERENCES trust.signing_key (kid),
  algorithm        text        NOT NULL CHECK (algorithm = 'ES256'),
  signature        bytea       NOT NULL,
  signed_at        timestamptz NOT NULL,
  PRIMARY KEY (tenant_id, signature_id),
  UNIQUE (tenant_id, record_type, record_id)
);

CREATE TABLE trust.decision_record (
  tenant_id        uuid        NOT NULL REFERENCES platform.tenant (id),
  decision_id      uuid        NOT NULL,
  decision_type    text        NOT NULL CHECK (decision_type IN ('AI_RECOMMENDATION_REVIEW', 'APPROVAL_DECISION',
                                                               'INVESTIGATION_OUTCOME')),
  subject_type     text        NOT NULL,
  subject_id       text        NOT NULL,
  recommendation   jsonb       NOT NULL,
  evidence_refs    jsonb       NOT NULL DEFAULT '[]'::jsonb,
  context          jsonb       NOT NULL DEFAULT '{}'::jsonb,
  model            jsonb,
  rules            jsonb       NOT NULL DEFAULT '[]'::jsonb,
  policy_version   integer,
  reviewer_id      uuid,
  disposition      text        NOT NULL CHECK (length(disposition) BETWEEN 1 AND 60),
  rationale_ref    jsonb,
  decided_at       timestamptz NOT NULL,
  snapshot_digest  bytea       NOT NULL CHECK (length(snapshot_digest) = 32),
  created_at       timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (tenant_id, decision_id),
  UNIQUE (tenant_id, decision_type, subject_id)
);
CREATE INDEX decision_record_by_time ON trust.decision_record (tenant_id, decided_at DESC);

CREATE TRIGGER signing_key_append_only BEFORE UPDATE OR DELETE ON trust.signing_key
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
CREATE TRIGGER signing_key_event_append_only BEFORE UPDATE OR DELETE ON trust.signing_key_event
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
GRANT SELECT, INSERT ON trust.signing_key, trust.signing_key_event TO continuum_app;

DO $trust$
DECLARE
  t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['signature', 'decision_record'] LOOP
    EXECUTE format('ALTER TABLE trust.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE trust.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format($f$CREATE POLICY %I ON trust.%I FOR SELECT TO continuum_app
                      USING (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_select', t);
    EXECUTE format($f$CREATE POLICY %I ON trust.%I FOR INSERT TO continuum_app
                      WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_insert', t);
    EXECUTE format('GRANT SELECT, INSERT ON trust.%I TO continuum_app', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON trust.%I FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation()',
                   t || '_append_only', t);
  END LOOP;
END
$trust$;

-- Requests a signature (and, for human decisions, a decision record) in the inserting transaction. SECURITY INVOKER:
-- the outbox row is written with the caller's own tenant context and privileges.
CREATE FUNCTION trust.request_signature() RETURNS trigger
  LANGUAGE plpgsql
  SET search_path = pg_catalog, platform
  AS $$
DECLARE
  v_type text := TG_ARGV[0];
  v_id   text := to_jsonb(NEW) ->> TG_ARGV[1];
  v_now  timestamptz := clock_timestamp();
BEGIN
  INSERT INTO platform.outbox (tenant_id, aggregate_type, aggregate_id, event_type, partition_key, payload,
                               created_at, available_at)
  VALUES (NEW.tenant_id, 'trust.record', v_type || ':' || v_id, 'trust.signature.requested', 'trust:' || v_id,
          jsonb_build_object('recordType', v_type, 'recordId', v_id), v_now, v_now);
  IF TG_NARGS > 2 THEN
    INSERT INTO platform.outbox (tenant_id, aggregate_type, aggregate_id, event_type, partition_key, payload,
                                 created_at, available_at)
    VALUES (NEW.tenant_id, 'trust.decision', v_type || ':' || v_id, 'trust.decision.capture', 'decision:' || v_id,
            jsonb_build_object('decisionType', TG_ARGV[2], 'recordType', v_type, 'recordId', v_id), v_now, v_now);
  END IF;
  RETURN NEW;
END
$$;
REVOKE ALL ON FUNCTION trust.request_signature() FROM PUBLIC;
GRANT EXECUTE ON FUNCTION trust.request_signature() TO continuum_app, continuum_worker;

CREATE TRIGGER evidence_sign AFTER INSERT ON memory.evidence
  FOR EACH ROW EXECUTE FUNCTION trust.request_signature('memory.evidence', 'evidence_id');
CREATE TRIGGER claim_sign AFTER INSERT ON investigation.claim
  FOR EACH ROW EXECUTE FUNCTION trust.request_signature('investigation.claim', 'claim_id');
CREATE TRIGGER verification_result_sign AFTER INSERT ON investigation.verification_result
  FOR EACH ROW EXECUTE FUNCTION trust.request_signature('investigation.verification_result', 'result_id');
CREATE TRIGGER approval_sign AFTER INSERT ON investigation.approval
  FOR EACH ROW EXECUTE FUNCTION trust.request_signature('investigation.approval', 'approval_id', 'APPROVAL_DECISION');
CREATE TRIGGER outcome_sign AFTER INSERT ON investigation.outcome
  FOR EACH ROW EXECUTE FUNCTION trust.request_signature('investigation.outcome', 'outcome_id', 'INVESTIGATION_OUTCOME');
CREATE TRIGGER enrichment_sign AFTER INSERT ON enrichment.enrichment
  FOR EACH ROW EXECUTE FUNCTION trust.request_signature('enrichment.enrichment', 'enrichment_id');
CREATE TRIGGER feedback_sign AFTER INSERT ON enrichment.feedback
  FOR EACH ROW EXECUTE FUNCTION trust.request_signature('enrichment.feedback', 'feedback_id', 'AI_RECOMMENDATION_REVIEW');
CREATE TRIGGER decision_record_sign AFTER INSERT ON trust.decision_record
  FOR EACH ROW EXECUTE FUNCTION trust.request_signature('trust.decision_record', 'decision_id');
