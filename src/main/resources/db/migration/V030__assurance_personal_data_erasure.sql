-- V030: AP-2 personal-data erasure (docs/AP_2_SECURITY_REVIEW.md, "Erasure design").
--
-- Problem closed here: V029 purged evidence content and the parsed population rows, but account and employee identifiers
-- also reached derived records (assessed accounts, findings, reconciliation entries, assessment content). Those records
-- are signed or append-only and cannot be edited.
--
-- Design: derived records no longer hold identifiers. They hold opaque, random TOKENS. The only place a token can be
-- turned back into an identifier is subject_vault, where the identifier is SEALED (AES-256-GCM, key 'assuranceevidence',
-- bound to tenant and token) next to a keyed lookup value (HMAC-SHA256, so an identifier can be found again without the
-- vault storing it in the clear). Erasing a subject deletes its vault row: every token everywhere becomes permanently
-- unresolvable, the signed rows are untouched and still verify, and nothing in the database or in a dump can be used to
-- recover the identifier. Rows are removed only through assurance.erase_subjects(), a SECURITY DEFINER function owned by
-- the existing controlled-erasure role (V010, V024, V029). What remains is a non-identifying erasure_event record.

CREATE TABLE assurance.subject_vault (
  tenant_id   uuid        NOT NULL,
  token       text        NOT NULL CHECK (token ~ '^[a-z2-7]{26}$'),
  lookup      bytea       NOT NULL CHECK (length(lookup) = 32),
  sealed      bytea       NOT NULL,
  created_at  timestamptz NOT NULL,
  PRIMARY KEY (tenant_id, token),
  UNIQUE (tenant_id, lookup)
);

CREATE TABLE assurance.erasure_event (
  tenant_id              uuid        NOT NULL,
  erasure_id             uuid        NOT NULL,
  kind                   text        NOT NULL CHECK (kind IN ('SUBJECT_REQUEST', 'EVIDENCE_PURGE')),
  evidence_id            uuid,
  subjects_erased        integer     NOT NULL CHECK (subjects_erased >= 0),
  population_rows_removed integer    NOT NULL CHECK (population_rows_removed >= 0),
  reason                 text        NOT NULL CHECK (length(btrim(reason)) > 0),
  performed_by           uuid        NOT NULL,
  performed_at           timestamptz NOT NULL,
  PRIMARY KEY (tenant_id, erasure_id)
);

-- Runs whose original inputs can no longer be reproduced because a subject they used was erased.
CREATE TABLE assurance.erasure_affected_run (
  tenant_id  uuid NOT NULL,
  erasure_id uuid NOT NULL,
  run_id     uuid NOT NULL,
  PRIMARY KEY (tenant_id, erasure_id, run_id),
  FOREIGN KEY (tenant_id, erasure_id) REFERENCES assurance.erasure_event (tenant_id, erasure_id),
  FOREIGN KEY (tenant_id, run_id) REFERENCES assurance.assurance_run (tenant_id, run_id)
);

DO $assurance$
DECLARE
  t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['subject_vault', 'erasure_event', 'erasure_affected_run'] LOOP
    EXECUTE format('ALTER TABLE assurance.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE assurance.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format($f$CREATE POLICY %I ON assurance.%I FOR INSERT TO continuum_app
                      WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_insert', t);
    EXECUTE format($f$CREATE POLICY %I ON assurance.%I FOR SELECT TO continuum_app
                      USING (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_select', t);
    EXECUTE format('GRANT SELECT, INSERT ON assurance.%I TO continuum_app', t);
    EXECUTE format($f$CREATE POLICY %I ON assurance.%I FOR SELECT TO continuum_eraser
                      USING (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_eraser_select', t);
    EXECUTE format('GRANT SELECT ON assurance.%I TO continuum_eraser', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON assurance.%I FOR EACH STATEMENT EXECUTE FUNCTION platform.reject_mutation()',
                   t || '_no_truncate', t);
  END LOOP;
END
$assurance$;

-- The vault is the one table here whose rows may be deleted (by the eraser only); the others are append-only.
CREATE TRIGGER subject_vault_guard BEFORE UPDATE OR DELETE ON assurance.subject_vault
  FOR EACH ROW EXECUTE FUNCTION assurance.purge_guard();
CREATE POLICY subject_vault_eraser_delete ON assurance.subject_vault FOR DELETE TO continuum_eraser
  USING (tenant_id = (SELECT platform.current_tenant_id()));
GRANT DELETE ON assurance.subject_vault TO continuum_eraser;
CREATE TRIGGER erasure_event_append_only BEFORE UPDATE OR DELETE ON assurance.erasure_event
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
CREATE TRIGGER erasure_affected_run_append_only BEFORE UPDATE OR DELETE ON assurance.erasure_affected_run
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();

CREATE POLICY erasure_event_eraser_insert ON assurance.erasure_event FOR INSERT TO continuum_eraser
  WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY erasure_affected_run_eraser_insert ON assurance.erasure_affected_run FOR INSERT TO continuum_eraser
  WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));
GRANT INSERT ON assurance.erasure_event, assurance.erasure_affected_run TO continuum_eraser;

-- What the eraser must read to decide which runs a subject touched.
CREATE POLICY assessed_account_eraser_select ON assurance.assessed_account FOR SELECT TO continuum_eraser
  USING (tenant_id = (SELECT platform.current_tenant_id()));
GRANT SELECT ON assurance.assessed_account TO continuum_eraser;

-- ------------------------------------------------------------------------------------------------ controlled erasure

-- p_lookups: keyed lookup values of the identifiers; p_identifiers: the identifiers themselves (used only to remove
-- the parsed population copies, never stored). p_remove_rows false: only the vault entries are erased (used after an
-- evidence purge has already removed its own rows).
CREATE FUNCTION assurance.erase_subjects(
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
     WHERE r.tenant_id = t AND (r.hr_snapshot_id = ANY (snaps) OR r.identity_snapshot_id = ANY (snaps))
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
ALTER FUNCTION assurance.erase_subjects(bytea[], text[], boolean, text, uuid, uuid, text, timestamptz)
  OWNER TO continuum_eraser;
REVOKE CREATE ON SCHEMA assurance FROM continuum_eraser;
GRANT EXECUTE ON FUNCTION assurance.erase_subjects(bytea[], text[], boolean, text, uuid, uuid, text, timestamptz)
  TO continuum_app;

-- ------------------------------------------------------------------------------------------------ policy

INSERT INTO platform.policy_template_rule (rule_no, role, action, effect, condition) VALUES
  (363, 'privacy_admin', 'assurance.subject.erase', 'ALLOW', '{"actorType":["HUMAN"]}'),
  (364, 'privacy_admin', 'assurance.erasure.read',  'ALLOW', '{}'),
  (365, 'auditor_readonly', 'assurance.erasure.read', 'ALLOW', '{}'),
  (366, 'ai_system', 'assurance.subject.erase', 'DENY', '{}'),
  (367, 'ai_system', 'assurance.erasure.read',  'DENY', '{}');
