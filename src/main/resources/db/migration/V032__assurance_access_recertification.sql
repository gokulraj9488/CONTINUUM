-- AP-3 M2 (ADR-031): the USER_ACCESS_RECERTIFICATION control family. Adds the reviewer-decision snapshot kind, its
-- population table (treated exactly like hr_record and identity_record: forced RLS, no UPDATE, rows removable only by
-- the controlled purge and erasure functions), the decision snapshot reference on a run, and one finding
-- classification (PROCESS_DEVIATION). The two controlled functions are redefined to cover the new table; their owner,
-- search_path and grants are as before. Nothing existing is rewritten.

DO $m2$
DECLARE c text;
BEGIN
  FOR c IN SELECT conname FROM pg_constraint
            WHERE conrelid = 'assurance.snapshot'::regclass AND contype = 'c'
              AND pg_get_constraintdef(oid) LIKE '%IDENTITY%' LOOP
    EXECUTE format('ALTER TABLE assurance.snapshot DROP CONSTRAINT %I', c);
  END LOOP;
  FOR c IN SELECT conname FROM pg_constraint
            WHERE conrelid = 'assurance.evidence_item'::regclass AND contype = 'c'
              AND pg_get_constraintdef(oid) LIKE '%IDENTITY_SNAPSHOT%' LOOP
    EXECUTE format('ALTER TABLE assurance.evidence_item DROP CONSTRAINT %I', c);
  END LOOP;
  FOR c IN SELECT conname FROM pg_constraint
            WHERE conrelid = 'assurance.finding'::regclass AND contype = 'c'
              AND pg_get_constraintdef(oid) LIKE '%UNRESOLVED_RELATIONSHIP%' LOOP
    EXECUTE format('ALTER TABLE assurance.finding DROP CONSTRAINT %I', c);
  END LOOP;
  FOR c IN SELECT conname FROM pg_constraint
            WHERE conrelid = 'assurance.claim'::regclass AND contype = 'c'
              AND pg_get_constraintdef(oid) LIKE '%POPULATION_COUNT%' LOOP
    EXECUTE format('ALTER TABLE assurance.claim DROP CONSTRAINT %I', c);
  END LOOP;
END
$m2$;
ALTER TABLE assurance.claim ADD CONSTRAINT claim_type_check
  CHECK (claim_type IN ('POPULATION_COUNT', 'POPULATION_COMPLETE', 'ALL_ACCOUNTS_REVIEWED',
                        'NO_TERMINATED_HOLDERS', 'ALL_ACCOUNTS_MATCHED_TO_EMPLOYEES', 'EVIDENCE_IS_CURRENT',
                        'NO_LEAVER_CERTIFIED', 'REVOCATIONS_EXECUTED', 'REVIEWERS_INDEPENDENT',
                        'COMPLETED_ON_TIME', 'OTHER'));
ALTER TABLE assurance.snapshot ADD CONSTRAINT snapshot_kind_check
  CHECK (kind IN ('HR', 'IDENTITY', 'REVIEW_DECISION'));
ALTER TABLE assurance.evidence_item ADD CONSTRAINT evidence_item_purpose_check
  CHECK (purpose IN ('ASSESSMENT_EVIDENCE', 'HR_SNAPSHOT', 'IDENTITY_SNAPSHOT', 'REVIEW_DECISION_SNAPSHOT'));
ALTER TABLE assurance.finding ADD CONSTRAINT finding_classification_check
  CHECK (classification IN ('CONFIRMED_DISCREPANCY', 'EVIDENCE_LIMITATION', 'DATA_QUALITY',
                            'UNRESOLVED_RELATIONSHIP', 'CONTROL_FAILURE', 'PROCESS_DEVIATION'));

CREATE TABLE assurance.review_decision_record (
  tenant_id        uuid        NOT NULL,
  snapshot_id      uuid        NOT NULL,
  row_no           integer     NOT NULL,
  campaign_ref     text        NOT NULL,
  provider         text        NOT NULL,
  account_id       text        NOT NULL,
  reviewer_ref     text        NOT NULL,
  decision         text        NOT NULL CHECK (decision IN ('CERTIFY', 'REVOKE', 'MODIFY')),
  decided_at       timestamptz NOT NULL,
  source_record_id text        NOT NULL,
  PRIMARY KEY (tenant_id, snapshot_id, row_no),
  UNIQUE (tenant_id, snapshot_id, campaign_ref, provider, account_id),
  FOREIGN KEY (tenant_id, snapshot_id) REFERENCES assurance.snapshot (tenant_id, snapshot_id)
);
ALTER TABLE assurance.review_decision_record ENABLE ROW LEVEL SECURITY;
ALTER TABLE assurance.review_decision_record FORCE ROW LEVEL SECURITY;
CREATE POLICY review_decision_record_isolation_insert ON assurance.review_decision_record FOR INSERT TO continuum_app
  WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY review_decision_record_isolation_select ON assurance.review_decision_record FOR SELECT TO continuum_app
  USING (tenant_id = (SELECT platform.current_tenant_id()));
GRANT SELECT, INSERT ON assurance.review_decision_record TO continuum_app;
CREATE TRIGGER review_decision_record_guard BEFORE UPDATE OR DELETE ON assurance.review_decision_record
  FOR EACH ROW EXECUTE FUNCTION assurance.purge_guard();
CREATE POLICY review_decision_record_eraser_select ON assurance.review_decision_record FOR SELECT TO continuum_eraser
  USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY review_decision_record_eraser_delete ON assurance.review_decision_record FOR DELETE TO continuum_eraser
  USING (tenant_id = (SELECT platform.current_tenant_id()));
GRANT SELECT, DELETE ON assurance.review_decision_record TO continuum_eraser;
CREATE TRIGGER review_decision_record_no_truncate BEFORE TRUNCATE ON assurance.review_decision_record
  FOR EACH STATEMENT EXECUTE FUNCTION platform.reject_mutation();

ALTER TABLE assurance.assurance_run ADD COLUMN decision_snapshot_id uuid;
ALTER TABLE assurance.assurance_run ADD CONSTRAINT assurance_run_decision_snapshot_fk
  FOREIGN KEY (tenant_id, decision_snapshot_id) REFERENCES assurance.snapshot (tenant_id, snapshot_id);

-- ------------------------------------------------------------------------------------------------ controlled functions

ALTER FUNCTION assurance.purge_evidence(uuid, uuid, text, boolean, timestamptz) OWNER TO CURRENT_USER;
CREATE OR REPLACE FUNCTION assurance.purge_evidence(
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
                                OR identity_snapshot_id IN (SELECT snapshot_id FROM assurance.snapshot WHERE tenant_id = t AND evidence_id = p_evidence)
                                OR decision_snapshot_id IN (SELECT snapshot_id FROM assurance.snapshot WHERE tenant_id = t AND evidence_id = p_evidence)));
  GET DIAGNOSTICS n = ROW_COUNT; removed := removed + n;
  DELETE FROM assurance.hr_record WHERE tenant_id = t AND snapshot_id IN
    (SELECT snapshot_id FROM assurance.snapshot WHERE tenant_id = t AND evidence_id = p_evidence);
  GET DIAGNOSTICS n = ROW_COUNT; removed := removed + n;
  DELETE FROM assurance.identity_record WHERE tenant_id = t AND snapshot_id IN
    (SELECT snapshot_id FROM assurance.snapshot WHERE tenant_id = t AND evidence_id = p_evidence);
  GET DIAGNOSTICS n = ROW_COUNT; removed := removed + n;
  DELETE FROM assurance.review_decision_record WHERE tenant_id = t AND snapshot_id IN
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

ALTER FUNCTION assurance.erase_subjects(bytea[], text[], boolean, text, uuid, uuid, text, timestamptz) OWNER TO CURRENT_USER;
CREATE OR REPLACE FUNCTION assurance.erase_subjects(
    p_lookups bytea[], p_identifiers text[], p_remove_rows boolean, p_kind text, p_evidence uuid,
    p_actor uuid, p_reason text, p_now timestamptz) RETURNS uuid
  LANGUAGE plpgsql SECURITY DEFINER
  SET search_path = pg_catalog, assurance, platform
  AS $$
DECLARE
  t        uuid := platform.current_tenant_id();
  eid      uuid := gen_random_uuid();
  tokens   text[];
  subj     integer := 0;
  rows_rm  integer := 0;
  n        integer;
  snaps    uuid[] := ARRAY[]::uuid[];
  runs_ids uuid[];
BEGIN
  IF t IS NULL THEN
    RAISE EXCEPTION 'no tenant context' USING ERRCODE = '42501';
  END IF;
  IF p_kind NOT IN ('SUBJECT_REQUEST', 'EVIDENCE_PURGE') THEN
    RAISE EXCEPTION 'unknown erasure kind' USING ERRCODE = '22023';
  END IF;

  SELECT coalesce(array_agg(token), ARRAY[]::text[]) INTO tokens
    FROM assurance.subject_vault WHERE tenant_id = t AND lookup = ANY (p_lookups);

  IF p_remove_rows AND coalesce(array_length(p_identifiers, 1), 0) > 0 THEN
    WITH d AS (DELETE FROM assurance.hr_record WHERE tenant_id = t AND employee_id = ANY (p_identifiers)
               RETURNING snapshot_id)
    SELECT coalesce(array_agg(DISTINCT snapshot_id), ARRAY[]::uuid[]), count(*) INTO snaps, n FROM d;
    rows_rm := rows_rm + n;
    WITH d AS (DELETE FROM assurance.identity_record
                WHERE tenant_id = t AND (account_id = ANY (p_identifiers) OR employee_ref = ANY (p_identifiers))
               RETURNING snapshot_id)
    SELECT snaps || coalesce(array_agg(DISTINCT snapshot_id), ARRAY[]::uuid[]), count(*) INTO snaps, n FROM d;
    rows_rm := rows_rm + n;
    WITH d AS (DELETE FROM assurance.review_decision_record
                WHERE tenant_id = t AND (account_id = ANY (p_identifiers) OR reviewer_ref = ANY (p_identifiers))
               RETURNING snapshot_id)
    SELECT snaps || coalesce(array_agg(DISTINCT snapshot_id), ARRAY[]::uuid[]), count(*) INTO snaps, n FROM d;
    rows_rm := rows_rm + n;
    WITH d AS (DELETE FROM assurance.ingestion_issue i
                WHERE tenant_id = t AND EXISTS (SELECT 1 FROM unnest(p_identifiers) x WHERE position(x IN i.detail) > 0)
               RETURNING snapshot_id)
    SELECT snaps || coalesce(array_agg(DISTINCT snapshot_id), ARRAY[]::uuid[]) INTO snaps FROM d;
    WITH d AS (DELETE FROM assurance.reconciliation_entry
                WHERE tenant_id = t AND (account_id = ANY (p_identifiers) OR employee_ref = ANY (p_identifiers))
               RETURNING run_id)
    SELECT count(*) INTO n FROM d;
    rows_rm := rows_rm + n;
  END IF;

  -- Runs that used an erased subject can no longer be reproduced from their original inputs.
  SELECT coalesce(array_agg(DISTINCT run_id), ARRAY[]::uuid[]) INTO runs_ids FROM (
    SELECT r.run_id FROM assurance.assurance_run r
     WHERE r.tenant_id = t AND (r.hr_snapshot_id = ANY (snaps) OR r.identity_snapshot_id = ANY (snaps)
            OR r.decision_snapshot_id = ANY (snaps))
    UNION
    SELECT r.run_id FROM assurance.assurance_run r
      JOIN assurance.assessed_account a ON a.tenant_id = r.tenant_id AND a.version_id = r.version_id
     WHERE r.tenant_id = t AND a.account_id = ANY (tokens)
  ) x;

  DELETE FROM assurance.subject_vault WHERE tenant_id = t AND token = ANY (tokens);
  GET DIAGNOSTICS subj = ROW_COUNT;

  INSERT INTO assurance.erasure_event (tenant_id, erasure_id, kind, evidence_id, subjects_erased,
                                       population_rows_removed, reason, performed_by, performed_at)
  VALUES (t, eid, p_kind, p_evidence, subj, rows_rm, p_reason, p_actor, p_now);
  INSERT INTO assurance.erasure_affected_run (tenant_id, erasure_id, run_id)
    SELECT t, eid, unnest(runs_ids);
  RETURN eid;
END
$$;
REVOKE ALL ON FUNCTION assurance.erase_subjects(bytea[], text[], boolean, text, uuid, uuid, text, timestamptz) FROM PUBLIC;
GRANT CREATE ON SCHEMA assurance TO continuum_eraser;
ALTER FUNCTION assurance.erase_subjects(bytea[], text[], boolean, text, uuid, uuid, text, timestamptz) OWNER TO continuum_eraser;
REVOKE CREATE ON SCHEMA assurance FROM continuum_eraser;
GRANT EXECUTE ON FUNCTION assurance.erase_subjects(bytea[], text[], boolean, text, uuid, uuid, text, timestamptz) TO continuum_app;
