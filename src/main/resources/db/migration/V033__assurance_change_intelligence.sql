-- AP-3 M3 (ADR-033, ADR-034): persistent investigation of assurance findings and deterministic change intelligence.
-- Three new insert-only, tenant-isolated tables; nothing existing is rewritten.
--   finding_investigation_link  an assurance finding is linked to an investigation (investigation module lifecycle)
--   run_evidence_status         the integrity status of each piece of evidence at the moment a run used it
--   run_reassessment            a human-started reassessment: prior run, new run, the reasons and the recorded differences
-- Staleness itself is never stored as a verdict: it is computed from these records and the current data.

CREATE TABLE assurance.finding_investigation_link (
  tenant_id        uuid        NOT NULL REFERENCES platform.tenant (id),
  link_id          uuid        NOT NULL,
  run_id           uuid        NOT NULL,
  finding_no       integer     NOT NULL,
  investigation_id uuid        NOT NULL,
  linked_by        uuid        NOT NULL,
  linked_at        timestamptz NOT NULL,
  note             text        CHECK (note IS NULL OR length(note) <= 1000),
  PRIMARY KEY (tenant_id, link_id),
  -- a finding belongs to at most one investigation; an investigation may hold many findings
  UNIQUE (tenant_id, run_id, finding_no),
  FOREIGN KEY (tenant_id, run_id, finding_no) REFERENCES assurance.finding (tenant_id, run_id, finding_no)
);
CREATE INDEX finding_investigation_link_by_investigation
  ON assurance.finding_investigation_link (tenant_id, investigation_id);

CREATE TABLE assurance.run_evidence_status (
  tenant_id   uuid NOT NULL,
  run_id      uuid NOT NULL,
  evidence_id uuid NOT NULL,
  status      text NOT NULL CHECK (length(status) BETWEEN 1 AND 40),
  PRIMARY KEY (tenant_id, run_id, evidence_id),
  FOREIGN KEY (tenant_id, run_id) REFERENCES assurance.assurance_run (tenant_id, run_id)
);

CREATE TABLE assurance.run_reassessment (
  tenant_id     uuid        NOT NULL REFERENCES platform.tenant (id),
  reassessment_id uuid      NOT NULL,
  prior_run_id  uuid        NOT NULL,
  new_run_id    uuid        NOT NULL,
  reason        text        NOT NULL CHECK (length(btrim(reason)) BETWEEN 1 AND 2000),
  stale_reasons jsonb       NOT NULL,
  differences   jsonb       NOT NULL,
  started_by    uuid        NOT NULL,
  started_at    timestamptz NOT NULL,
  PRIMARY KEY (tenant_id, reassessment_id),
  UNIQUE (tenant_id, new_run_id),
  CHECK (prior_run_id <> new_run_id),
  FOREIGN KEY (tenant_id, prior_run_id) REFERENCES assurance.assurance_run (tenant_id, run_id),
  FOREIGN KEY (tenant_id, new_run_id) REFERENCES assurance.assurance_run (tenant_id, run_id)
);
CREATE INDEX run_reassessment_by_prior ON assurance.run_reassessment (tenant_id, prior_run_id);

DO $m3$
DECLARE t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['finding_investigation_link', 'run_evidence_status', 'run_reassessment'] LOOP
    EXECUTE format('ALTER TABLE assurance.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE assurance.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format($f$CREATE POLICY %I ON assurance.%I FOR INSERT TO continuum_app
                      WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_insert', t);
    EXECUTE format($f$CREATE POLICY %I ON assurance.%I FOR SELECT TO continuum_app
                      USING (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_select', t);
    EXECUTE format('GRANT SELECT, INSERT ON assurance.%I TO continuum_app', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON assurance.%I FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation()',
                   t || '_append_only', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE TRUNCATE ON assurance.%I FOR EACH STATEMENT EXECUTE FUNCTION platform.reject_mutation()',
                   t || '_no_truncate', t);
  END LOOP;
END
$m3$;

-- Policy template: a person may open an investigation from a finding. The AI actor may not.
INSERT INTO platform.policy_template_rule (rule_no, role, action, effect, condition) VALUES
  (309, 'analyst', 'assurance.investigation.link', 'ALLOW', '{"actorType":["HUMAN"]}'),
  (368, 'ai_system', 'assurance.investigation.link', 'DENY', '{}');
