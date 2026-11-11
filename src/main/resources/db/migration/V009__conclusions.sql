-- V009: conclusion dependencies and staleness flags (FR-M-05, FR-M-06).
--
-- A conclusion is an ordinary fact whose basis is DERIVED or INFERRED. Its dependencies on input facts are
-- recorded here. When an input fact is superseded, the outbox worker inserts a stale flag for every dependent
-- conclusion. Nothing is recomputed or deleted; re-evaluation belongs to later phases.

CREATE TABLE memory.conclusion_dependency (
  tenant_id          uuid        NOT NULL REFERENCES platform.tenant (id),
  conclusion_fact_id uuid        NOT NULL,
  input_fact_id      uuid        NOT NULL,
  recorded_at        timestamptz NOT NULL,
  PRIMARY KEY (tenant_id, conclusion_fact_id, input_fact_id),
  CONSTRAINT dependency_distinct CHECK (conclusion_fact_id <> input_fact_id),
  FOREIGN KEY (tenant_id, conclusion_fact_id) REFERENCES memory.fact (tenant_id, fact_id),
  FOREIGN KEY (tenant_id, input_fact_id)      REFERENCES memory.fact (tenant_id, fact_id)
);
CREATE INDEX dependency_by_input ON memory.conclusion_dependency (tenant_id, input_fact_id);

CREATE TABLE memory.conclusion_stale_flag (
  tenant_id          uuid        NOT NULL REFERENCES platform.tenant (id),
  flag_id            uuid        NOT NULL DEFAULT gen_random_uuid(),
  conclusion_fact_id uuid        NOT NULL,
  cause_fact_id      uuid        NOT NULL,   -- the superseding fact that made an input outdated
  reason             text        NOT NULL CHECK (reason IN ('INPUT_SUPERSEDED')),
  recorded_at        timestamptz NOT NULL,
  command_id         uuid        NOT NULL,
  PRIMARY KEY (tenant_id, flag_id),
  UNIQUE (tenant_id, conclusion_fact_id, cause_fact_id),   -- idempotent flagging
  FOREIGN KEY (tenant_id, conclusion_fact_id) REFERENCES memory.fact (tenant_id, fact_id),
  FOREIGN KEY (tenant_id, cause_fact_id)      REFERENCES memory.fact (tenant_id, fact_id)
);
CREATE INDEX stale_flag_by_conclusion ON memory.conclusion_stale_flag (tenant_id, conclusion_fact_id);

-- Database-level invariant: only DERIVED or INFERRED facts can be conclusions.
CREATE FUNCTION memory.check_conclusion_basis() RETURNS trigger
  LANGUAGE plpgsql
  AS $$
DECLARE
  v_basis text;
BEGIN
  SELECT basis INTO v_basis FROM memory.fact
   WHERE tenant_id = NEW.tenant_id AND fact_id = NEW.conclusion_fact_id;
  IF v_basis IS NULL OR v_basis NOT IN ('DERIVED', 'INFERRED') THEN
    RAISE EXCEPTION 'only DERIVED or INFERRED facts can have dependencies' USING ERRCODE = '23514';
  END IF;
  RETURN NEW;
END
$$;
CREATE TRIGGER dependency_conclusion_basis BEFORE INSERT ON memory.conclusion_dependency
  FOR EACH ROW EXECUTE FUNCTION memory.check_conclusion_basis();

ALTER TABLE memory.conclusion_dependency ENABLE ROW LEVEL SECURITY;
ALTER TABLE memory.conclusion_dependency FORCE ROW LEVEL SECURITY;
ALTER TABLE memory.conclusion_stale_flag ENABLE ROW LEVEL SECURITY;
ALTER TABLE memory.conclusion_stale_flag FORCE ROW LEVEL SECURITY;

DO $policies$
DECLARE
  t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['conclusion_dependency', 'conclusion_stale_flag'] LOOP
    EXECUTE format($f$CREATE POLICY %I ON memory.%I FOR SELECT TO continuum_app
                      USING (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_select', t);
    EXECUTE format($f$CREATE POLICY %I ON memory.%I FOR INSERT TO continuum_app
                      WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_insert', t);
  END LOOP;
END
$policies$;

GRANT SELECT, INSERT ON memory.conclusion_dependency, memory.conclusion_stale_flag TO continuum_app;

CREATE TRIGGER dependency_append_only BEFORE UPDATE OR DELETE ON memory.conclusion_dependency
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
CREATE TRIGGER stale_flag_append_only BEFORE UPDATE OR DELETE ON memory.conclusion_stale_flag
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
