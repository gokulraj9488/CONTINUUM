-- V006: entity registry and predicate catalogue (DOMAIN_MODEL sections 3 and 4).
--
-- Entities are identity-only rows; everything descriptive lives in facts. The catalogue declares which
-- predicates are legal for which entity types, their value type, cardinality and whether the value is
-- personal data (which drives erasure). The catalogue is global platform data, not tenant data.
-- A tenant IS the organisation; OrganisationalUnit entities model its internal structure.

CREATE TABLE memory.entity_type (
  code        text PRIMARY KEY,
  description text NOT NULL
);

INSERT INTO memory.entity_type (code, description) VALUES
  ('PERSON',              'A human associated with the organisation (employee, contractor)'),
  ('IDENTITY_ACCOUNT',    'A login principal in a system'),
  ('ASSET',               'A system, application, dataset or infrastructure component'),
  ('VENDOR',              'A third-party organisation'),
  ('ORGANISATIONAL_UNIT', 'A department, team, legal entity or region'),
  ('OBLIGATION',          'A regulatory, contractual or internal requirement'),
  ('POLICY',              'An internal statement of intent implementing obligations'),
  ('CONTROL',             'A testable mechanism enforcing a policy'),
  ('RISK',                'A potential adverse outcome'),
  ('INCIDENT',            'A realised adverse event'),
  ('ASSESSMENT',          'A point-in-time evaluation of a control, risk or vendor'),
  ('EVIDENCE',            'An artefact reference supporting facts (metadata only)'),
  ('SOURCE_RECORD',       'A record in a source system that an entity resolves from');

CREATE TABLE memory.predicate_def (
  predicate        text    NOT NULL CHECK (predicate ~ '^[a-z][a-z0-9_]{0,63}$'),
  subject_type     text    NOT NULL REFERENCES memory.entity_type (code),
  object_type      text    REFERENCES memory.entity_type (code),
  object_type_key  text    GENERATED ALWAYS AS (COALESCE(object_type, '')) STORED,
  kind             text    NOT NULL CHECK (kind IN ('ATTRIBUTE', 'RELATIONSHIP')),
  value_type       text    CHECK (value_type IN ('STRING', 'BOOLEAN', 'INTEGER', 'DECIMAL', 'DATE', 'TIMESTAMP')),
  cardinality      text    NOT NULL CHECK (cardinality IN ('ONE', 'MANY')),
  personal_data    boolean NOT NULL DEFAULT false,
  erasure_cascade  boolean NOT NULL DEFAULT false,  -- erasing the subject also reaches the linked object entity
  description      text    NOT NULL,
  PRIMARY KEY (predicate, subject_type, object_type_key),
  UNIQUE (predicate, subject_type, object_type_key, kind),
  CONSTRAINT predicate_shape CHECK (
    (kind = 'ATTRIBUTE'    AND object_type IS NULL     AND value_type IS NOT NULL) OR
    (kind = 'RELATIONSHIP' AND object_type IS NOT NULL AND value_type IS NULL AND personal_data = false))
);

INSERT INTO memory.predicate_def (predicate, subject_type, kind, value_type, cardinality, personal_data, description) VALUES
  ('display_name',            'PERSON',              'ATTRIBUTE', 'STRING',    'ONE', true,  'Display name'),
  ('employment_status',       'PERSON',              'ATTRIBUTE', 'STRING',    'ONE', false, 'Employment status (for example ACTIVE, TERMINATED)'),
  ('employment_start',        'PERSON',              'ATTRIBUTE', 'DATE',      'ONE', false, 'Employment start date'),
  ('employment_end',          'PERSON',              'ATTRIBUTE', 'DATE',      'ONE', false, 'Employment end date'),
  ('employment_type',         'PERSON',              'ATTRIBUTE', 'STRING',    'ONE', false, 'Employee, contractor, etc.'),
  ('source_identifier',       'PERSON',              'ATTRIBUTE', 'STRING',    'ONE', true,  'Identifier in the source HR system'),
  ('account_identifier',      'IDENTITY_ACCOUNT',    'ATTRIBUTE', 'STRING',    'ONE', true,  'Login name or principal identifier'),
  ('enabled',                 'IDENTITY_ACCOUNT',    'ATTRIBUTE', 'BOOLEAN',   'ONE', false, 'Whether the account is enabled'),
  ('privileged',              'IDENTITY_ACCOUNT',    'ATTRIBUTE', 'BOOLEAN',   'ONE', false, 'Whether the account is privileged'),
  ('last_login',              'IDENTITY_ACCOUNT',    'ATTRIBUTE', 'TIMESTAMP', 'ONE', false, 'Last login time'),
  ('account_type',            'IDENTITY_ACCOUNT',    'ATTRIBUTE', 'STRING',    'ONE', false, 'User or service account'),
  ('name',                    'ASSET',               'ATTRIBUTE', 'STRING',    'ONE', false, 'Asset name'),
  ('asset_type',              'ASSET',               'ATTRIBUTE', 'STRING',    'ONE', false, 'Application, system, dataset, infrastructure'),
  ('criticality',             'ASSET',               'ATTRIBUTE', 'STRING',    'ONE', false, 'Business criticality'),
  ('data_classification',     'ASSET',               'ATTRIBUTE', 'STRING',    'ONE', false, 'Data classification'),
  ('legal_name',              'VENDOR',              'ATTRIBUTE', 'STRING',    'ONE', false, 'Legal name of the third party'),
  ('services',                'VENDOR',              'ATTRIBUTE', 'STRING',    'ONE', false, 'Services provided'),
  ('risk_tier',               'VENDOR',              'ATTRIBUTE', 'STRING',    'ONE', false, 'Vendor risk tier'),
  ('contract_start',          'VENDOR',              'ATTRIBUTE', 'DATE',      'ONE', false, 'Contract start'),
  ('contract_end',            'VENDOR',              'ATTRIBUTE', 'DATE',      'ONE', false, 'Contract end'),
  ('name',                    'ORGANISATIONAL_UNIT', 'ATTRIBUTE', 'STRING',    'ONE', false, 'Unit name'),
  ('unit_type',               'ORGANISATIONAL_UNIT', 'ATTRIBUTE', 'STRING',    'ONE', false, 'Department, team, legal entity, region'),
  ('region',                  'ORGANISATIONAL_UNIT', 'ATTRIBUTE', 'STRING',    'ONE', false, 'Region'),
  ('identifier',              'OBLIGATION',          'ATTRIBUTE', 'STRING',    'ONE', false, 'Obligation identifier'),
  ('source_type',             'OBLIGATION',          'ATTRIBUTE', 'STRING',    'ONE', false, 'Regulation, standard, contract, internal'),
  ('text_reference',          'OBLIGATION',          'ATTRIBUTE', 'STRING',    'ONE', false, 'Reference to the obligation text'),
  ('jurisdiction',            'OBLIGATION',          'ATTRIBUTE', 'STRING',    'ONE', false, 'Jurisdiction'),
  ('effective_from',          'OBLIGATION',          'ATTRIBUTE', 'DATE',      'ONE', false, 'Effective from'),
  ('effective_to',            'OBLIGATION',          'ATTRIBUTE', 'DATE',      'ONE', false, 'Effective to'),
  ('title',                   'POLICY',              'ATTRIBUTE', 'STRING',    'ONE', false, 'Policy title'),
  ('version',                 'POLICY',              'ATTRIBUTE', 'STRING',    'ONE', false, 'Policy version'),
  ('status',                  'POLICY',              'ATTRIBUTE', 'STRING',    'ONE', false, 'Policy status'),
  ('identifier',              'CONTROL',             'ATTRIBUTE', 'STRING',    'ONE', false, 'Control identifier'),
  ('description',             'CONTROL',             'ATTRIBUTE', 'STRING',    'ONE', false, 'Control description'),
  ('control_type',            'CONTROL',             'ATTRIBUTE', 'STRING',    'ONE', false, 'Preventive, detective, corrective'),
  ('frequency',               'CONTROL',             'ATTRIBUTE', 'STRING',    'ONE', false, 'Operating frequency'),
  ('implementation_status',   'CONTROL',             'ATTRIBUTE', 'STRING',    'ONE', false, 'Implementation status'),
  ('last_assessed',           'CONTROL',             'ATTRIBUTE', 'TIMESTAMP', 'ONE', false, 'Last assessed time'),
  ('effectiveness_rating',    'CONTROL',             'ATTRIBUTE', 'STRING',    'ONE', false, 'Effectiveness rating'),
  ('title',                   'RISK',                'ATTRIBUTE', 'STRING',    'ONE', false, 'Risk title'),
  ('category',                'RISK',                'ATTRIBUTE', 'STRING',    'ONE', false, 'Risk category'),
  ('inherent_rating',         'RISK',                'ATTRIBUTE', 'STRING',    'ONE', false, 'Inherent rating'),
  ('residual_rating',         'RISK',                'ATTRIBUTE', 'STRING',    'ONE', false, 'Residual rating'),
  ('status',                  'RISK',                'ATTRIBUTE', 'STRING',    'ONE', false, 'Risk status'),
  ('treatment',               'RISK',                'ATTRIBUTE', 'STRING',    'ONE', false, 'Risk treatment'),
  ('title',                   'INCIDENT',            'ATTRIBUTE', 'STRING',    'ONE', false, 'Incident title'),
  ('occurred_at',             'INCIDENT',            'ATTRIBUTE', 'TIMESTAMP', 'ONE', false, 'When the incident occurred'),
  ('detected_at',             'INCIDENT',            'ATTRIBUTE', 'TIMESTAMP', 'ONE', false, 'When it was detected'),
  ('severity',                'INCIDENT',            'ATTRIBUTE', 'STRING',    'ONE', false, 'Severity'),
  ('status',                  'INCIDENT',            'ATTRIBUTE', 'STRING',    'ONE', false, 'Incident status'),
  ('performed_at',            'ASSESSMENT',          'ATTRIBUTE', 'TIMESTAMP', 'ONE', false, 'When the assessment was performed'),
  ('result',                  'ASSESSMENT',          'ATTRIBUTE', 'STRING',    'ONE', false, 'Assessment result'),
  ('method',                  'ASSESSMENT',          'ATTRIBUTE', 'STRING',    'ONE', false, 'Assessment method'),
  ('evidence_type',           'EVIDENCE',            'ATTRIBUTE', 'STRING',    'ONE', false, 'Kind of evidence artefact'),
  ('sensitivity',             'EVIDENCE',            'ATTRIBUTE', 'STRING',    'ONE', false, 'Evidence sensitivity'),
  ('external_identifier',     'SOURCE_RECORD',       'ATTRIBUTE', 'STRING',    'ONE', true,  'Identifier in the source system'),
  ('source_system',           'SOURCE_RECORD',       'ATTRIBUTE', 'STRING',    'ONE', false, 'Source system key');

INSERT INTO memory.predicate_def (predicate, subject_type, object_type, kind, cardinality, erasure_cascade, description) VALUES
  ('holds',            'PERSON',           'IDENTITY_ACCOUNT',    'RELATIONSHIP', 'MANY', true,  'Person holds an identity account'),
  ('member_of',        'PERSON',           'ORGANISATIONAL_UNIT', 'RELATIONSHIP', 'ONE',  false, 'Person is a member of a unit'),
  ('reports_to',       'PERSON',           'PERSON',              'RELATIONSHIP', 'ONE',  false, 'Reporting line'),
  ('grants_access_to', 'IDENTITY_ACCOUNT', 'ASSET',               'RELATIONSHIP', 'MANY', false, 'Account has access to an asset'),
  ('owned_by',         'ASSET',            'PERSON',              'RELATIONSHIP', 'ONE',  false, 'Asset owner (person)'),
  ('owned_by',         'ASSET',            'ORGANISATIONAL_UNIT', 'RELATIONSHIP', 'ONE',  false, 'Asset owner (unit)'),
  ('provided_by',      'ASSET',            'VENDOR',              'RELATIONSHIP', 'MANY', false, 'Asset provided by a vendor'),
  ('implements',       'CONTROL',          'POLICY',              'RELATIONSHIP', 'MANY', false, 'Control implements a policy'),
  ('satisfies',        'POLICY',           'OBLIGATION',          'RELATIONSHIP', 'MANY', false, 'Policy satisfies an obligation'),
  ('mitigates',        'CONTROL',          'RISK',                'RELATIONSHIP', 'MANY', false, 'Control mitigates a risk'),
  ('protects',         'CONTROL',          'ASSET',               'RELATIONSHIP', 'MANY', false, 'Control protects an asset'),
  ('assessed_by',      'CONTROL',          'ASSESSMENT',          'RELATIONSHIP', 'MANY', false, 'Control has an assessment'),
  ('affects',          'RISK',             'ASSET',               'RELATIONSHIP', 'MANY', false, 'Risk affects an asset'),
  ('realises',         'INCIDENT',         'RISK',                'RELATIONSHIP', 'MANY', false, 'Incident realises a risk'),
  ('supports',         'EVIDENCE',         'CONTROL',             'RELATIONSHIP', 'MANY', false, 'Evidence supports a control'),
  ('resolves_to',      'PERSON',           'SOURCE_RECORD',       'RELATIONSHIP', 'MANY', true,  'Entity resolution to a source record'),
  ('resolves_to',      'IDENTITY_ACCOUNT', 'SOURCE_RECORD',       'RELATIONSHIP', 'MANY', true,  'Entity resolution to a source record');

CREATE TABLE memory.entity (
  tenant_id   uuid        NOT NULL REFERENCES platform.tenant (id),
  id          uuid        NOT NULL,
  entity_type text        NOT NULL REFERENCES memory.entity_type (code),
  created_at  timestamptz NOT NULL,
  created_by  uuid        NOT NULL,
  command_id  uuid        NOT NULL,
  PRIMARY KEY (tenant_id, id),
  UNIQUE (tenant_id, id, entity_type)
);
CREATE INDEX entity_by_type ON memory.entity (tenant_id, entity_type);

ALTER TABLE memory.entity ENABLE ROW LEVEL SECURITY;
ALTER TABLE memory.entity FORCE ROW LEVEL SECURITY;
CREATE POLICY entity_isolation_select ON memory.entity
  FOR SELECT TO continuum_app, continuum_eraser USING (tenant_id = (SELECT platform.current_tenant_id()));
CREATE POLICY entity_isolation_insert ON memory.entity
  FOR INSERT TO continuum_app WITH CHECK (tenant_id = (SELECT platform.current_tenant_id()));

GRANT SELECT ON memory.entity_type, memory.predicate_def TO continuum_app, continuum_eraser;
GRANT SELECT, INSERT ON memory.entity TO continuum_app;
GRANT SELECT ON memory.entity TO continuum_eraser;

CREATE TRIGGER entity_append_only BEFORE UPDATE OR DELETE ON memory.entity
  FOR EACH ROW EXECUTE FUNCTION platform.reject_mutation();
