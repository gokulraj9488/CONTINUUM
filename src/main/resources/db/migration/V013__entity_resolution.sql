-- V013: entity resolution (FR-M-07) and the predicates Phase 3 needs.
--
-- Resolution never merges entities. It links a source reference to an entity (EXACT, from a source-issued key)
-- or records a proposal that a human must decide. Keys are stored as SHA-256 hashes so the index holds no
-- readable identifiers; a hash is not an anonymisation guarantee for low-entropy identifiers (see the
-- security review).

INSERT INTO memory.predicate_def (predicate, subject_type, kind, value_type, cardinality, personal_data, description) VALUES
  ('email',        'PERSON',           'ATTRIBUTE', 'STRING', 'ONE',  true,  'Work email address'),
  ('open_finding', 'PERSON',           'ATTRIBUTE', 'STRING', 'MANY', false, 'Derived conclusion: a finding version concerns this entity'),
  ('open_finding', 'IDENTITY_ACCOUNT', 'ATTRIBUTE', 'STRING', 'MANY', false, 'Derived conclusion: a finding version concerns this entity'),
  ('open_finding', 'CONTROL',          'ATTRIBUTE', 'STRING', 'MANY', false, 'Derived conclusion: a finding version concerns this entity'),
  ('open_finding', 'VENDOR',           'ATTRIBUTE', 'STRING', 'MANY', false, 'Derived conclusion: a finding version concerns this entity'),
  ('open_finding', 'ASSET',            'ATTRIBUTE', 'STRING', 'MANY', false, 'Derived conclusion: a finding version concerns this entity');

INSERT INTO memory.predicate_def (predicate, subject_type, object_type, kind, cardinality, erasure_cascade, description) VALUES
  ('control_owner', 'CONTROL', 'PERSON', 'RELATIONSHIP', 'MANY', false, 'Person who owns the operation of a control');

CREATE TABLE memory.identity_key (
  tenant_id     uuid        NOT NULL REFERENCES platform.tenant (id),
  key_kind      text        NOT NULL CHECK (key_kind IN ('SOURCE_REF', 'EMPLOYEE_ID', 'EMAIL', 'NAME')),
  key_hash      bytea       NOT NULL CHECK (length(key_hash) = 32),
  source_key    text,
  entity_id     uuid        NOT NULL,
  entity_type   text        NOT NULL,
  registered_at timestamptz NOT NULL,
  command_id    uuid        NOT NULL,
  PRIMARY KEY (tenant_id, key_kind, key_hash, entity_id),
  FOREIGN KEY (tenant_id, entity_id, entity_type) REFERENCES memory.entity (tenant_id, id, entity_type)
);
CREATE INDEX identity_key_by_entity ON memory.identity_key (tenant_id, entity_id);

-- One row per candidate considered by one resolution. Classification and score come from a pure function.
CREATE TABLE memory.entity_match (
  tenant_id           uuid        NOT NULL REFERENCES platform.tenant (id),
  match_id            uuid        NOT NULL DEFAULT gen_random_uuid(),
  resolution_id       uuid        NOT NULL,
  event_id            uuid,
  source_key          text        NOT NULL,
  subject_entity_id   uuid        NOT NULL,   -- the entity that needs a counterpart (for example an account needing its holder)
  candidate_entity_id uuid,
  target_entity_type  text        NOT NULL,
  relationship        text        NOT NULL,   -- the relationship a confirmation would create (candidate -> subject)
  rule_key            text        NOT NULL,
  rule_version        text        NOT NULL,
  score               integer     NOT NULL CHECK (score BETWEEN 0 AND 100),
  classification      text        NOT NULL CHECK (classification IN ('EXACT', 'STRONG', 'AMBIGUOUS', 'WEAK', 'NONE')),
  attributes_compared text[]      NOT NULL,
  recorded_at         timestamptz NOT NULL,
  command_id          uuid        NOT NULL,
  PRIMARY KEY (tenant_id, match_id),
  CONSTRAINT match_candidate_present CHECK ((classification = 'NONE') = (candidate_entity_id IS NULL)),
  FOREIGN KEY (tenant_id, subject_entity_id)   REFERENCES memory.entity (tenant_id, id),
  FOREIGN KEY (tenant_id, candidate_entity_id) REFERENCES memory.entity (tenant_id, id)
);
CREATE INDEX entity_match_by_subject ON memory.entity_match (tenant_id, subject_entity_id);
CREATE INDEX entity_match_review ON memory.entity_match (tenant_id, recorded_at)
  WHERE classification IN ('STRONG', 'AMBIGUOUS', 'WEAK');

CREATE TABLE memory.entity_match_decision (
  tenant_id   uuid        NOT NULL REFERENCES platform.tenant (id),
  decision_id uuid        NOT NULL DEFAULT gen_random_uuid(),
  match_id    uuid        NOT NULL,
  decision    text        NOT NULL CHECK (decision IN ('CONFIRMED', 'REJECTED')),
  decided_by  uuid        NOT NULL,
  reason      text        CHECK (reason IS NULL OR length(reason) <= 500),
  fact_id     uuid,        -- the relationship fact a confirmation created
  recorded_at timestamptz NOT NULL,
  command_id  uuid        NOT NULL,
  PRIMARY KEY (tenant_id, decision_id),
  UNIQUE (tenant_id, match_id),                 -- one decision per proposed match
  CONSTRAINT decision_fact_iff_confirmed CHECK ((decision = 'CONFIRMED') = (fact_id IS NOT NULL)),
  FOREIGN KEY (tenant_id, match_id) REFERENCES memory.entity_match (tenant_id, match_id)
);

DO $resolution$
DECLARE
  t text;
BEGIN
  FOREACH t IN ARRAY ARRAY['identity_key', 'entity_match', 'entity_match_decision'] LOOP
    EXECUTE format('ALTER TABLE memory.%I ENABLE ROW LEVEL SECURITY', t);
    EXECUTE format('ALTER TABLE memory.%I FORCE ROW LEVEL SECURITY', t);
    EXECUTE format($f$CREATE POLICY %I ON memory.%I FOR SELECT TO continuum_app
                      USING (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_select', t);
    EXECUTE format($f$CREATE POLICY %I ON memory.%I FOR INSERT TO continuum_app
                      WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()))$f$, t || '_isolation_insert', t);
    EXECUTE format('GRANT SELECT, INSERT ON memory.%I TO continuum_app', t);
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OR DELETE ON memory.%I FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation()',
                   t || '_append_only', t);
  END LOOP;
END
$resolution$;
