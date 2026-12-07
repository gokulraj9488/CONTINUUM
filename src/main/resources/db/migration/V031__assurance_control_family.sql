-- AP-3 M1 (ADR-031): an assessment version and a run record the control family they belong to.
-- Every AP-2 row is a privileged access review, which is the default, so existing rows stay
-- valid and nothing is rewritten. Adding a column fires no row trigger, so the append-only
-- guarantees on both tables are untouched. The family set is code (ControlFamilies), not a
-- database constraint: a new family must not need a migration to be accepted, and the
-- application refuses unknown families at intake and at start-up.
ALTER TABLE assurance.assessment_version
  ADD COLUMN control_family text NOT NULL DEFAULT 'PRIVILEGED_ACCESS_REVIEW'
    CHECK (control_family ~ '^[A-Z][A-Z0-9_]{0,99}$');

ALTER TABLE assurance.assurance_run
  ADD COLUMN control_family text NOT NULL DEFAULT 'PRIVILEGED_ACCESS_REVIEW'
    CHECK (control_family ~ '^[A-Z][A-Z0-9_]{0,99}$');
