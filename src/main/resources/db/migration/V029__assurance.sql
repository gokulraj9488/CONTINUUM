-- V029: AP-2 independent assurance of privileged access reviews (docs/AP_2_IMPLEMENTATION_REPORT.md).
--
-- A submitted assessment is a set of CLAIMS (basis ASSERTED); CONTINUUM tests them against independently ingested HR and
-- identity snapshots with versioned deterministic tests. Everything below is tenant data under forced row-level security
-- and is insert-only, with ONE exception: the personal-data and protected-content tables (evidence_content, hr_record,
-- identity_record, ingestion_issue, reconciliation_entry) may lose rows, and only through assurance.purge_evidence(),
-- a SECURITY DEFINER function owned by continuum_eraser (the existing controlled-erasure role, V010 and V024). A direct
-- DELETE or UPDATE by anyone else, a superuser included, is rejected by trigger.
--
-- Evidence bytes are sealed (AES-256-GCM, versioned key, bound to tenant and evidence id) before they reach the database.
-- The application role can INSERT the sealed bytes but cannot read them back; continuum_payload (the existing read-only
-- role for encrypted payloads, V020) reads them. What survives a purge is non-sensitive metadata in evidence_deletion.

CREATE SCHEMA assurance;
GRANT USAGE ON SCHEMA assurance TO continuum_app, continuum_payload, continuum_eraser;

-- ------------------------------------------------------------------------------------------------ retention

CREATE TABLE assurance.retention_policy (
  tenant_id      uuid        NOT NULL DEFAULT platform.current_tenant_id() REFERENCES platform.tenant (id),
  id             bigint      GENERATED ALWAYS AS IDENTITY,
  sensitivity    text        NOT NULL CHECK (sensitivity IN ('LOW', 'MEDIUM', 'HIGH', 'RESTRICTED')),
  retention_days integer     NOT NULL CHECK (retention_days BETWEEN 1 AND 36500),
  set_by         uuid        NOT NULL,
  set_at         timestamptz NOT NULL,
  PRIMARY KEY (tenant_id, id)
);

-- ------------------------------------------------------------------------------------------------ evidence

CREATE TABLE assurance.evidence_item (
  tenant_id        uuid        NOT NULL REFERENCES platform.tenant (id),
  evidence_id      uuid        NOT NULL,
  logical_ref      text        NOT NULL CHECK (length(logical_ref) BETWEEN 1 AND 200),
  version          integer     NOT NULL CHECK (version > 0),
  purpose          text        NOT NULL CHECK (purpose IN ('ASSESSMENT_EVIDENCE', 'HR_SNAPSHOT', 'IDENTITY_SNAPSHOT')),
  source_system_key text       NOT NULL CHECK (source_system_key ~ '^[a-z0-9][a-z0-9._:-]{0,127}$'),
  content_type     text        NOT NULL CHECK (content_type IN ('text/csv', 'application/json', 'text/plain')),
  size_bytes       bigint      NOT NULL CHECK (size_bytes >= 0),
  sha256           bytea       NOT NULL CHECK (length(sha256) = 32),
  declared_sha256  bytea       CHECK (declared_sha256 IS NULL OR length(declared_sha256) = 32),
  sensitivity      text        NOT NULL CHECK (sensitivity IN ('LOW', 'MEDIUM', 'HIGH', 'RESTRICTED')),
  retain_until     timestamptz NOT NULL,
  ingested_at      timestamptz NOT NULL,
  ingested_by      uuid        NOT NULL,
  PRIMARY KEY (tenant_id, evidence_id),
  UNIQUE (tenant_id, logical_ref, version)
);

CREATE TABLE assurance.evidence_content (
  tenant_id   uuid  NOT NULL,
  evidence_id uuid  NOT NULL,
  sealed      bytea NOT NULL,
  key_ref     text  NOT NULL,
  PRIMARY KEY (tenant_id, evidence_id),
  FOREIGN KEY (tenant_id, evidence_id) REFERENCES assurance.evidence_item (tenant_id, evidence_id)
);

CREATE TABLE assurance.legal_hold_event (
  tenant_id   uuid        NOT NULL DEFAULT platform.current_tenant_id(),
  id          bigint      GENERATED ALWAYS AS IDENTITY,
  evidence_id uuid        NOT NULL,
  action      text        NOT NULL CHECK (action IN ('PLACE', 'RELEASE')),
  reason      text        NOT NULL CHECK (length(btrim(reason)) BETWEEN 1 AND 500),
  recorded_by uuid        NOT NULL,
  recorded_at timestamptz NOT NULL,
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, evidence_id) REFERENCES assurance.evidence_item (tenant_id, evidence_id)
);

CREATE TABLE assurance.evidence_integrity_event (
  tenant_id   uuid        NOT NULL DEFAULT platform.current_tenant_id(),
  id          bigint      GENERATED ALWAYS AS IDENTITY,
  evidence_id uuid        NOT NULL,
  result      text        NOT NULL CHECK (result IN ('VERIFIED', 'TAMPERED', 'UNREADABLE')),
  recorded_by uuid        NOT NULL,
  recorded_at timestamptz NOT NULL,
  PRIMARY KEY (tenant_id, id),
  FOREIGN KEY (tenant_id, evidence_id) REFERENCES assurance.evidence_item (tenant_id, evidence_id)
);

-- What remains after a purge: the fact that an item existed, and non-sensitive facts about it. Never content, never
-- personal data.
CREATE TABLE assurance.evidence_deletion (
  tenant_id   uuid        NOT NULL,
  evidence_id uuid        NOT NULL,
  logical_ref text        NOT NULL,
  version     integer     NOT NULL,
  purpose     text        NOT NULL,
  content_type text       NOT NULL,
  size_bytes  bigint      NOT NULL,
  sha256      bytea       NOT NULL,
  deleted_at  timestamptz NOT NULL,
  deleted_by  uuid        NOT NULL,
  reason      text        NOT NULL CHECK (length(btrim(reason)) BETWEEN 1 AND 500),
  early       boolean     NOT NULL,
  PRIMARY KEY (tenant_id, evidence_id),
  FOREIGN KEY (tenant_id, evidence_id) REFERENCES assurance.evidence_item (tenant_id, evidence_id)
);

-- ------------------------------------------------------------------------------------------------ population snapshots

CREATE TABLE assurance.snapshot (
  tenant_id         uuid        NOT NULL REFERENCES platform.tenant (id),
  snapshot_id       uuid        NOT NULL,
  kind              text        NOT NULL CHECK (kind IN ('HR', 'IDENTITY')),
  source_system_key text        NOT NULL,
  as_of             timestamptz NOT NULL,
  evidence_id       uuid        NOT NULL,
  schema_version    text        NOT NULL,
  rows_total        integer     NOT NULL,
  rows_accepted     integer     NOT NULL,
  rows_rejected     integer     NOT NULL,
  ingested_at       timestamptz NOT NULL,
  ingested_by       uuid        NOT NULL,
  PRIMARY KEY (tenant_id, snapshot_id),
  FOREIGN KEY (tenant_id, evidence_id) REFERENCES assurance.evidence_item (tenant_id, evidence_id)
);

CREATE TABLE assurance.hr_record (
  tenant_id        uuid    NOT NULL,
  snapshot_id      uuid    NOT NULL,
  row_no           integer NOT NULL,
  employee_id      text    NOT NULL,
  employment_status text   NOT NULL CHECK (employment_status IN ('ACTIVE', 'TERMINATED', 'ON_LEAVE')),
  start_date       date    NOT NULL,
  end_date         date,
  source_record_id text    NOT NULL,
  PRIMARY KEY (tenant_id, snapshot_id, row_no),
  UNIQUE (tenant_id, snapshot_id, employee_id),
  FOREIGN KEY (tenant_id, snapshot_id) REFERENCES assurance.snapshot (tenant_id, snapshot_id)
);

CREATE TABLE assurance.identity_record (
  tenant_id        uuid    NOT NULL,
  snapshot_id      uuid    NOT NULL,
  row_no           integer NOT NULL,
  provider         text    NOT NULL,
  account_id       text    NOT NULL,
  employee_ref     text,
  account_status   text    NOT NULL CHECK (account_status IN ('ENABLED', 'DISABLED')),
  privileged       boolean NOT NULL,
  role             text,
  source_record_id text    NOT NULL,
  PRIMARY KEY (tenant_id, snapshot_id, row_no),
  UNIQUE (tenant_id, snapshot_id, provider, account_id),
  FOREIGN KEY (tenant_id, snapshot_id) REFERENCES assurance.snapshot (tenant_id, snapshot_id)
);

CREATE TABLE assurance.ingestion_issue (
  tenant_id   uuid    NOT NULL,
  snapshot_id uuid    NOT NULL,
  id          integer NOT NULL,
  row_no      integer,
  code        text    NOT NULL,
  detail      text    NOT NULL,
  blocking    boolean NOT NULL,
  PRIMARY KEY (tenant_id, snapshot_id, id),
  FOREIGN KEY (tenant_id, snapshot_id) REFERENCES assurance.snapshot (tenant_id, snapshot_id)
);

-- ------------------------------------------------------------------------------------------------ assessments

CREATE TABLE assurance.assessment (
  tenant_id         uuid        NOT NULL REFERENCES platform.tenant (id),
  assessment_id     uuid        NOT NULL,
  source_system_key text        NOT NULL,
  source_ref        text        NOT NULL CHECK (length(source_ref) BETWEEN 1 AND 200),
  control_ref       text        NOT NULL CHECK (length(control_ref) BETWEEN 1 AND 200),
  created_at        timestamptz NOT NULL,
  PRIMARY KEY (tenant_id, assessment_id),
  UNIQUE (tenant_id, source_system_key, source_ref)
);

CREATE TABLE assurance.assessment_version (
  tenant_id         uuid        NOT NULL,
  version_id        uuid        NOT NULL,
  assessment_id     uuid        NOT NULL,
  version_no        integer     NOT NULL CHECK (version_no > 0),
  schema_version    text        NOT NULL,
  control_ref       text        NOT NULL,
  source_system_key text        NOT NULL,
  source_ref        text        NOT NULL,
  as_of             timestamptz NOT NULL,
  conclusion        text        NOT NULL CHECK (conclusion IN ('PASSED', 'FAILED', 'EXCEPTIONS')),
  declared_count    integer     NOT NULL CHECK (declared_count >= 0),
  produced_by       jsonb       NOT NULL,
  content           jsonb       NOT NULL,
  content_hash      bytea       NOT NULL CHECK (length(content_hash) = 32),
  submitted_at      timestamptz NOT NULL,
  submitted_by      uuid        NOT NULL,
  PRIMARY KEY (tenant_id, version_id),
  UNIQUE (tenant_id, assessment_id, version_no),
  FOREIGN KEY (tenant_id, assessment_id) REFERENCES assurance.assessment (tenant_id, assessment_id)
);

CREATE TABLE assurance.assessment_evidence_ref (
  tenant_id   uuid NOT NULL,
  version_id  uuid NOT NULL,
  logical_ref text NOT NULL,
  evidence_id uuid NOT NULL,
  PRIMARY KEY (tenant_id, version_id, logical_ref),
  FOREIGN KEY (tenant_id, version_id) REFERENCES assurance.assessment_version (tenant_id, version_id),
  FOREIGN KEY (tenant_id, evidence_id) REFERENCES assurance.evidence_item (tenant_id, evidence_id)
);

CREATE TABLE assurance.claim (
  tenant_id  uuid    NOT NULL,
  claim_id   uuid    NOT NULL,
  version_id uuid    NOT NULL,
  claim_key  text    NOT NULL,
  claim_type text    NOT NULL CHECK (claim_type IN ('POPULATION_COUNT', 'POPULATION_COMPLETE', 'ALL_ACCOUNTS_REVIEWED',
                                                    'NO_TERMINATED_HOLDERS', 'ALL_ACCOUNTS_MATCHED_TO_EMPLOYEES',
                                                    'EVIDENCE_IS_CURRENT', 'OTHER')),
  statement  text    NOT NULL CHECK (length(statement) BETWEEN 1 AND 2000),
  value      numeric,
  basis      text    NOT NULL CHECK (basis = 'ASSERTED'),
  PRIMARY KEY (tenant_id, claim_id),
  UNIQUE (tenant_id, version_id, claim_key),
  FOREIGN KEY (tenant_id, version_id) REFERENCES assurance.assessment_version (tenant_id, version_id)
);

CREATE TABLE assurance.assessed_account (
  tenant_id      uuid NOT NULL,
  version_id     uuid NOT NULL,
  provider       text NOT NULL,
  account_id     text NOT NULL,
  review_outcome text,
  PRIMARY KEY (tenant_id, version_id, provider, account_id),
  FOREIGN KEY (tenant_id, version_id) REFERENCES assurance.assessment_version (tenant_id, version_id)
);

-- ------------------------------------------------------------------------------------------------ runs

CREATE TABLE assurance.assurance_run (
  tenant_id            uuid        NOT NULL REFERENCES platform.tenant (id),
  run_id               uuid        NOT NULL,
  version_id           uuid        NOT NULL,
  hr_snapshot_id       uuid        NOT NULL,
  identity_snapshot_id uuid        NOT NULL,
  registry_version     text        NOT NULL,
  policy               jsonb       NOT NULL,
  status               text        NOT NULL CHECK (status IN ('COMPLETED', 'FAILED')),
  verdict              text        CHECK (verdict IN ('SUPPORTED', 'QUALIFIED', 'UNSUPPORTED', 'INCONCLUSIVE')),
  verdict_reasons      jsonb       NOT NULL,
  result_hash          bytea       CHECK (result_hash IS NULL OR length(result_hash) = 32),
  error_class          text,
  started_at           timestamptz NOT NULL,
  completed_at         timestamptz NOT NULL,
  started_by           uuid        NOT NULL,
  PRIMARY KEY (tenant_id, run_id),
  FOREIGN KEY (tenant_id, version_id) REFERENCES assurance.assessment_version (tenant_id, version_id),
  FOREIGN KEY (tenant_id, hr_snapshot_id) REFERENCES assurance.snapshot (tenant_id, snapshot_id),
  FOREIGN KEY (tenant_id, identity_snapshot_id) REFERENCES assurance.snapshot (tenant_id, snapshot_id),
  CHECK ((status = 'COMPLETED') = (verdict IS NOT NULL AND result_hash IS NOT NULL))
);

CREATE TABLE assurance.test_result (
  tenant_id    uuid    NOT NULL,
  run_id       uuid    NOT NULL,
  test_id      text    NOT NULL,
  test_version integer NOT NULL CHECK (test_version > 0),
  outcome      text    NOT NULL CHECK (outcome IN ('PASS', 'FAIL', 'INCONCLUSIVE')),
  summary      text    NOT NULL,
  stats        jsonb   NOT NULL,
  PRIMARY KEY (tenant_id, run_id, test_id),
  FOREIGN KEY (tenant_id, run_id) REFERENCES assurance.assurance_run (tenant_id, run_id)
);

CREATE TABLE assurance.claim_result (
  tenant_id  uuid  NOT NULL,
  run_id     uuid  NOT NULL,
  claim_key  text  NOT NULL,
  claim_type text  NOT NULL,
  outcome    text  NOT NULL CHECK (outcome IN ('SUPPORTED', 'CONTRADICTED', 'INDETERMINATE', 'NOT_TESTABLE')),
  tests      jsonb NOT NULL,
  PRIMARY KEY (tenant_id, run_id, claim_key),
  FOREIGN KEY (tenant_id, run_id) REFERENCES assurance.assurance_run (tenant_id, run_id)
);

CREATE TABLE assurance.finding (
  tenant_id      uuid    NOT NULL,
  run_id         uuid    NOT NULL,
  finding_no     integer NOT NULL,
  test_id        text    NOT NULL,
  test_version   integer NOT NULL,
  finding_type   text    NOT NULL,
  classification text    NOT NULL CHECK (classification IN ('CONFIRMED_DISCREPANCY', 'EVIDENCE_LIMITATION',
                                                           'DATA_QUALITY', 'UNRESOLVED_RELATIONSHIP', 'CONTROL_FAILURE')),
  severity       text    NOT NULL CHECK (severity IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
  subject_ref    text,
  explanation    text    NOT NULL,
  source_refs    jsonb   NOT NULL,
  PRIMARY KEY (tenant_id, run_id, finding_no),
  FOREIGN KEY (tenant_id, run_id) REFERENCES assurance.assurance_run (tenant_id, run_id)
);

CREATE TABLE assurance.reconciliation_entry (
  tenant_id    uuid    NOT NULL,
  run_id       uuid    NOT NULL,
  entry_no     integer NOT NULL,
  test_id      text    NOT NULL,
  provider     text,
  account_id   text,
  employee_ref text,
  outcome      text    NOT NULL,
  assessed     boolean NOT NULL,
  detail       jsonb   NOT NULL,
  PRIMARY KEY (tenant_id, run_id, entry_no),
  FOREIGN KEY (tenant_id, run_id) REFERENCES assurance.assurance_run (tenant_id, run_id)
);

CREATE TABLE assurance.run_replay (
  tenant_id       uuid        NOT NULL,
  replay_id       uuid        NOT NULL,
  run_id          uuid        NOT NULL,
  outcome         text        NOT NULL CHECK (outcome IN ('EQUIVALENT', 'DIFFERENT', 'UNAVAILABLE')),
  recomputed_hash bytea,
  detail          jsonb       NOT NULL,
  executed_at     timestamptz NOT NULL,
  executed_by     uuid        NOT NULL,
  PRIMARY KEY (tenant_id, replay_id),
  FOREIGN KEY (tenant_id, run_id) REFERENCES assurance.assurance_run (tenant_id, run_id)
);

-- Human decisions. A correction is a NEW row that supersedes the previous one; nothing is rewritten.
CREATE TABLE assurance.review (
  tenant_id            uuid        NOT NULL REFERENCES platform.tenant (id),
  review_id            uuid        NOT NULL,
  run_id               uuid        NOT NULL,
  version_id           uuid        NOT NULL,
  verdict_reviewed     text        NOT NULL,
  disposition          text        NOT NULL CHECK (disposition IN ('ACCEPT', 'REJECT', 'QUALIFY')),
  reason               text        CHECK (reason IS NULL OR length(reason) <= 2000),
  reviewed_by          uuid        NOT NULL,
  reviewed_at          timestamptz NOT NULL,
  supersedes_review_id uuid,
  finding_nos          jsonb       NOT NULL,
  evidence_ids         jsonb       NOT NULL,
  PRIMARY KEY (tenant_id, review_id),
  FOREIGN KEY (tenant_id, run_id) REFERENCES assurance.assurance_run (tenant_id, run_id),
  CHECK (disposition = 'ACCEPT' OR (reason IS NOT NULL AND length(btrim(reason)) > 0))
);
CREATE UNIQUE INDEX review_single_successor ON assurance.review (tenant_id, run_id, supersedes_review_id) NULLS NOT DISTINCT;

CREATE FUNCTION assurance.review_guard() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
  r   assurance.assurance_run%ROWTYPE;
  sub uuid;
BEGIN
  SELECT * INTO r FROM assurance.assurance_run WHERE tenant_id = NEW.tenant_id AND run_id = NEW.run_id;
  IF NOT FOUND OR r.status <> 'COMPLETED' OR r.verdict IS DISTINCT FROM NEW.verdict_reviewed
     OR r.version_id <> NEW.version_id THEN
    RAISE EXCEPTION 'a review must concern a completed run and the verdict it produced' USING ERRCODE = '55000';
  END IF;
  SELECT submitted_by INTO sub FROM assurance.assessment_version
   WHERE tenant_id = NEW.tenant_id AND version_id = NEW.version_id;
  IF sub = NEW.reviewed_by THEN
    RAISE EXCEPTION 'the submitter of an assessment cannot review it' USING ERRCODE = '42501';
  END IF;
  IF NEW.supersedes_review_id IS NOT NULL AND NOT EXISTS
     (SELECT 1 FROM assurance.review WHERE tenant_id = NEW.tenant_id AND review_id = NEW.supersedes_review_id
         AND run_id = NEW.run_id) THEN
    RAISE EXCEPTION 'a review can only supersede a review of the same run' USING ERRCODE = '55000';
  END IF;
  RETURN NEW;
END
$$;
CREATE TRIGGER review_guard BEFORE INSERT ON assurance.review FOR EACH ROW EXECUTE FUNCTION assurance.review_guard();

-- ------------------------------------------------------------------------------------------------ row-level security and append-only

CREATE FUNCTION assurance.purge_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  IF TG_OP = 'DELETE' AND current_user = 'continuum_eraser' THEN
    RETURN OLD;
  END IF;
  RAISE EXCEPTION '% is append-only; rows are removed only by assurance.purge_evidence()', TG_TABLE_NAME
    USING ERRCODE = '55000';
END
$$;

DO $assurance$
DECLARE
  t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['retention_policy', 'evidence_item', 'evidence_content', 'legal_hold_event',
      'evidence_integrity_event', 'evidence_deletion', 'snapshot', 'hr_record', 'identity_record', 'ingestion_issue',
      'assessment', 'assessment_version', 'assessment_evidence_ref', 'claim', 'assessed_account', 'assurance_run',
      'test_result', 'claim_result', 'finding', 'reconciliation_entry', 'run_replay', 'review'] LOOP
    EXECUTE format('ALTER TABLE assurance.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE assurance.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format($f$CREATE POLICY %I ON assurance.%I FOR INSERT TO continuum_app
                      WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_insert', t);
    IF t <> 'evidence_content' THEN
      EXECUTE format($f$CREATE POLICY %I ON assurance.%I FOR SELECT TO continuum_app
                        USING (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_select', t);
      EXECUTE format('GRANT SELECT, INSERT ON assurance.%I TO continuum_app', t);
    ELSE
      EXECUTE format('GRANT INSERT ON assurance.%I TO continuum_app', t);
    END IF;
    IF t IN ('evidence_content', 'hr_record', 'identity_record', 'ingestion_issue', 'reconciliation_entry') THEN
      EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON assurance.%I FOR EACH ROW EXECUTE FUNCTION assurance.purge_guard()',
                     t || '_guard', t);
      EXECUTE format($f$CREATE POLICY %I ON assurance.%I FOR SELECT TO continuum_eraser
                        USING (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_eraser_select', t);
      EXECUTE format($f$CREATE POLICY %I ON assurance.%I FOR DELETE TO continuum_eraser
                        USING (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_eraser_delete', t);
      EXECUTE format('GRANT SELECT, DELETE ON assurance.%I TO continuum_eraser', t);
    ELSE
      EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON assurance.%I FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation()',
                     t || '_append_only', t);
    END IF;
    EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON assurance.%I FOR EACH STATEMENT EXECUTE FUNCTION platform.reject_mutation()',
                   t || '_no_truncate', t);
  END LOOP;
END
$assurance$;

-- Sealed evidence bytes are read by the payload role only (as raw event payloads are, V020).
CREATE POLICY evidence_content_payload_read ON assurance.evidence_content FOR SELECT TO continuum_payload
  USING (tenant_id = (SELECT platform.current_tenant_id()));
GRANT SELECT ON assurance.evidence_content TO continuum_payload;

-- The eraser reads what it must decide on, and writes the non-sensitive deletion record.
CREATE POLICY evidence_item_eraser_select ON assurance.evidence_item FOR SELECT TO continuum_eraser
  USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY legal_hold_eraser_select ON assurance.legal_hold_event FOR SELECT TO continuum_eraser
  USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY snapshot_eraser_select ON assurance.snapshot FOR SELECT TO continuum_eraser
  USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY run_eraser_select ON assurance.assurance_run FOR SELECT TO continuum_eraser
  USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY deletion_eraser_select ON assurance.evidence_deletion FOR SELECT TO continuum_eraser
  USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY deletion_eraser_insert ON assurance.evidence_deletion FOR INSERT TO continuum_eraser
  WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));
GRANT SELECT ON assurance.evidence_item, assurance.legal_hold_event, assurance.snapshot, assurance.assurance_run,
  assurance.evidence_deletion TO continuum_eraser;
GRANT INSERT ON assurance.evidence_deletion TO continuum_eraser;

-- ------------------------------------------------------------------------------------------------ controlled purge

CREATE FUNCTION assurance.purge_evidence(
    p_evidence uuid, p_actor uuid, p_reason text, p_early boolean, p_now timestamptz) RETURNS integer
  LANGUAGE plpgsql SECURITY DEFINER
  SET search_path = pg_catalog, assurance, platform
  AS $$
DECLARE
  t       uuid := platform.current_tenant_id();
  it      assurance.evidence_item%ROWTYPE;
  hold    text;
  removed integer := 0;
  n       integer;
BEGIN
  IF t IS NULL THEN
    RAISE EXCEPTION 'no tenant context' USING ERRCODE = '42501';
  END IF;
  SELECT * INTO it FROM assurance.evidence_item WHERE tenant_id = t AND evidence_id = p_evidence;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'evidence not found' USING ERRCODE = 'P0002';
  END IF;
  IF EXISTS (SELECT 1 FROM assurance.evidence_deletion WHERE tenant_id = t AND evidence_id = p_evidence) THEN
    RAISE EXCEPTION 'evidence already deleted' USING ERRCODE = '55000';
  END IF;
  SELECT action INTO hold FROM assurance.legal_hold_event
   WHERE tenant_id = t AND evidence_id = p_evidence ORDER BY id DESC LIMIT 1;
  IF hold = 'PLACE' THEN
    RAISE EXCEPTION 'evidence is under legal hold' USING ERRCODE = '55006';
  END IF;
  IF NOT p_early AND it.retain_until > p_now THEN
    RAISE EXCEPTION 'retention period has not ended' USING ERRCODE = '55006';
  END IF;

  -- Derived personal data of the snapshots this evidence holds.
  DELETE FROM assurance.reconciliation_entry
   WHERE tenant_id = t AND run_id IN (SELECT run_id FROM assurance.assurance_run
          WHERE tenant_id = t AND (hr_snapshot_id IN (SELECT snapshot_id FROM assurance.snapshot WHERE tenant_id = t AND evidence_id = p_evidence)
                                OR identity_snapshot_id IN (SELECT snapshot_id FROM assurance.snapshot WHERE tenant_id = t AND evidence_id = p_evidence)));
  GET DIAGNOSTICS n = ROW_COUNT; removed := removed + n;
  DELETE FROM assurance.hr_record WHERE tenant_id = t AND snapshot_id IN
    (SELECT snapshot_id FROM assurance.snapshot WHERE tenant_id = t AND evidence_id = p_evidence);
  GET DIAGNOSTICS n = ROW_COUNT; removed := removed + n;
  DELETE FROM assurance.identity_record WHERE tenant_id = t AND snapshot_id IN
    (SELECT snapshot_id FROM assurance.snapshot WHERE tenant_id = t AND evidence_id = p_evidence);
  GET DIAGNOSTICS n = ROW_COUNT; removed := removed + n;
  DELETE FROM assurance.ingestion_issue WHERE tenant_id = t AND snapshot_id IN
    (SELECT snapshot_id FROM assurance.snapshot WHERE tenant_id = t AND evidence_id = p_evidence);
  GET DIAGNOSTICS n = ROW_COUNT; removed := removed + n;
  -- The protected payload itself.
  DELETE FROM assurance.evidence_content WHERE tenant_id = t AND evidence_id = p_evidence;
  GET DIAGNOSTICS n = ROW_COUNT; removed := removed + n;

  INSERT INTO assurance.evidence_deletion (tenant_id, evidence_id, logical_ref, version, purpose, content_type,
                                           size_bytes, sha256, deleted_at, deleted_by, reason, early)
  VALUES (t, p_evidence, it.logical_ref, it.version, it.purpose, it.content_type, it.size_bytes, it.sha256,
          p_now, p_actor, p_reason, p_early);
  RETURN removed;
END
$$;
REVOKE ALL ON FUNCTION assurance.purge_evidence(uuid, uuid, text, boolean, timestamptz) FROM PUBLIC;
GRANT CREATE ON SCHEMA assurance TO continuum_eraser;
ALTER FUNCTION assurance.purge_evidence(uuid, uuid, text, boolean, timestamptz) OWNER TO continuum_eraser;
REVOKE CREATE ON SCHEMA assurance FROM continuum_eraser;
GRANT EXECUTE ON FUNCTION assurance.purge_evidence(uuid, uuid, text, boolean, timestamptz) TO continuum_app;
GRANT EXECUTE ON FUNCTION platform.current_tenant_id() TO continuum_payload;

-- ------------------------------------------------------------------------------------------------ signatures (V027)

CREATE TRIGGER evidence_item_sign AFTER INSERT ON assurance.evidence_item
  FOR EACH ROW EXECUTE FUNCTION trust.request_signature('assurance.evidence_item', 'evidence_id');
CREATE TRIGGER assessment_version_sign AFTER INSERT ON assurance.assessment_version
  FOR EACH ROW EXECUTE FUNCTION trust.request_signature('assurance.assessment_version', 'version_id');
CREATE TRIGGER assurance_run_sign AFTER INSERT ON assurance.assurance_run
  FOR EACH ROW EXECUTE FUNCTION trust.request_signature('assurance.assurance_run', 'run_id');
CREATE TRIGGER review_sign AFTER INSERT ON assurance.review
  FOR EACH ROW EXECUTE FUNCTION trust.request_signature('assurance.review', 'review_id');

-- ------------------------------------------------------------------------------------------------ policy template

INSERT INTO platform.policy_template_rule (rule_no, role, action, effect, condition) VALUES
  (300, 'analyst', 'assurance.evidence.write',        'ALLOW', '{"actorType":["HUMAN"]}'),
  (301, 'analyst', 'assurance.evidence.read',         'ALLOW', '{}'),
  (302, 'analyst', 'assurance.evidence.content.read', 'ALLOW', '{}'),
  (303, 'analyst', 'assurance.assessment.submit',     'ALLOW', '{"actorType":["HUMAN"]}'),
  (304, 'analyst', 'assurance.assessment.read',       'ALLOW', '{}'),
  (305, 'analyst', 'assurance.snapshot.import',       'ALLOW', '{"actorType":["HUMAN"]}'),
  (306, 'analyst', 'assurance.run.execute',           'ALLOW', '{"actorType":["HUMAN"]}'),
  (307, 'analyst', 'assurance.run.read',              'ALLOW', '{}'),
  (308, 'analyst', 'assurance.run.replay',            'ALLOW', '{"actorType":["HUMAN"]}'),
  (310, 'approver', 'assurance.evidence.read',        'ALLOW', '{}'),
  (311, 'approver', 'assurance.assessment.read',      'ALLOW', '{}'),
  (312, 'approver', 'assurance.run.read',             'ALLOW', '{}'),
  (313, 'approver', 'assurance.run.replay',           'ALLOW', '{"actorType":["HUMAN"]}'),
  (314, 'approver', 'assurance.review.record',        'ALLOW', '{"actorType":["HUMAN"]}'),
  (320, 'auditor_readonly', 'assurance.evidence.read',         'ALLOW', '{}'),
  (321, 'auditor_readonly', 'assurance.evidence.content.read', 'ALLOW', '{}'),
  (322, 'auditor_readonly', 'assurance.assessment.read',       'ALLOW', '{}'),
  (323, 'auditor_readonly', 'assurance.run.read',              'ALLOW', '{}'),
  (324, 'auditor_readonly', 'assurance.run.replay',            'ALLOW', '{"actorType":["HUMAN"]}'),
  (330, 'tenant_admin', 'assurance.evidence.read',     'ALLOW', '{}'),
  (331, 'tenant_admin', 'assurance.assessment.read',   'ALLOW', '{}'),
  (332, 'tenant_admin', 'assurance.run.read',          'ALLOW', '{}'),
  (333, 'tenant_admin', 'assurance.retention.manage',  'ALLOW', '{"actorType":["HUMAN"]}'),
  (334, 'tenant_admin', 'assurance.evidence.hold',     'ALLOW', '{"actorType":["HUMAN"]}'),
  (340, 'privacy_admin', 'assurance.evidence.read',    'ALLOW', '{}'),
  (341, 'privacy_admin', 'assurance.evidence.hold',    'ALLOW', '{"actorType":["HUMAN"]}'),
  (342, 'privacy_admin', 'assurance.evidence.purge',   'ALLOW', '{"actorType":["HUMAN"]}'),
  (343, 'privacy_admin', 'assurance.retention.manage', 'ALLOW', '{"actorType":["HUMAN"]}'),
  -- The AI actor may do none of it (AiActorPolicyIT: the DENY list covers every action the application defines).
  (350, 'ai_system', 'assurance.evidence.write',        'DENY', '{}'),
  (351, 'ai_system', 'assurance.evidence.read',         'DENY', '{}'),
  (352, 'ai_system', 'assurance.evidence.content.read', 'DENY', '{}'),
  (353, 'ai_system', 'assurance.evidence.hold',         'DENY', '{}'),
  (354, 'ai_system', 'assurance.evidence.purge',        'DENY', '{}'),
  (355, 'ai_system', 'assurance.retention.manage',      'DENY', '{}'),
  (356, 'ai_system', 'assurance.assessment.submit',     'DENY', '{}'),
  (357, 'ai_system', 'assurance.assessment.read',       'DENY', '{}'),
  (358, 'ai_system', 'assurance.snapshot.import',       'DENY', '{}'),
  (359, 'ai_system', 'assurance.run.execute',           'DENY', '{}'),
  (360, 'ai_system', 'assurance.run.read',              'DENY', '{}'),
  (361, 'ai_system', 'assurance.run.replay',            'DENY', '{}'),
  (362, 'ai_system', 'assurance.review.record',         'DENY', '{}');
