-- V008: immutable bitemporal facts, insert-only supersession and conflict records (ADR-002, ADR-014).
--
-- * Fact rows are immutable. The application role has no UPDATE or DELETE privilege, and triggers reject
--   mutation from every other role, with ONE controlled exception: the erasure role may clear personal
--   content columns (V010). Nothing else about a fact can ever change.
-- * Valid time is `valid_period`, a half-open range [from, to) with a finite lower bound.
-- * Transaction time is `recorded_at`, assigned by the application clock at write.
-- * Supersession never edits a fact. It inserts a row naming the superseded fact, the superseding fact and the
--   OVERLAP range. A fact is effective at (validAt, knownAt) when validAt is in its valid_period and no
--   supersession row recorded at or before knownAt has an overlap containing validAt.

CREATE TABLE memory.fact (
  tenant_id            uuid        NOT NULL REFERENCES platform.tenant (id),
  fact_id              uuid        NOT NULL DEFAULT gen_random_uuid(),
  kind                 text        NOT NULL CHECK (kind IN ('ATTRIBUTE', 'RELATIONSHIP')),
  subject_entity_id    uuid        NOT NULL,
  subject_type         text        NOT NULL,
  predicate            text        NOT NULL,
  object_entity_id     uuid,
  object_type          text,
  object_type_key      text        GENERATED ALWAYS AS (COALESCE(object_type, '')) STORED,
  value                jsonb,
  valid_period         tstzrange   NOT NULL,
  recorded_at          timestamptz NOT NULL,
  basis                text        NOT NULL CHECK (basis IN ('OBSERVED', 'DERIVED', 'ASSERTED', 'INFERRED')),
  basis_rank           smallint    NOT NULL,
  confidence           text        NOT NULL CHECK (confidence IN ('CERTAIN', 'HIGH', 'MEDIUM', 'LOW')),
  time_precision       text        NOT NULL CHECK (time_precision IN ('INSTANT', 'DAY')),
  source_system_key    text        NOT NULL CHECK (source_system_key ~ '^[a-z0-9][a-z0-9._:-]{0,127}$'),
  source_relationship  text        NOT NULL,  -- equal-rank supersession is allowed only within one source relationship
  source_record_ref    text,
  idempotency_key      text        CHECK (idempotency_key IS NULL OR length(idempotency_key) BETWEEN 1 AND 200),
  actor_id             uuid        NOT NULL,
  actor_type           text        NOT NULL CHECK (actor_type IN ('HUMAN', 'SYSTEM')),
  authorisation_ref    text        NOT NULL,  -- policy version and rule that authorised the write
  command_id           uuid        NOT NULL,  -- correlates the fact with its audit record
  content_hash         bytea,
  erased_at            timestamptz,
  erasure_request_id   uuid,
  PRIMARY KEY (tenant_id, fact_id),
  CONSTRAINT fact_period_valid CHECK (
    NOT isempty(valid_period) AND NOT lower_inf(valid_period) AND lower_inc(valid_period) AND NOT upper_inc(valid_period)),
  CONSTRAINT fact_rank_matches_basis CHECK (basis_rank = CASE basis
    WHEN 'OBSERVED' THEN 4 WHEN 'DERIVED' THEN 3 WHEN 'ASSERTED' THEN 2 ELSE 1 END),
  CONSTRAINT fact_shape CHECK (
    (kind = 'ATTRIBUTE' AND object_entity_id IS NULL AND object_type IS NULL
       AND (value IS NOT NULL OR erased_at IS NOT NULL)) OR
    (kind = 'RELATIONSHIP' AND object_entity_id IS NOT NULL AND object_type IS NOT NULL AND value IS NULL)),
  CONSTRAINT fact_content_hash_present CHECK (content_hash IS NOT NULL OR erased_at IS NOT NULL),
  CONSTRAINT fact_erasure_consistent CHECK ((erased_at IS NULL) = (erasure_request_id IS NULL)),
  FOREIGN KEY (tenant_id, subject_entity_id, subject_type) REFERENCES memory.entity (tenant_id, id, entity_type),
  FOREIGN KEY (tenant_id, object_entity_id, object_type)   REFERENCES memory.entity (tenant_id, id, entity_type),
  FOREIGN KEY (predicate, subject_type, object_type_key, kind)
    REFERENCES memory.predicate_def (predicate, subject_type, object_type_key, kind)
);

CREATE INDEX fact_by_subject  ON memory.fact (tenant_id, subject_entity_id, predicate);
CREATE INDEX fact_by_object   ON memory.fact (tenant_id, object_entity_id) WHERE object_entity_id IS NOT NULL;
-- Repeated source events are safe: one fact per (source relationship, idempotency key).
CREATE UNIQUE INDEX fact_idempotency ON memory.fact (tenant_id, source_relationship, idempotency_key)
  WHERE idempotency_key IS NOT NULL;

CREATE TABLE memory.fact_supersession (
  tenant_id          uuid        NOT NULL REFERENCES platform.tenant (id),
  supersession_id    uuid        NOT NULL DEFAULT gen_random_uuid(),
  superseded_fact_id uuid        NOT NULL,
  superseding_fact_id uuid       NOT NULL,
  overlap            tstzrange   NOT NULL,
  reason             text        NOT NULL CHECK (reason IN ('HIGHER_RANK', 'SAME_SOURCE_RELATIONSHIP')),
  recorded_at        timestamptz NOT NULL,
  actor_id           uuid        NOT NULL,
  authorisation_ref  text        NOT NULL,
  command_id         uuid        NOT NULL,
  PRIMARY KEY (tenant_id, supersession_id),
  CONSTRAINT supersession_distinct CHECK (superseded_fact_id <> superseding_fact_id),
  CONSTRAINT supersession_overlap_valid CHECK (
    NOT isempty(overlap) AND NOT lower_inf(overlap) AND lower_inc(overlap) AND NOT upper_inc(overlap)),
  FOREIGN KEY (tenant_id, superseded_fact_id)  REFERENCES memory.fact (tenant_id, fact_id),
  FOREIGN KEY (tenant_id, superseding_fact_id) REFERENCES memory.fact (tenant_id, fact_id)
);
CREATE INDEX supersession_by_superseded  ON memory.fact_supersession (tenant_id, superseded_fact_id);
CREATE INDEX supersession_by_superseding ON memory.fact_supersession (tenant_id, superseding_fact_id);

-- Competing facts that were preserved rather than superseded. Reads also derive conflicts directly from
-- effective facts; these rows record that the conflict was detected, when, and why.
CREATE TABLE memory.fact_conflict (
  tenant_id       uuid        NOT NULL REFERENCES platform.tenant (id),
  conflict_id     uuid        NOT NULL DEFAULT gen_random_uuid(),
  existing_fact_id uuid       NOT NULL,
  new_fact_id     uuid        NOT NULL,
  overlap         tstzrange   NOT NULL,
  kind            text        NOT NULL CHECK (kind IN ('NEW_LOWER_RANK', 'EQUAL_RANK_DIFFERENT_SOURCE')),
  recorded_at     timestamptz NOT NULL,
  command_id      uuid        NOT NULL,
  PRIMARY KEY (tenant_id, conflict_id),
  CONSTRAINT conflict_distinct CHECK (existing_fact_id <> new_fact_id),
  FOREIGN KEY (tenant_id, existing_fact_id) REFERENCES memory.fact (tenant_id, fact_id),
  FOREIGN KEY (tenant_id, new_fact_id)      REFERENCES memory.fact (tenant_id, fact_id)
);
CREATE INDEX conflict_by_existing ON memory.fact_conflict (tenant_id, existing_fact_id);
CREATE INDEX conflict_by_new      ON memory.fact_conflict (tenant_id, new_fact_id);

-- Supporting evidence metadata linked to a fact (provenance).
CREATE TABLE memory.fact_evidence (
  tenant_id   uuid NOT NULL REFERENCES platform.tenant (id),
  fact_id     uuid NOT NULL,
  evidence_id uuid NOT NULL,
  PRIMARY KEY (tenant_id, fact_id, evidence_id),
  FOREIGN KEY (tenant_id, fact_id)     REFERENCES memory.fact (tenant_id, fact_id),
  FOREIGN KEY (tenant_id, evidence_id) REFERENCES memory.evidence (tenant_id, evidence_id)
);
CREATE INDEX fact_evidence_by_evidence ON memory.fact_evidence (tenant_id, evidence_id);

ALTER TABLE memory.fact             ENABLE ROW LEVEL SECURITY;
ALTER TABLE memory.fact             FORCE ROW LEVEL SECURITY;
ALTER TABLE memory.fact_supersession ENABLE ROW LEVEL SECURITY;
ALTER TABLE memory.fact_supersession FORCE ROW LEVEL SECURITY;
ALTER TABLE memory.fact_conflict    ENABLE ROW LEVEL SECURITY;
ALTER TABLE memory.fact_conflict    FORCE ROW LEVEL SECURITY;
ALTER TABLE memory.fact_evidence    ENABLE ROW LEVEL SECURITY;
ALTER TABLE memory.fact_evidence    FORCE ROW LEVEL SECURITY;

DO $policies$
DECLARE
  t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['fact', 'fact_supersession', 'fact_conflict', 'fact_evidence'] LOOP
    EXECUTE format($f$CREATE POLICY %I ON memory.%I FOR SELECT TO continuum_app
                      USING (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_select', t);
    EXECUTE format($f$CREATE POLICY %I ON memory.%I FOR INSERT TO continuum_app
                      WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_insert', t);
  END LOOP;
END
$policies$;

-- The erasure role may read facts and update them only through the policy below (V010 adds its function).
CREATE POLICY fact_eraser_select ON memory.fact
  FOR SELECT TO continuum_eraser USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY fact_eraser_update ON memory.fact
  FOR UPDATE TO continuum_eraser
  USING (tenant_id = (SELECT platform.current_tenant_id()))
  WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));

GRANT SELECT, INSERT ON memory.fact, memory.fact_supersession, memory.fact_conflict, memory.fact_evidence
  TO continuum_app;
GRANT SELECT ON memory.fact TO continuum_eraser;
GRANT UPDATE (value, source_record_ref, content_hash, erased_at, erasure_request_id)
  ON memory.fact TO continuum_eraser;

CREATE FUNCTION memory.fact_update_guard() RETURNS trigger
  LANGUAGE plpgsql
  AS $$
BEGIN
  IF current_user <> 'continuum_eraser' THEN
    RAISE EXCEPTION 'memory.fact is immutable: UPDATE rejected' USING ERRCODE = '55000';
  END IF;
  IF OLD.erased_at IS NOT NULL
     OR NEW.erased_at IS NULL
     OR (NEW.value IS NOT NULL AND NEW.value IS DISTINCT FROM OLD.value)  -- value may be cleared, never altered
     OR NEW.source_record_ref IS NOT NULL OR NEW.content_hash IS NOT NULL
     OR (NEW.tenant_id, NEW.fact_id, NEW.kind, NEW.subject_entity_id, NEW.subject_type, NEW.predicate,
         NEW.object_entity_id, NEW.object_type, NEW.valid_period, NEW.recorded_at, NEW.basis, NEW.basis_rank,
         NEW.confidence, NEW.time_precision, NEW.source_system_key, NEW.source_relationship,
         NEW.idempotency_key, NEW.actor_id, NEW.actor_type, NEW.authorisation_ref, NEW.command_id)
        IS DISTINCT FROM
        (OLD.tenant_id, OLD.fact_id, OLD.kind, OLD.subject_entity_id, OLD.subject_type, OLD.predicate,
         OLD.object_entity_id, OLD.object_type, OLD.valid_period, OLD.recorded_at, OLD.basis, OLD.basis_rank,
         OLD.confidence, OLD.time_precision, OLD.source_system_key, OLD.source_relationship,
         OLD.idempotency_key, OLD.actor_id, OLD.actor_type, OLD.authorisation_ref, OLD.command_id)
  THEN
    RAISE EXCEPTION 'memory.fact UPDATE is restricted to controlled erasure of personal content'
      USING ERRCODE = '55000';
  END IF;
  RETURN NEW;
END
$$;

CREATE TRIGGER fact_update_guard BEFORE UPDATE ON memory.fact
  FOR EACH ROW EXECUTE FUNCTION memory.fact_update_guard();
CREATE TRIGGER fact_no_delete BEFORE DELETE ON memory.fact
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
CREATE TRIGGER fact_no_truncate BEFORE TRUNCATE ON memory.fact
  FOR EACH STATEMENT EXECUTE FUNCTION platform.reject_mutation();
CREATE TRIGGER supersession_append_only BEFORE UPDATE OR DELETE ON memory.fact_supersession
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
CREATE TRIGGER conflict_append_only BEFORE UPDATE OR DELETE ON memory.fact_conflict
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
CREATE TRIGGER fact_evidence_append_only BEFORE UPDATE OR DELETE ON memory.fact_evidence
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
